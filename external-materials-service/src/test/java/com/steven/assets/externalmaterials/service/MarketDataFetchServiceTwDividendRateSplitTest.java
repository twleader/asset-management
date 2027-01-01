package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.StockMarketData.DatedClose;
import com.steven.assets.externalmaterials.service.MarketDataFetchService.DividendRateResult;
import com.steven.assets.externalmaterials.service.port.MarketDataTransportPort;
import com.steven.assets.externalmaterials.service.port.MarketDataTransportPort.TextResponse;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Task 729：FinMind 每股配息須先換算為目前的股數基準再求配息率。 */
class MarketDataFetchServiceTwDividendRateSplitTest {

    private static final Instant TAIPEI_2026_12_31 = Instant.parse("2026-12-31T04:00:00Z");
    private static final Instant TAIPEI_2027_01_01 = Instant.parse("2027-01-01T04:00:00Z");
    private static final String FINMIND = "FinMind(3Y平均)";

    private static final List<DatedClose> SPLIT_0050 = List.of(
            close("2025-06-10", "188.65"), close("2025-06-18", "47.57"), close("2026-07-01", "80.00"),
            close("2026-12-31", "90.90"));

    private static final String DIVIDENDS_0050 = body(
            dividend("2023-01-30", "2023-01-30", 2.6), dividend("2023-07-18", "2023-07-18", 1.9),
            dividend("2024-01-17", "2024-01-17", 3.0), dividend("2024-07-16", "2024-07-16", 1.0),
            dividend("2025-01-17", "2025-01-17", 2.7), dividend("2025-07-21", "2025-07-21", 0.36),
            dividend("2026-01-22", "2026-01-22", 1.0), dividend("2026-07-21", "2026-07-21", 0.6));

    private final StockSourceQuery store = mock(StockSourceQuery.class);
    private final MarketDataTransportPort transport = mock(MarketDataTransportPort.class);

    @BeforeEach
    void emptyResultDataset() throws Exception {
        finMind("TaiwanStockDividendResult", body());
    }

    @Test
    void splitAdjustedRateUsesLastThreeCompleteYears() throws Exception {
        closes(SPLIT_0050);
        finMind("TaiwanStockDividend", DIVIDENDS_0050);

        DividendRateResult result = rateAt(TAIPEI_2026_12_31);

        assertThat(result.source()).isEqualTo(FINMIND);
        assertThat(result.dividendRate()).isEqualByComparingTo("0.011588");
        // 查詢起始日再往前 14 天，且只查一次
        verify(store, times(1)).findDatedClosesSince("0050", "台股", LocalDate.of(2022, 12, 17));
        verify(transport).getFinMind(contains("start_date=2022-12-31"), any());
    }

    @Test
    void nextYearRollsTheThreeYearWindow() throws Exception {
        closes(SPLIT_0050);
        finMind("TaiwanStockDividend", DIVIDENDS_0050);

        assertThat(rateAt(TAIPEI_2027_01_01).dividendRate()).isEqualByComparingTo("0.013330");
    }

    @Test
    void yearBoundaryFollowsTaipeiDateNotUtc() throws Exception {
        closes(SPLIT_0050);
        finMind("TaiwanStockDividend", DIVIDENDS_0050);

        assertThat(rateAt(Instant.parse("2026-12-31T15:59:59Z")).dividendRate()).isEqualByComparingTo("0.011588");
        assertThat(rateAt(Instant.parse("2026-12-31T16:00:00Z")).dividendRate()).isEqualByComparingTo("0.013330");
    }

    @Test
    void withoutSplitTheRateIsPlainAverageOverLatestClose() throws Exception {
        closes(List.of(close("2023-01-03", "27.00"), close("2026-12-31", "40.00")));
        finMind("TaiwanStockDividend", body(
                dividend("2023-07-18", "2023-07-18", 1.0), dividend("2024-07-16", "2024-07-16", 2.0),
                dividend("2025-07-21", "", 3.0), dividend("2026-07-21", "2026-07-21", 9.0)));

        DividendRateResult result = rateAt(TAIPEI_2026_12_31);

        assertThat(result.dividendRate()).isEqualByComparingTo("0.050000");
        assertThat(result.description()).isEqualTo("近 3 年平均配息 2.00 元，殖利率 5.00%");
    }

