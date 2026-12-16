package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Attempt;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Receipt;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Request;
import com.steven.assets.externalmaterials.service.UsPriceBasisProof.Close;
import com.steven.assets.externalmaterials.service.UsPriceBasisProof.Rejected;
import com.steven.assets.externalmaterials.service.port.StockUniversePort;
import com.steven.assets.externalmaterials.service.port.UsPriceBasisEvidencePort;
import com.steven.assets.externalmaterials.service.port.UsPriceBasisSourcePort;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.erdtman.jcs.JsonCanonicalizer;
import org.springframework.stereotype.Service;

import static com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.sha256;
import static com.steven.assets.externalmaterials.service.UsPriceBasisProof.decimal;
import static com.steven.assets.externalmaterials.service.UsPriceBasisProof.require;

/** Bounded background work only. Vendor calls never run inside the receipt transaction. */
@Service
@Slf4j
@RequiredArgsConstructor
class UsPriceBasisProducer {
    private static final int MAX_SYMBOLS = 32;
    private final UsPriceBasisSourcePort sources;
    private final StockUniversePort universe;
    private final MarketCalendar calendar;
    private final MarketClock clock;
    private final UsPriceBasisEvidencePort store;
    private final AtomicBoolean running = new AtomicBoolean();
    private int cursor;

    void requestCapture() {
        requestCapture(clock.instant());
    }

    /** Pin session selection to the scheduler tick, even if the worker starts later. */
    void requestCapture(Instant cutoff) {
        if (!running.compareAndSet(false, true)) return;
        try {
            Thread.ofVirtual().name("us-completed-price-basis").start(() -> {
                try {
                    captureLatest(cutoff);
                } catch (RuntimeException failure) {
                    log.warn("美股完成日價基背景作業失敗 {}", failure.getClass().getSimpleName());
                } finally {
                    running.set(false);
                }
            });
        } catch (RuntimeException failure) {
            running.set(false);
            throw failure;
        }
    }

    Optional<LocalDate> latestEligible(Instant cutoff) {
        var ny = cutoff.atZone(MarketClock.US_ZONE);
        if (ny.getYear() < 2026 || ny.getYear() > 2028) return Optional.empty();
        var day = ny.toLocalDate();
        if (ny.toLocalTime().isBefore(LocalTime.of(18, 0))) day = day.minusDays(1);
        for (int i = 0; i < 14 && day.getYear() >= 2026; i++, day = day.minusDays(1)) {
            if (calendar.isUsTradingDay(day)) return Optional.of(day);
        }
        return Optional.empty();
    }

    void captureLatest(Instant cutoff) {
        var date = latestEligible(cutoff);
        if (date.isEmpty()) {
            log.warn("美股完成日價基缺口 US_PRICE_BASIS_CALENDAR_UNAVAILABLE");
            return;
        }
        var target = date.get();
        var sessions = target.minusYears(2).datesUntil(target.plusDays(1)).filter(calendar::isUsTradingDay).toList();
        require(!sessions.isEmpty() && target.equals(sessions.getLast()), "US_PRICE_BASIS_CALENDAR_UNAVAILABLE");
        var held = new LinkedHashSet<String>();
        universe.collectHeldStockCodes(new LinkedHashSet<>(), held, new LinkedHashSet<>());
        var symbols = held.stream().filter(code -> code != null && code.matches("[A-Z0-9][A-Z0-9.-]{0,19}"))
                .sorted().toList();
        int attempted = 0;
        for (int i = 0; i < symbols.size() && attempted < MAX_SYMBOLS; i++) {
            if (Thread.currentThread().isInterrupted()) return;
            cursor %= symbols.size();
            String symbol = symbols.get(cursor++);
            try {
                if (store.verified(symbol, target)) continue;
                attempted++;
                capture(new Attempt(UUID.randomUUID(), symbol, target), sessions);
            } catch (RuntimeException unavailable) {
                log.warn("美股完成日價基收據無法保存 {} {} {}", symbol, target, unavailable.getClass().getSimpleName());
            }
        }
    }

