package com.steven.assets.bff.snapshotform;

import com.steven.assets.bff.common.LentHoldings;
import com.steven.assets.bff.snapshotform.dto.LentPreview;
import com.steven.assets.bff.snapshotform.dto.LentPreview.BrokerRow;
import com.steven.assets.bff.snapshotform.dto.LentPreview.Group;
import com.steven.assets.bff.snapshotform.dto.LentPreview.Request;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 以已核對的出借投影及當下現股預覽估值，不改動任何可存檔欄位。 */
final class LentPreviewCalculator {
    private final List<Map<String, Object>> positions = new ArrayList<>();
    private final List<Map<String, Object>> standalone = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private LentPreviewCalculator() {}

    static LentPreview saved(LentHoldings.FormProjection loans, Map<String, BigDecimal> cashValues,
                             BigDecimal twValue, int cashCount) {
        var display = new LentPreviewCalculator();
        for (var loan : loans.positions()) {
            String code = (String) loan.get("stockCode");
            if (display.canCombine(loan)) display.add(loan, cashValues.get("台股_" + code), loans.included().get(code));
        }
        return display.result(loans.adjustment().getOrDefault("totalValue", BigDecimal.ZERO), twValue, cashCount);
    }

    static LentPreview calculate(Request draft, List<Map<String, Object>> stocks, List<Map<String, Object>> loans) {
        var groups = draft.groups().stream().collect(Collectors.groupingBy(Group::stockCode));
        var display = new LentPreviewCalculator();
        BigDecimal total = BigDecimal.ZERO;
        for (var loan : loans) {
            String code = (String) loan.get("stockCode");
            if (!display.canCombine(loan)) continue;
            var saved = stocks.stream().filter(row -> "台股".equals(row.get("market"))
                    && code.equals(row.get("stockCode"))).toList();
            List<Group> matches = groups.getOrDefault(code, List.of());
            boolean unchanged = saved.isEmpty() ? matches.isEmpty()
                    : matches.size() == 1 && sameRows(saved, matches.getFirst());
            if (!unchanged) {
                display.warnings.add(code + " 現股明細已變更，暫不計入出借部位。");
                continue;
            }
            BigDecimal cash = saved.isEmpty() ? null : matches.getFirst().cashValue();
            total = total.add(display.add(loan, cash, (BigDecimal) loan.get("estimatedValue")));
        }
        return display.result(total, draft.twCashValue().add(total), draft.twStockCount().intValueExact());
    }

    private boolean canCombine(Map<String, Object> loan) {
        if (Boolean.TRUE.equals(loan.get("canCombine"))) return true;
        warnings.add(loan.get("stockCode") + " 出借股數待核對，尚未計入。請至儀表板確認。");
        return false;
    }

    private BigDecimal add(Map<String, Object> loan, BigDecimal cash, BigDecimal value) {
        String code = (String) loan.get("stockCode");
        if (value == null) {
            warnings.add(code + (loan.get("estimatedValue") == null
                    ? " 出借市值待確認，僅計入股數。" : " 出借估值基礎不完整，僅計入股數。"));
        }
        var row = new LinkedHashMap<>(loan);
        row.put("estimatedValue", value);
        BigDecimal included = value == null ? BigDecimal.ZERO : value;
        row.put("heldValue", cash == null ? included : cash.add(included));
        if (cash == null) standalone.add(row);
        else positions.add(row);
        return included;
    }

    private LentPreview result(BigDecimal total, BigDecimal twValue, int cashCount) {
        return new LentPreview(positions, standalone, total, twValue, Math.addExact(cashCount, standalone.size()), warnings);
    }

    /** 同券商可有多筆相同股數。逐筆消去，忽略排序，不能只比總股數。 */
    private static boolean sameRows(List<Map<String, Object>> saved, Group group) {
        if (group.cashValue() == null || group.brokerRows() == null || group.brokerRows().size() != saved.size()) {
            return false;
        }
        Map<BrokerRow, Integer> remaining = new HashMap<>();
        for (var row : saved) {
            var key = new BrokerRow(decimal(row.get("brokerId")), decimal(row.get("shares")));
            remaining.merge(key, 1, Integer::sum);
        }
        for (var row : group.brokerRows()) {
            if (row == null || row.brokerId() == null || row.shares() == null) return false;
            var key = new BrokerRow(row.brokerId().stripTrailingZeros(), row.shares().stripTrailingZeros());
            if (remaining.merge(key, -1, Integer::sum) < 0) return false;
        }
        return true;
    }

    private static BigDecimal decimal(Object value) {
        return new BigDecimal(value.toString()).stripTrailingZeros();
    }
}
