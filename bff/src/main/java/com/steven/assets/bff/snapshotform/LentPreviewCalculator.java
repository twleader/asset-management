package com.steven.assets.bff.snapshotform;

import com.steven.assets.bff.common.LentHoldings;
import com.steven.assets.bff.common.LentHoldings.FormProjection;
import com.steven.assets.bff.common.LentHoldings.LentPart;
import com.steven.assets.bff.snapshotform.dto.LentPreview;
import com.steven.assets.bff.snapshotform.dto.LentPreview.BrokerRow;
import com.steven.assets.bff.snapshotform.dto.LentPreview.Group;
import com.steven.assets.bff.snapshotform.dto.LentPreview.Request;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.steven.assets.bff.common.CashValuation.amount;
import static com.steven.assets.bff.common.SnapshotEnricher.toBigDecimal;

/** 以已核對的出借投影及當下現股預覽估值、成本與損益，不改動任何可存檔欄位。已存摘要與草稿共用。 */
final class LentPreviewCalculator {
    private static final String TW = "台股";

    /** 單檔台股現股。brokerRows 只供計算各券商均價與股數。 */
    private record Cash(BigDecimal value, BigDecimal dividend, List<BrokerRow> brokerRows) {
        private BigDecimal cost() {
            return brokerRows.stream().map(row -> amount(row.cost())).reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        private long shares() {
            return brokerRows.stream().map(BrokerRow::shares).reduce(BigDecimal.ZERO, BigDecimal::add).longValueExact();
        }

        /** 任一列成本未知時該券商均價即未知。 */
        private BigDecimal brokerCost(long brokerId) {
            BigDecimal total = BigDecimal.ZERO;
            for (BrokerRow row : brokerRows) {
                if (row.brokerId() == null || row.brokerId().compareTo(BigDecimal.valueOf(brokerId)) != 0) continue;
                if (row.cost() == null) return null;
                total = total.add(row.cost());
            }
            return total;
        }
    }

    private record Lent(BigDecimal value, BigDecimal cost, BigDecimal dividend, long shares) {}

    private final List<Map<String, Object>> positions = new ArrayList<>();
    private final List<Map<String, Object>> standalone = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private BigDecimal lentValue = BigDecimal.ZERO;
    private BigDecimal cost;
    private BigDecimal profit;
    private BigDecimal dividend;

    private LentPreviewCalculator(BigDecimal cashValue, BigDecimal cashCost, BigDecimal cashDividend) {
        cost = cashCost;
        profit = cashValue.subtract(cashCost);
        dividend = cashDividend;
    }

    /** stored 為未改寫的合併現股列。cashValues 為畫面採用的現股估值。 */
    static LentPreview saved(FormProjection loans, List<Map<String, Object>> stored,
                             Map<String, BigDecimal> cashValues, BigDecimal twValue) {
        Map<String, Cash> cash = new LinkedHashMap<>();
        for (var row : stored) {
            if (!TW.equals(row.get("market"))) continue;
            String code = (String) row.get("stockCode");
            cash.put(code, storedCash(row, amount(cashValues.get(TW + "_" + code))));
        }
        var display = new LentPreviewCalculator(sum(cash, Cash::value), sum(cash, Cash::cost), sum(cash, Cash::dividend));
        for (var loan : loans.positions()) {
            String code = (String) loan.get("stockCode");
            display.add(loan, cash.get(code), loans.parts().getOrDefault(code, List.of()).stream()
                    .map(part -> part.included() ? part : new LentPart(part.brokerId(), part.brokerCashShares(),
                            part.lentShares(), null, false)).toList());
        }
        return display.result(twValue, cash.size());
    }

    static LentPreview calculate(Request draft, List<Map<String, Object>> stocks, FormProjection loans) {
        var groups = draft.groups().stream().collect(Collectors.groupingBy(Group::stockCode));
        var display = new LentPreviewCalculator(draft.twCashValue(), draft.twCashCost(), draft.twCashDividend());
        for (var loan : loans.positions()) {
            String code = (String) loan.get("stockCode");
            var parts = loans.parts().getOrDefault(code, List.of());
            var saved = stocks.stream().filter(row -> TW.equals(row.get("market"))
                    && code.equals(row.get("stockCode"))).toList();
            List<Group> matches = groups.getOrDefault(code, List.of());
            boolean unchanged = saved.isEmpty() ? matches.isEmpty()
                    : matches.size() == 1 && sameRows(saved, matches.getFirst());
            if (!unchanged && !parts.isEmpty()) {
                display.warnings.add(code + " 現股明細已變更，暫不計入出借部位。");
                continue;
            }
            Cash cash = saved.isEmpty() || !unchanged ? null : new Cash(matches.getFirst().cashValue(),
                    amount(matches.getFirst().dividend()), matches.getFirst().brokerRows());
            display.add(loan, cash, parts);
        }
        return display.result(draft.twCashValue().add(display.lentValue), draft.twStockCount().intValueExact());
    }

    static LentPreview cashOnly(Request draft, String warning) {
        var display = new LentPreviewCalculator(draft.twCashValue(), draft.twCashCost(), draft.twCashDividend());
        display.warnings.add(warning);
        return display.result(draft.twCashValue(), draft.twStockCount().intValueExact());
    }

