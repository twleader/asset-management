package com.steven.assets.externalmaterials.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.steven.assets.externalmaterials.model.marketdata.StockMarketData.ClosePoint;
import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData.CanonicalIndex;
import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData.FindResult;
import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData.ReadStatus;
import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort;
import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort.IndexIntradayPoint;
import com.steven.assets.externalmaterials.service.port.StockMarketRepository;
import com.steven.assets.externalmaterials.service.port.TaiexCanonicalRepository;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore.Bar;
import com.steven.assets.externalmaterials.service.port.TaiexStreamStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class IndexIntradayChartServiceTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 21);
    private static final BigDecimal ORIGINAL = new BigDecimal("39558.63");
    private static final BigDecimal OFFICIAL = new BigDecimal("39520.69");
    private static final String SYMBOL = "TESTIDX";
    private static final List<IndexIntradayPoint> YAHOO = List.of(new IndexIntradayPoint("09:00", BigDecimal.TEN));
    private final MarketClock clock = mock(MarketClock.class);
    private final MarketCalendar calendar = mock(MarketCalendar.class);
    private final TaiexStreamStatus stream = mock(TaiexStreamStatus.class);
    private final IndexChartSourcePort fallback = mock(IndexChartSourcePort.class);
    private final TaiexChartStore store = mock(TaiexChartStore.class);
    private final StockMarketRepository daily = mock(StockMarketRepository.class);
    private final TaiexCanonicalRepository latest = mock(TaiexCanonicalRepository.class);
    private final IndexIntradayChartService service =
            new IndexIntradayChartService(fallback, store, clock, calendar, stream, daily, latest, SYMBOL);
    private final Map<Integer, Bar> bars = new HashMap<>();

    @BeforeEach
    void setup() {
        when(clock.instant()).thenReturn(at("09:05:30"));
        when(stream.isRunning()).thenReturn(true);
        when(calendar.isTwTradingDayKnown(DAY)).thenReturn(Optional.of(true));
        when(fallback.fetchIndexIntraday("TWSE")).thenReturn(YAHOO);
        when(store.read(SYMBOL, DAY)).thenReturn(bars);
    }

    @Test
    void lastObservationCanSpanSlotBoundaryButIsNeverCopiedToTheNextSlot() {
        bars.put(0, new Bar(at("09:04:00"), BigDecimal.ONE));
        var result = service.read("TWSE");
        assertThat(result).hasSize(55);
        assertThat(result.getFirst()).isEqualTo(new IndexIntradayPoint("2026-12-21T09:00", BigDecimal.ONE));
        assertThat(result.getLast()).isEqualTo(new IndexIntradayPoint("2026-12-21T13:30", null));
        assertThat(result.subList(1, 55)).allSatisfy(point -> assertThat(point.close()).isNull());
        verifyNoInteractions(fallback);
        when(clock.instant()).thenReturn(at("09:05:30.000001"));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(1, new Bar(at("09:05:30"), BigDecimal.TWO));
        assertThat(service.read("TWSE").get(1).close()).isEqualByComparingTo("2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"13:30:59.999999", "13:31", "14:00", "23:59"})
    void completeClosingSeriesDoesNotExpireAfterTheSession(String localTime) {
        when(clock.instant()).thenReturn(at(localTime));
        for (int i = 0; i < 54; i++) {
            bars.put(i, new Bar(at("09:00").plusSeconds(i * 300L + 210), BigDecimal.ONE));
        }
        bars.put(54, new Bar(at("13:30:59.999999"), BigDecimal.TEN));
        assertThat(service.read("TWSE")).hasSize(55).last()
                .isEqualTo(new IndexIntradayPoint("2026-12-21T13:30", BigDecimal.TEN));
        verifyNoInteractions(fallback);
        bars.remove(54);
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(54, new Bar(at("13:31:00"), BigDecimal.TEN));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(54, new Bar(at("13:30:00"), BigDecimal.TEN));
        bars.remove(30);
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        verify(daily).loadRecentTaiexCloses(1);
        verifyNoMoreInteractions(daily, latest);
    }

    @Test
    void coldStartInvalidOrMismatchedTimesAndFailedReadsAlwaysUseWholeFallback() {
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(1, new Bar(at("09:05"), BigDecimal.TEN));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        for (Instant bad : List.of(at("09:03:29.999999"), at("09:05"), at("08:59:59"),
                at("09:04").minusSeconds(86400))) {
            bars.put(0, new Bar(bad, BigDecimal.ONE));
            assertThat(service.read("TWSE")).isSameAs(YAHOO);
        }
        bars.put(0, new Bar(at("09:04"), BigDecimal.ZERO));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(0, new Bar(at("09:04"), BigDecimal.ONE));
        bars.put(1, new Bar(at("09:05:31"), BigDecimal.ONE));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        when(store.read(SYMBOL, DAY)).thenThrow(new IllegalStateException());
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
    }

    @Test
    void publishOnlyCloseAndRejectWholeSeriesWhenEvenOneBarHasInvalidPricesOrRange() {
        Instant time = at("09:04:30");
        bars.put(0, new Bar(time, BigDecimal.TWO, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.valueOf(7)));
        bars.put(1, new Bar(at("09:05:10"), BigDecimal.ONE));
        assertThat(service.read("TWSE")).hasSize(55).first()
                .isEqualTo(new IndexIntradayPoint("2026-12-21T09:00", BigDecimal.valueOf(7)));
        for (Bar invalid : List.of(
                new Bar(time, null, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TWO),
                new Bar(time, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TWO),
                new Bar(time, BigDecimal.TEN, BigDecimal.TWO, BigDecimal.ONE, BigDecimal.TWO),
                new Bar(time, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TWO, BigDecimal.ONE),
                new Bar(time, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TWO, BigDecimal.TEN),
                new Bar(time, BigDecimal.TWO, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TWO),
                new Bar(time, BigDecimal.TWO, new BigDecimal("123456789012345678901"), BigDecimal.ONE, BigDecimal.TWO),
                new Bar(time, BigDecimal.TWO, BigDecimal.TEN, new BigDecimal("0.00000000001"), BigDecimal.TWO))) {
            bars.put(0, invalid);
            assertThat(service.read("TWSE")).as("bar %s", invalid).isSameAs(YAHOO);
        }
    }

    @Test
    void disabledStreamUnknownCalendarHolidayAndOtherMarketsNeverReadChartCache() {
        when(clock.instant()).thenReturn(at("14:00"));
        when(stream.isRunning()).thenReturn(false);
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        when(stream.isRunning()).thenReturn(true);
        when(calendar.isTwTradingDayKnown(DAY)).thenReturn(Optional.empty());
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        when(calendar.isTwTradingDayKnown(DAY)).thenReturn(Optional.of(false));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        when(calendar.isTwTradingDayKnown(DAY)).thenReturn(Optional.of(true));
        for (String market : List.of("DJI", "TPEX")) {
            service.read(market);
            verify(fallback).fetchIndexIntraday(market);
        }
        var invalidSymbol = new IndexIntradayChartService(fallback, store, clock, calendar, stream, daily, latest, "?");
        assertThat(invalidSymbol.read("TWSE")).isSameAs(YAHOO);
        verifyNoInteractions(store, daily, latest);
    }

    @Test
    void dec21UsesTheVerifiedLaterFubonPointWithoutRewritingTheOriginalSnapshotOrTimestamp() {
        completeDay("14:01");
        var snapshot = Map.copyOf(bars);
        var before = TaiexChartSeries.render(at("14:01"), snapshot);
        when(daily.loadRecentTaiexCloses(1)).thenReturn(List.of(new ClosePoint(DAY, OFFICIAL)));
        when(latest.findForTradingDate(DAY)).thenReturn(FindResult.found(
                canonical(at("13:33:15.081033"), new BigDecimal("39520.6900000000"))));

        Logger logger = (Logger) LoggerFactory.getLogger(IndexIntradayChartService.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            var actual = service.read("TWSE");
            assertThat(actual).hasSize(55);
            assertThat(actual.subList(0, 54)).containsExactlyElementsOf(before.subList(0, 54));
            assertThat(actual.getLast()).isEqualTo(new IndexIntradayPoint("2026-12-21T13:30", OFFICIAL));
            assertThat(actual.getLast().close()).isNotSameAs(OFFICIAL);
            assertThat(bars).isEqualTo(snapshot);
            assertThat(bars.get(54)).isEqualTo(new Bar(at("13:30"), ORIGINAL));
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).anySatisfy(message ->
                assertThat(message).contains("source=FUBON_INDICES", "result=VERIFIED_LATEST",
                        "barTime=2026-12-21T05:30:00Z", "providerTime=2026-12-21T05:33:15.081033Z")
                        .doesNotContain(SYMBOL));
        verify(clock).instant();
        verify(store).read(SYMBOL, DAY);
        verify(daily).loadRecentTaiexCloses(1);
        verify(latest).findForTradingDate(DAY);
        verifyNoMoreInteractions(clock, store, daily, latest, fallback);
    }

    @Test
    void neverReadsDailyOrLatestBeforeCloseOrWithInvalidBars() {
        completeDay("13:29:59.999999");
        bars.remove(54);
        assertThat(service.read("TWSE")).hasSize(55).last()
                .isEqualTo(new IndexIntradayPoint("2026-12-21T13:30", null));
        when(clock.instant()).thenReturn(at("13:30"));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(54, new Bar(at("13:30:00.000001"), ORIGINAL));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(54, new Bar(at("13:30"), BigDecimal.ZERO));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        verifyNoInteractions(daily, latest);
    }

    @Test
    void atCloseKeepTheOriginalWhenOfficialIsPendingOrAlreadyEqualRegardlessOfScale() {
        completeDay("13:30");
        var original = TaiexChartSeries.render(at("13:30"), bars);
        when(daily.loadRecentTaiexCloses(1)).thenReturn(List.of())
                .thenReturn(List.of(new ClosePoint(DAY.minusDays(3), OFFICIAL)))
                .thenReturn(List.of(new ClosePoint(DAY, ORIGINAL.setScale(8))));
        for (int i = 0; i < 3; i++) assertThat(service.read("TWSE")).isEqualTo(original);
        verify(daily, times(3)).loadRecentTaiexCloses(1);
        verifyNoInteractions(latest, fallback);
    }

    @Test
    void invalidDailyReadNeverUsesLatestOrReturnsPartialData() {
        completeDay("14:00");
        var today = new ClosePoint(DAY, OFFICIAL);
        when(daily.loadRecentTaiexCloses(1)).thenReturn(null)
                .thenReturn(java.util.Collections.singletonList(null))
                .thenReturn(List.of(today, today))
                .thenReturn(List.of(new ClosePoint(null, OFFICIAL)))
                .thenReturn(List.of(new ClosePoint(DAY.plusDays(1), ORIGINAL)))
                .thenReturn(List.of(new ClosePoint(DAY, null)))
                .thenReturn(List.of(new ClosePoint(DAY, BigDecimal.ZERO)))
                .thenReturn(List.of(new ClosePoint(DAY, BigDecimal.ONE.negate())))
                .thenThrow(new IllegalStateException("private database detail"));
        for (int i = 0; i < 9; i++) assertThat(service.read("TWSE")).isSameAs(YAHOO);
        verifyNoInteractions(latest);
    }

    @Test
    void onlyFoundNonNullAndExactFubonIdentityCanResolveADisagreement() {
        disagreeingDay();
        Instant time = at("13:31");
        var good = canonical(time, OFFICIAL);
        when(latest.findForTradingDate(DAY)).thenReturn(null)
                .thenReturn(FindResult.missing())
                .thenReturn(FindResult.failed())
                .thenReturn(new FindResult(ReadStatus.FAILED, good))
                .thenReturn(FindResult.found(null));
        for (int i = 0; i < 5; i++) assertThat(service.read("TWSE")).isSameAs(YAHOO);
        for (var row : List.of(
                new CanonicalIndex("0001", SYMBOL, "TWSE", DAY, time, OFFICIAL, "FUBON_INDICES"),
                new CanonicalIndex("0000", "OTHER", "TWSE", DAY, time, OFFICIAL, "FUBON_INDICES"),
                new CanonicalIndex("0000", SYMBOL, "TPEX", DAY, time, OFFICIAL, "FUBON_INDICES"),
                new CanonicalIndex("0000", SYMBOL, "TWSE", DAY.minusDays(1), time, OFFICIAL, "FUBON_INDICES"),
                new CanonicalIndex("0000", SYMBOL, "TWSE", DAY, time, OFFICIAL, "YAHOO"),
                canonical(null, OFFICIAL), canonical(time, null),
                canonical(time, BigDecimal.ZERO), canonical(time, BigDecimal.ONE.negate()),
                canonical(time, new BigDecimal("39520.6900000001")))) {
            when(latest.findForTradingDate(DAY)).thenReturn(FindResult.found(row));
            assertThat(service.read("TWSE")).as("invalid row %s", row).isSameAs(YAHOO);
        }
        when(latest.findForTradingDate(DAY)).thenThrow(new IllegalStateException("private database detail"));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
    }

    @Test
    void requireTheExactIntervalAfterTheLastBarSampleThroughNowWithMicrosecondPrecision() {
        disagreeingDay();
        Instant end = at("13:30:59.999999");
        bars.put(54, new Bar(end, ORIGINAL));
        for (Instant invalid : List.of(at("13:30"), end, end.plusNanos(1), at("14:00:00.000001"),
                at("13:31").minusSeconds(86400), at("13:31").plusSeconds(86400))) {
            when(latest.findForTradingDate(DAY)).thenReturn(FindResult.found(canonical(invalid, OFFICIAL)));
            assertThat(service.read("TWSE")).as("invalid time %s", invalid).isSameAs(YAHOO);
        }
        for (Instant valid : List.of(at("13:31"), at("14:00"))) {
            when(latest.findForTradingDate(DAY)).thenReturn(FindResult.found(canonical(valid, OFFICIAL)));
            assertThat(service.read("TWSE")).hasSize(55).last()
                    .isEqualTo(new IndexIntradayPoint("2026-12-21T13:30", OFFICIAL));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456789012345678901", "1234567890.12345678901", "0.00000000001",
            "39520.69000000000", "4E+4"})
    void rejectInvalidCanonicalPrecisionEvenWhenNumericallyEqualToOfficial(String price) {
        completeDay("14:00");
        BigDecimal invalid = new BigDecimal(price);
        when(daily.loadRecentTaiexCloses(1)).thenReturn(List.of(new ClosePoint(DAY, invalid)));
        when(latest.findForTradingDate(DAY)).thenReturn(FindResult.found(canonical(at("13:31"), invalid)));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345678901234567890.0000000000", "1234567890.1234567891", "0.0000000001"})
    void databasePaddingAndExactPrecisionLimitsPreserveTheFubonDecimal(String price) {
        completeDay("13:30:00.000001");
        BigDecimal point = new BigDecimal(price);
        when(daily.loadRecentTaiexCloses(1)).thenReturn(List.of(new ClosePoint(DAY, point.stripTrailingZeros())));
        when(latest.findForTradingDate(DAY)).thenReturn(FindResult.found(canonical(at("13:30:00.000001"), point)));
        assertThat(service.read("TWSE").getLast().close()).isEqualByComparingTo(point);
        verifyNoInteractions(fallback);
    }

    private void completeDay(String now) {
        when(clock.instant()).thenReturn(at(now));
        for (int i = 0; i < 54; i++) {
            bars.put(i, new Bar(at("09:00").plusSeconds(i * 300L + 299), BigDecimal.valueOf(i + 1)));
        }
        bars.put(54, new Bar(at("13:30"), ORIGINAL));
    }

    private void disagreeingDay() {
        completeDay("14:00");
        when(daily.loadRecentTaiexCloses(1)).thenReturn(List.of(new ClosePoint(DAY, OFFICIAL)));
    }

    private static CanonicalIndex canonical(Instant time, BigDecimal price) {
        return new CanonicalIndex("0000", SYMBOL, "TWSE", DAY, time, price, "FUBON_INDICES");
    }

    private static Instant at(String time) {
        return DAY.atTime(java.time.LocalTime.parse(time)).atZone(MarketClock.TW_ZONE).toInstant();
    }
}
