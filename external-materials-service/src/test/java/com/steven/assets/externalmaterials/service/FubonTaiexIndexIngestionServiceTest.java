package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.PriceData.PriceResult;
import com.steven.assets.externalmaterials.model.marketdata.PriceProjectionData;
import com.steven.assets.externalmaterials.model.marketdata.StockMarketData;
import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FubonTaiexIndexIngestionServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-27T01:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final TaiexChartStore charts = mock(TaiexChartStore.class);

    @Test
    void appliedCanonicalRowProjectsOnlyAfterStoreResultAndPreservesMicroseconds() {
        FubonTaiexIndexStore store = mock(FubonTaiexIndexStore.class);
        PriceCacheWriter writer = mock(PriceCacheWriter.class);
        StockSourceQuery source = mock(StockSourceQuery.class);
        FubonTaiexIndexIngestionService service = service(store, writer, source);
        Instant provider = NOW.plusNanos(123_000);
        TaiexCanonicalData.CanonicalIndex canonical = canonical(provider, "22345.67");
        when(store.persist(any())).thenReturn(new TaiexCanonicalData.PersistResult(
                TaiexCanonicalData.PersistStatus.APPLIED, canonical));
        when(source.loadRecentTaiexCloses(2)).thenReturn(List.of(
                new StockMarketData.ClosePoint(LocalDate.of(2026, 8, 26), new BigDecimal("22000.00"))));
        when(writer.writeTaiwanIndexLive(any())).thenReturn(PriceProjectionData.CacheWriteOutcome.WRITTEN);

        assertThat(service.ingest(event(provider, "22345.67")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_APPLIED);

        ArgumentCaptor<TaiexCanonicalData.Candidate> candidate = ArgumentCaptor.forClass(TaiexCanonicalData.Candidate.class);
        verify(store).persist(candidate.capture());
        assertThat(candidate.getValue().providerUpdatedAt()).isEqualTo(provider);
        assertThat(candidate.getValue().indexPoint()).isEqualByComparingTo("22345.67");
        ArgumentCaptor<PriceResult> cache = ArgumentCaptor.forClass(PriceResult.class);
        verify(writer).writeTaiwanIndexLive(cache.capture());
        assertThat(cache.getValue().freshnessInstant()).isEqualTo(provider);
        assertThat(cache.getValue().source()).isEqualTo("FUBON_INDICES");
        assertThat(cache.getValue().highPrice()).isNull();
        assertThat(cache.getValue().lowPrice()).isNull();
        assertThat(cache.getValue().volume()).isNull();
        verify(charts).advance("IR0001", canonical.tradingDate(), 0,
                new TaiexChartStore.Sample(provider, canonical.indexPoint()));
    }

    @Test
    void rawEqualInputDoesNotRepairUnlessThePriorAppliedCacheProjectionFailed() {
        FubonTaiexIndexStore store = mock(FubonTaiexIndexStore.class);
        PriceCacheWriter writer = mock(PriceCacheWriter.class);
        StockSourceQuery source = mock(StockSourceQuery.class);
        FubonTaiexIndexIngestionService service = service(store, writer, source);
        Instant provider = NOW.plusNanos(456_000);
        TaiexCanonicalData.CanonicalIndex canonical = canonical(provider, "22345.67");
        when(source.loadRecentTaiexCloses(2)).thenReturn(List.of());

        when(store.persist(any())).thenReturn(new TaiexCanonicalData.PersistResult(
                TaiexCanonicalData.PersistStatus.STALE_OR_EQUAL, canonical));
        assertThat(service.ingest(event(provider, "99999.99")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_STALE_OR_EQUAL);
        verify(writer, never()).writeTaiwanIndexLive(any());

        when(store.persist(any())).thenReturn(
                new TaiexCanonicalData.PersistResult(TaiexCanonicalData.PersistStatus.APPLIED, canonical),
                new TaiexCanonicalData.PersistResult(TaiexCanonicalData.PersistStatus.STALE_OR_EQUAL, canonical));
        when(writer.writeTaiwanIndexLive(any())).thenReturn(
                PriceProjectionData.CacheWriteOutcome.FAILED,
                PriceProjectionData.CacheWriteOutcome.WRITTEN);

        assertThat(service.ingest(event(provider, "22345.67")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_APPLIED);
        assertThat(service.ingest(event(provider, "1.00")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.CANONICAL_CACHE_REPAIR);
        ArgumentCaptor<PriceResult> writes = ArgumentCaptor.forClass(PriceResult.class);
        verify(writer, times(2)).writeTaiwanIndexLive(writes.capture());
        verify(charts).advance("IR0001", canonical.tradingDate(), 0,
                new TaiexChartStore.Sample(provider, canonical.indexPoint()));
        verifyNoMoreInteractions(charts);
        assertThat(writes.getAllValues()).allSatisfy(row ->
                assertThat(row.price()).isEqualByComparingTo("22345.67"));
    }

    @Test
    void rejectedFutureOrWrongIdentityHasZeroDbAndRedisSideEffects() {
        FubonTaiexIndexStore store = mock(FubonTaiexIndexStore.class);
        PriceCacheWriter writer = mock(PriceCacheWriter.class);
        StockSourceQuery source = mock(StockSourceQuery.class);
        FubonTaiexIndexIngestionService service = service(store, writer, source);

        assertThat(service.ingest(event(NOW.plusSeconds(31), "22345.67")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.REJECTED);
        assertThat(service.ingest(new FubonTaiexIndexEvent("OTHER", "TWSE", "INDEX", "22345.67",
                NOW.toEpochMilli() * 1_000L))).isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.REJECTED);

        verify(store, never()).persist(any());
        verify(writer, never()).writeTaiwanIndexLive(any());
        verifyNoMoreInteractions(charts);
    }

    @Test
    void dbFailureNeverCallsRedisWriter() {
        FubonTaiexIndexStore store = mock(FubonTaiexIndexStore.class);
        PriceCacheWriter writer = mock(PriceCacheWriter.class);
        StockSourceQuery source = mock(StockSourceQuery.class);
        FubonTaiexIndexIngestionService service = service(store, writer, source);
        when(store.persist(any())).thenReturn(new TaiexCanonicalData.PersistResult(
                TaiexCanonicalData.PersistStatus.FAILED, null));

        assertThat(service.ingest(event(NOW, "22345.67")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_FAILED);
        verify(writer, never()).writeTaiwanIndexLive(any());
        verifyNoMoreInteractions(charts);
    }

    @Test
    void independentProjectionFailuresDoNotMaskACommittedPoint() {
        var store = mock(FubonTaiexIndexStore.class);
        var writer = mock(PriceCacheWriter.class);
        var service = service(store, writer, mock(StockSourceQuery.class));
        var first = canonical(NOW, "20100.00");
        var second = canonical(NOW.plusSeconds(5), "20100.01");
        when(store.persist(any())).thenReturn(TaiexCanonicalData.PersistResult.applied(first),
                TaiexCanonicalData.PersistResult.applied(second));
        when(writer.writeTaiwanIndexLive(any())).thenThrow(new IllegalStateException())
                .thenReturn(PriceProjectionData.CacheWriteOutcome.WRITTEN);
        doThrow(new IllegalStateException()).when(charts).advance("IR0001", second.tradingDate(), 0,
                new TaiexChartStore.Sample(second.providerUpdatedAt(), second.indexPoint()));

        assertThat(service.ingest(event(NOW, "20100.00")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_APPLIED);
        verify(charts).advance("IR0001", first.tradingDate(), 0,
                new TaiexChartStore.Sample(first.providerUpdatedAt(), first.indexPoint()));
        assertThat(service.ingest(event(NOW.plusSeconds(5), "20100.01")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_APPLIED);
        verify(writer, times(2)).writeTaiwanIndexLive(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lateCompletionCannotResurrectOldRepairOrClearANewerFailure(boolean oldFails) throws Exception {
        var store = mock(FubonTaiexIndexStore.class);
        var writer = mock(PriceCacheWriter.class);
        var service = service(store, writer, mock(StockSourceQuery.class));
        var first = canonical(NOW, "20100");
        var second = canonical(NOW.plusSeconds(5), "20101");
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var failed = PriceProjectionData.CacheWriteOutcome.FAILED;
        var success = PriceProjectionData.CacheWriteOutcome.WRITTEN;
        when(store.persist(any())).thenReturn(
                TaiexCanonicalData.PersistResult.applied(first), TaiexCanonicalData.PersistResult.applied(second),
                TaiexCanonicalData.PersistResult.stale(first), TaiexCanonicalData.PersistResult.stale(second));
        when(writer.writeTaiwanIndexLive(any())).thenAnswer(invocation -> {
            blocked.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return oldFails ? failed : success;
        }).thenReturn(oldFails ? success : failed, success);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var older = executor.submit(() -> service.ingest(event(NOW, "20100")));
            try {
                assertThat(blocked.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(service.ingest(event(NOW.plusSeconds(5), "20101")))
                        .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_APPLIED);
            } finally {
                release.countDown();
            }
            older.get(5, TimeUnit.SECONDS);
        }
        assertThat(service.ingest(event(NOW, "20100")))
                .isEqualTo(FubonTaiexIndexIngestionService.IngestionOutcome.DB_STALE_OR_EQUAL);
        assertThat(service.ingest(event(NOW.plusSeconds(5), "20101"))).isEqualTo(oldFails
                ? FubonTaiexIndexIngestionService.IngestionOutcome.DB_STALE_OR_EQUAL
                : FubonTaiexIndexIngestionService.IngestionOutcome.CANONICAL_CACHE_REPAIR);
        verify(writer, times(oldFails ? 2 : 3)).writeTaiwanIndexLive(any());
    }

    private FubonTaiexIndexIngestionService service(
            FubonTaiexIndexStore store, PriceCacheWriter writer, StockSourceQuery source) {
        return new FubonTaiexIndexIngestionService(store, writer, source, charts, CLOCK, "IR0001");
    }

    private static FubonTaiexIndexEvent event(Instant instant, String index) {
        long micros = Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000L),
                instant.getNano() / 1_000L);
        return new FubonTaiexIndexEvent("IR0001", "TWSE", "INDEX", index, micros);
    }

    private static TaiexCanonicalData.CanonicalIndex canonical(Instant instant, String index) {
        return new TaiexCanonicalData.CanonicalIndex("0000", "IR0001", "TWSE",
                instant.atZone(MarketClock.TW_ZONE).toLocalDate(), instant, new BigDecimal(index), "FUBON_INDICES");
    }
}
