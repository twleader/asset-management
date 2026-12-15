package com.steven.assets.service;

import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.model.StockHolding;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.repository.StockRepository;
import com.steven.assets.service.PriceQueryService.DisplayPhase;
import com.steven.assets.service.PriceQueryService.DisplaySession;
import com.steven.assets.service.PriceQueryService.LivePrice;
import com.steven.assets.service.srpp.us.UsReportCalendar;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class UsCompletedAssetValuationTest {
    private static final LocalDate DAY = LocalDate.parse("2026-12-14");
    private static final Instant NOON = Instant.parse("2026-12-15T04:00:00Z");
    private static final DisplaySession CLOSED = new DisplaySession(DisplayPhase.AFTER_CLOSE, DAY, DAY);
    private final StockPriceHistoryRepository history = mock(StockPriceHistoryRepository.class);
    private final MarketDataService market = new MarketDataService(null, null, null);
    private final UsCompletedAssetValuation service =
            new UsCompletedAssetValuation(history, new UsReportCalendar(market));

    @Test void exactHistoryAfterRedisLiveOrStartupPreviousCloseKeepsTheOriginalSource() {
        var row = recordFor(DAY);
        when(history.findByStockCodeAndMarketAndTradingDate("VOO", "美股", DAY)).thenReturn(Optional.of(row));
        for (String status : List.of("LIVE", "PREVIOUS_CLOSE")) {
            var actual = service.resolve("VOO", CLOSED, NOON, quote(DAY, status)).orElseThrow();
            assertThat(actual.price()).isEqualByComparingTo("675.31");
            assertThat(actual.closed()).isTrue();
            assertThat(actual.tradingDate()).isEqualTo("2026-12-14");
            assertThat(actual.updatedAt()).isEqualTo("2026-12-14T21:00:00Z");
            assertThat(actual.quoteStatus()).isEqualTo("CLOSE_FALLBACK");
            assertThat(actual.source()).isEqualTo("NASDAQ_REDIS_CLOSE");
            assertThat(actual.buyPrice()).isNull();
            assertThat(actual.sellPrice()).isNull();
        }
        row.setCloseSource("FINMIND_US_CLOSE");
        var corrected = service.resolve("VOO", CLOSED, NOON, quote(DAY, "LIVE")).orElseThrow();
        assertThat(corrected.source()).isEqualTo("FINMIND_US_CLOSE");
        assertThat(corrected.quoteStatus()).isEqualTo("VERIFIED_CLOSE");
    }

    @Test void premarketUsesPreviousTradingSessionWithRealEarlyCloseBoundary() {
        var day = LocalDate.parse("2026-11-27");
        var session = new DisplaySession(DisplayPhase.PREVIOUS_SESSION, day, day.plusDays(3));
        when(history.findByStockCodeAndMarketAndTradingDate("VOO", "美股", day))
                .thenReturn(Optional.of(recordFor(day)));
        var resolved = service.resolve("VOO", session, Instant.parse("2026-11-30T04:00:00Z"), quote(day, "LIVE"));
        assertThat(resolved.orElseThrow().updatedAt()).isEqualTo("2026-11-27T18:00:00Z");
    }

    @Test void noCrossSessionNoOpenReplacementAndNoPrematureOrFutureEvidence() {
        var live = quote(DAY, "LIVE");
        assertThat(service.resolve("VOO", new DisplaySession(DisplayPhase.OPEN, DAY, DAY), NOON, live)).isEqualTo(live);
        assertThat(service.resolve("VOO", CLOSED, Instant.parse("2026-12-14T22:59:59Z"), live)).isEqualTo(live);
        assertThat(service.resolve("VOO", CLOSED, Instant.parse("2026-12-15T16:00:00Z"), live)).isEqualTo(live);
        assertThat(service.resolve("VT", CLOSED, NOON, live)).isEqualTo(live);
        var previous = quote(DAY.minusDays(3), "PREVIOUS_CLOSE");
        assertThat(service.resolve("VOO", CLOSED, NOON, previous)).isEqualTo(previous);
        var verified = quote(DAY, "VERIFIED_CLOSE");
        assertThat(service.resolve("VOO", CLOSED, NOON, verified)).isEqualTo(verified);
        verifyNoInteractions(history);
    }

    @Test void missingOrUnprovenHistoryNeverRelabelsTheExistingTick() {
        var live = quote(DAY, "LIVE");
        assertThat(service.resolve("VOO", CLOSED, NOON, live)).isEqualTo(live);
        var row = recordFor(DAY);
        when(history.findByStockCodeAndMarketAndTradingDate("VOO", "美股", DAY)).thenReturn(Optional.of(row));
        row.setMarket("台股");
        assertThat(service.resolve("VOO", CLOSED, NOON, live)).isEqualTo(live);
        row.setMarket("美股");
        row.setStockCode("VT");
        assertThat(service.resolve("VOO", CLOSED, NOON, live)).isEqualTo(live);
        row.setStockCode("VOO");
        row.setTradingDate(DAY.minusDays(3));
        assertThat(service.resolve("VOO", CLOSED, NOON, live)).isEqualTo(live);
        row.setTradingDate(DAY);
        row.setCloseSource("US_PRICE_BASIS_EVIDENCE:" + "a".repeat(64));
        assertThat(service.resolve("VOO", CLOSED, NOON, live)).isEqualTo(live);
        row.setCloseSource("NASDAQ_REDIS_CLOSE");
        row.setClosePrice(BigDecimal.ZERO);
        assertThat(service.resolve("VOO", CLOSED, NOON, live)).isEqualTo(live);
    }

    @Test void latestAssetsReusesOneValuationAcrossBrokersAndLeavesOrdinaryDisplayUnchanged() {
        var valuation = mock(UsCompletedAssetValuation.class);
        var prices = mock(PriceQueryService.class);
        var stale = quote(DAY, "LIVE");
        when(prices.displaySession("美股")).thenReturn(CLOSED);
        when(prices.getDisplayPrice("VOO", "美股")).thenReturn(stale);
        when(history.findByStockCodeAndMarketAndTradingDate("VOO", "美股", DAY)).thenReturn(Optional.of(recordFor(DAY)));
        var recorded = service.resolve("VOO", CLOSED, NOON, stale);
        when(valuation.resolve(eq("VOO"), eq(CLOSED), any(), eq(stale))).thenReturn(recorded);
        var pricesService = new StockPriceService(null, null, mock(StockRepository.class), prices,
                mock(MarketDataService.class), valuation);
        var asset = AssetSnapshot.builder().id(1L).snapshotDate(DAY).usdExchangeRate(BigDecimal.valueOf(32))
                .stocks(List.of(holding(1L), holding(2L))).build();
        var result = pricesService.getLatestAssets(asset);
        assertThat(result.liveStockValue()).isEqualByComparingTo("43220");
        assertThat(result.stocks()).allMatch(s -> "CLOSE_FALLBACK".equals(s.quoteStatus())
                && "TARGET_SESSION_PRICE".equals(s.valuationSource()));
        assertThat(pricesService.getLiveAssets(asset).stocks()).allMatch(s -> "LIVE".equals(s.quoteStatus()));
        verify(valuation).resolve(eq("VOO"), eq(CLOSED), any(), eq(stale));
    }

    private static StockHolding holding(long id) {
        return StockHolding.builder().id(id).stockCode("VOO").market("美股").shares(BigDecimal.ONE).build();
    }

    private static StockPriceHistory recordFor(LocalDate day) {
        return StockPriceHistory.builder().market("美股").stockCode("VOO").tradingDate(day)
                .closePrice(new BigDecimal("675.31")).closeSource("NASDAQ_REDIS_CLOSE").build();
    }

    private static Optional<LivePrice> quote(LocalDate day, String status) {
        return Optional.of(new LivePrice("VOO", null, "美股", BigDecimal.TEN, null, null, null,
                null, null, null, null, null, null, day.toString(), "2026-12-14T20:58:00Z",
                !"LIVE".equals(status), "NASDAQ", status));
    }
}
