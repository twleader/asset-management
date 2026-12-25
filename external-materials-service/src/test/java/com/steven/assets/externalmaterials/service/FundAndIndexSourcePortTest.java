package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.FundMarketData.DividendRow;
import com.steven.assets.externalmaterials.model.marketdata.FundMarketData.NavResult;
import com.steven.assets.externalmaterials.model.marketdata.IndexDayData.DailyOhlc;
import com.steven.assets.externalmaterials.service.FundNavSourceQuery.FundMasterRow;
import com.steven.assets.externalmaterials.service.port.FundDividendSourcePort;
import com.steven.assets.externalmaterials.service.port.FundNavSourcePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 基金與大盤排程只依賴來源 port；以假 port 驗證寫入與失敗計數。 */
class FundAndIndexSourcePortTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 1);
    private static final BigDecimal VALUE = new BigDecimal("4.563000");

    private final FundNavSourceQuery store = mock(FundNavSourceQuery.class);

    @BeforeEach
    void funds() {
        when(store.findActiveFunds()).thenReturn(List.of(fund("OK"), fund("EMPTY"), fund("ERROR")));
    }

    @Test
    void navPollerWritesLatestAndCountsMissingAndFailedFunds() {
        var summary = new FundNavPoller(store, new FakeNav()).refreshAll();

        assertThat(summary).isEqualTo(new FundNavPoller.RefreshSummary(1, 2, 3));
        verify(store).upsertNav("OK", DATE, VALUE, "FUNDCLEAR");
        verify(store, times(1)).upsertNav(anyString(), any(), any(), anyString());
    }

    @Test
    void navBackfillFetchesOneRangePerYear() {
        FakeNav source = new FakeNav();
        var summary = new FundNavBackfillService(store, source).backfillAll(2);

        assertThat(summary).isEqualTo(new FundNavBackfillService.BackfillSummary(1, 2, 3, 2));
        assertThat(source.okRanges).hasSize(2);
        assertThat(source.okRanges.get(1)[1]).isEqualTo(source.okRanges.get(0)[0].minusDays(1));
    }

    @Test
    void dividendPollerTreatsEmptyAsSuccess() {
        FakeDividend source = new FakeDividend();
        var summary = new FundDividendPoller(store, source).refreshAll();

        assertThat(summary).isEqualTo(new FundDividendPoller.RefreshSummary(2, 1, 3, 1));
        assertThat(source.okRanges).containsExactly("13-0");
        verify(store).upsertDividend("OK", DATE, VALUE, "USD", "每月");
    }

    @Test
    void dividendBackfillFetchesTwelveMonthSegments() {
        FakeDividend source = new FakeDividend();
        var summary = new FundDividendBackfillService(store, source).backfillAll(2);

        assertThat(summary).isEqualTo(new FundDividendBackfillService.BackfillSummary(2, 1, 3, 2));
        assertThat(source.okRanges).containsExactly("12-0", "24-12");
        verify(store, never()).upsertDividend(eq("EMPTY"), any(), any(), any(), any());
    }

    @Test
    void twseIndexPollerWritesEveryReportedColumn() {
        StockSourceQuery stocks = mock(StockSourceQuery.class);
        BigDecimal open = new BigDecimal("1"), high = new BigDecimal("4"),
                low = new BigDecimal("0.5"), close = new BigDecimal("3"), turnover = new BigDecimal("99");
        new TwseIndexPoller((year, month) -> List.of(
                new DailyOhlc(DATE, open, high, low, close, 7L, turnover)), stocks).afternoonRefresh();

        verify(stocks, atLeastOnce()).upsertTwseIndexDaily(DATE, open, high, low, close, 7L, turnover);
    }

    private static FundMasterRow fund(String code) {
        return new FundMasterRow(code, "USD", "offshore", "org", code, "class");
    }

    private static final class FakeNav implements FundNavSourcePort {
        private final List<LocalDate[]> okRanges = new ArrayList<>();

        @Override
        public Optional<NavResult> fetchLatest(String site, String org, String fund, String fundClass) {
            return fetchRange(site, org, fund, fundClass, DATE, DATE).map(List::getFirst);
        }

        @Override
        public Optional<List<NavResult>> fetchRange(String site, String org, String fund, String fundClass,
                                                    LocalDate from, LocalDate to) {
            if ("ERROR".equals(fund)) throw new IllegalStateException("source failed");
            if ("EMPTY".equals(fund)) return Optional.empty();
            okRanges.add(new LocalDate[]{from, to});
            return Optional.of(List.of(new NavResult(DATE, VALUE, "USD")));
        }
    }

    private static final class FakeDividend implements FundDividendSourcePort {
        private final List<String> okRanges = new ArrayList<>();

        @Override
        public List<DividendRow> fetchRecent(String site, String org, String fund, String fundClass, int months) {
            return fetchRange(site, org, fund, fundClass, months, 0);
        }

        @Override
        public List<DividendRow> fetchRange(String site, String org, String fund, String fundClass,
                                            int monthsBackFrom, int monthsBackTo) {
            if ("ERROR".equals(fund)) throw new IllegalStateException("source failed");
            if ("EMPTY".equals(fund)) return List.of();
            okRanges.add(monthsBackFrom + "-" + monthsBackTo);
            return List.of(new DividendRow(DATE, VALUE, "USD", "每月"));
        }
    }
}
