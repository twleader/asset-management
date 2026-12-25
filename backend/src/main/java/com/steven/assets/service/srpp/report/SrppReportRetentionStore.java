package com.steven.assets.service.srpp.report;

import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.SourceIdentity;
import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.StoredProjection;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 報告計算表的保留期清理。每個方法都須在呼叫端的交易內執行。 */
public interface SrppReportRetentionStore {
    int BATCH_SIZE = 100;

    record Cursor(LocalDate tradingDate, UUID baseId) {
        public static final Cursor START = new Cursor(LocalDate.EPOCH, new UUID(0, 0));
    }

    record Summary(String metadataSha256, int version, StoredProjection projection) {}

    /** representative 是預留讀取為這個 base 選用的 package。 */
    record Candidate(SourceIdentity representative, Optional<Summary> summary) {}

    /** 依 (trading_date, id) 排序，最多 BATCH_SIZE 筆；少於此數代表已到底。 */
    List<Candidate> expiredTwBases(Cursor after, Set<UUID> referencedRuns, LocalDate firstBaseDate, LocalDate openingDate);

    /** 連同全部 package 刪除，回傳 base 筆數。 */
    int deleteTwBases(Collection<UUID> baseIds);

    /** 刪除一批過期且未被觀察狀態轉移引用的美股 package。 */
    int deleteExpiredUsPackages();

    /** 有讀取交易正在使用 package 表。該批須整批回復後再重試。 */
    final class LockUnavailable extends RuntimeException {
        public LockUnavailable(Throwable cause) {
            super("SRPP_REPORT_RETENTION_LOCK_UNAVAILABLE", cause);
        }
    }
}
