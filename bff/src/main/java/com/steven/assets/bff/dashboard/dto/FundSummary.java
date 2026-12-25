package com.steven.assets.bff.dashboard.dto;

import com.steven.assets.bff.common.SnapshotEnricher;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/** 儀表板「信託基金」面板合計；profitRate 為比率（非百分比），成本不大於 0 時為 0。 */
public record FundSummary(
        BigDecimal totalValue,
        BigDecimal totalCost,
        BigDecimal totalDividend,
        BigDecimal profit,
        BigDecimal profitRate) {

    public static FundSummary of(List<Map<String, Object>> funds) {
        BigDecimal value = sum(funds, "currentValue");
        BigDecimal cost = sum(funds, "investmentAmount");
        BigDecimal profit = value.subtract(cost);
        return new FundSummary(value, cost, sum(funds, "estimatedDividend"), profit,
                cost.signum() > 0 ? profit.divide(cost, 10, RoundingMode.HALF_UP) : BigDecimal.ZERO);
    }

    private static BigDecimal sum(List<Map<String, Object>> funds, String field) {
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> fund : funds) {
            BigDecimal amount = SnapshotEnricher.toBigDecimal(fund.get(field));
            if (amount != null) total = total.add(amount);
        }
        return total;
    }
}
