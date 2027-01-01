package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendEvent;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendFetchResult;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.FetchStatus;
import com.steven.assets.externalmaterials.service.port.DividendEvidencePort;
import com.steven.assets.externalmaterials.service.port.EtfDistributionSource;
import com.steven.assets.externalmaterials.service.port.EtfDistributionSource.Distributions;
import com.steven.assets.externalmaterials.service.port.StockUniversePort;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.annotation.Scheduled;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class EtfDistributionSyncServiceTest {
    // 台北已是 2027-01-01，UTC 仍是前一年，用來確認年度依台北時間計算。
    private static final Instant NOW = Instant.parse("2026-12-31T16:30:00Z");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1), TO = LocalDate.of(2028, 12, 31);
    private static final DividendEvent EVENT = new DividendEvent(2027, new BigDecimal("1.72"), null,
            "2027-01-22", null, "2027-02-23", null, "id");

    private final EtfDistributionSource source = mock(EtfDistributionSource.class);
    private final StockUniversePort universe = mock(StockUniversePort.class);
    private final DividendEvidencePort store = mock(DividendEvidencePort.class);
    private final MarketClock clock = mock(MarketClock.class);
    private final EtfDistributionSyncService service = new EtfDistributionSyncService(source, universe, store, clock);

    @BeforeEach void setup() { when(clock.instant()).thenReturn(NOW); }

    private void universe(String... codes) {
        doAnswer(call -> {
            call.<Set<String>>getArgument(0).addAll(List.of(codes));
            call.<Set<String>>getArgument(1).add("VOO");
            return null;
        }).when(universe).collectAllStockCodes(any(), any(), any());
    }

    @Test void recordsOnlyTheIntersectionAsIncompletePartialEvidence() {
        universe("0056", "2330");
        when(source.fetch(FROM, TO)).thenReturn(new Distributions("https://example.test/etfDiv",
                Map.of("0056", List.of(EVENT), "00900", List.of(EVENT), "VOO", List.of(EVENT))));
        service.scheduled();

        var saved = ArgumentCaptor.forClass(DividendFetchResult.class);
        verify(store).record(eq("0056"), eq("台股"), saved.capture(), eq(NOW));
        verifyNoMoreInteractions(store);
        var result = saved.getValue();
        assertThat(result.source()).isEqualTo("EXCHANGE_ETF_DISTRIBUTION").doesNotContain("TWSE", "TPEX");
        assertThat(result.events()).containsExactly(EVENT);
        assertThat(result.status()).isEqualTo(FetchStatus.PARTIAL);
        assertThat(result.scopeFrom()).isEqualTo(FROM);
        assertThat(result.scopeTo()).isEqualTo(TO);
        assertThat(result.sourceAvailableAt()).isNull();
        assertThat(result.sourceUrls()).containsExactly("https://example.test/etfDiv");
        assertThat(result.normalizerVersion()).isEqualTo(2);
        assertThat(result.amountBasis()).isEqualTo("NOMINAL_PER_EX_DATE");
        assertThat(result.dateGroupsComplete()).isFalse();
    }

    @Test void emptyUniverseNeverCallsTheSource() {
        universe();
        service.sync();
        verifyNoInteractions(source, store);
    }

    @Test void sourceFailureWritesNothingAndReleasesTheFlagForTheNextRun() {
        universe("0056");
        when(source.fetch(FROM, TO)).thenThrow(new IllegalStateException("HTTP 503"))
                .thenReturn(new Distributions("https://example.test/etfDiv", Map.of("0056", List.of(EVENT))));
        service.sync();
        verify(source).fetch(FROM, TO);
        verifyNoInteractions(store);
        service.sync();
        verify(store).record(eq("0056"), any(), any(), any());
    }

    @Test void oneFailedCodeDoesNotStopTheOthers() {
        universe("0056", "00713");
        when(source.fetch(FROM, TO)).thenReturn(new Distributions("https://example.test/etfDiv",
                Map.of("0056", List.of(EVENT), "00713", List.of(EVENT))));
        when(store.record(eq("0056"), any(), any(), any())).thenThrow(new IllegalStateException("db"));
        service.sync();
        verify(store).record(eq("00713"), any(), any(), any());
    }

    @Test void reentrantTriggerIsSkippedWhileARunIsInFlight() {
        universe("0056");
        when(source.fetch(FROM, TO)).thenAnswer(call -> {
            service.scheduled();
            return new Distributions("https://example.test/etfDiv", Map.of());
        });
        service.sync();
        verify(source, times(1)).fetch(FROM, TO);
    }

    @Test void runsDailyAtTaipei1720() throws Exception {
        var schedule = EtfDistributionSyncService.class.getMethod("scheduled").getAnnotation(Scheduled.class);
        assertThat(schedule.cron()).isEqualTo("0 20 17 * * *");
        assertThat(schedule.zone()).isEqualTo("Asia/Taipei");
    }
}
