package com.steven.assets.bff.common;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.steven.assets.bff.common.SnapshotEnricher.toBigDecimal;

/** 儀表板與管理頁共用的現股估值。先按檔合併各券商，再依市場資格決定總值來源。 */
public final class CashValuation {
    private static final List<String> MARKETS = List.of("台股", "美股", "英股");

    public record Summary(String basis, BigDecimal totalAssets, BigDecimal totalStockValue,
                          BigDecimal totalTwStockValue, BigDecimal totalUsStockValue, BigDecimal totalUkStockValue) {}

    public record Projection(Summary summary, Map<String, BigDecimal> cashValues,
                             List<Map<String, Object>> mergedStocks, List<Map<String, Object>> stockPrices) {}

    private CashValuation() {}

    /** rows 是本次請求專用的合併列。表單需傳入副本，保留可編輯現股的原始估值。 */
    public static Projection project(Map<String, Object> detail, List<Map<String, Object>> rows,
                                     SnapshotEnricher.SnapshotCloseData close, Map<String, Object> live, Clock clock) {
        var eligible = MARKETS.stream().filter(market ->
                LatestSnapshotLiveEligibility.isEligible(detail, live, market, clock)).toList();
        var quotes = DashboardStockPrices.forSnapshot(detail, live, close, clock);
        Map<String, BigDecimal> prices = new HashMap<>();
        for (var row : quotes) {
            Object status = row.get("quoteStatus");
            if (("LIVE".equals(status) || "VERIFIED_CLOSE".equals(status))
                    && LatestSnapshotLiveEligibility.isMarketToday(row.get("tradingDate"), (String) row.get("market"), clock)) {
                prices.put(key(row), toBigDecimal(row.get("price")));
            }
        }

        // prices-on-date 有時回 LIVE，不能讓其他快照的即時報價經收盤備援重新進入。
        var fallback = new HashMap<>(close.closeMap());
        close.displayRows().forEach((key, row) -> {
            String market = (String) row.get("market");
            if ("LIVE".equals(row.get("quoteStatus")) && (!eligible.contains(market)
                    || !LatestSnapshotLiveEligibility.isMarketToday(row.get("tradingDate"), market, clock))) {
                fallback.remove(key);
            }
        });
        SnapshotEnricher.applyPrices(detail, rows, fallback, true, clock);
        var liveValues = liveValues(live, false);
        var cash = new LinkedHashMap<String, BigDecimal>();
        for (var row : rows) {
            String market = (String) row.get("market");
            String key = key(row);
            BigDecimal shares = amount(row.get("shares"));
            BigDecimal value = amount(row.get("currentValue"));
            if (eligible.contains(market) && shares.signum() > 0) {
                if (liveValues.containsKey(key)) value = liveValues.get(key);
                else if (prices.get(key) != null) {
                    BigDecimal fx = "台股".equals(market) ? BigDecimal.ONE : amount(detail.get("usdExchangeRate"));
                    value = shares.multiply(prices.get(key)).multiply(fx);
                }
            }
            cash.put(key, value);
        }
        return new Projection(summary(detail, live, eligible, cash), cash, rows, quotes);
    }

    /** 輪詢沒有快照明細可備援，僅三市場合格且金額完整時才能交替更新。 */
    public static Optional<Summary> realtime(Map<String, Object> live, Clock clock) {
        if (!(live.get("snapshotId") instanceof Number id) || id.longValue() <= 0
                || !MARKETS.stream().allMatch(m -> LatestSnapshotLiveEligibility.isCurrentDate(live.get("snapshotDate"), m, clock))
                || !(live.get("liveTotalAssets") instanceof Number) || !(live.get("liveStockValue") instanceof Number)
                || !(live.get("totalDeposit") instanceof Number) || !(live.get("totalFundValue") instanceof Number)) {
            return Optional.empty();
        }
        var values = liveValues(live, true);
        if (values == null) return Optional.empty();
        var result = summary(live, live, MARKETS, values);
        BigDecimal total = result.totalStockValue().add(amount(live.get("totalDeposit"))).add(amount(live.get("totalFundValue")));
        return result.totalStockValue().compareTo(amount(live.get("liveStockValue"))) == 0
                && result.totalAssets().compareTo(total) == 0 ? Optional.of(result) : Optional.empty();
    }

    private static Map<String, BigDecimal> liveValues(Map<String, Object> live, boolean requireComplete) {
        Map<String, BigDecimal> values = new HashMap<>();
        if (!(live.get("stocks") instanceof List<?> stocks)) return requireComplete ? null : values;
        for (Object item : stocks) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("market") instanceof String market)
                    || !MARKETS.contains(market) || !(row.get("stockCode") instanceof String code) || code.isBlank()
                    || !(row.get("liveValue") instanceof Number value)) {
                if (requireComplete) return null;
                continue;
            }
            values.merge(key(row), toBigDecimal(value), BigDecimal::add);
        }
        return values;
    }

    private static Summary summary(Map<String, Object> detail, Map<String, Object> live, List<String> eligible,
                                   Map<String, BigDecimal> values) {
        Map<String, BigDecimal> totals = new HashMap<>();
        values.forEach((key, value) -> totals.merge(key.substring(0, key.indexOf('_')), value, BigDecimal::add));
        BigDecimal tw = totals.getOrDefault("台股", BigDecimal.ZERO);
        BigDecimal us = totals.getOrDefault("美股", BigDecimal.ZERO);
        BigDecimal uk = totals.getOrDefault("英股", BigDecimal.ZERO);
        BigDecimal stocks = tw.add(us).add(uk);
        boolean allLive = eligible.size() == MARKETS.size();
        BigDecimal total = allLive ? toBigDecimal(live.get("liveTotalAssets")) : null;
        if (total == null) total = amount(detail.get("totalDeposit")).add(amount(detail.get("totalFundValue"))).add(stocks);
        return new Summary(eligible.isEmpty() ? "CLOSE" : allLive ? "LIVE" : "MIXED", total, stocks, tw, us, uk);
    }

    private static String key(Map<?, ?> row) {
        return row.get("market") + "_" + row.get("stockCode");
    }

    public static BigDecimal amount(Object value) {
        BigDecimal number = toBigDecimal(value);
        return number == null ? BigDecimal.ZERO : number;
    }
}
