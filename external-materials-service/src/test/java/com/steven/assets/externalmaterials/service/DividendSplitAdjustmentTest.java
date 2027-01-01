package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.StockMarketData.DatedClose;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class DividendSplitAdjustmentTest {

    private static final LocalDate FIRST = LocalDate.of(2025, 6, 10);

    @ParameterizedTest(name = "{0} → {1} 換算因子 {2}")
    @CsvSource({
            "188.65, 47.57, 4",
            "700, 101, 7",
            "2200, 99, 22",
            "100, 50, 2",
            "10, 39, 0.25",
            "50, 100, 0.5",
            // 2.4 與 2 的誤差達 20%，用觀察值
            "240, 100, 2.4",
            "100, 240, 0.4166666667",
    })
    void dividendBeforeJumpIsDividedByFactor(String before, String after, double factor) {
        DividendSplitAdjustment splits = DividendSplitAdjustment.fromCloses(closes(before, after));

        assertThat(splits.toCurrentBasis(12, FIRST)).isCloseTo(12 / factor, within(1e-6));
    }

    @Test
    void ordinaryMovesLeaveDividendUntouched() {
        DividendSplitAdjustment splits = DividendSplitAdjustment.fromCloses(
                closes("100", "51", "101", "90", "99"));

        assertThat(splits.toCurrentBasis(2.6, FIRST.minusYears(1))).isEqualTo(2.6);
    }

    @Test
    void emptyOrSingleCloseHasNoBasisChange() {
        assertThat(DividendSplitAdjustment.fromCloses(List.of()).toCurrentBasis(1.5, FIRST)).isEqualTo(1.5);
        assertThat(DividendSplitAdjustment.fromCloses(closes("100")).toCurrentBasis(1.5, FIRST)).isEqualTo(1.5);
    }

    @Test
    void twoSplitsAccumulateOnlyForDividendsBeforeEach() {
        // 第 2 日 1 拆 4、第 4 日 1 拆 2
        DividendSplitAdjustment splits = DividendSplitAdjustment.fromCloses(
                closes("400", "100", "100", "50"));

        assertThat(splits.toCurrentBasis(8, FIRST)).isEqualTo(1);
        assertThat(splits.toCurrentBasis(8, FIRST.plusDays(2))).isEqualTo(4);
        assertThat(splits.toCurrentBasis(8, FIRST.plusDays(3))).isEqualTo(8);
    }

    @Test
    void exDividendOnOrAfterEffectiveDateIsNotConverted() {
        DividendSplitAdjustment splits = DividendSplitAdjustment.fromCloses(closes("188.65", "47.57"));
        LocalDate effective = FIRST.plusDays(1);

        assertThat(splits.toCurrentBasis(0.36, effective.minusDays(1))).isEqualTo(0.09);
        assertThat(splits.toCurrentBasis(0.36, effective)).isEqualTo(0.36);
        assertThat(splits.toCurrentBasis(0.36, effective.plusDays(1))).isEqualTo(0.36);
    }

    private static List<DatedClose> closes(String... prices) {
        List<DatedClose> rows = new ArrayList<>();
        for (int i = 0; i < prices.length; i++) {
            rows.add(new DatedClose(FIRST.plusDays(i), new BigDecimal(prices[i])));
        }
        return rows;
    }
}
