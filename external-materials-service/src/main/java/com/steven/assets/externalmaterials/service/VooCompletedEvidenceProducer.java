package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.externalmaterials.model.marketdata.VooCompletedSourceWindow;
import com.steven.assets.externalmaterials.service.port.VooCompletedSourcePort;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
class VooCompletedEvidenceProducer {
    private static final LocalDate CALENDAR_START = LocalDate.of(2025, 1, 1);
    private static final LocalDate CALENDAR_END = LocalDate.of(2028, 12, 31);
    // Both regular and shortened sessions wait through the existing 18:00 ET correction boundary.
    private static final LocalTime READY_AT = LocalTime.of(18, 0);

    private final MarketCalendar calendar;
    private final MarketClock clock;
    private final VooCompletedSourcePort sources;
    private final VooCompletedEvidenceStore store;
    private final AtomicBoolean capturing = new AtomicBoolean();

    VooCompletedEvidenceProducer(MarketCalendar calendar, MarketClock clock, VooCompletedSourcePort sources,
                                 VooCompletedEvidenceStore store) {
        this.calendar = calendar;
        this.clock = clock;
        this.sources = sources;
        this.store = store;
    }

    void requestCapture() {
        requestCapture(false);
    }

    void requestRetry() {
        requestCapture(true);
    }

    private void requestCapture(boolean missingOnly) {
        if (!capturing.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                if (missingOnly) retryLatest(clock.instant());
                else captureLatest(clock.instant());
            } catch (RuntimeException failed) {
                log.warn("VOO completion evidence could not be saved (VOO_RECEIPT_STORE_UNAVAILABLE)");
            } finally {
                capturing.set(false);
            }
        });
    }

    Optional<LocalDate> latestEligible(Instant cutoff) {
        ZonedDateTime ny = cutoff.atZone(MarketClock.US_ZONE);
        LocalDate day = ny.toLocalDate();
        if (day.isBefore(CALENDAR_START) || day.isAfter(CALENDAR_END)) return Optional.empty();
        if (ny.toLocalTime().isBefore(READY_AT)) day = day.minusDays(1);
        for (int step = 0; step < 14 && !day.isBefore(CALENDAR_START); step++, day = day.minusDays(1)) {
            if (calendar.isUsTradingDay(day)) return Optional.of(day);
        }
        return Optional.empty();
    }

    List<LocalDate> sessions(LocalDate target) {
        List<LocalDate> newestFirst = new ArrayList<>(VooCompletedSourceWindow.SESSION_COUNT);
        for (LocalDate day = target; !day.isBefore(CALENDAR_START)
                && newestFirst.size() < VooCompletedSourceWindow.SESSION_COUNT; day = day.minusDays(1)) {
            if (calendar.isUsTradingDay(day)) newestFirst.add(day);
        }
        return List.copyOf(newestFirst.reversed());
    }

    void captureLatest(Instant cutoff) {
        latestEligible(cutoff).ifPresent(this::capture);
    }

    void retryLatest(Instant cutoff) {
        latestEligible(cutoff).filter(day -> !store.verified(day, cutoff)).ifPresent(this::capture);
    }

    private void capture(LocalDate target) {
        List<LocalDate> days = sessions(target);
        Map<String, byte[]> raw = new LinkedHashMap<>();
        ObjectNode evidence = null;
        Map<String, String> urls = Map.of();
        String reason = null;
        boolean interrupted = false;
        try {
            if (days.size() != VooCompletedSourceWindow.SESSION_COUNT) {
                throw new VooCompletedEvidenceProof.Unavailable("VOO_CALENDAR_COVERAGE_UNAVAILABLE");
            }
            LocalDate first = days.getFirst();
            var window = new VooCompletedSourceWindow(first, target);
            urls = window.urls();
            boolean sourceUnavailable = false;
            for (String vendor : urls.keySet()) {
                try {
                    raw.put(vendor, sources.fetch(vendor, window));
                } catch (IOException unavailable) {
                    sourceUnavailable = true;
                }
            }
            if (sourceUnavailable) throw new VooCompletedEvidenceProof.Unavailable("VOO_SOURCE_UNAVAILABLE");
            evidence = VooCompletedEvidenceProof.verify(days, raw, store.canonicalCash(first, target, clock.instant()));
        } catch (VooCompletedEvidenceProof.Unavailable invalid) {
            reason = invalid.getMessage();
        } catch (InterruptedException stopped) {
            interrupted = true;
            reason = "VOO_SOURCE_INTERRUPTED";
        } catch (RuntimeException unavailable) {
            reason = "VOO_PROOF_UNAVAILABLE";
        }
        try {
            if (evidence == null) evidence = VooCompletedEvidenceProof.identity(target, raw);
            store.append(target, clock.instant(), reason, VooCompletedEvidenceProof.json(evidence), rawJson(raw, urls));
            if (reason != null) log.warn("VOO completion evidence for {} unavailable ({})", target, reason);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static String rawJson(Map<String, byte[]> raw, Map<String, String> urls) {
        ObjectNode envelope = VooCompletedEvidenceProof.jsonObject();
        raw.forEach((source, bytes) -> envelope.putObject(source)
                .put("url", urls.get(source))
                .put("bodyBase64", Base64.getEncoder().encodeToString(bytes))
                .put("sha256", VooCompletedEvidenceProof.hash(bytes)));
        return VooCompletedEvidenceProof.json(envelope);
    }
}
