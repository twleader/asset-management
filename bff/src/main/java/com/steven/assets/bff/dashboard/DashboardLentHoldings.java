package com.steven.assets.bff.dashboard;

import com.steven.assets.bff.common.LatestSnapshotLiveEligibility;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 組合已核對的出借部位與同一基準的估值，保留既有現股成本與損益欄位。 */
final class DashboardLentHoldings {
    private static final String TW = "台股";
    private static final long MAX_SHARES = 9_999_999_999L;
    private static final List<String> UNCHANGED_CLASS_KEYS = List.of(
            "cashValue", "totalTwdDeposit", "totalUsdDeposit", "totalFundValue");
    private static final List<String> CLASS_KEYS = List.of("bondValue", "stockValue",
            "bondShortValue", "bondMidValue", "bondLongValue", "growthValue", "incomeValue");

    private DashboardLentHoldings() {}

    static Map<String, Object> project(Map<String, Object> loanRead, Map<String, Object> detail,
                                       Map<String, Object> live, Clock clock) {
        if (loanRead.isEmpty()) return Map.of();

        Long brokerId = integer(loanRead.get("brokerId"));
        Long snapshotId = integer(detail.get("id"));
        boolean matchingSnapshot = brokerId != null && brokerId > 0 && snapshotId != null && snapshotId > 0
                && snapshotId.equals(integer(loanRead.get("snapshotId")))
                && detail.get("snapshotDate") instanceof String date && !date.isBlank()
                && date.equals(loanRead.get("snapshotDate"));

        List<?> snapshotRows = detail.get("stocks") instanceof List<?> rows ? rows : null;
        boolean liveEligible = LatestSnapshotLiveEligibility.isEligible(detail, live, TW, clock);
        List<Map<?, ?>> positions = new ArrayList<>();
        Map<String, BigDecimal> adjustment = new LinkedHashMap<>();
        List<Map<String, Object>> loanClassified = new ArrayList<>();
        for (String key : CLASS_KEYS) adjustment.put(key, BigDecimal.ZERO);
        adjustment.put("totalValue", BigDecimal.ZERO);

        if (loanRead.get("positions") instanceof List<?> rawPositions) {
            for (Object item : rawPositions) {
                if (!(item instanceof Map<?, ?> source) || !(source.get("stockCode") instanceof String stockCode)) {
                    continue; // A malformed position cannot contribute to either quantity or valuation.
                }
                Map<String, Object> displayed = new LinkedHashMap<>();
                source.forEach((key, value) -> {
                    if (key instanceof String name) displayed.put(name, value);
                });

                Long cash = integer(source.get("currentCashShares"));
                Long ref = integer(source.get("referenceCashShares"));
                Long lent = integer(source.get("effectiveLentShares"));
                Long recorded = integer(source.get("lentShares"));
                boolean verified = matchingSnapshot && cash != null && cash >= 0 && cash <= MAX_SHARES && cash.equals(ref)
                        && lent != null && lent > 0 && lent <= MAX_SHARES && lent.equals(recorded)
                        && Boolean.FALSE.equals(source.get("requiresReconfirmation"))
                        && cashMatches(snapshotRows, stockCode, brokerId, cash);
                Map<Long, Long> snapshotShares = verified ? sharesById(snapshotRows, "id", stockCode) : null;
                boolean canCombine = snapshotShares != null
                        && (!liveEligible || liveMatches(snapshotShares, live, stockCode));
                displayed.put("canCombine", canCombine);
                displayed.put("combinedShares", canCombine ? cash + lent : null);
                displayed.put("totalHeldShares", canCombine ? ownedShares(snapshotShares, lent) : null);
                positions.add(displayed);

                // The absolute valuation below is produced with the book values in the loan read,
                // not with the independently refreshed live quote totals.
                BigDecimal value = decimal(source.get("estimatedValue"));
                if (verified && value != null && value.signum() > 0) {
                    String bucket = classificationBucket(source);
                    if (bucket != null) {
                        String type = "BOND".equals(source.get("assetClass")) ? "bondValue" : "stockValue";
                        adjustment.merge("totalValue", value, BigDecimal::add);
                        adjustment.merge(type, value, BigDecimal::add);
                        adjustment.merge(bucket, value, BigDecimal::add);
                        loanClassified.add(classifiedRow(source, stockCode, value));
                    }
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("lentHoldings", present(loanRead, positions));
        if (adjustment.get("totalValue").signum() > 0 && loanRead.get("assetClassBasis") instanceof Map<?, ?> basis) {
            Map<String, BigDecimal> selectedClass = correctedClass(basis, adjustment);
            BigDecimal totalAssets = decimal(basis.get("totalAssets"));
            BigDecimal twStockValue = decimal(basis.get("totalTwStockValue"));
            BigDecimal usStockValue = decimal(basis.get("totalUsStockValue"));
            BigDecimal ukStockValue = decimal(basis.get("totalUkStockValue"));
            if (selectedClass != null && totalAssets != null && twStockValue != null
                    && usStockValue != null && ukStockValue != null) {
                BigDecimal supplement = adjustment.get("totalValue");
                adjustment.put("totalAssets", totalAssets.add(supplement));
                adjustment.put("twStockValue", twStockValue.add(supplement));
                adjustment.put("usStockValue", usStockValue);
                adjustment.put("ukStockValue", ukStockValue);
                selectedClass.put("totalAssets", adjustment.get("totalAssets"));
                result.put("selectedAssetClass", selectedClass);
                if (loanRead.get("classifiedHoldingsBasis") instanceof List<?> classified
                        && classified.stream().allMatch(row -> row instanceof Map<?, ?>)) {
                    List<Map<?, ?>> augmented = new ArrayList<>();
                    classified.forEach(row -> augmented.add((Map<?, ?>) row));
                    augmented.addAll(loanClassified);
                    result.put("classifiedHoldings", augmented);
                    result.put("selectedClassBuckets", classBuckets(augmented));
                }
            }
        }
        if (!result.containsKey("selectedAssetClass")) adjustment.replaceAll((key, value) -> BigDecimal.ZERO);
        result.put("lentAdjustment", adjustment);
        return result;
    }

    static Map<String, Object> present(Map<String, Object> loanRead) {
        return present(loanRead, rows(loanRead.get("positions")));
    }

    private static Map<String, Object> present(Map<String, Object> loanRead, List<Map<?, ?>> positions) {
        Map<String, Map<String, Object>> choices = new TreeMap<>();
        Map<String, Map<?, ?>> displayed = new TreeMap<>();
        Map<String, Long> totalHeldSharesByCode = new TreeMap<>();
        rows(loanRead.get("cashPositions")).forEach(row -> putChoice(choices, row));
        for (Map<?, ?> row : positions) {
            String code = putChoice(choices, row);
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

    record ClassItem(String name, BigDecimal value) {}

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
            if (id == null || id <= 0 || quantity == null || quantity < 0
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
