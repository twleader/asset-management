package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Attempt;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.CashRecord;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Receipt;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Request;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Source;
import com.steven.assets.externalmaterials.service.port.StockUniversePort;
import com.steven.assets.externalmaterials.service.port.UsPriceBasisEvidencePort;
import com.steven.assets.externalmaterials.service.port.UsPriceBasisSourcePort;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class UsPriceBasisProducerTest {
    private static final LocalDate D = LocalDate.parse("2026-12-11");
    private static final Instant AT = Instant.parse("2026-12-11T23:00:00.123456789Z");
    private final MarketCalendar calendar = new MarketCalendar(null);
    private final MarketClock clock = new MarketClock(calendar, Clock.fixed(AT, ZoneOffset.UTC));
    private final Saved store = new Saved();
    private final List<Request> calls = new ArrayList<>();
    private final Set<String> symbols = new LinkedHashSet<>(List.of("VT"));

    @Test
    void independentClosesYahooAndCanonicalCashBindToOneCompletedAttempt() {
        var producer = producer(this::fixture);
        producer.captureLatest(AT);
        producer.captureLatest(AT);
        assertThat(calls).hasSize(3);
        assertThat(calls.get(2).url()).contains("assetclass=etf&fromdate=2026-12-10&todate=2026-12-11");
        assertThat(store.saved).hasSize(1);
        var saved = store.saved.getFirst();
        var evidence = saved.json();
        assertThat(evidence.path("status").asText()).isEqualTo("VERIFIED");
        assertThat(evidence.path("rows")).hasSize(502);
        assertThat(evidence.at("/rows/0/date").asText()).isEqualTo("2024-12-11");
        assertThat(evidence.at("/rows/501/date").asText()).isEqualTo(D.toString());
        assertThat(evidence.at("/rows/501/close").asText()).isEqualTo("100");
        assertThat(evidence.at("/appliedCashEvents/0/cash").asText()).isEqualTo("0.4084");
        assertThat(evidence.at("/appliedCashEvents/0/source").asText()).isEqualTo("VANGUARD_ISSUER");
        assertThat(evidence.path("capturedAt").asText()).isEqualTo(AT.truncatedTo(ChronoUnit.MICROS).toString());
        assertThat(saved.receipts()).hasSize(3);
        for (var receipt : saved.receipts()) {
            var source = json(receipt.json());
            assertThat(receipt.hash()).isEqualTo(sha256(bytes(receipt.json())));
            assertThat(source.path("attemptId")).isEqualTo(evidence.path("attemptId"));
            assertThat(source.path("responseSha256").asText()).isEqualTo(sha256(receipt.body()));
            var path = switch (receipt.provider()) {
                case "YAHOO" -> "/chartReceiptSha256";
                case "NASDAQ" -> "/officialCloseReceiptSha256/1";
                case "FINMIND" -> "/officialCloseReceiptSha256/0";
                default -> throw new AssertionError();
            };
            assertThat(evidence.at(path).asText()).isEqualTo(receipt.hash());
        }
    }

    @Test
    void openingWorkerUsesTheTickDateAndSharesSingleFlightWithExistingRetries() throws Exception {
        var source = mock(UsPriceBasisSourcePort.class);
        var universe = mock(StockUniversePort.class);
        var evidence = mock(UsPriceBasisEvidencePort.class);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var checked = new CountDownLatch(1);
        doAnswer(call -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException();
            call.<Set<String>>getArgument(1).add("VT");
            return null;
        }).when(universe).collectHeldStockCodes(anySet(), anySet(), anySet());
        when(evidence.verified("VT", D)).thenAnswer(call -> {
            checked.countDown();
            return true;
        });
        // Even if the worker sees Monday after 18:00 ET, the opening tick still targets Friday.
        var later = new MarketClock(calendar, Clock.fixed(Instant.parse("2026-12-14T23:30:00Z"), ZoneOffset.UTC));
        var producer = new UsPriceBasisProducer(source, universe, calendar, later, evidence);
        producer.requestCapture(Instant.parse("2026-12-14T14:30:00Z"));
        try {
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            producer.requestCapture();
        } finally {
            release.countDown();
        }
        assertThat(checked.await(5, TimeUnit.SECONDS)).isTrue();
        verify(universe).collectHeldStockCodes(anySet(), anySet(), anySet());
        verify(evidence).verified("VT", D);
        verifyNoMoreInteractions(evidence);
        verifyNoInteractions(source);
    }

    @Test
    void emptyYahooTailDoesNotBorrowTheTwoValidOfficialClosesOrEarlierAttempts() {
        var producer = producer(request -> {
            if ("YAHOO".equals(request.provider()) && store.saved.isEmpty()) {
                var raw = UsPriceBasisProof.parse(chart().body());
                for (String path : List.of("/quote/0/close", "/adjclose/0/adjclose")) {
                    var values = (com.fasterxml.jackson.databind.node.ArrayNode)
                            raw.at("/chart/result/0/indicators" + path);
                    values.set(values.size() - 1, JsonNodeFactory.instance.nullNode());
                }
                return new Source(200, bytes(raw.toString()));
            }
            return fixture(request);
        });
        producer.captureLatest(AT);
        var missing = store.saved.getFirst();
        assertThat(missing.json().path("status").asText()).isEqualTo("UNAVAILABLE");
        assertThat(missing.json().path("reason").asText()).isEqualTo("US_CHART_COMPLETED_CLOSE_MISSING");
        assertThat(missing.json().has("rows")).isFalse();
        assertThat(missing.receipts()).hasSize(3);
        producer.captureLatest(Instant.parse("2026-12-14T14:30:00Z"));
        var recovered = store.saved.getLast();
        assertThat(recovered.json().path("status").asText()).isEqualTo("VERIFIED");
        assertThat(recovered.attempt().id()).isNotEqualTo(missing.attempt().id());
        assertThat(recovered.receipts()).hasSize(3).allSatisfy(receipt ->
                assertThat(json(receipt.json()).path("attemptId").asText()).isEqualTo(recovered.attempt().id().toString()));
        assertThat(calls).hasSize(6);
    }

    @Test
    void quotaIsTerminalForRoundButNextScheduledAttemptCanRecover() {
        var producer = producer(request -> {
            if (store.saved.isEmpty() && "FINMIND".equals(request.provider())) {
                return new Source(429, bytes("{}"));
            }
            return fixture(request);
        });
        producer.captureLatest(AT);
        assertThat(store.saved).hasSize(1);
        var failed = store.saved.getFirst();
        assertThat(failed.json().path("status").asText()).isEqualTo("UNAVAILABLE");
        assertThat(failed.json().size()).isEqualTo(7);
        assertThat(failed.json().path("reason").asText()).isEqualTo("FINMIND_HTTP_429");
        assertThat(failed.json().has("rows")).isFalse();
        assertThat(failed.receipts()).hasSize(2);
        producer.captureLatest(AT);
        assertThat(store.saved).hasSize(2);
        assertThat(store.saved.getLast().json().path("status").asText()).isEqualTo("VERIFIED");
        assertThat(store.saved.getLast().attempt().id()).isNotEqualTo(failed.attempt().id());
    }

    @Test
    void nasdaqTransportCanRecoverOnceWithoutChangingUrlOrReusingAnOlderAttempt() {
        producer(request -> {
            if (calls.size() == 3) throw new IOException("private transport details");
            return fixture(request);
        }).captureLatest(AT);
        assertThat(calls).hasSize(4);
        assertThat(calls.get(2)).isEqualTo(calls.getLast());
        var saved = store.saved.getFirst();
        assertThat(saved.json().path("status").asText()).isEqualTo("VERIFIED");
        assertThat(saved.receipts()).hasSize(4).allSatisfy(receipt -> {
            assertThat(receipt.json()).doesNotContain("private transport details");
            assertThat(json(receipt.json()).path("attemptId").asText()).isEqualTo(saved.attempt().id().toString());
        });
        var nasdaq = saved.receipts().stream().filter(r -> "NASDAQ".equals(r.provider())).toList();
        assertThat(nasdaq).hasSize(2);
        assertThat(json(nasdaq.getFirst().json()).path("reason").asText()).isEqualTo("NASDAQ_TRANSPORT_UNAVAILABLE");
        assertThat(nasdaq.getFirst().body()).isNull();
        assertThat(json(nasdaq.getFirst().json()).path("requestNumber").intValue()).isEqualTo(1);
        assertThat(json(nasdaq.getLast().json()).propertyStream().map(java.util.Map.Entry::getKey))
                .containsExactlyInAnyOrder("symbol", "completedDate", "capturedAt", "attemptId", "provider",
                        "requestStart", "requestEnd", "url", "responseSha256", "reason", "currency",
                        "sourceCloseText", "normalizedClose");
        assertThat(saved.json().at("/officialCloseReceiptSha256/1").asText()).isEqualTo(nasdaq.getLast().hash());
    }

    @Test
    void exhaustedRetryRetainsBothFailuresEvenWithTheSameClock() {
        producer(request -> {
            if ("NASDAQ".equals(request.provider())) throw new IOException();
            return fixture(request);
        }).captureLatest(AT);
        assertThat(calls).hasSize(4);
        var saved = store.saved.getFirst();
        assertThat(saved.json().path("reason").asText()).isEqualTo("NASDAQ_TRANSPORT_UNAVAILABLE");
        assertThat(saved.json().has("rows")).isFalse();
        assertThat(saved.receipts()).hasSize(4).extracting(Receipt::hash).doesNotHaveDuplicates();
    }

    @Test
    void alternateClassDoesNotResetTheTransportBudget() {
        producer(request -> {
            if (calls.size() == 4) return new Source(404, bytes("{}"));
            if ("NASDAQ".equals(request.provider())) throw new IOException();
            return fixture(request);
        }).captureLatest(AT);
        assertThat(calls).hasSize(5);
        assertThat(calls.get(2)).isEqualTo(calls.get(3));
        assertThat(calls.getLast().etf()).isFalse();
        assertThat(store.saved.getFirst().json().path("reason").asText()).isEqualTo("NASDAQ_TRANSPORT_UNAVAILABLE");
    }

    @Test
    void nasdaqHttpContentRuntimeAndInterruptErrorsDoNotCauseTransportRetries() {
        for (var failed : List.of(new Source(429, bytes("{}")), new Source(503, null),
                new Source(200, bytes("{")), new Source(200, null), new Source(200, bytes("{}")))) {
            calls.clear();
            store.saved.clear();
            producer(r -> "NASDAQ".equals(r.provider()) ? failed : fixture(r)).captureLatest(AT);
            assertThat(calls).hasSize(3);
            assertThat(store.saved.getFirst().json().path("status").asText()).isEqualTo("UNAVAILABLE");
        }
        calls.clear();
        store.saved.clear();
        producer(r -> {
            if ("NASDAQ".equals(r.provider())) throw new IllegalStateException();
            return fixture(r);
        }).captureLatest(AT);
        assertThat(calls).hasSize(3);
        assertThat(store.saved.getFirst().json().path("reason").asText()).isEqualTo("NASDAQ_RESPONSE_UNAVAILABLE");
        calls.clear();
        store.saved.clear();
        try {
            producer(r -> {
                if ("NASDAQ".equals(r.provider())) throw new InterruptedException();
                return fixture(r);
            }).captureLatest(AT);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(calls).hasSize(3);
            assertThat(store.saved.getFirst().json().path("reason").asText()).isEqualTo("US_PRICE_BASIS_INTERRUPTED");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void onlyAnAbsentNasdaqClassCanUseItsAlternate() {
        var producer = producer(request -> {
            if ("NASDAQ".equals(request.provider()) && request.etf()) return new Source(404, bytes("{}"));
            return fixture(request);
        });
        producer.captureLatest(AT);
        assertThat(store.saved.getFirst().json().path("status").asText()).isEqualTo("VERIFIED");
        assertThat(store.saved.getFirst().receipts()).hasSize(4);
        assertThat(calls.getLast().url()).contains("assetclass=stocks");

        store.saved.clear();
        calls.clear();
        producer(request -> "NASDAQ".equals(request.provider()) ? nasdaq("101.25") : fixture(request)).captureLatest(AT);
        assertThat(calls).hasSize(3);
        assertThat(store.saved.getFirst().json().path("reason").asText()).isEqualTo("US_OFFICIAL_CLOSE_UNVERIFIED");
        assertThat(store.saved.getFirst().json().has("rows")).isFalse();
    }

    @Test
    void clockHonorsNewYorkCloseAndExceptionalCalendar() {
        var producer = producer(this::fixture);
        assertThat(producer.latestEligible(Instant.parse("2026-11-27T22:59:59Z"))).contains(LocalDate.parse("2026-11-25"));
        assertThat(producer.latestEligible(Instant.parse("2026-11-27T23:00:00Z"))).contains(LocalDate.parse("2026-11-27"));
        assertThat(producer.latestEligible(Instant.parse("2026-12-14T14:30:00Z"))).contains(D);
        assertThat(producer.latestEligible(Instant.parse("2029-01-01T23:00:00Z"))).isEmpty();
        assertThat(calendar.isUsTradingDay(LocalDate.parse("2025-01-09"))).isFalse();
    }

    @Test
    void boundedFailuresRotateFairlyAndNeverEmitTransportSecrets() {
        for (int i = 0; i < 33; i++) symbols.add("BAD" + i);
        var producer = producer(request -> { throw new IOException("credential-in-test-exception"); });
        producer.captureLatest(AT);
        assertThat(calls).hasSize(32);
        assertThat(store.saved).hasSize(32);
        producer.captureLatest(AT);
        assertThat(calls.get(33).symbol()).isEqualTo("VT");
        for (var item : store.saved) {
            assertThat(item.json().path("reason").asText()).isEqualTo("YAHOO_TRANSPORT_UNAVAILABLE");
            assertThat(item.receipts().getFirst().json()).doesNotContain("credential-in-test-exception");
        }
    }

    private UsPriceBasisProducer producer(UsPriceBasisSourcePort source) {
        var universe = mock(StockUniversePort.class);
        doAnswer(call -> {
            call.<Set<String>>getArgument(1).addAll(symbols);
            return null;
        }).when(universe).collectHeldStockCodes(anySet(), anySet(), anySet());
        return new UsPriceBasisProducer(request -> {
            calls.add(request);
            return source.fetch(request);
        }, universe, calendar, clock, store);
    }

    private Source fixture(Request request) {
        return switch (request.provider()) {
            case "YAHOO" -> chart();
            case "NASDAQ" -> nasdaq("100.00");
            case "FINMIND" -> new Source(200, bytes("""
                    {"status":200,"data":[{"stock_id":"VT","date":"2026-12-11","Close":99.99999}]}
                    """));
            default -> throw new AssertionError();
        };
    }

    private static Source nasdaq(String price) {
        return new Source(200, bytes("""
                {"status":{"rCode":200},"data":{"symbol":"VT","tradesTable":{"rows":[
                    {"date":"12/11/2026","close":"%s"}]}}}
                """.formatted(price)));
    }

    private Source chart() {
        var root = JsonNodeFactory.instance.objectNode();
        var result = root.putObject("chart").putNull("error").putArray("result").addObject();
        result.putObject("meta").put("currency", "USD").put("symbol", "VT").put("instrumentType", "ETF")
                .put("exchangeTimezoneName", "America/New_York").put("dataGranularity", "1d");
        var times = result.putArray("timestamp");
        var indicators = result.putObject("indicators");
        var raw = indicators.putArray("quote").addObject();
        var adj = indicators.putArray("adjclose").addObject().putArray("adjclose");
        for (var day : D.minusYears(2).datesUntil(D.plusDays(1)).filter(calendar::isUsTradingDay).toList()) {
            long epoch = day.atTime(9, 30).atZone(MarketClock.US_ZONE).toEpochSecond();
            times.add(epoch);
            for (String field : List.of("open", "high", "low", "close", "volume")) raw.withArray(field).add(100);
            if (day.equals(D)) {
                adj.add(100);
                result.putObject("events").putObject("dividends").putObject(Long.toString(epoch))
                        .put("date", epoch).put("amount", new BigDecimal("0.408"));
            } else adj.add(new BigDecimal("99.592"));
        }
        return new Source(200, bytes(root.toString()));
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static JsonNode json(String value) { return UsPriceBasisProof.parse(bytes(value)); }

    private record Result(Attempt attempt, List<Receipt> receipts, JsonNode json) {}

    static class Saved implements UsPriceBasisEvidencePort {
        final List<Result> saved = new ArrayList<>();
        public boolean verified(String symbol, LocalDate date) {
            return !saved.isEmpty() && "VERIFIED".equals(saved.getLast().json().path("status").asText());
        }
        public List<CashRecord> cashRecords(String symbol, LocalDate after, LocalDate through, Instant cutoff) {
            var amount = new BigDecimal("0.4084");
            return List.of(new CashRecord(1, D, amount, BigDecimal.ZERO, "VANGUARD_ISSUER", 9,
                    "a".repeat(64), true, amount));
        }
        public void append(Attempt attempt, List<Receipt> receipts, Instant at, String status, String body) {
            saved.add(new Result(attempt, receipts, json(body)));
        }
    }
}
