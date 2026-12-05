package com.steven.assets.service.srpp.report;

import com.steven.assets.service.MarketDataService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.steven.assets.service.srpp.report.VooCompletedEvidence.*;

/** Selects the completed US window and adopts only its latest verified receipt at the cutoff. */
@Service
public class VooCompletedEvidenceReader {
    private final VooCompletedEvidenceRepository repository;
    private final MarketDataService market;

    public VooCompletedEvidenceReader(VooCompletedEvidenceRepository repository, MarketDataService market) {
        this.repository = repository;
        this.market = market;
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public VooCompletedEvidence load(Instant cutoff) {
        List<LocalDate> sessions = requiredSessions(cutoff);
        var attempt = repository.findLatest(sessions.getLast(), cutoff)
                .orElseThrow(() -> new IllegalArgumentException(UNAVAILABLE));
        if ("UNAVAILABLE".equals(attempt.status())) throw new RecordedFailure(attempt.reason());
        if (!"VERIFIED".equals(attempt.status()) || attempt.schemaVersion() != 1 || attempt.reason() != null) {
            throw new IllegalArgumentException(INVALID);
        }
        return VooCompletedEvidence.verify(attempt.capturedAt(), cutoff, sessions, attempt.evidenceJson(),
                attempt.evidenceSha256(), attempt.rawSourcesJson(), attempt.rawSourcesSha256());
    }

    static final class RecordedFailure extends IllegalArgumentException {
        private RecordedFailure(String reason) {
            super(reason != null && reason.matches("VOO_[A-Z0-9_]{1,88}") ? reason : UNAVAILABLE);
        }
    }

    List<LocalDate> requiredSessions(Instant cutoff) {
        var local = cutoff.atZone(NEW_YORK);
        LocalDate last = local.toLocalDate();
        if (local.getYear() < 2025 || local.getYear() > 2028) throw new IllegalArgumentException(UNAVAILABLE);
        if (local.getHour() < 18) last = last.minusDays(1);
        for (int skip = 0; skip < 14 && covered(last); skip++, last = last.minusDays(1)) {
            if (market.isTradingDayCachedOnly(MARKET, last).orElseThrow(() -> new IllegalArgumentException(UNAVAILABLE)))
                return sessionsEnding(last);
        }
        throw new IllegalArgumentException(UNAVAILABLE);
    }

    private List<LocalDate> sessionsEnding(LocalDate last) {
        List<LocalDate> sessions = new ArrayList<>(SESSION_COUNT);
        for (LocalDate date = last; sessions.size() < SESSION_COUNT && covered(date); date = date.minusDays(1)) {
            if (market.isTradingDayCachedOnly(MARKET, date).orElseThrow(() -> new IllegalArgumentException(UNAVAILABLE)))
                sessions.add(date);
        }
        if (sessions.size() != SESSION_COUNT) throw new IllegalArgumentException(UNAVAILABLE);
        Collections.reverse(sessions);
        return List.copyOf(sessions);
    }

    private static boolean covered(LocalDate date) { return date.getYear() >= 2025 && date.getYear() <= 2028; }
}
