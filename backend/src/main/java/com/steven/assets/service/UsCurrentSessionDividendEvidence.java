package com.steven.assets.service;

import com.steven.assets.model.CanonicalDividend;
import com.steven.assets.model.CanonicalDividendResolver;
import com.steven.assets.repository.StockDividendHistoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

/** The completed receipt ends on D. A current-session action requires independent canonical coverage. */
@Service
public class UsCurrentSessionDividendEvidence {
    public static final String UNVERIFIED = "US_CURRENT_SESSION_DIVIDEND_UNVERIFIED";
    private static final Comparator<CanonicalDividend.Evidence> ORDER = Comparator
            .comparing(CanonicalDividend.Evidence::observedAt)
            .thenComparingLong(CanonicalDividend.Evidence::observationId);
    private final CanonicalDividendRepository canonical;
    private final StockDividendHistoryRepository history;

    public UsCurrentSessionDividendEvidence(CanonicalDividendRepository canonical,
                                             StockDividendHistoryRepository history) {
        this.canonical = canonical;
        this.history = history;
    }

    /** A verified empty list is distinct from a missing Session. Keep the proof bound to its receipt and cutoff. */
    public static final class Session {
        private final UsCompletedPriceBasis.Snapshot snapshot;
        private final LocalDate date;
        private final Instant cutoff;
        private final List<UsCompletedPriceBasis.CashEvent> cash;

        private Session(UsCompletedPriceBasis.Snapshot snapshot, LocalDate date, Instant cutoff,
                        List<UsCompletedPriceBasis.CashEvent> cash) {
            this.snapshot = snapshot;
            this.date = date;
            this.cutoff = cutoff;
            this.cash = List.copyOf(cash);
        }

        public UsCompletedPriceBasis.Snapshot snapshot() { return snapshot; }
        public LocalDate date() { return date; }
        public Instant cutoff() { return cutoff; }
        public List<UsCompletedPriceBasis.CashEvent> cash() { return cash; }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<Session> find(UsCompletedPriceBasis.Snapshot snapshot, LocalDate date, Instant cutoff) {
        if (!date.isAfter(snapshot.completedDate())
                || !date.equals(cutoff.atZone(ZoneId.of("America/New_York")).toLocalDate())) return Optional.empty();
        var key = new CanonicalDividend.Key(snapshot.symbol(), UsCompletedPriceBasis.MARKET);
        var from = snapshot.completedDate().plusDays(1);
        var rows = history.findAdjustmentEvents(key.code(), key.market(), from, date);
        var projection = CanonicalDividendFinancialFacts.assess(rows);
        // D is the preceding trading day. An action on an intervening closed day is ambiguous.
        if (!projection.available() || projection.events().stream().anyMatch(event ->
                !key.code().equals(event.code()) || !key.market().equals(event.market())
                        || !date.equals(event.date()) || event.stock().signum() != 0)) return Optional.empty();

        var facts = canonical.load(key, cutoff);
        if (!key.equals(facts.key())) return Optional.empty();
        var latest = new HashMap<String, CanonicalDividend.Evidence>();
        for (var receipt : facts.evidence()) {
            if (receipt.observedAt() == null || receipt.observedAt().isAfter(cutoff)
                    || receipt.availableAt() != null && receipt.availableAt().isAfter(cutoff)
                    || receipt.scopeFrom() == null || receipt.scopeFrom().isAfter(date)
                    || receipt.scopeTo() == null || receipt.scopeTo().isBefore(date)
                    || CanonicalDividendResolver.rank(key.market(), receipt.provider()) >= 100) continue;
            latest.merge(receipt.provider(), receipt, (a, b) -> ORDER.compare(a, b) > 0 ? a : b);
        }
        if (latest.values().stream().noneMatch(e -> covers(e, date, cutoff))) return Optional.empty();

        var days = CanonicalDividendResolver.resolve(facts, cutoff, date, false).days().stream()
                .filter(day -> !day.date().isBefore(from) && !day.date().isAfter(date) && !day.withdrawn())
                .toList();
        if (days.size() != projection.events().size()) return Optional.empty();
        if (days.isEmpty()) return Optional.of(new Session(snapshot, date, cutoff, List.of()));
        var day = days.getFirst();
        var source = latest.get(day.source());
        if (!date.equals(day.date()) || !day.financial() || !"RESOLVED".equals(day.resolution())
                || day.stock() == null || day.stock().signum() != 0 || day.cash() == null
                || source == null || !covers(source, date, cutoff)
                || day.observationId() == null || day.observationId() != source.observationId()
                || day.snapshotId() == null || day.snapshotId() != source.snapshotId()
                || rows.stream().anyMatch(row -> !day.snapshotId().equals(row.getSourceSnapshotId())
                        || !day.source().equals(row.getSource()) || !date.equals(row.getExDividendDate())
                        || row.getExRightsDate() != null)
                || day.cash().compareTo(projection.events().getFirst().cash()) != 0) return Optional.empty();
        return Optional.of(new Session(snapshot, date, cutoff, day.cash().signum() == 0 ? List.of()
                : List.of(new UsCompletedPriceBasis.CashEvent(date, day.cash(), day.source()))));
    }

    private static boolean covers(CanonicalDividend.Evidence receipt, LocalDate date, Instant cutoff) {
        return receipt.snapshotId() > 0 && receipt.observationId() > 0 && receipt.version() == 2
                && receipt.contentHash() != null && receipt.contentHash().matches("[0-9a-f]{64}")
                && receipt.complete() && receipt.groupsComplete() && "NOMINAL_PER_EX_DATE".equals(receipt.basis())
                && ("COMPLETE".equals(receipt.status())
                        || "EMPTY_COMPLETE".equals(receipt.status()) && receipt.components().isEmpty())
                && receipt.components().stream().noneMatch(component ->
                        (date.equals(component.cashDate()) || date.equals(component.stockDate()))
                                && component.availableAt() != null && component.availableAt().isAfter(cutoff));
    }
}
