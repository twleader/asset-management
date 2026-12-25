package com.steven.assets.service.srpp.report;

import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.SourceIdentity;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.Candidate;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.Cursor;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.LockUnavailable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/** 報告計算表只保留最近 10 個交易日。刪除不可復原，任何保留條件無法確認時都保留。 */
@Service
public final class SrppReportRetentionService {
    private static final Logger LOG = LoggerFactory.getLogger(SrppReportRetentionService.class);
    static final int MAX_LOCK_RETRIES = 60;
    private static final int BATCH_TIMEOUT_SECONDS = 60;
    private static final long MAX_ROUND_NANOS = Duration.ofMinutes(30).toNanos();
    private final SrppReportReferencedRuns referencedRuns;
    private final SrppReportRetentionStore store;
    private final TransactionTemplate transaction;
    private final Runnable lockWait;
    private final LongSupplier nanoTime;
    private final AtomicBoolean running = new AtomicBoolean();

    /** next 為 null 代表已無候選。 */
    private record Batch(int deleted, Cursor next) {}

    @Autowired
    public SrppReportRetentionService(SrppReportReferencedRuns referencedRuns, SrppReportRetentionStore store,
                                      PlatformTransactionManager manager) {
        this(referencedRuns, store, manager, SrppReportRetentionService::waitOneSecond, System::nanoTime);
    }

    SrppReportRetentionService(SrppReportReferencedRuns referencedRuns, SrppReportRetentionStore store,
                               PlatformTransactionManager manager, Runnable lockWait, LongSupplier nanoTime) {
        this.referencedRuns = referencedRuns;
        this.store = store;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setTimeout(BATCH_TIMEOUT_SECONDS);
        this.lockWait = lockWait;
        this.nanoTime = nanoTime;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startup() {
        Thread.ofVirtual().name("srpp-report-retention").start(this::purge);
    }

    @Scheduled(cron = "${srpp.report-retention-cron:0 35 3 * * *}", zone = "Asia/Taipei")
    public void purge() {
        if (!running.compareAndSet(false, true)) return;
        try {
            long startedAt = nanoTime.getAsLong();
            int tw = purgeTw(startedAt);
            int us = purgeUs(startedAt);
            LOG.info("SRPP 報告計算保留期清理 twBases={} usPackages={}", tw, us);
        } finally {
            running.set(false);
        }
    }

    private int purgeTw(long startedAt) {
        int deleted = 0;
        int lockRetries = 0;
        try {
            var referenced = referencedRuns.read();
            if (referenced.isEmpty()) {
                LOG.warn("SRPP 台股報告清理本輪略過：無法取得引用清單");
                return 0;
            }
            Cursor cursor = Cursor.START;
            while (cursor != null && withinRound(startedAt)) {
                Cursor from = cursor;
                Batch batch;
                try {
                    batch = Objects.requireNonNull(transaction.execute(tx -> purgeTwBatch(from, referenced.get())));
                } catch (LockUnavailable busy) {
                    if (lockRetries++ == MAX_LOCK_RETRIES) {
                        LOG.warn("SRPP 台股報告清理本輪提前結束：報告表持續使用中 deletedBases={}", deleted);
                        break;
                    }
                    lockWait.run();
                    continue;
                }
                deleted += batch.deleted();
                cursor = batch.next();
            }
        } catch (RuntimeException failure) {
            LOG.warn("SRPP 台股報告清理未完成 exception={}", failure.getClass().getSimpleName());
        }
        return deleted;
    }

    private Batch purgeTwBatch(Cursor from, Set<UUID> referenced) {
        List<Candidate> candidates = store.expiredTwBases(from, referenced,
                SrppStrategyAccountCapture.BASELINE, SrppTwBearHistory.OPEN);
        List<UUID> removable = candidates.stream().filter(SrppReportRetentionService::reservesNothing)
                .map(candidate -> candidate.representative().sharedCalculationId()).toList();
        int deleted = removable.isEmpty() ? 0 : store.deleteTwBases(removable);
        if (candidates.size() < SrppReportRetentionStore.BATCH_SIZE) return new Batch(deleted, null);
        SourceIdentity last = candidates.getLast().representative();
        return new Batch(deleted, new Cursor(last.date(), last.sharedCalculationId()));
    }

    private static boolean reservesNothing(Candidate candidate) {
        return candidate.summary().filter(summary -> SrppReportReservationProjectionCache.verifiedWithoutReservations(
                candidate.representative(), summary.metadataSha256(), summary.version(), summary.projection())).isPresent();
    }

    private int purgeUs(long startedAt) {
        int deleted = 0;
        try {
            while (withinRound(startedAt)) {
                int count = Objects.requireNonNull(transaction.execute(tx -> store.deleteExpiredUsPackages()));
                deleted += count;
                if (count < SrppReportRetentionStore.BATCH_SIZE) break;
            }
        } catch (RuntimeException failure) {
            LOG.warn("SRPP 美股報告清理未完成 exception={}", failure.getClass().getSimpleName());
        }
        return deleted;
    }

    private boolean withinRound(long startedAt) {
        return nanoTime.getAsLong() - startedAt < MAX_ROUND_NANOS;
    }

    private static void waitOneSecond() {
        try {
            Thread.sleep(Duration.ofSeconds(1));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("SRPP_REPORT_RETENTION_INTERRUPTED", interrupted);
        }
    }
}
