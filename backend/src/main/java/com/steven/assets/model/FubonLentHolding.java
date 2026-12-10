package com.steven.assets.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Instant;

@Entity
@Table(name = "fubon_lent_holding")
@IdClass(FubonLentHolding.IdKey.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FubonLentHolding {

    @Id
    @Column(name = "snapshot_id", nullable = false)
    private Long snapshotId;

    @Id
    @Column(name = "stock_code", nullable = false, length = 20)
    private String stockCode;

    @Column(name = "lent_shares", nullable = false)
    private long lentShares;

    @Column(name = "reference_cash_shares", nullable = false)
    private long referenceCashShares;

    @Column(name = "confirmed_at", nullable = false)
    private Instant confirmedAt;

    @Column(nullable = false)
    private long revision;

    @Column(name = "requires_reconfirmation", nullable = false)
    private boolean requiresReconfirmation;

    public FubonLentHolding(Long snapshotId, String stockCode) {
        this.snapshotId = snapshotId;
        this.stockCode = stockCode;
    }

    public void replaceConfirmation(long lentShares, long referenceCashShares, Instant confirmedAt,
                                    long revision, boolean requiresReconfirmation) {
        this.lentShares = lentShares;
        this.referenceCashShares = referenceCashShares;
        this.confirmedAt = confirmedAt;
        this.revision = revision;
        this.requiresReconfirmation = requiresReconfirmation;
    }

    public record IdKey(Long snapshotId, String stockCode) implements Serializable {}
}
