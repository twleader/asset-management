package com.steven.assets.bff.dashboard;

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
        var result = DashboardLentHoldings.project(loan(2000, 3000, 123_450), snapshot, live, CLOCK);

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
                        new DashboardLentHoldings.ClassItem("測試債券", new BigDecimal("303450"))),
                "中期", List.of(), "長期", List.of()));
        assertThat(lentHoldings(result).get("totalHeldSharesByCode")).isEqualTo(Map.of(CODE, 5700L));
        assertThat(snapshot).doesNotContainKeys("selectedAssetClass", "lentAdjustment");
    }

    @Test
    void oldLoanAndCashAfterReturnCannotDoubleCount() {
        var snapshot = detail(cash(7, FUBON, 5000));
        var result = DashboardLentHoldings.project(loan(2000, 3000, 123_450), snapshot,
                live(liveRow(7, 5000)), CLOCK);

        assertThat(position(result)).containsEntry("canCombine", false).containsEntry("combinedShares", null);
        assertThat(amounts(result, "lentAdjustment")).containsEntry("totalValue", BigDecimal.ZERO);
        assertThat(result).doesNotContainKey("selectedAssetClass");
    }

    @Test
    void freshLiveQuantityDoesNotRebaseTheFrozenAddition() {
        var snapshot = detail(cash(7, FUBON, 2000));
        var result = DashboardLentHoldings.project(loan(2000, 3000, 123_450), snapshot,
                live(liveRow(7, 5000)), CLOCK);

        assertThat(position(result)).containsEntry("canCombine", false);
        // The adjusted amount uses the coherent closed snapshot totals, never the incompatible live quantity.
        assertThat(amounts(result, "lentAdjustment")).containsEntry("totalAssets", new BigDecimal("623450"));
    }

    @Test
    void allLentCanCountWithNoCashRowButUnknownBrokerCannotProveAbsence() {
        var loan = loan(0, 3000, 123_450);
        var full = DashboardLentHoldings.project(loan, detail(cash(8, 44, 700)),
                live(liveRow(8, 700)), CLOCK);
        assertThat(position(full)).containsEntry("combinedShares", 3000L);

        Map<String, Object> unknown = new LinkedHashMap<>(cash(9, FUBON, 700));
        unknown.put("brokerId", null);
        var unprovable = DashboardLentHoldings.project(loan, detail(unknown), Map.of(), CLOCK);
        assertThat(position(unprovable)).containsEntry("canCombine", false);
        assertThat(unprovable).doesNotContainKey("selectedAssetClass");
    }

    @Test
    void missingPriceStillShowsVerifiedSharesButCannotAddAValue() {
        var result = DashboardLentHoldings.project(loan(2000, 3000, null), detail(cash(7, FUBON, 2000)),
                Map.of(), CLOCK);
        assertThat(position(result)).containsEntry("combinedShares", 5000L)
                .containsEntry("estimatedValue", null);
        assertThat(amounts(result, "lentAdjustment")).containsEntry("totalValue", BigDecimal.ZERO);
        assertThat(result).doesNotContainKey("selectedAssetClass");
    }

    @Test
    void presentationDeduplicatesAndSortsChoicesWhilePreservingClearedRevision() {
        Map<String, Object> read = Map.of("editable", true, "positions", List.of(
                Map.of("stockCode", "BBBB", "stockName", "紀錄原始名稱", "currentCashShares", 700,
                        "lentShares", 0, "revision", 9),
                Map.of("stockCode", "DDDD", "stockName", "有效出借", "currentCashShares", 100,
                        "lentShares", 1, "revision", 2)), "cashPositions", List.of(
                Map.of("stockCode", "CCCC", "stockName", "現股", "currentCashShares", 1400),
                Map.of("stockCode", "BBBB", "stockName", "現股名稱", "currentCashShares", 300),
                Map.of("stockCode", "AAAA", "stockName", "現股", "currentCashShares", 1)));
        Map<String, Object> view = DashboardLentHoldings.present(read);
        assertThat(displayRows(view, "displayPositions")).extracting(row -> row.get("stockCode"))
                .containsExactly("DDDD");
        List<Map<String, Object>> choices = displayRows(view, "confirmationChoices");
        assertThat(choices).extracting(row -> row.get("stockCode")).containsExactly("AAAA", "BBBB", "CCCC", "DDDD");
        assertThat(choices.get(1)).containsEntry("lentShares", 0).containsEntry("revision", 9)
                .containsEntry("currentCashShares", 700);
        assertThat(choices.getFirst()).containsEntry("revision", null);
        assertThat(view).doesNotContainKeys("positions", "cashPositions");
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
        Map<String, Object> position = new LinkedHashMap<>(Map.of(
                "stockCode", CODE, "stockName", "測試債券", "assetClass", "BOND", "bondTerm", "SHORT",
                "referenceCashShares", cash, "currentCashShares", cash, "lentShares", shares,
                "effectiveLentShares", shares, "requiresReconfirmation", false));
        position.put("estimatedValue", value);
        return Map.of("snapshotId", 15, "snapshotDate", DATE, "brokerId", FUBON,
                "positions", List.of(position), "editable", true, "cashPositions", List.of(),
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
