package com.steven.assets.bff.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 組合已核對的出借部位與同一基準的估值。出借成本以富邦現股均價推得，不入庫（Task 683）。 */
public final class LentHoldings {
    private static final String TW = "台股";
    private static final long MAX_SHARES = 9_999_999_999L;
    private static final List<String> UNCHANGED_CLASS_KEYS = List.of(
            "cashValue", "totalTwdDeposit", "totalUsdDeposit", "totalFundValue");
    private static final List<String> CLASS_KEYS = List.of("bondValue", "stockValue",
            "bondShortValue", "bondMidValue", "bondLongValue", "growthValue", "incomeValue");

    private LentHoldings() {}

    /** 確認清單只屬於所選快照。沒有富邦券商設定時，空清單仍為有效回應。 */
    private static boolean matchesSnapshot(Map<String, Object> loans, Map<String, Object> snapshot) {
        Long id = integer(snapshot.get("id"));
        return id != null && id > 0 && id.equals(integer(loans.get("snapshotId")))
                && snapshot.get("snapshotDate") instanceof String date && !date.isBlank()
                && date.equals(loans.get("snapshotDate")) && loans.get("positions") instanceof List<?>;
    }

    public static boolean hasPositions(Map<String, Object> loans, Map<String, Object> snapshot) {
        if (!matchesSnapshot(loans, snapshot)) throw new IllegalArgumentException("出借快照不符");
        boolean found = false;
        for (Object item : (List<?>) loans.get("positions")) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("stockCode") instanceof String code)
                    || code.isBlank()) throw new IllegalArgumentException("出借部位缺少代號");
            Long shares = integer(row.get("lentShares"));
            if (shares == null || shares < 0 || shares > MAX_SHARES) throw new IllegalArgumentException("出借股數無效");
            if (shares > 0) found = true;
        }
        return found;
    }

    /** cost、dividend 僅含出借部位。富邦現股為零、成本缺漏或非正時兩者皆為 null。 */
    private record Checked(Map<?, ?> source, String code, long lent, Long combined, Long total,
                           Map<Long, Long> shares, BigDecimal value, BigDecimal cost, BigDecimal dividend) {}

    private static List<Checked> reconcile(Map<String, Object> loans, Map<String, Object> detail) {
        Long broker = integer(loans.get("brokerId"));
        boolean matchingSnapshot = broker != null && broker > 0 && matchesSnapshot(loans, detail);
        List<?> stocks = detail.get("stocks") instanceof List<?> rows ? rows : null;
        var seen = new HashSet<String>();
        var duplicates = new HashSet<String>();
        Map<String, Map<?, ?>> recorded = new TreeMap<>();
        for (Map<?, ?> source : rows(loans.get("positions"))) {
            if (!(source.get("stockCode") instanceof String code) || code.isBlank()) continue;
            if (!seen.add(code)) duplicates.add(code);
            Long lent = integer(source.get("lentShares"));
            if (lent != null && lent > 0) recorded.put(code, source);
        }
        List<Checked> checked = new ArrayList<>();
        recorded.forEach((code, source) -> {
            Long cash = integer(source.get("currentCashShares"));
            Long lent = integer(source.get("lentShares"));
            boolean verified = matchingSnapshot && !duplicates.contains(code)
                    && cash != null && cash >= 0 && cash <= MAX_SHARES
                    && cash.equals(integer(source.get("referenceCashShares")))
                    && lent <= MAX_SHARES && lent.equals(integer(source.get("effectiveLentShares")))
                    && Boolean.FALSE.equals(source.get("requiresReconfirmation"))
                    && cashMatches(stocks, code, broker, cash);
            Map<Long, Long> shares = verified ? sharesById(stocks, "id", code) : null;
            Long total = shares == null ? null : ownedShares(shares, lent);
            BigDecimal value = decimal(source.get("estimatedValue"));
            BigDecimal cost = total == null ? null : lentCost(stocks, code, broker, cash, lent);
            checked.add(new Checked(source, code, lent, total == null ? null : cash + lent, total, shares,
                    total != null && value != null && value.signum() > 0 ? value : null,
                    cost, cost == null ? null : lentDividend(stocks, code, total - lent, lent)));
        });
        return checked;
    }

    /** 出借股票與富邦現股為同一批持股，以該券商均價推算，不混入其他券商成本。 */
    private static BigDecimal lentCost(List<?> stocks, String code, Long broker, long cash, long lent) {
        if (cash <= 0) return null;
        BigDecimal cost = BigDecimal.ZERO;
        for (Map<?, ?> row : rows(stocks)) {
            if (!TW.equals(row.get("market")) || !code.equals(row.get("stockCode"))
                    || !broker.equals(integer(row.get("brokerId")))) continue;
            BigDecimal amount = decimal(row.get("investmentCostTwd"));
            if (amount == null) amount = decimal(row.get("investmentCost"));
            if (amount == null) return null;
            cost = cost.add(amount);
        }
        return cost.signum() > 0 ? share(cost, lent, cash) : null;
    }

    private static BigDecimal lentDividend(List<?> stocks, String code, long cash, long lent) {
        BigDecimal dividend = BigDecimal.ZERO;
        for (Map<?, ?> row : rows(stocks)) {
            BigDecimal amount = decimal(row.get("estimatedDividend"));
            if (amount != null && TW.equals(row.get("market")) && code.equals(row.get("stockCode"))) {
                dividend = dividend.add(amount);
            }
        }
        return share(dividend, lent, cash);
    }

    private static BigDecimal share(BigDecimal amount, long part, long whole) {
        return amount.multiply(BigDecimal.valueOf(part)).divide(BigDecimal.valueOf(whole), 2, RoundingMode.HALF_UP);
    }

    /**
     * 將已核對且成本已知的合併列改為總持有口徑，另附 cashShares、lentShares 供拆分顯示。
     * 現值與配息按股數比例放大，與列上的股價同源。其餘列原樣保留。
     */
    public static List<Map<String, Object>> combineRows(List<Map<String, Object>> merged, Map<String, Object> loans,
                                                        Map<String, Object> detail, Map<String, Object> live, Clock clock) {
        if (loans.isEmpty()) return merged;
        boolean liveEligible = LatestSnapshotLiveEligibility.isEligible(detail, live, TW, clock);
        Map<String, Checked> held = new HashMap<>();
        for (Checked position : reconcile(loans, detail)) {
            if (position.cost() != null && canCombine(position, liveEligible, live)) held.put(position.code(), position);
        }
        return merged.stream().map(row -> {
            Checked position = TW.equals(row.get("market")) ? held.get(row.get("stockCode")) : null;
            return position == null ? row : combineRow(row, position);
        }).toList();
    }

    private static Map<String, Object> combineRow(Map<String, Object> row, Checked position) {
        long cash = position.total() - position.lent();
        BigDecimal value = decimal(row.get("currentValue"));
        BigDecimal cost = decimal(row.get("investmentCost"));
        BigDecimal original = decimal(row.get("investmentCostOriginal"));
        if (!Long.valueOf(cash).equals(integer(row.get("shares"))) || value == null || cost == null || original == null) {
            return row;
        }
        BigDecimal shares = BigDecimal.valueOf(position.total());
        BigDecimal heldValue = scale(value, shares, cash);
        BigDecimal heldCost = cost.add(position.cost());
        BigDecimal heldOriginal = original.add(position.cost());
        BigDecimal profit = heldValue.subtract(heldCost);
        Map<String, Object> result = new HashMap<>(row);
        result.put("shares", shares);
        result.put("cashShares", cash);
        result.put("lentShares", position.lent());
        result.put("currentValue", heldValue);
        result.put("investmentCost", heldCost);
        result.put("investmentCostOriginal", heldOriginal);
        result.put("avgCostOriginal", heldOriginal.divide(shares, 4, RoundingMode.HALF_UP));
        result.put("profit", profit);
        result.put("profitRate", profit.divide(heldCost, 6, RoundingMode.HALF_UP));
        BigDecimal dividend = decimal(row.get("estimatedDividend"));
        if (dividend != null) result.put("estimatedDividend", scale(dividend, shares, cash));
        return result;
    }

    private static BigDecimal scale(BigDecimal amount, BigDecimal shares, long cash) {
        return amount.multiply(shares).divide(BigDecimal.valueOf(cash), 4, RoundingMode.HALF_UP);
    }

    private static boolean canCombine(Checked position, boolean liveEligible, Map<String, Object> live) {
        return position.total() != null
                && (!liveEligible || liveMatches(position.shares(), live, position.code()));
    }

    /** 表單只輸出唯讀欄位，不把出借登錄混入可編輯的持股。 */
    public static List<Map<String, Object>> formPositions(Map<String, Object> loans, Map<String, Object> detail) {
        if (!hasPositions(loans, detail)) return List.of();
        return formPositions(reconcile(loans, detail), loans.get("brokerId"));
    }

    private static List<Map<String, Object>> formPositions(List<Checked> checked, Object brokerId) {
        return checked.stream().map(position -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("stockCode", position.code());
            row.put("stockName", position.source().get("stockName"));
            row.put("lentShares", position.lent());
            row.put("totalHeldShares", position.total());
            row.put("estimatedValue", position.value());
            row.put("canCombine", position.total() != null);
            // 供表單以當下草稿的該券商成本推算出借成本。
            row.put("brokerId", brokerId);
            row.put("brokerCashShares", position.total() == null ? null : position.combined() - position.lent());
            return row;
        }).toList();
    }

    private record Valuation(Map<String, BigDecimal> adjustment, Map<String, BigDecimal> selectedClass,
                             List<Map<String, Object>> classified, boolean warning) {}

    private static Valuation valuation(Map<String, Object> loans, List<Checked> positions, Object annualDividend) {
        BigDecimal dividend = decimal(annualDividend);
        Map<String, BigDecimal> adjustment = new LinkedHashMap<>();
        List<Map<String, Object>> classified = new ArrayList<>();
        for (String key : CLASS_KEYS) adjustment.put(key, BigDecimal.ZERO);
        adjustment.put("totalValue", BigDecimal.ZERO);
        for (Checked position : positions) {
            BigDecimal value = position.value();
            String bucket = classificationBucket(position.source());
            if (value == null || bucket == null) continue;
            String type = "BOND".equals(position.source().get("assetClass")) ? "bondValue" : "stockValue";
            adjustment.merge("totalValue", value, BigDecimal::add);
            adjustment.merge(type, value, BigDecimal::add);
            adjustment.merge(bucket, value, BigDecimal::add);
            if (dividend != null && position.dividend() != null) dividend = dividend.add(position.dividend());
            classified.add(classifiedRow(position.source(), position.code(), value));
        }

        BigDecimal supplement = adjustment.get("totalValue");
        if (supplement.signum() > 0 && loans.get("assetClassBasis") instanceof Map<?, ?> basis) {
            Map<String, BigDecimal> selectedClass = correctedClass(basis, adjustment);
            BigDecimal totalAssets = decimal(basis.get("totalAssets"));
            BigDecimal twStockValue = decimal(basis.get("totalTwStockValue"));
            BigDecimal usStockValue = decimal(basis.get("totalUsStockValue"));
            BigDecimal ukStockValue = decimal(basis.get("totalUkStockValue"));
            if (selectedClass != null && totalAssets != null && twStockValue != null
                    && usStockValue != null && ukStockValue != null) {
                adjustment.put("totalAssets", totalAssets.add(supplement));
                adjustment.put("twStockValue", twStockValue.add(supplement));
                adjustment.put("usStockValue", usStockValue);
                adjustment.put("ukStockValue", ukStockValue);
                if (dividend != null) adjustment.put("estimatedAnnualDividend", dividend);
                selectedClass.put("totalAssets", adjustment.get("totalAssets"));
                return new Valuation(adjustment, selectedClass, classified, classified.size() != positions.size());
            }
        }
        adjustment.replaceAll((key, value) -> BigDecimal.ZERO);
        return new Valuation(adjustment, Map.of(), List.of(), !positions.isEmpty());
    }

    /** 原登錄供草稿核對。已存摘要只展示與儀表板總額同一批實際認列的逐檔金額。 */
    public record FormProjection(List<Map<String, Object>> positions, Map<String, BigDecimal> adjustment,
                                 Map<String, BigDecimal> included, BigDecimal deposit, BigDecimal fund) {
        public static final FormProjection EMPTY = new FormProjection(List.of(), Map.of(), Map.of(), null, null);
    }

    public static FormProjection forForm(Map<String, Object> loans, Map<String, Object> detail) {
        if (!hasPositions(loans, detail)) return FormProjection.EMPTY;
        var checked = reconcile(loans, detail);
        var value = valuation(loans, checked, detail.get("estimatedAnnualDividend"));
        var included = new LinkedHashMap<String, BigDecimal>();
        for (var row : value.classified()) {
            included.put((String) row.get("code"), (BigDecimal) row.get("currentValue"));
        }
        BigDecimal deposit = loans.get("assetClassBasis") instanceof Map<?, ?> basis
                ? decimal(basis.get("totalDeposit")) : null;
        return new FormProjection(formPositions(checked, loans.get("brokerId")), value.adjustment(), included,
                deposit != null ? deposit : value.selectedClass().get("cashValue"), value.selectedClass().get("totalFundValue"));
    }

    /** 僅在最新列、detail、出借三者同批時替換歷史列，避免拿即時總額加快照估值。 */
    public static Map<String, Object> historyValues(Map<String, Object> latest, Map<String, Object> loans,
                                                     Map<String, Object> detail) {
        if (!matchesSnapshot(loans, latest) || !matchesSnapshot(loans, detail)) return Map.of("lentWarning", true);
        Valuation valuation = valuation(loans, reconcile(loans, detail),
                latest.get("estimatedAnnualDividend"));
        if (valuation.selectedClass().isEmpty() || !(loans.get("assetClassBasis") instanceof Map<?, ?> basis)
                || !sameAmounts(basis, detail, List.of("totalDeposit", "totalFundValue", "totalStockValue", "totalAssets"))
                || !sameAmounts(basis, latest, UNCHANGED_CLASS_KEYS) || !sameAmounts(basis, latest, CLASS_KEYS)
                || !sameAmounts(basis, latest, List.of("totalDeposit", "totalStockValue", "totalAssets",
                        "totalTwStockValue", "totalUsStockValue", "totalUkStockValue"))) {
            return Map.of("lentWarning", true);
        }
        Map<String, Object> values = new LinkedHashMap<>(valuation.selectedClass());
        BigDecimal supplement = valuation.adjustment().get("totalValue");
        values.put("totalTwStockValue", valuation.adjustment().get("twStockValue"));
        values.put("totalStockValue", decimal(basis.get("totalStockValue")).add(supplement));
        values.put("lentValue", supplement);
        BigDecimal dividend = valuation.adjustment().get("estimatedAnnualDividend");
        if (dividend != null) values.put("estimatedAnnualDividend", dividend);
        if (valuation.warning()) values.put("lentWarning", true);
        return values;
    }

    private static boolean sameAmounts(Map<?, ?> basis, Map<?, ?> snapshot, List<String> keys) {
        for (String key : keys) {
            BigDecimal expected = decimal(basis.get(key));
            BigDecimal actual = decimal(snapshot.get(key));
            if (expected == null || actual == null || expected.compareTo(actual) != 0) return false;
        }
        return true;
    }

    public static Map<String, Object> project(Map<String, Object> loanRead, Map<String, Object> detail,
                                               Map<String, Object> live, Clock clock) {
        if (loanRead.isEmpty()) return Map.of();
        List<Checked> checked = reconcile(loanRead, detail);
        boolean liveEligible = LatestSnapshotLiveEligibility.isEligible(detail, live, TW, clock);
        List<Map<?, ?>> positions = new ArrayList<>();
        for (Checked position : checked) {
            Map<String, Object> displayed = new LinkedHashMap<>();
            position.source().forEach((key, value) -> {
                if (key instanceof String name) displayed.put(name, value);
            });
            boolean canCombine = canCombine(position, liveEligible, live);
            displayed.put("canCombine", canCombine);
            displayed.put("combinedShares", canCombine ? position.combined() : null);
            displayed.put("totalHeldShares", canCombine ? position.total() : null);
            displayed.put("estimatedValue", position.value());
            positions.add(displayed);
        }
        // 即時現股核對僅控制顯示股數，估值使用同一批凍結快照。
        Valuation valuation = valuation(loanRead, checked, detail.get("estimatedAnnualDividend"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("lentHoldings", present(loanRead, positions));
        result.put("lentAdjustment", valuation.adjustment());
        if (!valuation.selectedClass().isEmpty()) {
            result.put("selectedAssetClass", valuation.selectedClass());
            if (loanRead.get("classifiedHoldingsBasis") instanceof List<?> classified
                    && classified.stream().allMatch(row -> row instanceof Map<?, ?>)) {
                List<Map<?, ?>> augmented = new ArrayList<>();
                classified.forEach(row -> augmented.add((Map<?, ?>) row));
                augmented.addAll(valuation.classified());
                result.put("classifiedHoldings", augmented);
                result.put("selectedClassBuckets", classBuckets(augmented));
            }
        }
        return result;
    }

    public static Map<String, Object> present(Map<String, Object> loanRead) {
        return present(loanRead, rows(loanRead.get("positions")));
    }

    private static Map<String, Object> present(Map<String, Object> loanRead, List<Map<?, ?>> positions) {
        Map<String, Map<String, Object>> choices = new TreeMap<>();
        Map<String, Map<?, ?>> displayed = new TreeMap<>();
        Map<String, Long> totalHeldSharesByCode = new TreeMap<>();
        rows(loanRead.get("cashPositions")).forEach(row -> putChoice(choices, row));
        rows(loanRead.get("positions")).forEach(row -> putChoice(choices, row)); // 保留已清零的確認版本
        for (Map<?, ?> row : positions) {
            String code = row.get("stockCode") instanceof String text && !text.isBlank() ? text : null;
            Long recordedShares = integer(row.get("lentShares"));
            if (code == null || recordedShares == null || recordedShares <= 0) continue;

            displayed.put(code, row);
            Long totalHeldShares = integer(row.get("totalHeldShares"));
            if (Boolean.TRUE.equals(row.get("canCombine")) && totalHeldShares != null) {
                totalHeldSharesByCode.put(code, totalHeldShares);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("snapshotId", loanRead.get("snapshotId"));
        result.put("snapshotDate", loanRead.get("snapshotDate"));
        result.put("editable", Boolean.TRUE.equals(loanRead.get("editable")));
        result.put("displayPositions", List.copyOf(displayed.values()));
        result.put("confirmationChoices", List.copyOf(choices.values()));
        result.put("totalHeldSharesByCode", totalHeldSharesByCode);
        return result;
    }

    private static List<Map<?, ?>> rows(Object rawRows) {
        List<Map<?, ?>> result = new ArrayList<>();
        if (rawRows instanceof List<?> list) {
            for (Object row : list) {
                if (row instanceof Map<?, ?> map) result.add(map);
            }
        }
        return result;
    }

    private static String putChoice(Map<String, Map<String, Object>> choices, Map<?, ?> row) {
        if (!(row.get("stockCode") instanceof String code) || code.isBlank()) return null;
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("stockCode", code);
        choice.put("stockName", row.get("stockName"));
        choice.put("currentCashShares", row.get("currentCashShares"));
        choice.put("lentShares", row.get("lentShares"));
        choice.put("revision", row.get("revision"));
        choices.put(code, choice);
        return code;
    }

    private static Map<String, List<ClassItem>> classBuckets(List<Map<?, ?>> classified) {
        Map<String, Map<String, ClassItem>> byBucket = new LinkedHashMap<>();
        for (String bucket : List.of("成長型", "收益型", "短期", "中期", "長期")) {
            byBucket.put(bucket, new LinkedHashMap<>());
        }
        for (Map<?, ?> row : classified) {
            String bucket = displayBucket(row);
            BigDecimal value = decimal(row.get("currentValue"));
            if (bucket == null || value == null || value.signum() <= 0) continue;

            String name = row.get("name") instanceof String text && !text.isBlank() ? text : null;
            String code = row.get("code") instanceof String text && !text.isBlank() ? text : null;
            String key = code != null ? code : name;
            if (key == null) continue;

            ClassItem item = new ClassItem(name != null ? name : key, value);
            byBucket.get(bucket).merge(key, item, (left, right) ->
                    new ClassItem(left.name(), left.value().add(right.value())));
        }

        Map<String, List<ClassItem>> result = new LinkedHashMap<>();
        byBucket.forEach((bucket, items) -> result.put(bucket, items.values().stream()
                .sorted(Comparator.comparing(ClassItem::value).reversed().thenComparing(ClassItem::name))
                .toList()));
        return result;
    }

    private static String displayBucket(Map<?, ?> row) {
        if ("BOND".equals(row.get("assetClass"))) {
            if ("SHORT".equals(row.get("bondTerm"))) return "短期";
            if ("LONG".equals(row.get("bondTerm"))) return "長期";
            return "中期";
        }
        if ("STOCK".equals(row.get("assetClass"))) {
            return "INCOME".equals(row.get("stockStyle")) ? "收益型" : "成長型";
        }
        return null;
    }

    public record ClassItem(String name, BigDecimal value) {}

    private static boolean cashMatches(List<?> rows, String stockCode, Long brokerId, long expected) {
        if (rows == null) return false;
        long observed = 0;
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) return false;
            if (!TW.equals(row.get("market")) || !stockCode.equals(row.get("stockCode"))) continue;

            Long rowBroker = integer(row.get("brokerId"));
            if (rowBroker == null || rowBroker <= 0) return false;
            if (brokerId.equals(rowBroker)) {
                Long shares = integer(row.get("shares"));
                if (shares == null || shares < 0 || shares > expected - observed) return false;
                observed += shares;
            }
        }
        return observed == expected;
    }

    private static boolean liveMatches(Map<Long, Long> snapshotShares, Map<String, Object> live, String stockCode) {
        return live.get("stocks") instanceof List<?> liveRows
                && snapshotShares.equals(sharesById(liveRows, "holdingId", stockCode));
    }

    private static Long ownedShares(Map<Long, Long> snapshotShares, long lent) {
        long total = lent;
        for (Long shares : snapshotShares.values()) {
            if (shares > Long.MAX_VALUE - total) return null;
            total += shares;
        }
        return total;
    }

    private static Map<Long, Long> sharesById(List<?> rows, String idKey, String stockCode) {
        Map<Long, Long> quantities = new HashMap<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) return null;
            if (!TW.equals(row.get("market")) || !stockCode.equals(row.get("stockCode"))) continue;

            Long id = integer(row.get(idKey));
            Long quantity = integer(row.get("shares"));
            if (id == null || id <= 0 || quantity == null || quantity < 0 || quantity > MAX_SHARES
                    || quantities.putIfAbsent(id, quantity) != null) return null;
        }
        return quantities;
    }

    private static String classificationBucket(Map<?, ?> source) {
        if (!(source.get("assetClass") instanceof String assetClass) || assetClass.isBlank()) return null;
        // Mirror the history buckets for configured overrides: the remaining position is equity,
        // its default style is growth, and any other bond term is shown as mid-term.
        if ("BOND".equals(assetClass)) {
            if ("SHORT".equals(source.get("bondTerm"))) return "bondShortValue";
            if ("LONG".equals(source.get("bondTerm"))) return "bondLongValue";
            return "bondMidValue";
        }
        return "INCOME".equals(source.get("stockStyle")) ? "incomeValue" : "growthValue";
    }

    private static Map<String, Object> classifiedRow(Map<?, ?> source, String code, BigDecimal value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", code);
        row.put("name", source.get("stockName"));
        row.put("market", TW);
        row.put("assetClass", "BOND".equals(source.get("assetClass")) ? "BOND" : "STOCK");
        row.put("bondTerm", source.get("bondTerm"));
        row.put("stockStyle", source.get("stockStyle"));
        row.put("currentValue", value);
        row.put("lent", true);
        return row;
    }

    private static Map<String, BigDecimal> correctedClass(Map<?, ?> basis, Map<String, BigDecimal> adjustment) {
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        for (String key : UNCHANGED_CLASS_KEYS) {
            BigDecimal base = decimal(basis.get(key));
            if (base == null) return null;
            result.put(key, base);
        }
        for (String key : CLASS_KEYS) {
            BigDecimal base = decimal(basis.get(key));
            if (base == null) return null;
            result.put(key, base.add(adjustment.get(key)));
        }
        return result;
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal decimal) return decimal;
        if (!(value instanceof Number number)) return null;
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Long integer(Object value) {
        BigDecimal decimal = decimal(value);
        if (decimal == null) return null;
        try {
            return decimal.longValueExact();
        } catch (ArithmeticException ignored) {
            return null;
        }
    }
}
