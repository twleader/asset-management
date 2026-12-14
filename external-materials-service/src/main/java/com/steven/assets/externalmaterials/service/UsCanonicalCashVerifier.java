package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.CashRecord;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import static com.steven.assets.externalmaterials.service.UsPriceBasisProof.require;

/** Mirrors the US provider ranks and checks each returned date group against its nominal snapshot. */
final class UsCanonicalCashVerifier {
    private static final Set<String> PROVIDERS = Set.of("VANGUARD_ISSUER", "NASDAQ_DIVIDEND_CALENDAR",
            "NASDAQ.stocks", "NASDAQ.etf", "Yahoo Finance (nominal from verified splits)");

    private UsCanonicalCashVerifier() {}

    static List<UsPriceBasisProof.CashEvent> verify(List<CashRecord> rows) {
        var totals = new TreeMap<LocalDate, CashRecord>();
        var ids = new HashSet<Long>();
        for (var row : rows) {
            require(row.id() > 0 && ids.add(row.id()) && row.date() != null && row.snapshotId() > 0 && row.qualified()
                    && row.snapshotHash() != null && row.snapshotHash().matches("[0-9a-f]{64}")
                    && row.source() != null && PROVIDERS.contains(row.source())
                    && row.cash() != null && row.cash().signum() > 0 && row.snapshotCash() != null
                    && row.stock() != null && row.stock().signum() == 0, "US_CANONICAL_CASH_UNVERIFIED");
            totals.merge(row.date(), row, (a, b) -> {
                require(a.snapshotId() == b.snapshotId() && a.source().equals(b.source())
                        && a.snapshotHash().equals(b.snapshotHash()) && a.snapshotCash().compareTo(b.snapshotCash()) == 0,
                        "US_CANONICAL_CASH_REVISION_CONFLICT");
                return new CashRecord(a.id(), a.date(), a.cash().add(b.cash()), a.stock(), a.source(),
                        a.snapshotId(), a.snapshotHash(), true, a.snapshotCash());
            });
        }
        return totals.values().stream().map(row -> {
            require(row.cash().compareTo(row.snapshotCash()) == 0, "US_CANONICAL_CASH_SNAPSHOT_MISMATCH");
            return new UsPriceBasisProof.CashEvent(row.date(), row.cash(), row.source());
        }).toList();
    }
}
