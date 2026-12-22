package com.steven.assets.bff.snapshotform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.bff.common.CashValuation;
import com.steven.assets.bff.common.LentHoldings;
import com.steven.assets.bff.common.SnapshotEnricher;
import com.steven.assets.bff.dashboard.DashboardLookthroughService;
import com.steven.assets.bff.dashboard.DashboardPanelService;
import com.steven.assets.bff.snapshotform.dto.AssetSummary;
import com.steven.assets.bff.snapshotform.dto.LentPreview;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class SavedAssetSummaryTest {
    private static final String TODAY = LocalDate.now(ZoneId.of("Asia/Taipei")).toString();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LENT = "/api/snapshots/15/fubon-lent-holdings";
    private static final String LIVE = "/api/market-data/live-assets";
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Map<String, Object> detail = new LinkedHashMap<>(Map.of("id", 15, "snapshotDate", TODAY,
            "usdExchangeRate", 20, "totalDeposit", 200, "totalFundValue", 300, "totalAssets", 3800,
            "deposits", List.of(), "funds", List.of(), "stocks", List.of(
                stock(1, "台股", "00ZZB", 41, 20, 800), stock(2, "台股", "00ZZB", 42, 5, 200),
                stock(3, "美股", "XYZ", 42, 2, 2000), stock(4, "英股", "XYZ", 42, 1, 300))));
    private final Map<String, Object> live = new LinkedHashMap<>(Map.of("snapshotId", 15, "snapshotDate", TODAY,
            "liveTotalAssets", 5555, "stocks", List.of(
                Map.of("market", "台股", "stockCode", "00ZZB", "liveValue", 900),
                Map.of("market", "台股", "stockCode", "00ZZB", "liveValue", 250),
                Map.of("market", "美股", "stockCode", "XYZ", "liveValue", 2500),
                Map.of("market", "英股", "stockCode", "XYZ", "liveValue", 350))));
    private final Map<String, Object> bond = loan(41, 20, 10, 0, 400);
    private final Map<String, Object> loans = new LinkedHashMap<>(Map.of(
            "snapshotId", 15, "snapshotDate", TODAY, "positions", List.of(bond),
            "assetClassBasis", Map.ofEntries(
                    Map.entry("cashValue", 200), Map.entry("totalDeposit", 200), Map.entry("totalTwdDeposit", 200),
                    Map.entry("totalUsdDeposit", 0), Map.entry("totalFundValue", 300), Map.entry("totalAssets", 3800),
                    Map.entry("totalTwStockValue", 1000), Map.entry("totalUsStockValue", 2000), Map.entry("totalUkStockValue", 300),
                    Map.entry("bondValue", 1000), Map.entry("bondShortValue", 1000), Map.entry("bondMidValue", 0),
                    Map.entry("bondLongValue", 0), Map.entry("stockValue", 2600), Map.entry("growthValue", 2600),
                    Map.entry("incomeValue", 0))));
    private final WebClient client = WebClient.builder().exchangeFunction(request -> {
        String path = request.url().getPath();
        calls.add(path);
        assertThat(request.method()).isEqualTo(path.endsWith("/prices-on-date") ? HttpMethod.POST : HttpMethod.GET);
        Object body = switch (path) {
            case "/api/snapshots/15" -> detail;
            case "/api/snapshots/history" -> List.of(Map.of("id", 15, "snapshotDate", detail.get("snapshotDate"), "totalAssets", 3800));
            case "/api/market-data/history/prices-on-date", "/api/settings/brokers" -> List.of();
            case "/api/market-data/prices" -> List.of(Map.of("market", "台股", "stockCode", "00ZZB", "price", 99999));
            case "/api/market-data/market-status" -> Map.of();
            case LENT -> loans;
            case LIVE -> live;
            default -> throw new AssertionError(path);
        };
        return Mono.fromCallable(() -> ClientResponse.create(HttpStatus.OK).header("Content-Type", "application/json")
                .body(JSON.writeValueAsString(body)).build());
    }).build();
    private final SnapshotEnricher enricher = new SnapshotEnricher(client);
    private final SnapshotFormPanelService form = new SnapshotFormPanelService(client, enricher);

    private static Map<String, Object> stock(int id, String market, String code, int broker, int shares, int value) {
        return Map.of("id", id, "market", market, "stockCode", code, "brokerId", broker, "shares", shares,
                "currentValue", value, "investmentCost", 100);
    }

    private static Map<String, Object> loan(int broker, int cash, int lent, int undeducted, Integer value) {
        var row = new LinkedHashMap<String, Object>(Map.of("brokerId", broker, "stockCode", "00ZZB", "stockName", "合成債券",
                "assetClass", "BOND", "bondTerm", "SHORT", "currentCashShares", cash, "referenceCashShares", cash,
                "lentShares", lent, "undeductedShares", undeducted, "requiresReconfirmation", false));
        row.put("effectiveLentShares", lent - undeducted);
        row.put("estimatedValue", value);
        return row;
    }

    private void stockCosts(Integer first, Integer second) {
        var stocks = new java.util.ArrayList<>((List<Map<String, Object>>) detail.get("stocks"));
        for (int index = 0; index < 2; index++) {
            var copy = new LinkedHashMap<>(stocks.get(index));
            copy.put("investmentCost", index == 0 ? first : second);
            copy.put("estimatedDividend", index == 0 ? 40 : 10);
            stocks.set(index, copy);
        }
        detail.put("stocks", stocks);
    }

    /** 以快照列原值組出的草稿，等同使用者尚未修改表單。 */
    private LentPreview preview(BigDecimal secondCost) {
        var rows = List.of(new LentPreview.BrokerRow(BigDecimal.valueOf(41), BigDecimal.valueOf(20), new BigDecimal("700")),
                new LentPreview.BrokerRow(BigDecimal.valueOf(42), BigDecimal.valueOf(5), secondCost));
        var cost = secondCost == null ? new BigDecimal("700") : secondCost.add(new BigDecimal("700"));
        return form.lentPreview(15L, new LentPreview.Request(SnapshotFormPanelService.fingerprint(wireDetail()),
                LocalDate.parse(TODAY), new BigDecimal("1000"), cost, new BigDecimal("50"), BigDecimal.ONE,
                List.of(new LentPreview.Group("00ZZB", new BigDecimal("1000"), new BigDecimal("50"), rows)))).block();
    }

    private Map<String, Object> wireDetail() {
        return client.get().uri("/api/snapshots/15").retrieve().bodyToMono(
                new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {}).block();
    }

    private static void assertAmount(Object actual, String expected) {
        assertThat(new BigDecimal(actual.toString())).isEqualByComparingTo(expected);
    }

    @Test
    void twoBrokersRoundCostsSeparatelyAndSavedSummaryEqualsTheUnmodifiedDraft() {
        stockCosts(700, 101);
        // 41：700×1÷20=35.00；42：101×2÷5=40.40。
        loans.put("positions", List.of(loan(41, 20, 3, 2, 40), loan(42, 5, 2, 0, 80)));
        var saved = summary();
        assertThat(saved.basis()).isEqualTo("LENT_CLOSE");
        assertAmount(saved.twStockValue(), "1120");
        var lending = saved.lending();
        var row = lending.positions().getFirst();
        assertThat(lending.positions()).hasSize(1);
        assertAmount(row.get("lentShares"), "3");
        for (var expected : Map.of("totalHeldShares", "28", "heldShares", "28", "heldCost", "876.40",
                "heldAvgCost", "31.30", "heldValue", "1120", "heldProfit", "243.60", "heldDividend", "56").entrySet()) {
            assertAmount(row.get(expected.getKey()), expected.getValue());
        }
        assertAmount(row.get("heldProfitRate"), "0.277955");
        assertAmount(lending.twCost(), "876.40");
        assertAmount(lending.twProfit(), "243.60");
        assertAmount(lending.twProfitRate(), "0.277955");
        assertAmount(lending.twDividend(), "56");
        assertThat(lending.warnings()).isEmpty();

        var draft = preview(new BigDecimal("101"));
        assertThat(draft).usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(lending);

        var dashboard = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client));
        live.put("snapshotId", 14);
        var held = ((List<Map<String, Object>>) dashboard.holdings(15L).block().data().get("mergedStocks")).stream()
                .filter(stock -> "台股".equals(stock.get("market"))).findFirst().orElseThrow();
        assertAmount(held.get("shares"), "28");
        assertAmount(held.get("investmentCost"), "876.40");
        assertAmount(held.get("lentShares"), "3");
    }

    @Test
    void eachBrokerCostIsRoundedBeforeSummingAndFollowsTheDraft() {
        stockCosts(700, 101);
        detail.put("stocks", ((List<Map<String, Object>>) detail.get("stocks")).stream().map(stock -> {
            var copy = new LinkedHashMap<>(stock);
            if (stock.get("id").equals(1)) copy.putAll(Map.of("shares", 3, "investmentCost", 1));
            if (stock.get("id").equals(2)) copy.putAll(Map.of("shares", 3, "investmentCost", 1));
            return (Map<String, Object>) copy;
        }).toList());
        loans.put("positions", List.of(loan(41, 3, 2, 0, 40), loan(42, 3, 2, 0, 40)));
        // 每券商 2/3 先取整為 0.67，合計 1.34，不可先加總成 1.33。
        assertAmount(summary().lending().positions().getFirst().get("heldCost"), "3.34");
    }

    @Test
    void draftCostChangesOnlyRecalculateDerivedAmountsAndUnknownCostKeepsCashTotals() {
        stockCosts(700, 101);
        loans.put("positions", List.of(loan(41, 20, 1, 0, 40), loan(42, 5, 2, 0, 80)));
        var changed = preview(new BigDecimal("200"));
        // 35 + 200×2÷5 = 115。
        assertAmount(changed.twCost(), "1015");
        assertAmount(changed.positions().getFirst().get("heldCost"), "1015");
        assertAmount(changed.twValue(), "1120");
        assertThat(changed.warnings()).isEmpty();

        for (BigDecimal unknown : new BigDecimal[] {null, BigDecimal.ZERO}) {
            var partial = preview(unknown);
            assertThat(partial.positions().getFirst()).containsEntry("heldCost", null).containsEntry("heldProfit", null)
                    .containsEntry("heldProfitRate", null).containsEntry("heldDividend", null)
                    .containsEntry("heldAvgCost", null).containsEntry("heldShares", null);
            assertAmount(partial.positions().getFirst().get("heldValue"), "1120");
            assertAmount(partial.twValue(), "1120");
            assertAmount(partial.twCost(), "700");
            assertAmount(partial.twProfit(), "300");
            assertAmount(partial.twDividend(), "50");
        }
    }

    @Test
    void partlyPendingCodeKeepsItsCashRowButCountsTheVerifiedBroker() {
        stockCosts(700, 101);
        var pending = loan(42, 5, 2, 0, null);
        pending.put("requiresReconfirmation", true);
        pending.put("effectiveLentShares", 0);
        loans.put("positions", List.of(loan(41, 20, 1, 0, 40), pending));
        var saved = summary();
        assertAmount(saved.twStockValue(), "1040");
        assertThat(saved.lending().positions()).isEmpty();
        assertThat(saved.lending().warnings()).singleElement().asString().contains("部分券商");
        assertAmount(saved.lending().totalValue(), "40");
        assertAmount(saved.lending().twCost(), "836");
        assertThat(preview(new BigDecimal("101"))).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(saved.lending());

        live.put("snapshotId", 14);
        var dashboard = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client));
        var held = ((List<Map<String, Object>>) dashboard.holdings(15L).block().data().get("mergedStocks")).stream()
                .filter(stock -> "台股".equals(stock.get("market"))).findFirst().orElseThrow();
        assertAmount(held.get("shares"), "25");
        assertThat(held).doesNotContainKey("lentShares");
        assertThat(((Map<?, ?>) dashboard.kpis(15L).block().data().get("lentHoldings")).get("totalHeldSharesByCode"))
                .isEqualTo(Map.of());
    }

    @Test
    void lendingStillInsideCashIsIdenticalToHavingNoRecordOnFormAndDashboard() {
        stockCosts(700, 101);
        var dashboard = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client));
        loans.put("positions", List.of());
        var form = this.form.stocks(15L).block();
        var preview = preview(new BigDecimal("101"));
        var holdings = dashboard.holdings(15L).block();
        var allocation = dashboard.allocation(15L, "category").block();
        var kpis = new LinkedHashMap<>(dashboard.kpis(15L).block().data());

        loans.put("positions", List.of(loan(41, 20, 10, 10, null), loan(42, 5, 5, 5, null)));
        assertThat(this.form.stocks(15L).block()).isEqualTo(form);
        assertThat(((AssetSummary) form.data().get("assetSummary")).basis()).isEqualTo("LIVE");
        assertThat(preview(new BigDecimal("101"))).isEqualTo(preview);
        assertThat(dashboard.holdings(15L).block().data().get("mergedStocks")).isEqualTo(holdings.data().get("mergedStocks"));
        assertThat(dashboard.allocation(15L, "category").block().data().get("cashSummary"))
                .isEqualTo(allocation.data().get("cashSummary"));
        var recorded = new LinkedHashMap<>(dashboard.kpis(15L).block().data());
        var shown = (Map<?, ?>) recorded.remove("lentHoldings");
        kpis.remove("lentHoldings");
        assertThat(recorded).isEqualTo(kpis);
        assertThat(shown.get("totalHeldSharesByCode")).isEqualTo(Map.of());
        assertThat((List<Map<String, Object>>) shown.get("displayPositions")).hasSize(2)
                .allSatisfy(row -> assertThat(row).containsEntry("cashIncluded", true));
    }

    private AssetSummary summary() {
        return (AssetSummary) form.stocks(15L).block().data().get("assetSummary");
    }

    private void assertDashboardMatches(AssetSummary form, Clock clock) {
        var dashboard = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client),
                Duration.ofSeconds(20), Duration.ofSeconds(5), clock);
        for (var panel : List.of(dashboard.kpis(15L).block(), dashboard.allocation(15L, "category").block())) {
            var cash = (CashValuation.Summary) panel.data().get("cashSummary");
            assertThat(cash.basis()).isEqualTo(form.basis());
            assertThat(cash.totalAssets()).isEqualByComparingTo(form.totalAssets());
            assertThat(cash.totalTwStockValue()).isEqualByComparingTo(form.twStockValue());
            assertThat(cash.totalUsStockValue()).isEqualByComparingTo(form.usStockValue());
            assertThat(cash.totalUkStockValue()).isEqualByComparingTo(form.ukStockValue());
            assertThat(cash.totalStockValue()).isEqualByComparingTo(
                    form.twStockValue().add(form.usStockValue()).add(form.ukStockValue()));
        }
    }

    @Test
    void savedFormAndDashboardShareFrozenLendingAndMarketTotalsOnFirstReadAndReload() {
        var dashboard = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client));
        var adjustment = (Map<?, ?>) dashboard.kpis(15L).block().data().get("lentAdjustment");
        calls.clear();
        var saved = summary();
        assertThat(calls).containsOnlyOnce(LIVE, LENT, "/api/snapshots/15").doesNotContain("/api/snapshots/history");
        assertThat(saved.basis()).isEqualTo("LENT_CLOSE");
        assertThat(saved.totalAssets()).isEqualTo(adjustment.get("totalAssets")).isEqualByComparingTo("4200");
        assertThat(saved.twStockValue()).isEqualTo(adjustment.get("twStockValue")).isEqualByComparingTo("1400");
        assertThat(saved.usStockValue()).isEqualTo(adjustment.get("usStockValue"));
        assertThat(saved.ukStockValue()).isEqualTo(adjustment.get("ukStockValue"));
        assertThat(saved.totalDeposit()).isEqualByComparingTo("200");
        assertThat(saved.totalFundValue()).isEqualByComparingTo("300");
        assertThat(saved.cashValues().get("台股_00ZZB")).isEqualByComparingTo("1000");
        assertThat(saved.lending().totalValue()).isEqualByComparingTo("400");
        assertThat(saved.lending().twValue()).isEqualTo(saved.twStockValue());
        assertThat(saved.lending().positions().getFirst()).containsEntry("totalHeldShares", 35L);
        assertThat((BigDecimal) saved.lending().positions().getFirst().get("heldValue")).isEqualByComparingTo("1400");
        live.put("liveTotalAssets", 123456);
        assertThat(summary()).isEqualTo(saved);
    }

    @Test
    void annualDividendIncludesValuedLendingAndOtherwiseKeepsTheSnapshotAmount() {
        detail.put("estimatedAnnualDividend", 1000);
        var stocks = new java.util.ArrayList<>((List<Map<String, Object>>) detail.get("stocks"));
        stocks.replaceAll(row -> {
            var copy = new LinkedHashMap<>(row);
            copy.put("estimatedDividend", "台股".equals(row.get("market")) ? 50 : 7);
            return copy;
        });
        detail.put("stocks", stocks);
        // 兩券商現股 25 股配息 100，出借 10 股加計 40。
        assertThat(summary().estimatedAnnualDividend()).isEqualByComparingTo("1040");
        assertThat(summary().lending().positions().getFirst())
                .containsEntry("lentShares", 10L).doesNotContainKeys("brokerId", "brokerCashShares");
        assertThat(summary().lending().twDividend()).isEqualByComparingTo("140");
        var dashboard = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client));
        var adjustment = (Map<?, ?>) dashboard.kpis(15L).block().data().get("lentAdjustment");
        assertThat((BigDecimal) adjustment.get("estimatedAnnualDividend")).isEqualByComparingTo("1040");
        bond.put("estimatedValue", null);
        assertThat(summary().estimatedAnnualDividend()).isEqualByComparingTo("1000");
    }

    @Test
    void dashboardStockPanelsShowTotalHeldRowsWhileOtherMarketsStayUnchanged() {
        live.put("snapshotId", 14); // 即時資料不屬於此快照，採凍結估值。
        var dashboard = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client));
        for (var panel : List.of(dashboard.holdings(15L).block(), dashboard.stockValues(15L).block())) {
            var rows = (List<Map<String, Object>>) panel.data().get("mergedStocks");
            var tw = rows.stream().filter(row -> "台股".equals(row.get("market"))).findFirst().orElseThrow();
            assertThat((BigDecimal) tw.get("shares")).isEqualByComparingTo("35");
            assertThat((BigDecimal) tw.get("investmentCost")).isEqualByComparingTo("250");
            assertThat((BigDecimal) tw.get("currentValue")).isEqualByComparingTo("1400");
            assertThat((BigDecimal) tw.get("profit")).isEqualByComparingTo("1150");
            assertThat(rows).filteredOn(row -> !"台股".equals(row.get("market"))).hasSize(2)
                    .allSatisfy(row -> assertThat(row).doesNotContainKey("lentShares"));
        }
    }

    @Test
    void onlyClassifiedPositionsContributeOnceAndStandaloneCountsAsOne() {
        var full = new LinkedHashMap<>(bond);
        full.putAll(Map.of("stockCode", "XYZ", "currentCashShares", 0, "referenceCashShares", 0, "estimatedValue", 50));
        var duplicate = new LinkedHashMap<>(full);
        duplicate.put("stockCode", "DUP");
        bond.remove("assetClass");
        loans.put("positions", List.of(bond, duplicate, full, duplicate));
        var saved = summary();
        assertThat(saved.totalAssets()).isEqualByComparingTo("3850");
        var display = saved.lending();
        assertThat(display.totalValue()).isEqualByComparingTo("50");
        assertThat(display.twValue()).isEqualByComparingTo("1050");
        assertThat(display.stockCount()).isEqualTo(2);
        assertThat(display.positions()).singleElement().satisfies(row -> assertThat(row).containsEntry("estimatedValue", null));
        assertThat(display.standalone()).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("stockCode", "XYZ").containsEntry("heldValue", new BigDecimal("50")));
        assertThat(display.warnings()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "cleared", "missing", "changed", "noBasis"})
    void noAdmittedLendingUsesLiveTotalWithoutChangingEditableRows(String issue) {
        switch (issue) {
            case "none" -> loans.put("positions", List.of());
            case "cleared" -> bond.put("lentShares", 0);
            case "missing" -> bond.remove("estimatedValue");
            case "changed" -> bond.put("requiresReconfirmation", true);
            case "noBasis" -> loans.remove("assetClassBasis");
        }
        var data = form.stocks(15L).block().data();
        var saved = (AssetSummary) data.get("assetSummary");
        assertDashboardMatches(saved, Clock.systemUTC());
        assertThat(saved.basis()).isEqualTo("LIVE");
        assertThat(saved.totalAssets()).isEqualByComparingTo("5555");
        assertThat(saved.twStockValue()).isEqualByComparingTo("1150");
        assertThat(saved.usStockValue()).isEqualByComparingTo("2500");
        assertThat(saved.ukStockValue()).isEqualByComparingTo("350");
        assertThat(saved.cashValues().get("台股_00ZZB")).isEqualByComparingTo("1150");
        assertThat(saved.lending().totalValue()).isZero();
        assertThat(saved.lending().stockCount()).isEqualTo(1);
        assertThat(saved.lending().twValue()).isEqualTo(saved.twStockValue());
        if (issue.equals("none") || issue.equals("cleared")) assertThat(saved.lending().warnings()).isEmpty();
        else assertThat(saved.lending().warnings()).isNotEmpty();
        var tw = ((List<?>) data.get("mergedStocks")).stream().map(row -> (Map<?, ?>) row)
                .filter(row -> "台股".equals(row.get("market"))).findFirst().orElseThrow();
        assertThat((BigDecimal) tw.get("currentValue")).isEqualByComparingTo("1000");
        assertThat((List<?>) tw.get("brokerRows")).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"date", "id", "past"})
    void staleLiveCannotReplaceSnapshotValues(String issue) {
        loans.put("positions", List.of());
        if (issue.equals("id")) live.put("snapshotId", 16);
        else live.put("snapshotDate", "2020-01-01");
        if (issue.equals("past")) {
            detail.put("snapshotDate", "2020-01-01");
            loans.put("snapshotDate", "2020-01-01");
        }
        var saved = summary();
        assertDashboardMatches(saved, Clock.systemUTC());
        assertThat(saved.basis()).isEqualTo("CLOSE");
        assertThat(saved.totalAssets()).isEqualByComparingTo("3800");
    }

    @Test
    void liveFromDateQueryCannotReenterThroughTheCloseFallbackWhenSnapshotIdentityDiffers() {
        live.put("snapshotId", 16);
        var prices = Map.of("台股_00ZZB", new BigDecimal("45"));
        var merged = enricher.buildMergedStocks(detail, prices, true, false);
        for (String status : List.of("LIVE", "VERIFIED_CLOSE")) {
            Map<String, Object> quote = Map.of("market", "台股", "stockCode", "00ZZB", "price", 45,
                    "quoteStatus", status, "tradingDate", TODAY);
            var close = new SnapshotEnricher.SnapshotCloseData(prices, Map.of(), Map.of("台股_00ZZB", quote));
            var saved = SavedAssetSummary.project(detail, close, merged, LentHoldings.FormProjection.EMPTY,
                    live, Clock.systemUTC());
            assertThat(saved.twStockValue()).isEqualByComparingTo("LIVE".equals(status) ? "1000" : "1125");
        }
    }

    @Test
    void acrossMidnightOnlyEligibleMarketsUseTodaysQualifiedPricesAndSnapshotFx() {
        var clock = Clock.fixed(Instant.parse("2020-01-04T17:00:00Z"), ZoneOffset.UTC);
        detail.put("snapshotDate", "2020-01-04");
        live.put("snapshotDate", "2020-01-04");
        loans.put("snapshotDate", "2020-01-04");
        loans.put("positions", List.of());
        live.put("stocks", List.of(
                Map.of("market", "台股", "stockCode", "00ZZB", "liveValue", 99999),
                Map.of("market", "美股", "stockCode", "XYZ", "currentPrice", 55, "quoteStatus", "LIVE", "tradingDate", "2020-01-04"),
                Map.of("market", "英股", "stockCode", "XYZ", "currentPrice", 77, "quoteStatus", "LIVE", "tradingDate", "2020-01-03")));
        var close = new SnapshotEnricher.SnapshotCloseData(Map.of(), Map.of(), Map.of());
        var merged = enricher.buildMergedStocks(detail, close.closeMap(), true, false);
        var saved = SavedAssetSummary.project(detail, close, merged, LentHoldings.FormProjection.EMPTY, live, clock);
        assertDashboardMatches(saved, clock);
        assertThat(saved.basis()).isEqualTo("MIXED");
        assertThat(saved.twStockValue()).isEqualByComparingTo("1000");
        assertThat(saved.usStockValue()).isEqualByComparingTo("2200");
        assertThat(saved.ukStockValue()).isEqualByComparingTo("300");
        assertThat(saved.totalAssets()).isEqualByComparingTo("4000");
    }

    @Test
    void bothPanelsUseTheSamePartialDataFallbackWhenPricesOrAmountsAreMissing() {
        loans.put("positions", List.of());
        live.remove("liveTotalAssets");
        live.put("stocks", List.of(
                Map.of("market", "台股", "stockCode", "00ZZB", "liveValue", 220),
                Map.of("market", "台股", "stockCode", "00ZZB", "currentPrice", 88),
                Map.of("market", "美股", "stockCode", "XYZ", "currentPrice", 51, "tradingDate",
                        LocalDate.now(ZoneId.of("America/New_York")).toString(), "quoteStatus", "VERIFIED_CLOSE")));
        var saved = summary();
        assertDashboardMatches(saved, Clock.systemUTC());
        assertThat(saved.totalAssets()).isEqualByComparingTo("3060");
    }

    @Test
    void realtimeUsesOnlyItsTwoExistingReadsAndReturnsTheSameCompleteLiveSummary() {
        loans.put("positions", List.of());
        live.putAll(Map.of("totalDeposit", 200, "totalFundValue", 300, "liveStockValue", 4000, "liveTotalAssets", 4500));
        var service = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client));
        var expected = service.kpis(15L).block().data().get("cashSummary");
        calls.clear();
        var result = service.realtime().block();
        assertThat(calls).containsExactlyInAnyOrder("/api/market-data/market-status", LIVE);
        assertThat(result).containsEntry("cashSummary", expected).containsKeys("stockPrices", "marketStatus", "liveAssets");
        assertThat(((CashValuation.Summary) expected).totalStockValue()).isEqualByComparingTo("4000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"partial", "missing", "noId", "total", "stockValue"})
    void realtimeNeverSubstitutesIncompleteOrPartialMarketAmounts(String issue) {
        live.putAll(Map.of("totalDeposit", 200, "totalFundValue", 300, "liveStockValue", 4000, "liveTotalAssets", 4500));
        switch (issue) {
            case "partial" -> live.put("snapshotDate", "2020-01-04");
            case "missing" -> live.put("stocks", List.of(Map.of("market", "台股", "stockCode", "00ZZB")));
            case "noId" -> live.remove("snapshotId");
            case "total" -> live.put("liveTotalAssets", 4600);
            case "stockValue" -> live.remove("liveStockValue");
        }
        Clock clock = issue.equals("partial") ? Clock.fixed(Instant.parse("2020-01-04T17:00:00Z"), ZoneOffset.UTC)
                : Clock.systemUTC();
        var service = new DashboardPanelService(client, enricher, new DashboardLookthroughService(client),
                Duration.ofSeconds(20), Duration.ofSeconds(5), clock);
        assertThat(service.realtime().block()).containsOnlyKeys("stockPrices", "marketStatus", "liveAssets");
        assertThat(calls).containsExactlyInAnyOrder("/api/market-data/market-status", LIVE);
    }
}
