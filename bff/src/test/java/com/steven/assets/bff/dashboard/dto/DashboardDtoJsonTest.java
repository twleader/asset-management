package com.steven.assets.bff.dashboard.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 由 Lombok 類別改為 record 後，JSON 欄位名稱、順序、null 與小數位數都不得改變。 */
class DashboardDtoJsonTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void taiwanLookthroughKeepsEveryField() throws Exception {
        var items = new ArrayList<>(List.of(new TwStockLookthroughDto.Item(
                null, "台積電", new BigDecimal("1100.00"), new BigDecimal("73.3333"))));
        var dto = new TwStockLookthroughDto("2026-01-02", new BigDecimal("1500.00"), items,
                new TwStockLookthroughDto.Others(new BigDecimal("0.00"), new BigDecimal("0.0000"), 3),
                List.of(new TwStockLookthroughDto.DegradedEtf("0050", "查無成分股資料")));
        items.clear();

        assertThat(JSON.writeValueAsString(dto)).isEqualTo("""
                {"snapshotDate":"2026-01-02","totalTwStockValue":1500.00,\
                "items":[{"stockCode":null,"stockName":"台積電","value":1100.00,"percent":73.3333}],\
                "others":{"value":0.00,"percent":0.0000,"constituentCount":3},\
                "degradedEtfs":[{"code":"0050","message":"查無成分股資料"}]}""");
        assertThatThrownBy(() -> dto.items().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void unitedStatesLookthroughKeepsEveryField() throws Exception {
        var dto = new UsStockLookthroughDto(null, new BigDecimal("0.00"), List.of(
                new UsStockLookthroughDto.Item("AAPL", "Apple", new BigDecimal("900.00"), new BigDecimal("60.0000"))),
                new UsStockLookthroughDto.Others(new BigDecimal("360.00"), new BigDecimal("24.0000"), 0), 1);

        assertThat(JSON.writeValueAsString(dto)).isEqualTo("""
                {"snapshotDate":null,"totalUsStockValue":0.00,\
                "items":[{"stockCode":"AAPL","stockName":"Apple","value":900.00,"percent":60.0000}],\
                "others":{"value":360.00,"percent":24.0000,"constituentCount":0},"lookthroughEtfCount":1}""");
    }

    @Test
    void summaryKeepsEveryFieldAndNullValuesAndCopiesInput() throws Exception {
        Map<String, Object> row = new HashMap<>();
        row.put("notes", null);
        List<Map<String, Object>> snapshots = new ArrayList<>(List.of(row));
        var dto = new DashboardSummaryDto(snapshots, List.of(), row, Collections.emptyList(),
                Map.of("twMarketOpen", true), null, Map.of());
        row.put("notes", "改過");
        snapshots.clear();

        assertThat(JSON.writeValueAsString(dto)).isEqualTo("""
                {"snapshots":[{"notes":null}],"history":[],"latestSnapshotDetail":{"notes":null},\
                "stockPrices":[],"marketStatus":{"twMarketOpen":true},"mergedStocks":null,"liveAssets":{}}""");
        assertThatThrownBy(() -> dto.latestSnapshotDetail().put("x", 1))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void fundSummaryTreatsMissingAmountsAsZero() {
        Map<String, Object> missing = new HashMap<>();
        missing.put("currentValue", null);
        var summary = FundSummary.of(List.of(missing,
                Map.of("currentValue", 120, "investmentAmount", "100", "estimatedDividend", 3.5),
                Map.of("currentValue", 30, "investmentAmount", 100)));

        assertThat(summary.totalValue()).isEqualByComparingTo("150");
        assertThat(summary.totalCost()).isEqualByComparingTo("200");
        assertThat(summary.totalDividend()).isEqualByComparingTo("3.5");
        assertThat(summary.profit()).isEqualByComparingTo("-50");
        assertThat(summary.profitRate()).isEqualByComparingTo("-0.25");
        assertThat(JSON.<com.fasterxml.jackson.databind.JsonNode>valueToTree(summary).properties())
                .extracting(Map.Entry::getKey)
                .containsExactly("totalValue", "totalCost", "totalDividend", "profit", "profitRate");
    }

    @Test
    void fundSummaryWithoutCostHasZeroRate() {
        assertThat(FundSummary.of(List.of()).totalValue()).isZero();
        var free = FundSummary.of(List.of(Map.of("currentValue", 10)));
        assertThat(free.profit()).isEqualByComparingTo("10");
        assertThat(free.profitRate()).isZero();
    }
}