    private void add(Map<String, Object> loan, Cash cash, List<LentPart> parts) {
        String code = (String) loan.get("stockCode");
        BigDecimal partial = parts.stream().map(part -> amount(part.value())).reduce(BigDecimal.ZERO, BigDecimal::add);
        lentValue = lentValue.add(partial);
        Lent lent = lent(cash, parts);
        if (lent != null) {
            cost = cost.add(lent.cost());
            profit = profit.add(lent.value()).subtract(lent.cost());
            dividend = dividend.add(lent.dividend());
        }
        if (!Boolean.TRUE.equals(loan.get("canCombine"))) {
            warnings.add(code + (partial.signum() > 0
                    ? " 部分券商的出借股數待核對，總值只計入已核對部分。請至儀表板確認。"
                    : " 出借股數待核對，尚未計入。請至儀表板確認。"));
            return;
        }

        BigDecimal value = parts.stream().anyMatch(part -> part.value() == null) ? null : partial;
        if (value == null) {
            warnings.add(code + (loan.get("estimatedValue") == null
                    ? " 出借市值待確認，僅計入股數。" : " 出借估值基礎不完整，僅計入股數。"));
        }
        var row = new LinkedHashMap<>(loan);
        row.put("estimatedValue", value);
        row.put("heldValue", cash == null ? partial : cash.value().add(partial));
        putHeld(row, cash, lent);
        (cash == null ? standalone : positions).add(row);
    }

    /** 逐券商推算成本後加總。任一計入部分的成本或市值未知時，整檔出借不計入損益。 */
    private static Lent lent(Cash cash, List<LentPart> parts) {
        if (cash == null || parts.isEmpty()) return null;
        BigDecimal value = BigDecimal.ZERO, cost = BigDecimal.ZERO, dividend = BigDecimal.ZERO;
        long shares = 0;
        for (LentPart part : parts) {
            BigDecimal partCost = LentHoldings.lentCost(
                    cash.brokerCost(part.brokerId()), part.lentShares(), part.brokerCashShares());
            if (partCost == null || part.value() == null) return null;
            value = value.add(part.value());
            cost = cost.add(partCost);
            dividend = dividend.add(LentHoldings.lentDividend(cash.dividend(), part.lentShares(), cash.shares()));
            shares += part.lentShares();
        }
        return new Lent(value, cost, dividend, shares);
    }

    private static void putHeld(Map<String, Object> row, Cash cash, Lent lent) {
        Long shares = lent == null ? null : cash.shares() + lent.shares();
        BigDecimal heldCost = lent == null ? null : cash.cost().add(lent.cost());
        BigDecimal heldProfit = lent == null ? null : cash.value().add(lent.value()).subtract(heldCost);
        row.put("heldShares", shares);
        row.put("heldCost", heldCost);
        row.put("heldAvgCost", lent == null ? null
                : heldCost.divide(BigDecimal.valueOf(shares), 2, RoundingMode.HALF_UP));
        row.put("heldProfit", heldProfit);
        row.put("heldProfitRate", lent == null ? null : rate(heldProfit, heldCost));
        row.put("heldDividend", lent == null ? null : cash.dividend().add(lent.dividend()));
    }

    private LentPreview result(BigDecimal twValue, int cashCount) {
        return new LentPreview(positions, standalone, lentValue, twValue, cost, profit, rate(profit, cost), dividend,
                Math.addExact(cashCount, standalone.size()), warnings);
    }

    private static BigDecimal rate(BigDecimal profit, BigDecimal cost) {
        return cost.signum() > 0 ? profit.divide(cost, 6, RoundingMode.HALF_UP) : BigDecimal.ZERO;
    }

    private static BigDecimal sum(Map<String, Cash> rows, Function<Cash, BigDecimal> field) {
        return rows.values().stream().map(field).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** 配息與表單相同，優先取快照值，缺值才以現股估值與配息率計算。 */
    private static Cash storedCash(Map<String, Object> row, BigDecimal value) {
        List<BrokerRow> brokerRows = new ArrayList<>();
        for (Object item : (List<?>) row.get("brokerRows")) {
            var broker = (Map<?, ?>) item;
            brokerRows.add(new BrokerRow(toBigDecimal(broker.get("brokerId")), amount(broker.get("shares")),
                    toBigDecimal(broker.get("investmentCost"))));
        }
        BigDecimal dividend = amount(row.get("estimatedDividend"));
        return new Cash(value, dividend.signum() > 0 ? dividend
                : value.multiply(amount(row.get("dividendRate"))), brokerRows);
    }

    private record ShareKey(BigDecimal brokerId, BigDecimal shares) {}

    /** 同券商可有多筆相同股數。逐筆消去，忽略排序，不能只比總股數。成本草稿可自由修改。 */
    private static boolean sameRows(List<Map<String, Object>> saved, Group group) {
        if (group.cashValue() == null || group.brokerRows() == null || group.brokerRows().size() != saved.size()) {
            return false;
        }
        Map<ShareKey, Integer> remaining = new HashMap<>();
        for (var row : saved) {
            var key = new ShareKey(decimal(row.get("brokerId")), decimal(row.get("shares")));
            remaining.merge(key, 1, Integer::sum);
        }
        for (var row : group.brokerRows()) {
            if (row == null || row.brokerId() == null || row.shares() == null) return false;
            var key = new ShareKey(row.brokerId().stripTrailingZeros(), row.shares().stripTrailingZeros());
            if (remaining.merge(key, -1, Integer::sum) < 0) return false;
        }
        return true;
    }

    private static BigDecimal decimal(Object value) {
        return new BigDecimal(value.toString()).stripTrailingZeros();
    }
}
