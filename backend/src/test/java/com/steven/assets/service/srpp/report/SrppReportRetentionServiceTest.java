package com.steven.assets.service.srpp.report;

import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.SourceIdentity;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.Candidate;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.Cursor;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.LockUnavailable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SrppReportRetentionServiceTest {
    private static final String EMPTY = "{\"bondCandidates\":[],\"reportRows\":[]}";
    private final SrppReportReferencedRuns references = mock(SrppReportReferencedRuns.class);
    private final SrppReportRetentionStore store = mock(SrppReportRetentionStore.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final AtomicInteger waits = new AtomicInteger();
    private final AtomicLong nanos = new AtomicLong();
    private final SrppReportRetentionService service = new SrppReportRetentionService(
            references, store, manager, waits::incrementAndGet, nanos::get);

    @BeforeEach
    void referencesAreReadable() {
        when(references.read()).thenReturn(Optional.of(Set.of()));
    }

    @Test
    void usesReferencedRunsAndTheProtectedDatesOfTheirReaders() {
        Set<UUID> runs = Set.of(UUID.randomUUID());
        when(references.read()).thenReturn(Optional.of(runs));
        service.purge();
        verify(store).expiredTwBases(Cursor.START, runs, SrppStrategyAccountCapture.BASELINE, SrppTwBearHistory.OPEN);
        verify(store, never()).deleteTwBases(any());
        verify(store).deleteExpiredUsPackages();
        var definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(manager, times(2)).getTransaction(definition.capture());
        assertThat(definition.getAllValues()).allSatisfy(d -> assertThat(d.getTimeout()).isEqualTo(60));
    }

    @Test
    void unavailableReferencesSkipOnlyTaiwan() {
        when(references.read()).thenReturn(Optional.empty());
        service.purge();
        verify(store, never()).expiredTwBases(any(), any(), any(), any());
        verify(store, never()).deleteTwBases(any());
        verify(store).deleteExpiredUsPackages();
    }

    @Test
    void failureOfOneMarketDoesNotStopTheOther() {
        when(store.expiredTwBases(any(), any(), any(), any())).thenThrow(new IllegalStateException("tw"));
        service.purge();
        verify(store).deleteExpiredUsPackages();

        var other = mock(SrppReportRetentionStore.class);
        when(other.deleteExpiredUsPackages()).thenThrow(new IllegalStateException("us"));
        var candidate = candidate(1, EMPTY);
        when(other.expiredTwBases(any(), any(), any(), any())).thenReturn(List.of(candidate));
        new SrppReportRetentionService(references, other, manager, waits::incrementAndGet, nanos::get).purge();
        verify(other).deleteTwBases(List.of(candidate.representative().sharedCalculationId()));
    }

    @Test
    void keptCandidatesDoNotBlockTheNextBatchAndFullUsBatchesContinue() {
        var kept = IntStream.range(0, 100).mapToObj(i -> candidate(i, null)).toList();
        var removable = candidate(200, EMPTY);
        var last = kept.getLast().representative();
        when(store.expiredTwBases(eq(Cursor.START), any(), any(), any())).thenReturn(kept);
        when(store.expiredTwBases(eq(new Cursor(last.date(), last.sharedCalculationId())), any(), any(), any()))
                .thenReturn(List.of(removable, candidate(201, null),
                        candidate(202, "{\"bondCandidates\":[],\"reportRows\":[{\"a\":\"b\"}]}")));
        when(store.deleteExpiredUsPackages()).thenReturn(100, 100, 3);
        service.purge();
        verify(store, times(1)).deleteTwBases(any());
        verify(store).deleteTwBases(List.of(removable.representative().sharedCalculationId()));
        verify(store, times(3)).deleteExpiredUsPackages();
    }

    @Test
    void busyLockRetriesTheSameCursor() {
        when(store.expiredTwBases(any(), any(), any(), any())).thenReturn(List.of(candidate(1, EMPTY)));
        when(store.deleteTwBases(any())).thenThrow(new LockUnavailable(null)).thenReturn(1);
        service.purge();
        assertThat(waits).hasValue(1);
        verify(store, times(2)).expiredTwBases(eq(Cursor.START), any(), any(), any());
        verify(store, times(2)).deleteTwBases(any());
        verify(manager).rollback(any());
    }

    @Test
    void exhaustedLockRetriesEndTaiwanAndStillPurgeUs() {
        when(store.expiredTwBases(any(), any(), any(), any())).thenReturn(List.of(candidate(1, EMPTY)));
        when(store.deleteTwBases(any())).thenThrow(new LockUnavailable(null));
        service.purge();
        assertThat(waits).hasValue(60);
        verify(store, times(61)).deleteTwBases(any());
        verify(store).deleteExpiredUsPackages();
    }

    @Test
    void roundStopsAfterThirtyMinutes() {
        doAnswer(call -> {
            nanos.addAndGet(Duration.ofMinutes(10).toNanos());
            return 100;
        }).when(store).deleteExpiredUsPackages();
        service.purge();
        verify(store, times(3)).deleteExpiredUsPackages();
    }

    @Test
    void overlappingRunIsIgnoredAndALaterRunIsAllowed() {
        when(store.deleteExpiredUsPackages()).thenAnswer(call -> {
            service.purge();
            return 0;
        });
        service.purge();
        verify(references, times(1)).read();
        service.purge();
        verify(references, times(2)).read();
    }

    @Test
    void startupRunsOnAVirtualThread() throws Exception {
        var virtual = new CompletableFuture<Boolean>();
        when(references.read()).thenAnswer(call -> {
            virtual.complete(Thread.currentThread().isVirtual());
            return Optional.empty();
        });
        service.startup();
        assertThat(virtual.get(10, TimeUnit.SECONDS)).isTrue();
        verify(references, atLeastOnce()).read();
    }

    private static Candidate candidate(int number, String projection) {
        String hash = "a".repeat(64);
        var source = new SourceIdentity(7, new UUID(1, number), new UUID(2, number), "Codex",
                LocalDate.of(2026, 11, 2), "09:05", hash, hash, "v1", hash, hash, hash,
                "FINAL", Instant.parse("2026-11-02T01:05:00Z"));
        if (projection == null) return new Candidate(source, Optional.empty());
        return new Candidate(source, Optional.of(SrppReportRetentionPostgresTest.summary(source, projection)));
    }
}
