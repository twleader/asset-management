package com.steven.assets.service;

import com.steven.assets.dto.ExchangeRatePairDto.Rate;
import com.steven.assets.model.ExchangeRateHistory;
import com.steven.assets.repository.ExchangeRateHistoryRepository;
import com.steven.assets.service.export.ExcelDocRenderer;
import com.steven.assets.service.port.HistoricalDataPort;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static java.math.RoundingMode.HALF_UP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ExchangeRatePairServiceTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-19T16:01:00Z"), ZoneOffset.UTC);
    private final ExchangeRateHistoryRepository repository = mock(ExchangeRateHistoryRepository.class);
    private final HistoricalDataPort external = mock(HistoricalDataPort.class);
    private final ExchangeRatePairService service = new ExchangeRatePairService(repository, external,
            new ExcelDocRenderer(), CLOCK);

    @Test
    void allTwentyDirectionsUseOneTaipeiRangeAndSameDayBankSides() {
        var leg = Map.of("USD", rate("USD", null, 0, "33.0500", "33.1500"),
                "JPY", rate("JPY", "SPOT", 0, "0.2035", "0.2075"),
                "CNY", rate("CNY", "SPOT", 0, "4.9090", "4.9590"),
                "KRW", rate("KRW", "CASH", 0, "0.02288", "0.02678"),
                "TWD", rate("TWD", null, 0, "1", "1"));
        when(repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(
                anyCollection(), eq(TODAY.minusMonths(1)), eq(TODAY))).thenAnswer(invocation -> {
            Collection<String> symbols = invocation.getArgument(0);
            assertThat(symbols).doesNotContain("TWD").doesNotHaveDuplicates();
            return symbols.stream().map(leg::get).toList();
        });
        for (String base : leg.keySet()) {
            for (String quote : leg.keySet()) {
                if (base.equals(quote)) continue;
                var result = service.history(base, quote, 1);
                assertThat(result.derived()).isEqualTo(!quote.equals("TWD"));
                assertThat(result.basis()).isEqualTo(List.of(base, quote).contains("KRW") ? "CASH" : "SPOT");
                assertThat(result.rates()).hasSize(1);
                Rate actual = result.rates().getFirst();
                var b = leg.get(base);
                var q = leg.get(quote);
                assertThat(actual.buyRate()).isEqualByComparingTo(b.getBuyRate().divide(q.getSellRate(), 10, HALF_UP));
                assertThat(actual.sellRate()).isEqualByComparingTo(b.getSellRate().divide(q.getBuyRate(), 10, HALF_UP));
                assertThat(actual.midRate()).isEqualByComparingTo(mid(b).divide(mid(q), 10, HALF_UP));
                assertThat(actual.spread()).isPositive().isEqualByComparingTo(actual.sellRate().subtract(actual.buyRate()));
            }
        }
        verify(repository, times(20)).findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(
                anyCollection(), eq(TODAY.minusMonths(1)), eq(TODAY));
        verifyNoInteractions(external);
    }

    @Test
    void requiresOverlappingValidDaysAndConfirmedBasisAndKeepsFirstExtremes() {
        when(repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(
                List.of("JPY", "KRW"), TODAY.minusMonths(6), TODAY)).thenReturn(List.of(
                rate("JPY", "SPOT", 0, "0.20", "0.22"), rate("KRW", "CASH", 0, "0.02", "0.04"),
                rate("JPY", "SPOT", 1, "0.21", "0.23"), rate("KRW", "SPOT", 1, "0.02", "0.04"),
                rate("JPY", null, 2, "0.20", "0.22"), rate("KRW", "CASH", 2, "0.02", "0.04"),
                rate("JPY", "SPOT", 3, "0.20", "0.22"), rate("KRW", "CASH", 3, "0.02", "0.04"),
                rate("JPY", "SPOT", 4, "0.17", "0.19"), rate("KRW", "CASH", 4, "0.02", "0.04"),
                rate("JPY", "SPOT", 5, "0.20", "0.22"), rate("KRW", "CASH", 6, "0.02", "0.04")));
        var result = service.history("JPY", "KRW", 6);
        assertThat(result.rates()).extracting(Rate::rateDate).containsExactly(TODAY.minusDays(4), TODAY.minusDays(3), TODAY);
        assertThat(result.stats().max()).isEqualByComparingTo("7");
        assertThat(result.stats().min()).isEqualByComparingTo("6");
        assertThat(result.stats().maxDate()).isEqualTo(TODAY.minusDays(3));
        assertThat(result.stats().minDate()).isEqualTo(TODAY.minusDays(4));
        assertThat(result.stats().avg()).isEqualByComparingTo("6.6666666667");
        assertThat(result.stats().range()).isEqualByComparingTo("1");
        assertThat(result.rates().getLast().buyRate()).isEqualByComparingTo("5");
        assertThat(result.rates().getLast().sellRate()).isEqualByComparingTo("11");
    }

    @Test
    void invalidOrUnconfirmedRowsAreNeverProjected() {
        when(repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(
                List.of("CNY"), TODAY.minusMonths(3), TODAY)).thenReturn(List.of(
                rate("CNY", "CASH", 0, "4", "5"), rate("CNY", null, 1, "4", "5"),
                rate("CNY", "SPOT", 2, "5", "5"), rate("CNY", "SPOT", 3, "-1", "5"),
                rate("CNY", "SPOT", 4, "4", "0"), rate("CNY", "SPOT", 5, "6", "5"),
                rate("CNY", "SPOT", 6, null, "5"), rate("CNY", "SPOT", 7, "4", null)));
        var empty = service.history("TWD", "CNY", 3);
        assertThat(empty.rates()).isEmpty();
        assertThat(empty.stats()).isNull();
    }

    @Test
    void usdMidUsesFourPlacesAndTemporaryUsdQuoteIsAllowed() {
        when(repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(
                List.of("USD"), TODAY.minusYears(10), TODAY)).thenReturn(List.of(
                rate("USD", null, 0, "33.0000", "33.0001"), rate("USD", null, 1, "32.2000", "32.2000")));
        var result = service.history("USD", "TWD", 120);
        assertThat(result.rates().getFirst().spread()).isZero();
        assertThat(result.rates().getLast().midRate()).isEqualTo("33.0001");
    }

    @Test
    void workbookUsesSameNumericSeriesAsQueryIncludingSmallInverseAndBasis() throws Exception {
        var days = List.of(rate("KRW", "CASH", 0, "0.02288", "0.02678"),
                rate("USD", null, 0, "33.0500", "33.1500"), rate("USD", null, 1, "32", "33"));
        when(repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(
                List.of("KRW", "USD"), TODAY.minusMonths(1), TODAY)).thenReturn(days);
        Rate expected = service.history("KRW", "USD", 1).rates().getFirst();
        var file = service.export("KRW", "USD", TODAY.minusMonths(1), TODAY);
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(file.content()))) {
            var sheet = workbook.getSheet("KRW_USD");
            assertThat(sheet.getLastRowNum()).isOne();
            assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).contains("韓圓現金", "USD 即期", "換算", "買入 KRW");
            assertThat(sheet.getRow(0).getCell(3).getStringCellValue()).contains("1 KRW 折合 USD");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo(TODAY.toString());
            int index = 1;
            for (var price : List.of(expected.buyRate(), expected.sellRate(), expected.midRate(), expected.spread())) {
                var cell = sheet.getRow(1).getCell(index++);
                assertThat(cell.getCellType()).isEqualTo(CellType.NUMERIC);
                assertThat(BigDecimal.valueOf(cell.getNumericCellValue())).isEqualByComparingTo(price);
                assertThat(cell.getCellStyle().getDataFormatString()).contains(".0000######");
            }
        }
        verifyNoInteractions(external);
    }

    @Test
    void manualBackfillSelectsForeignLegsAndReportsProcessedCounts() {
        var since = TODAY.minusYears(10);
        when(external.backfillExchangeRateFrom("JPY", since)).thenReturn(Map.of("currency", "JPY", "records", 5));
        when(external.backfillExchangeRateFrom("KRW", since)).thenReturn(Map.of("currency", "KRW", "records", 0));
        assertThat(service.backfill("TWD", "JPY").counts()).isEqualTo(Map.of("JPY", 5));
        assertThat(service.backfill("JPY", "KRW").counts()).isEqualTo(Map.of("JPY", 5, "KRW", 0));
        verify(external, times(2)).backfillExchangeRateFrom("JPY", since);
        verify(external).backfillExchangeRateFrom("KRW", since);
        verifyNoMoreInteractions(external);
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsFailedBackfillRatherThanReportingZeroRows() {
        assertThatThrownBy(() -> service.backfill("USD", "TWD")).isInstanceOf(IllegalStateException.class);
    }

    private static BigDecimal mid(ExchangeRateHistory row) {
        return row.getBuyRate().add(row.getSellRate()).divide(BigDecimal.TWO);
    }

    private static ExchangeRateHistory rate(String currency, String basis, int daysAgo, String buy, String sell) {
        return ExchangeRateHistory.builder().currency(currency).quoteBasis(basis).rateDate(TODAY.minusDays(daysAgo))
                .buyRate(buy == null ? null : new BigDecimal(buy)).sellRate(sell == null ? null : new BigDecimal(sell))
                .build();
    }
}
