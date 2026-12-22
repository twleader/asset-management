package com.steven.assets.bff.dashboard;

import com.steven.assets.bff.common.LentHoldings;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DashboardLentHoldingsTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2020-01-02T04:00:00Z"), ZoneOffset.UTC);
    private static final String DATE = "2020-01-02";
    private static final String CODE = "00X1B";
    private static final long FUBON = 33;

    @Test
    void supplementsOnlyVerifiedCashBasisAndLeavesRawInputsUnchanged() {
        var snapshot = detail(cash(7, FUBON, 2000), cash(8, 44, 700));
        var live = live(liveRow(7, 2000), liveRow(8, 700));
        var result = LentHoldings.project(loan(2000, 3000, 123_450), snapshot, live, CLOCK);

        assertThat(position(result)).containsEntry("canCombine", true).containsEntry("combinedShares", 5000L)
                .containsEntry("totalHeldShares", 5700L);
        assertThat(amounts(result, "lentAdjustment"))
                .containsEntry("totalAssets", new BigDecimal("623450"))
                .containsEntry("twStockValue", new BigDecimal("323450"))
                .containsEntry("usStockValue", new BigDecimal("10000"))
                .containsEntry("ukStockValue", new BigDecimal("0"));
        assertThat(amounts(result, "selectedAssetClass"))
                .containsEntry("cashValue", new BigDecimal("300000"))
                .containsEntry("totalTwdDeposit", new BigDecimal("250000"))
                .containsEntry("totalUsdDeposit", new BigDecimal("50000"))
                .containsEntry("totalFundValue", new BigDecimal("5000"))
                .containsEntry("bondValue", new BigDecimal("303450"))
                .containsEntry("bondShortValue", new BigDecimal("303450"))
                .containsEntry("stockValue", new BigDecimal("20000"));
        @SuppressWarnings("unchecked")
        var classified = (List<Map<String, Object>>) result.get("classifiedHoldings");
        assertThat(classified.getLast()).containsEntry("lent", true)
                .containsEntry("currentValue", new BigDecimal("123450"));
        assertThat(result.get("selectedClassBuckets")).isEqualTo(Map.of(
                "成長型", List.of(), "收益型", List.of(), "短期", List.of(
                        new LentHoldings.ClassItem("測試債券", new BigDecimal("303450"))),
                "中期", List.of(), "長期", List.of()));
        assertThat(lentHoldings(result).get("totalHeldSharesByCode")).isEqualTo(Map.of(CODE, 5700L));
        assertThat(snapshot).doesNotContainKeys("selectedAssetClass", "lentAdjustment");
    }

    @Test
    void oldLoanAndCashAfterReturnCannotDoubleCount() {
        var snapshot = detail(cash(7, FUBON, 5000));
        var result = LentHoldings.project(loan(2000, 3000, 123_450), snapshot,
                live(liveRow(7, 5000)), CLOCK);

        assertThat(position(result)).containsEntry("canCombine", false).containsEntry("combinedShares", null);
        assertThat(amounts(result, "lentAdjustment")).containsEntry("totalValue", BigDecimal.ZERO);
        assertThat(result).doesNotContainKey("selectedAssetClass");
    }

    @Test
    void freshLiveQuantityDoesNotRebaseTheFrozenAddition() {
        var snapshot = detail(cash(7, FUBON, 2000));
        var result = LentHoldings.project(loan(2000, 3000, 123_450), snapshot,
                live(liveRow(7, 5000)), CLOCK);

        assertThat(position(result)).containsEntry("canCombine", false);
        // The adjusted amount uses the coherent closed snapshot totals, never the incompatible live quantity.
        assertThat(amounts(result, "lentAdjustment")).containsEntry("totalAssets", new BigDecimal("623450"));
    }

    @Test
    void allLentCanCountWithNoCashRowButUnknownBrokerCannotProveAbsence() {
        var loan = loan(0, 3000, 123_450);
        var full = LentHoldings.project(loan, detail(cash(8, 44, 700)),
                live(liveRow(8, 700)), CLOCK);
        assertThat(position(full)).containsEntry("combinedShares", 3000L);

        Map<String, Object> unknown = new LinkedHashMap<>(cash(9, FUBON, 700));
        unknown.put("brokerId", null);
        var unprovable = LentHoldings.project(loan, detail(unknown), Map.of(), CLOCK);
        assertThat(position(unprovable)).containsEntry("canCombine", false);
        assertThat(unprovable).doesNotContainKey("selectedAssetClass");
    }

    @Test
    void missingPriceStillShowsVerifiedSharesButCannotAddAValue() {
        var result = LentHoldings.project(loan(2000, 3000, null), detail(cash(7, FUBON, 2000)),
                Map.of(), CLOCK);
        assertThat(position(result)).containsEntry("combinedShares", 5000L)
                .containsEntry("estimatedValue", null);
        assertThat(amounts(result, "lentAdjustment")).containsEntry("totalValue", BigDecimal.ZERO);
        assertThat(result).doesNotContainKey("selectedAssetClass");
    }

    @Test
    void presentationDeduplicatesAndSortsChoicesWhilePreservingClearedRevision() {
        Map<String, Object> read = Map.of("editable", true, "positions", List.of(
                Map.of("brokerId", 1, "stockCode", "BBBB", "stockName", "紀錄原始名稱", "currentCashShares", 700,
                        "lentShares", 0, "revision", 9),
                Map.of("brokerId", 1, "stockCode", "DDDD", "stockName", "有效出借", "currentCashShares", 100,
                        "lentShares", 1, "revision", 2)), "cashPositions", List.of(
                Map.of("brokerId", 1, "stockCode", "CCCC", "stockName", "現股", "currentCashShares", 1400),
                Map.of("brokerId", 1, "stockCode", "BBBB", "stockName", "現股名稱", "currentCashShares", 300),
                Map.of("brokerId", 2, "stockCode", "BBBB", "brokerName", "乙", "currentCashShares", 40),
                Map.of("stockCode", "AAAA", "stockName", "現股", "currentCashShares", 1)));
        Map<String, Object> view = LentHoldings.present(read);
        assertThat(displayRows(view, "displayPositions")).extracting(row -> row.get("stockCode"))
                .containsExactly("DDDD");
        List<Map<String, Object>> choices = displayRows(view, "confirmationChoices");
        assertThat(choices).extracting(row -> row.get("stockCode")).containsExactly("AAAA", "BBBB", "BBBB", "CCCC", "DDDD");
        assertThat(choices.get(1)).containsEntry("lentShares", 0).containsEntry("revision", 9)
                .containsEntry("currentCashShares", 700);
        assertThat(choices.get(2)).containsEntry("brokerId", 2).containsEntry("brokerName", "乙")
                .containsEntry("currentCashShares", 40).containsEntry("revision", null);
        assertThat(choices.getFirst()).containsEntry("revision", null);
        assertThat(view).doesNotContainKeys("positions", "cashPositions");
    }

    @Test
    void verifiedRowUsesTotalHeldSharesForCostValueProfitAndDividend() {
        var snapshot = detail(cash(7, FUBON, 5000, 244_300));
        var merged = List.of(merged(5000, 244_300, 257_000, 1000));
        var row = LentHoldings.combineRows(merged, loan(5000, 5000, 257_000), snapshot,
                live(liveRow(7, 5000)), CLOCK).getFirst();
        assertAmounts(row, Map.of("shares", "10000", "cashShares", "5000", "lentShares", "5000",
                "investmentCost", "488600", "avgCostOriginal", "48.86", "currentValue", "514000",
                "profit", "25400", "estimatedDividend", "2000"));
        assertThat((BigDecimal) row.get("profitRate")).isEqualByComparingTo("0.051985");
        assertThat(merged.getFirst()).containsEntry("shares", new BigDecimal("5000")).doesNotContainKey("lentShares");
    }

    @Test
    void lentCostUsesOnlyTheLendingBrokerAverage() {
        var snapshot = detail(cash(7, FUBON, 2000, 20_000), cash(8, 44, 1000, 90_000));
        var row = LentHoldings.combineRows(List.of(merged(3000, 110_000, 150_000, 300)),
                loan(2000, 3000, 150_000), snapshot, Map.of(), CLOCK).getFirst();
        assertAmounts(row, Map.of("shares", "6000", "investmentCost", "140000",
                "currentValue", "300000", "profit", "160000", "estimatedDividend", "600"));
    }

    @Test
    void sameCodeAcrossBrokersAddsEachCountedPartOnceAndPartlyPendingCodeIsNotCombined() {
        var snapshot = detail(cash(7, FUBON, 2000, 20_000), cash(8, 44, 1000, 90_000), cash(9, 55, 500, 5_000));
        var first = recorded(FUBON, 2000, 3000, 1000, 100_000);
        var second = recorded(44, 1000, 100, 0, 5_000);
        var included = recorded(55, 500, 500, 500, null);
        var both = loans(second, included, first);
        var result = LentHoldings.project(both, snapshot, Map.of(), CLOCK);
        var rows = displayRows(lentHoldings(result), "displayPositions");
        assertThat(rows).extracting(row -> row.get("brokerId")).containsExactly(FUBON, 44L, 55L);
        assertThat(rows).extracting(row -> row.get("combinedShares")).containsExactly(4000L, 1100L, 500L);
        assertThat(rows).extracting(row -> row.get("cashIncluded")).containsExactly(false, false, true);
        assertThat(rows).allSatisfy(row -> assertThat(row).containsEntry("totalHeldShares", 5600L));
        assertThat(lentHoldings(result).get("totalHeldSharesByCode")).isEqualTo(Map.of(CODE, 5600L));
        assertThat(amounts(result, "lentAdjustment")).containsEntry("totalValue", new BigDecimal("105000"));
        // 20000×2000÷2000 + 90000×100÷1000。
        var merged = merged(3500, 115_000, 175_000, 350);
        var row = LentHoldings.combineRows(List.of(merged), both, snapshot, Map.of(), CLOCK).getFirst();
        assertAmounts(row, Map.of("shares", "5600", "cashShares", "3500", "lentShares", "2100",
                "investmentCost", "144000", "currentValue", "280000", "estimatedDividend", "560"));

        second.put("requiresReconfirmation", true);
        second.put("effectiveLentShares", 0);
        second.put("estimatedValue", null);
        var partial = LentHoldings.project(both, snapshot, Map.of(), CLOCK);
        assertThat(lentHoldings(partial).get("totalHeldSharesByCode")).isEqualTo(Map.of());
        assertThat(displayRows(lentHoldings(partial), "displayPositions").getFirst())
                .containsEntry("combinedShares", 4000L).containsEntry("totalHeldShares", null);
        assertThat(amounts(partial, "lentAdjustment")).containsEntry("totalValue", new BigDecimal("100000"));
        assertUnchanged(merged, both, snapshot, Map.of());
    }

    @Test
    void inconsistentUndeductedSharesNeverCount() {
        for (var invalid : List.of(recorded(FUBON, 2000, 3000, 2001, 1), recorded(FUBON, 5000, 3000, 3001, 1))) {
            var result = LentHoldings.project(loans(invalid), detail(cash(7, FUBON,
                    (long) invalid.get("currentCashShares"))), Map.of(), CLOCK);
            assertThat(position(result)).containsEntry("canCombine", false).containsEntry("cashIncluded", false);
            assertThat(amounts(result, "lentAdjustment")).containsEntry("totalValue", BigDecimal.ZERO);
        }
    }

    @Test
    void unverifiableOrCostlessLendingKeepsTheCashRow() {
        var row = merged(2000, 20_000, 100_000, 0);
        var verified = detail(cash(7, FUBON, 2000, 20_000));
        assertUnchanged(row, loan(2000, 3000, 1), verified, live(liveRow(7, 5000)));
        assertUnchanged(row, loan(1000, 3000, 1), verified, Map.of());
        assertUnchanged(row, loan(0, 3000, 1), detail(cash(8, 44, 2000, 20_000)), Map.of());
        assertUnchanged(row, loan(2000, 3000, 1), detail(cash(7, FUBON, 2000, 0)), Map.of());
        var missing = new LinkedHashMap<>(cash(7, FUBON, 2000));
        missing.remove("investmentCost");
        assertUnchanged(row, loan(2000, 3000, 1), detail(missing), Map.of());
        assertUnchanged(row, Map.of(), verified, Map.of());
    }

    private static void assertUnchanged(Map<String, Object> row, Map<String, Object> loans,
                                        Map<String, Object> detail, Map<String, Object> live) {
        assertThat(LentHoldings.combineRows(List.of(row), loans, detail, live, CLOCK)).containsExactly(row);
    }

    private static void assertAmounts(Map<String, Object> row, Map<String, String> expected) {
        expected.forEach((key, value) -> assertThat(new BigDecimal(row.get(key).toString()))
                .as(key).isEqualByComparingTo(value));
    }

    private static Map<String, Object> merged(long shares, long cost, long value, long dividend) {
        return Map.of("stockCode", CODE, "market", "台股", "shares", BigDecimal.valueOf(shares),
                "investmentCost", BigDecimal.valueOf(cost), "investmentCostOriginal", BigDecimal.valueOf(cost),
                "currentValue", BigDecimal.valueOf(value), "estimatedDividend", BigDecimal.valueOf(dividend));
    }

    private static Map<String, Object> cash(long id, long broker, long shares, int cost) {
        var row = new LinkedHashMap<>(cash(id, broker, shares));
        row.put("investmentCost", cost);
        return row;
    }

    private static Map<String, Object> cash(long id, long broker, long shares) {
        return Map.of("id", id, "brokerId", broker, "stockCode", CODE, "market", "台股",
                "shares", shares, "investmentCost", 10_000);
    }

    private static Map<String, Object> liveRow(long id, long shares) {
        return Map.of("holdingId", id, "stockCode", CODE, "market", "台股", "shares", shares);
    }

    @SafeVarargs
    private static Map<String, Object> detail(Map<String, Object>... stocks) {
        return Map.of("id", 15, "snapshotDate", DATE, "stocks", List.of(stocks));
    }

    @SafeVarargs
    private static Map<String, Object> live(Map<String, Object>... stocks) {
        return Map.of("snapshotId", 15, "snapshotDate", DATE, "stocks", List.of(stocks),
                "liveTotalAssets", 900_000);
    }

    private static Map<String, Object> loan(long cash, long shares, Integer value) {
        return loans(recorded(FUBON, cash, shares, 0, value));
    }

    private static Map<String, Object> recorded(long broker, long cash, long shares, long undeducted, Integer value) {
        Map<String, Object> position = new LinkedHashMap<>(Map.of("brokerId", broker,
                "stockCode", CODE, "stockName", "測試債券", "assetClass", "BOND", "bondTerm", "SHORT",
                "referenceCashShares", cash, "currentCashShares", cash, "lentShares", shares,
                "undeductedShares", undeducted, "requiresReconfirmation", false));
        position.put("effectiveLentShares", shares - undeducted);
        position.put("estimatedValue", value);
        return position;
    }

    @SafeVarargs
    private static Map<String, Object> loans(Map<String, Object>... positions) {
        return Map.of("snapshotId", 15, "snapshotDate", DATE,
                "positions", List.of(positions), "editable", true, "cashPositions", List.of(),
                "classifiedHoldingsBasis", List.of(Map.of("code", CODE, "name", "測試債券",
                        "assetClass", "BOND", "bondTerm", "SHORT", "currentValue", 180_000)),
                "assetClassBasis", Map.ofEntries(Map.entry("cashValue", 300_000),
                        Map.entry("totalTwdDeposit", 250_000), Map.entry("totalUsdDeposit", 50_000),
                        Map.entry("bondValue", 180_000), Map.entry("stockValue", 20_000),
                        Map.entry("bondShortValue", 180_000), Map.entry("bondMidValue", 0),
                        Map.entry("bondLongValue", 0), Map.entry("growthValue", 20_000),
                        Map.entry("incomeValue", 0), Map.entry("totalAssets", 500_000),
                        Map.entry("totalTwStockValue", 200_000), Map.entry("totalUsStockValue", 10_000),
                        Map.entry("totalUkStockValue", 0), Map.entry("totalFundValue", 5_000)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> lentHoldings(Map<String, Object> result) {
        return (Map<String, Object>) result.get("lentHoldings");
    }

    private static Map<String, Object> position(Map<String, Object> result) {
        return displayRows(lentHoldings(result), "displayPositions").getFirst();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> displayRows(Map<String, Object> holdings, String name) {
        return (List<Map<String, Object>>) holdings.get(name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, BigDecimal> amounts(Map<String, Object> result, String key) {
        return (Map<String, BigDecimal>) result.get(key);
    }
}
