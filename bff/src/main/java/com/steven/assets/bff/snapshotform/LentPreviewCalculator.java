package com.steven.assets.bff.snapshotform;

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
    private LentPreviewCalculator() {}

    static LentPreview calculate(Request draft, List<Map<String, Object>> stocks, List<Map<String, Object>> loans) {
        var groups = draft.groups().stream().collect(Collectors.groupingBy(Group::stockCode));
        var positions = new ArrayList<Map<String, Object>>();
        var standalone = new ArrayList<Map<String, Object>>();
        var warnings = new ArrayList<String>();
        BigDecimal total = BigDecimal.ZERO;
        for (var loan : loans) {
            String code = (String) loan.get("stockCode");
            if (!Boolean.TRUE.equals(loan.get("canCombine"))) {
                warnings.add(code + " 出借股數待核對，尚未計入。請至儀表板確認。");
                continue;
            }
            var saved = stocks.stream().filter(row -> "台股".equals(row.get("market"))
                    && code.equals(row.get("stockCode"))).toList();
            List<Group> matches = groups.getOrDefault(code, List.of());
            boolean unchanged = saved.isEmpty() ? matches.isEmpty()
                    : matches.size() == 1 && sameRows(saved, matches.getFirst());
            if (!unchanged) {
                warnings.add(code + " 現股明細已變更，暫不計入出借部位。");
                continue;
            }
            BigDecimal held = saved.isEmpty() ? BigDecimal.ZERO : matches.getFirst().cashValue();
            if (loan.get("estimatedValue") instanceof BigDecimal value) {
                total = total.add(value);
                held = held.add(value);
            } else {
                warnings.add(code + " 出借市值待確認，僅計入股數。");
            }
            var display = new LinkedHashMap<>(loan);
            display.put("heldValue", held);
            if (saved.isEmpty()) standalone.add(display);
            else positions.add(display);
        }
        return new LentPreview(positions, standalone, total, draft.twCashValue().add(total),
                Math.addExact(draft.twStockCount().intValueExact(), standalone.size()), warnings);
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