    private void capture(Attempt attempt, List<LocalDate> sessions) {
        var receipts = new ArrayList<Receipt>();
        ObjectNode evidence;
        boolean interrupted = false;
        try {
            evidence = verify(attempt, sessions, receipts);
        } catch (InterruptedException stop) {
            interrupted = true;
            evidence = unavailable("US_PRICE_BASIS_INTERRUPTED");
        } catch (Rejected rejected) {
            evidence = unavailable(rejected.getMessage());
        } catch (RuntimeException invalid) {
            evidence = unavailable("US_PRICE_BASIS_PROOF_UNAVAILABLE");
        }
        Instant at = now();
        if (receipts.stream().anyMatch(r -> r.capturedAt().isAfter(at))) {
            evidence = unavailable("US_PRICE_BASIS_CLOCK_INVALID");
        }
        evidence.put("market", UsPriceBasisProof.MARKET).put("symbol", attempt.symbol())
                .put("completedDate", attempt.date().toString()).put("attemptId", attempt.id().toString())
                .put("capturedAt", at.toString());
        try {
            store.append(attempt, List.copyOf(receipts), at, evidence.path("status").asText(), canonical(evidence));
            log.info("美股完成日價基 {} {} {}", attempt.symbol(), attempt.date(), evidence.path("reason").asText("VERIFIED"));
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private ObjectNode verify(Attempt attempt, List<LocalDate> sessions, List<Receipt> receipts)
            throws InterruptedException {
        var symbol = attempt.symbol();
        var date = attempt.date();
        var yahoo = fetch(new Request("YAHOO", symbol, date, false), attempt, receipts);
        try {
            var root = UsPriceBasisProof.parse(yahoo.body());
            boolean etf = "ETF".equals(root.path("chart").path("result").path(0).path("meta")
                    .path("instrumentType").textValue());
            var finmind = official(attempt, "FINMIND", false, receipts);
            var nasdaq = nasdaq(attempt, etf, receipts);
            var close = finmind.price().normalizedClose();
            require(close.compareTo(nasdaq.price().normalizedClose()) == 0, "US_OFFICIAL_CLOSE_UNVERIFIED");
            var events = UsCanonicalCashVerifier.verify(store.cashRecords(symbol, sessions.getFirst(), date, now()));
            var proof = UsPriceBasisProof.chart(root, symbol, sessions, close, events);
            var chart = yahoo.seal(receipts, "VERIFIED");
            var evidence = JsonNodeFactory.instance.objectNode().put("status", "VERIFIED")
                    .put("chartSnapshotSha256", sha256(yahoo.body())).put("chartReceiptSha256", chart.hash())
                    .put("officialClose", decimal(close)).put("verificationMaxDiff", decimal(proof.maxDifference()));
            evidence.putArray("officialCloseReceiptSha256").add(finmind.hash()).add(nasdaq.hash());
            var cash = evidence.putArray("appliedCashEvents");
            for (var event : events) {
                var item = cash.addObject().put("exDate", event.exDate().toString())
                        .put("cash", decimal(event.cash())).put("source", event.source());
                var chartCash = proof.cashDifferences().get(event.exDate());
                if (chartCash != null) item.put("chartSource", "YAHOO").put("chartCash", decimal(chartCash));
            }
            var rows = evidence.putArray("rows");
            for (var bar : proof.rows()) rows.addObject().put("date", bar.date().toString())
                    .put("open", decimal(bar.open())).put("high", decimal(bar.high()))
                    .put("low", decimal(bar.low())).put("close", decimal(bar.close()))
                    .put("volume", Long.toString(bar.volume()));
            return evidence;
        } catch (RuntimeException | InterruptedException failure) {
            yahoo.seal(receipts, reason(failure));
            throw failure;
        }
    }

    private record Official(Close price, String hash) {}

    /** One transport retry per attempt, independent of the existing no-data alternate-class lookup. */
    private Official nasdaq(Attempt attempt, boolean etf, List<Receipt> receipts) throws InterruptedException {
        boolean retried = false, alternate = false;
        while (true) {
            try {
                return official(attempt, "NASDAQ", alternate ? !etf : etf, receipts);
            } catch (Rejected failure) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (!retried && "NASDAQ_TRANSPORT_UNAVAILABLE".equals(failure.getMessage())) {
                    retried = true;
                } else if (!alternate && "NASDAQ_NO_DATA".equals(failure.getMessage())) {
                    alternate = true;
                } else {
                    throw failure;
                }
            }
        }
    }

    private Official official(Attempt attempt, String provider, boolean etf, List<Receipt> receipts)
            throws InterruptedException {
        var response = fetch(new Request(provider, attempt.symbol(), attempt.date(), etf), attempt, receipts);
        try {
            JsonNode root = UsPriceBasisProof.parse(response.body());
            Close price = "FINMIND".equals(provider)
                    ? UsPriceBasisProof.finmindClose(root, attempt.symbol(), attempt.date())
                    : UsPriceBasisProof.nasdaqClose(root, attempt.symbol(), attempt.date());
            response.metadata().put("currency", "USD").put("sourceCloseText", price.sourceCloseText())
                    .put("normalizedClose", decimal(price.normalizedClose()));
            return new Official(price, response.seal(receipts, "AVAILABLE").hash());
        } catch (RuntimeException failure) {
            response.seal(receipts, reason(failure));
            throw failure;
        }
    }

    private record Response(Request request, Instant capturedAt, ObjectNode metadata, byte[] body) {
        Receipt seal(List<Receipt> receipts, String reason) {
            String json = canonical(metadata.put("reason", reason));
            var receipt = new Receipt(request.provider(), capturedAt, json,
                    sha256(json.getBytes(StandardCharsets.UTF_8)), body);
            receipts.add(receipt);
            return receipt;
        }
    }

    private Response fetch(Request request, Attempt attempt, List<Receipt> receipts) throws InterruptedException {
        var metadata = JsonNodeFactory.instance.objectNode().put("attemptId", attempt.id().toString())
                .put("symbol", attempt.symbol()).put("completedDate", attempt.date().toString())
                .put("provider", request.provider()).put("requestStart", request.start().toString())
                .put("requestEnd", request.target().toString()).put("url", request.url());
        byte[] body = null;
        int status = 0;
        boolean interrupted = false;
        boolean transport = false;
        try {
            var source = sources.fetch(request);
            status = source.status();
            body = source.body();
        } catch (IOException unavailable) {
            transport = true;
        } catch (RuntimeException failure) {
            // Do not persist exception text. It may contain response headers or credentials.
        } catch (InterruptedException stop) {
            interrupted = true;
        }
        var at = now();
        metadata.put("capturedAt", at.toString());
        if (body != null) metadata.put("responseSha256", sha256(body));
        var response = new Response(request, at, metadata, body);
        if (status == 200 && body != null && body.length != 0) return response;
        // Preserve two failed calls even under an identical microsecond clock and with no body.
        if ("NASDAQ".equals(request.provider())) {
            metadata.put("requestNumber", 1 + receipts.stream().filter(r -> "NASDAQ".equals(r.provider())).count());
        }
        String reason = interrupted ? "US_PRICE_BASIS_INTERRUPTED"
                : status == 404 && "NASDAQ".equals(request.provider()) ? "NASDAQ_NO_DATA"
                : status == 0 && !transport && "NASDAQ".equals(request.provider()) ? "NASDAQ_RESPONSE_UNAVAILABLE"
                : status == 0 ? request.provider() + "_TRANSPORT_UNAVAILABLE"
                : status == 200 ? request.provider() + "_EMPTY_RESPONSE" : request.provider() + "_HTTP_" + status;
        response.seal(receipts, reason);
        if (interrupted) throw new InterruptedException();
        throw new Rejected(reason);
    }

    private static String canonical(ObjectNode body) {
        try {
            return new JsonCanonicalizer(body.toString()).getEncodedString();
        } catch (IOException failed) {
            throw new Rejected("US_PRICE_BASIS_JCS_FAILURE");
        }
    }

    private static ObjectNode unavailable(String reason) {
        return JsonNodeFactory.instance.objectNode().put("status", "UNAVAILABLE").put("reason", reason);
    }

    private static String reason(Exception failure) {
        return failure instanceof Rejected ? failure.getMessage() : "US_PRICE_BASIS_PROOF_UNAVAILABLE";
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