    @Test
    void exDividendDateDecidesConversionEvenWhenRecordDateIsAfterSplit() throws Exception {
        closes(SPLIT_0050);
        finMind("TaiwanStockDividend", body(dividend("2025-06-20", "2025-06-10", 3.636)));

        // 3.636 ÷ 4 ÷ 90.90
        assertThat(rateAt(TAIPEI_2026_12_31).dividendRate()).isEqualByComparingTo("0.010000");
    }

    @Test
    void blankOrMalformedExDividendDateFallsBackToDate() throws Exception {
        closes(SPLIT_0050);
        finMind("TaiwanStockDividend", body(
                dividend("2025-01-17", "", 1.818), dividend("2025-01-18", "0000-00-00", 1.818)));

        assertThat(rateAt(TAIPEI_2026_12_31).dividendRate()).isEqualByComparingTo("0.010000");
    }

    @Test
    void dividendResultDatasetUsesItsDateAsExDividendDate() throws Exception {
        closes(SPLIT_0050);
        finMind("TaiwanStockDividend", body());
        finMind("TaiwanStockDividendResult", body(
                "{\"date\":\"2025-01-17\",\"stock_and_cache_dividend\":3.636}"));

        DividendRateResult result = rateAt(TAIPEI_2026_12_31);

        assertThat(result.source()).isEqualTo(FINMIND);
        assertThat(result.dividendRate()).isEqualByComparingTo("0.010000");
    }

    @Test
    void closeQueryFailureFallsBackToExchangeYield() throws Exception {
        when(store.findDatedClosesSince(anyString(), anyString(), any()))
                .thenThrow(new IllegalStateException("db down"));
        finMind("TaiwanStockDividend", DIVIDENDS_0050);
        exchangeYield();

        assertExchangeFallback(rateAt(TAIPEI_2026_12_31));
    }

    @Test
    void missingClosesNeverYieldUnadjustedRate() throws Exception {
        closes(List.of());
        finMind("TaiwanStockDividend", DIVIDENDS_0050);
        exchangeYield();

        assertExchangeFallback(rateAt(TAIPEI_2026_12_31));
    }

    private static void assertExchangeFallback(DividendRateResult result) {
        assertThat(result.source()).isEqualTo("TWSE(3Y平均)");
        assertThat(result.dividendRate()).isEqualByComparingTo("0.025000");
    }

    private DividendRateResult rateAt(Instant now) {
        return new MarketDataFetchService(store, mock(TwTyphoonClosureService.class), transport,
                year -> Optional.empty(), Clock.fixed(now, ZoneOffset.UTC)).getDividendRate("0050", "台股");
    }

    private void closes(List<DatedClose> rows) {
        when(store.findDatedClosesSince(eq("0050"), eq("台股"), any())).thenReturn(rows);
    }

    private void finMind(String dataset, String body) throws Exception {
        when(transport.getFinMind(contains("dataset=" + dataset + "&"), any()))
                .thenReturn(new TextResponse(200, body));
    }

    private void exchangeYield() throws Exception {
        when(transport.get(contains("/exchangeReport/BWIBBU?"), any(), any())).thenReturn(new TextResponse(200,
                "{\"fields\":[\"日期\",\"殖利率(%)\"],\"data\":[[\"12/01\",\"2.50\"]]}"));
    }

    private static DatedClose close(String date, String price) {
        return new DatedClose(LocalDate.parse(date), new BigDecimal(price));
    }

    private static String dividend(String date, String exDate, double cash) {
        return "{\"date\":\"" + date + "\",\"CashExDividendTradingDate\":\"" + exDate
                + "\",\"CashEarningsDistribution\":" + cash + ",\"CashStatutorySurplus\":0}";
    }

    private static String body(String... rows) {
        return "{\"data\":[" + String.join(",", rows) + "]}";
    }
}
