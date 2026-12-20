package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort;
import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort.IndexIntradayPoint;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class IndexIntradayChartServiceTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);
    private static final String SYMBOL = "TESTIDX";
    private static final List<IndexIntradayPoint> YAHOO = List.of(new IndexIntradayPoint("09:00", BigDecimal.TEN));
    private final MarketClock clock = mock(MarketClock.class);
    private final MarketCalendar calendar = mock(MarketCalendar.class);
    private final TaiexStreamStatus stream = mock(TaiexStreamStatus.class);
    private final IndexChartSourcePort fallback = mock(IndexChartSourcePort.class);
    private final TaiexChartStore store = mock(TaiexChartStore.class);
    private final IndexIntradayChartService service =
            new IndexIntradayChartService(fallback, store, clock, calendar, stream, SYMBOL);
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
        assertThat(result.getFirst()).isEqualTo(new IndexIntradayPoint("2026-12-18T09:00", BigDecimal.ONE));
        assertThat(result.getLast()).isEqualTo(new IndexIntradayPoint("2026-12-18T13:30", null));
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
                .isEqualTo(new IndexIntradayPoint("2026-12-18T13:30", BigDecimal.TEN));
        verifyNoInteractions(fallback);
        bars.remove(54);
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(54, new Bar(at("13:31:00"), BigDecimal.TEN));
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
        bars.put(54, new Bar(at("13:30:00"), BigDecimal.TEN));
        bars.remove(30);
        assertThat(service.read("TWSE")).isSameAs(YAHOO);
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
                .isEqualTo(new IndexIntradayPoint("2026-12-18T09:00", BigDecimal.valueOf(7)));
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
        verifyNoInteractions(store);
    }

    private static Instant at(String time) {
        return DAY.atTime(java.time.LocalTime.parse(time)).atZone(MarketClock.TW_ZONE).toInstant();
    }
}
