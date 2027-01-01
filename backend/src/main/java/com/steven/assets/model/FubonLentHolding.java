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

/** 各券商的未還出借登錄。表名與類別名沿用最初僅支援富邦時的命名（Task 693）。 */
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
    @Column(name = "broker_id", nullable = false)
    private Long brokerId;

    @Id
    @Column(name = "stock_code", nullable = false, length = 20)
    private String stockCode;

    @Column(name = "lent_shares", nullable = false)
    private long lentShares;

    @Column(name = "reference_cash_shares", nullable = false)
    private long referenceCashShares;

    /** 確認時仍包含在現股內的出借股數。 */
    @Column(name = "undeducted_shares", nullable = false)
    private long undeductedShares;

    @Column(name = "confirmed_at", nullable = false)
    private Instant confirmedAt;

    @Column(nullable = false)
    private long revision;

    @Column(name = "requires_reconfirmation", nullable = false)
    private boolean requiresReconfirmation;

    public FubonLentHolding(Long snapshotId, Long brokerId, String stockCode) {
        this.snapshotId = snapshotId;
        this.brokerId = brokerId;
        this.stockCode = stockCode;
    }

    public void replaceConfirmation(long lentShares, long referenceCashShares, long undeductedShares,
                                    Instant confirmedAt, long revision, boolean requiresReconfirmation) {
        this.lentShares = lentShares;
        this.referenceCashShares = referenceCashShares;
        this.undeductedShares = undeductedShares;
        this.confirmedAt = confirmedAt;
        this.revision = revision;
        this.requiresReconfirmation = requiresReconfirmation;
    }

    /** 沿用到另一快照。使用者沒有重新確認，確認時間與核對狀態原樣保留。 */
    public FubonLentHolding carryTo(Long snapshotId) {
        FubonLentHolding carried = new FubonLentHolding(snapshotId, brokerId, stockCode);
        carried.replaceConfirmation(lentShares, referenceCashShares, undeductedShares,
                confirmedAt, revision, requiresReconfirmation);
        return carried;
    }

    public record IdKey(Long snapshotId, Long brokerId, String stockCode) implements Serializable {}
}
