package com.steven.assets.bff.snapshotform;

import com.steven.assets.bff.common.CashValuation;
import com.steven.assets.bff.common.LentHoldings;
import com.steven.assets.bff.common.SnapshotEnricher;
import com.steven.assets.bff.snapshotform.dto.AssetSummary;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.steven.assets.bff.common.CashValuation.amount;
import static com.steven.assets.bff.common.SnapshotEnricher.toBigDecimal;

/** 唯讀現值與儀表板的 KPI 採相同估值順序，不覆蓋表單編輯列、成本或報價。 */
final class SavedAssetSummary {
    private SavedAssetSummary() {}

    static AssetSummary project(Map<String, Object> detail,
                                SnapshotEnricher.SnapshotCloseData close, List<Map<String, Object>> stored,
                                LentHoldings.FormProjection loans, Map<String, Object> live, Clock clock) {
        var adjustment = loans.adjustment();
        BigDecimal dividend = adjustment.containsKey("estimatedAnnualDividend")
                ? adjustment.get("estimatedAnnualDividend") : toBigDecimal(detail.get("estimatedAnnualDividend"));
        int count = (int) stored.stream().filter(row -> "台股".equals(row.get("market"))).count();
        if (adjustment.containsKey("totalAssets")) {
            Map<String, BigDecimal> cash = new LinkedHashMap<>();
            for (var row : stored) cash.put(row.get("market") + "_" + row.get("stockCode"), amount(row.get("currentValue")));
            BigDecimal tw = adjustment.get("twStockValue");
            return new AssetSummary("LENT_CLOSE", adjustment.get("totalAssets"), loans.deposit(), loans.fund(),
                    tw, adjustment.get("usStockValue"), adjustment.get("ukStockValue"), dividend, cash,
                    LentPreviewCalculator.saved(loans, cash, tw, count));
        }

        var rows = new ArrayList<Map<String, Object>>(stored.size());
        for (var row : stored) rows.add(new LinkedHashMap<>(row));
        var projection = CashValuation.project(detail, rows, close, live, clock);
        var summary = projection.summary();
        return new AssetSummary(summary.basis(), summary.totalAssets(), amount(detail.get("totalDeposit")),
                amount(detail.get("totalFundValue")), summary.totalTwStockValue(), summary.totalUsStockValue(),
                summary.totalUkStockValue(), dividend, projection.cashValues(),
                LentPreviewCalculator.saved(loans, projection.cashValues(), summary.totalTwStockValue(), count));
    }
}
