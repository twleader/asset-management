package com.steven.assets.model.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Persisted observations only. The reader decides whether a terminal attempt is usable. */
public record UsPriceBasisReceipt(String hash, String body, UUID attemptId, Instant capturedAt, String status) {
    /** Response digest and length are computed from the stored bytes, not copied from the receipt. */
    public record Source(String hash, String body, UUID attemptId, String symbol, LocalDate date, String provider,
                         Instant capturedAt, String responseSha256, int responseLength) {}

    public record Dividend(long id, LocalDate date, LocalDate exDate, LocalDate rightsDate,
                           BigDecimal cash, BigDecimal stock, String status, String source, Long snapshotId,
                           DividendSnapshot snapshot, Component component) {}

    public record DividendSnapshot(long id, String symbol, String market, String provider, LocalDate from,
                                   LocalDate to, Instant createdAt, String hash, int version, String basis,
                                   boolean groupsComplete) {}

    public record Component(long id, LocalDate exDate, LocalDate rightsDate, BigDecimal cash, BigDecimal stock,
                            Instant availableAt) {}
}
