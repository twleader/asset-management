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

/** 組合已核對的出借部位與同一基準的估值。出借成本以該券商現股均價推得，不入庫（Task 683、693）。 */
public final class LentHoldings {
    private static final String TW = "台股";
    private static final long MAX_SHARES = 9_999_999_999L;
    private static final List<String> UNCHANGED_CLASS_KEYS = List.of(
            "cashValue", "totalTwdDeposit", "totalUsdDeposit", "totalFundValue");
    private static final List<String> CLASS_KEYS = List.of("bondValue", "stockValue",
            "bondShortValue", "bondMidValue", "bondLongValue", "growthValue", "incomeValue");

    private LentHoldings() {}

    /** 確認清單只屬於所選快照。沒有任何登錄時，空清單仍為有效回應。 */
    private static boolean matchesSnapshot(Map<String, Object> loans, Map<String, Object> snapshot) {
        Long id = integer(snapshot.get("id"));
        return id != null && id > 0 && id.equals(integer(loans.get("snapshotId")))
                && snapshot.get("snapshotDate") instanceof String date && !date.isBlank()
                && date.equals(loans.get("snapshotDate")) && loans.get("positions") instanceof List<?>;
    }

    /** 是否有須補計或待核對的出借。出借全數仍含於現股時，結果須與沒有登錄相同。 */
    public static boolean hasPositions(Map<String, Object> loans, Map<String, Object> snapshot) {
        if (!matchesSnapshot(loans, snapshot)) throw new IllegalArgumentException("出借快照不符");
        boolean found = false;
        for (Object item : (List<?>) loans.get("positions")) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("stockCode") instanceof String code)
                    || code.isBlank()) throw new IllegalArgumentException("出借部位缺少代號");
            Long shares = integer(row.get("lentShares"));
            if (shares == null || shares < 0 || shares > MAX_SHARES) throw new IllegalArgumentException("出借股數無效");
            if (shares > 0 && !(isVerified(row) && Long.valueOf(0).equals(integer(row.get("effectiveLentShares"))))) {
                found = true;
            }
        }
        return found;
    }

    /** business 已判定的有效狀態須自洽：計入合計的出借 = 未還總數 − 仍含於現股的股數。 */
    private static boolean isVerified(Map<?, ?> source) {
        Long broker = integer(source.get("brokerId"));
        Long cash = integer(source.get("currentCashShares"));
        Long lent = integer(source.get("lentShares"));
        Long undeducted = integer(source.get("undeductedShares"));
        return Boolean.FALSE.equals(source.get("requiresReconfirmation")) && broker != null && broker > 0
                && cash != null && cash.equals(integer(source.get("referenceCashShares")))
                && lent != null && lent > 0
                && undeducted != null && validShares(cash, lent, undeducted)
                && Long.valueOf(lent - undeducted).equals(integer(source.get("effectiveLentShares")));
    }

    private static boolean validShares(long cash, long lent, long undeducted) {
        return cash >= 0 && cash <= MAX_SHARES && lent >= 0 && lent <= MAX_SHARES
                && undeducted >= 0 && undeducted <= Math.min(lent, cash);
    }

    /** 單一券商合計持有：仍含於現股的出借只算一次。登錄試算與正式列共用。 */
    private static long combinedShares(long cash, long lent, long undeducted) {
        return cash + lent - undeducted;
    }

    /** 登錄視窗試算。輸入不完整或超出範圍時擲出 IllegalArgumentException。 */
    public static long previewCombinedShares(BigDecimal cashShares, BigDecimal lentShares, BigDecimal undeductedShares) {
        Long cash = integer(cashShares);
        Long lent = integer(lentShares);
        Long undeducted = integer(undeductedShares);
        if (cash == null || lent == null || undeducted == null || !validShares(cash, lent, undeducted)) {
            throw new IllegalArgumentException("出借試算股數不完整或超出範圍");
        }
        return combinedShares(cash, lent, undeducted);
    }

    private record Key(String code, long brokerId) {
        private static final Comparator<Key> ORDER = Comparator.comparing(Key::code).thenComparing(Key::brokerId);

        private static Key of(Map<?, ?> source) {
            if (!(source.get("stockCode") instanceof String code) || code.isBlank()) return null;
            Long broker = integer(source.get("brokerId"));
            return new Key(code, broker == null ? 0 : broker);
        }
    }

    /**
     * 單一券商的出借登錄。counted 為計入合計的出借，待核對時為 0。total 為全券商現股加各券商計入值，
     * 同代號任一登錄待核對時為 null。cost、dividend 僅含計入部分，該券商無現股或成本未知時為 null。
     */
    private record Checked(Map<?, ?> source, Key key, boolean verified, long counted, long brokerCash, Long total,
                           Map<Long, Long> shares, BigDecimal value, BigDecimal cost, BigDecimal dividend) {
        private String code() { return key.code(); }
        /** 出借全數仍含於現股，不需補計。 */
        private boolean cashIncluded() { return verified && counted == 0; }
    }

    private static List<Checked> reconcile(Map<String, Object> loans, Map<String, Object> detail) {
        boolean matchingSnapshot = matchesSnapshot(loans, detail);
        List<?> stocks = detail.get("stocks") instanceof List<?> rows ? rows : null;
        var seen = new HashSet<Key>();
        var duplicates = new HashSet<Key>();
        Map<Key, Map<?, ?>> recorded = new TreeMap<>(Key.ORDER);
        for (Map<?, ?> source : rows(loans.get("positions"))) {
            Key key = Key.of(source);
            if (key == null) continue;
            if (!seen.add(key)) duplicates.add(key);
            Long lent = integer(source.get("lentShares"));
            if (lent != null && lent > 0) recorded.put(key, source);
        }

        List<Checked> checked = new ArrayList<>();
        recorded.forEach((key, source) -> {
            boolean verified = matchingSnapshot && !duplicates.contains(key) && isVerified(source)
                    && cashMatches(stocks, key.code(), key.brokerId(), integer(source.get("currentCashShares")));
            Map<Long, Long> shares = verified ? sharesById(stocks, "id", key.code()) : null;
            if (shares == null) {
                checked.add(new Checked(source, key, false, 0, 0, null, null, null, null, null));
                return;
            }
            long cash = integer(source.get("currentCashShares"));
            long counted = integer(source.get("effectiveLentShares"));
            BigDecimal value = decimal(source.get("estimatedValue"));
            BigDecimal cost = counted == 0 ? null
                    : lentCost(brokerCost(stocks, key.code(), key.brokerId()), counted, cash);
            checked.add(new Checked(source, key, true, counted, cash, null, shares,
                    counted > 0 && value != null && value.signum() > 0 ? value : null, cost,
                    cost == null ? null : lentDividend(dividends(stocks, key.code()), counted, cashShares(shares))));
        });

        Map<String, Long> totals = new HashMap<>();
        byCode(checked).forEach((code, group) -> {
            if (group.stream().allMatch(Checked::verified)) {
                totals.put(code, cashShares(group.getFirst().shares())
                        + group.stream().mapToLong(Checked::counted).sum());
            }
        });
        return checked.stream().map(row -> new Checked(row.source(), row.key(), row.verified(), row.counted(),
                row.brokerCash(), totals.get(row.code()), row.shares(), row.value(), row.cost(), row.dividend())).toList();
    }

    private static Map<String, List<Checked>> byCode(List<Checked> positions) {
        Map<String, List<Checked>> groups = new TreeMap<>();
        for (Checked position : positions) {
            groups.computeIfAbsent(position.code(), ignored -> new ArrayList<>()).add(position);
        }
        return groups;
    }

    /** 須補計或待核對的登錄，不含出借全數仍在現股內者。 */
    private static List<Checked> supplements(List<Checked> positions) {
        return positions.stream().filter(position -> !position.cashIncluded()).toList();
    }

    private static BigDecimal brokerCost(List<?> stocks, String code, long broker) {
        BigDecimal cost = BigDecimal.ZERO;
        for (Map<?, ?> row : rows(stocks)) {
            if (!TW.equals(row.get("market")) || !code.equals(row.get("stockCode"))
                    || !Long.valueOf(broker).equals(integer(row.get("brokerId")))) continue;
            BigDecimal amount = decimal(row.get("investmentCostTwd"));
            if (amount == null) amount = decimal(row.get("investmentCost"));
            if (amount == null) return null;
            cost = cost.add(amount);
        }
        return cost;
    }

    /** 出借股票與該券商現股為同一批持股，以該券商均價推算，不混入其他券商成本。儀表板與表單共用。 */
    public static BigDecimal lentCost(BigDecimal brokerCost, long lentShares, long brokerCashShares) {
        return brokerCashShares <= 0 || brokerCost == null || brokerCost.signum() <= 0
                ? null : share(brokerCost, lentShares, brokerCashShares);
    }

    /** 配息沿用整檔現股每股配息。 */
    public static BigDecimal lentDividend(BigDecimal cashDividend, long lentShares, long cashShares) {
        return share(cashDividend, lentShares, cashShares);
    }

    private static BigDecimal dividends(List<?> stocks, String code) {
        BigDecimal dividend = BigDecimal.ZERO;
        for (Map<?, ?> row : rows(stocks)) {
            BigDecimal amount = decimal(row.get("estimatedDividend"));
            if (amount != null && TW.equals(row.get("market")) && code.equals(row.get("stockCode"))) {
                dividend = dividend.add(amount);
            }
        }
        return dividend;
    }

    private static BigDecimal share(BigDecimal amount, long part, long whole) {
        return amount.multiply(BigDecimal.valueOf(part)).divide(BigDecimal.valueOf(whole), 2, RoundingMode.HALF_UP);
    }

    /**
     * 同代號須補計的登錄全部核對且成本已知時，合併列改為總持有口徑，另附 cashShares、lentShares 供拆分顯示。
     * 現值與配息按股數比例放大，與列上的股價同源。其餘列原樣保留，避免部分合併被誤認為完整。
     */
    public static List<Map<String, Object>> combineRows(List<Map<String, Object>> merged, Map<String, Object> loans,
                                                        Map<String, Object> detail, Map<String, Object> live, Clock clock) {
        if (loans.isEmpty()) return merged;
        boolean liveEligible = LatestSnapshotLiveEligibility.isEligible(detail, live, TW, clock);
        Map<String, List<Checked>> held = new HashMap<>();
        byCode(supplements(reconcile(loans, detail))).forEach((code, positions) -> {
            if (positions.stream().allMatch(position -> position.cost() != null
                    && canCombine(position, liveEligible, live))) held.put(code, positions);
        });
        return merged.stream().map(row -> {
            List<Checked> positions = TW.equals(row.get("market")) ? held.get(row.get("stockCode")) : null;
            return positions == null ? row : combineRow(row, positions);
        }).toList();
    }

    private static Map<String, Object> combineRow(Map<String, Object> row, List<Checked> positions) {
        long cash = cashShares(positions.getFirst().shares());
        long lent = positions.stream().mapToLong(Checked::counted).sum();
        BigDecimal lentCost = positions.stream().map(Checked::cost).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal value = decimal(row.get("currentValue"));
        BigDecimal cost = decimal(row.get("investmentCost"));
        BigDecimal original = decimal(row.get("investmentCostOriginal"));
        if (!Long.valueOf(cash).equals(integer(row.get("shares"))) || value == null || cost == null || original == null) {
            return row;
        }
        BigDecimal shares = BigDecimal.valueOf(cash + lent);
        BigDecimal heldValue = scale(value, shares, cash);
        BigDecimal heldCost = cost.add(lentCost);
        BigDecimal heldOriginal = original.add(lentCost);
        BigDecimal profit = heldValue.subtract(heldCost);
        Map<String, Object> result = new HashMap<>(row);
        result.put("shares", shares);
        result.put("cashShares", cash);
        result.put("lentShares", lent);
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
        return position.verified()
                && (!liveEligible || liveMatches(position.shares(), live, position.code()));
    }

    /** 表單每代號只輸出一筆唯讀欄位，不把出借登錄混入可編輯的持股。lentShares 為各券商計入值合計。 */
    private static List<Map<String, Object>> formPositions(List<Checked> supplements) {
        List<Map<String, Object>> result = new ArrayList<>();
        byCode(supplements).forEach((code, positions) -> {
            Long total = positions.getFirst().total();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("stockCode", code);
            row.put("stockName", positions.getFirst().source().get("stockName"));
            row.put("lentShares", positions.stream().mapToLong(Checked::counted).sum());
            row.put("totalHeldShares", total);
            row.put("estimatedValue", total == null || positions.stream().anyMatch(position -> position.value() == null)
                    ? null : positions.stream().map(Checked::value).reduce(BigDecimal.ZERO, BigDecimal::add));
            row.put("canCombine", total != null);
            result.add(row);
        });
        return result;
    }

    private record Valuation(Map<String, BigDecimal> adjustment, Map<String, BigDecimal> selectedClass,
                             List<Map<String, Object>> classified, List<Checked> included, boolean warning) {}

    private static Valuation valuation(Map<String, Object> loans, List<Checked> checked, Object annualDividend) {
        List<Checked> positions = supplements(checked);
        // 同代號任一已核對部位成本未知時，整檔出借都不計入損益與配息，與持股列一致。
        var costless = new HashSet<String>();
        for (Checked position : positions) {
            if (position.verified() && position.cost() == null) costless.add(position.code());
        }
        List<Checked> included = new ArrayList<>();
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
            if (dividend != null && position.dividend() != null && !costless.contains(position.code())) {
                dividend = dividend.add(position.dividend());
            }
            included.add(position);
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
                return new Valuation(adjustment, selectedClass, classified, included, included.size() != positions.size());
            }
        }
        adjustment.replaceAll((key, value) -> BigDecimal.ZERO);
        return new Valuation(adjustment, Map.of(), List.of(), List.of(), !positions.isEmpty());
    }

    /** 單一券商已核對且計入合計的出借。included 表示市值已納入與儀表板相同的調整額。 */
    public record LentPart(long brokerId, long brokerCashShares, long lentShares, BigDecimal value, boolean included) {}

    /** positions 供畫面呈現，parts 為同代號各券商的計入部分，供表單以現股列推算成本。 */
    public record FormProjection(List<Map<String, Object>> positions, Map<String, List<LentPart>> parts,
                                 Map<String, BigDecimal> adjustment, BigDecimal deposit, BigDecimal fund) {
        public static final FormProjection EMPTY = new FormProjection(List.of(), Map.of(), Map.of(), null, null);
    }

    public static FormProjection forForm(Map<String, Object> loans, Map<String, Object> detail) {
        if (!hasPositions(loans, detail)) return FormProjection.EMPTY;
        var checked = reconcile(loans, detail);
        var value = valuation(loans, checked, detail.get("estimatedAnnualDividend"));
        var parts = new HashMap<String, List<LentPart>>();
        byCode(supplements(checked)).forEach((code, positions) -> parts.put(code, positions.stream()
                .filter(Checked::verified)
                .map(position -> new LentPart(position.key().brokerId(), position.brokerCash(), position.counted(),
                        position.value(), value.included().contains(position)))
                .toList()));
        BigDecimal deposit = loans.get("assetClassBasis") instanceof Map<?, ?> basis
                ? decimal(basis.get("totalDeposit")) : null;
        return new FormProjection(formPositions(supplements(checked)), parts, value.adjustment(),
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
            displayed.put("combinedShares", canCombine ? combinedShares(position.brokerCash(),
                    integer(position.source().get("lentShares")), integer(position.source().get("undeductedShares"))) : null);
            displayed.put("totalHeldShares", canCombine ? position.total() : null);
            displayed.put("estimatedValue", position.value());
            displayed.put("cashIncluded", position.cashIncluded());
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
        Map<Key, Map<String, Object>> choices = new TreeMap<>(Key.ORDER);
        Map<Key, Map<?, ?>> displayed = new TreeMap<>(Key.ORDER);
        rows(loanRead.get("cashPositions")).forEach(row -> putChoice(choices, row));
        rows(loanRead.get("positions")).forEach(row -> putChoice(choices, row)); // 保留已清零的確認版本
        for (Map<?, ?> row : positions) {
            Key key = Key.of(row);
            Long recordedShares = integer(row.get("lentShares"));
            if (key != null && recordedShares != null && recordedShares > 0) displayed.put(key, row);
        }

        // 只提供確有計入出借且整檔都可合併的代號，否則列上會誤標為完整的總持有。
        Map<String, Long> totalHeldSharesByCode = new TreeMap<>();
        var incomplete = new HashSet<String>();
        displayed.forEach((key, row) -> {
            Long total = integer(row.get("totalHeldShares"));
            if (!Boolean.TRUE.equals(row.get("canCombine")) || total == null) incomplete.add(key.code());
            else if (!Boolean.TRUE.equals(row.get("cashIncluded"))) totalHeldSharesByCode.put(key.code(), total);
        });
        totalHeldSharesByCode.keySet().removeAll(incomplete);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("snapshotId", loanRead.get("snapshotId"));
        result.put("snapshotDate", loanRead.get("snapshotDate"));
        result.put("editable", Boolean.TRUE.equals(loanRead.get("editable")));
        result.put("brokers", rows(loanRead.get("brokers")));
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

    private static void putChoice(Map<Key, Map<String, Object>> choices, Map<?, ?> row) {
        Key key = Key.of(row);
        if (key == null) return;
        Map<String, Object> choice = new LinkedHashMap<>();
        for (String name : List.of("brokerId", "brokerName", "stockCode", "stockName", "currentCashShares",
                "lentShares", "undeductedShares", "revision")) {
            choice.put(name, row.get(name));
        }
        choices.put(key, choice);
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

    private static boolean cashMatches(List<?> rows, String stockCode, long brokerId, long expected) {
        if (rows == null) return false;
        long observed = 0;
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) return false;
            if (!TW.equals(row.get("market")) || !stockCode.equals(row.get("stockCode"))) continue;

            Long rowBroker = integer(row.get("brokerId"));
            if (rowBroker == null || rowBroker <= 0) return false;
            if (brokerId == rowBroker) {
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

    private static long cashShares(Map<Long, Long> snapshotShares) {
        return snapshotShares.values().stream().mapToLong(Long::longValue).sum();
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
