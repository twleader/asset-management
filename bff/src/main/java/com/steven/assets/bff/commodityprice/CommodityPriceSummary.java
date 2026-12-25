package com.steven.assets.bff.commodityprice;

import com.steven.assets.bff.common.SnapshotEnricher;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 油價金價頁的最新價漲跌與區間統計（Task 699）。只看歷史收盤序列，盤中即時值不得混入。
 * 百分比欄位單位為 %；沒有資料的標的不輸出。
 */
public record CommodityPriceSummary(
        Map<String, Latest> latest,
        Map<String, Map<String, Range>> ranges) {

    public CommodityPriceSummary {
        latest = copy(latest);
        Map<String, Map<String, Range>> copied = new LinkedHashMap<>();
        ranges.forEach((key, byCode) -> copied.put(key, copy(byCode)));
        ranges = Collections.unmodifiableMap(copied);
    }

    public record Latest(BigDecimal close, LocalDate date, BigDecimal change, BigDecimal changePct) {}

    public record Range(BigDecimal latest, BigDecimal max, BigDecimal min, BigDecimal avg, BigDecimal changePct) {}

    private record Point(LocalDate date, BigDecimal close) {}

    /** key 須與 CommodityPriceView 的 rangeOptions 相同；0 代表全部。 */
    private static final Map<String, Integer> RANGE_MONTHS = new LinkedHashMap<>();
    static {
        RANGE_MONTHS.put("1m", 1);
        RANGE_MONTHS.put("3m", 3);
        RANGE_MONTHS.put("6m", 6);
        RANGE_MONTHS.put("1y", 12);
        RANGE_MONTHS.put("3y", 36);
        RANGE_MONTHS.put("5y", 60);
        RANGE_MONTHS.put("all", 0);
    }

    private static final int SCALE = 10;

    /** @param series 各標的由舊到新的收盤列（priceDate、closePrice） */
    public static CommodityPriceSummary of(Map<String, List<Map<String, Object>>> series, LocalDate today) {
        Map<String, List<Point>> points = new LinkedHashMap<>();
        series.forEach((code, rows) -> points.put(code, points(rows)));

        Map<String, Latest> latest = new LinkedHashMap<>();
        points.forEach((code, rows) -> {
            if (!rows.isEmpty()) latest.put(code, latest(rows));
        });

        Map<String, Map<String, Range>> ranges = new LinkedHashMap<>();
        RANGE_MONTHS.forEach((key, months) -> {
            LocalDate cutoff = months == 0 ? LocalDate.MIN : today.minusMonths(months);
            Map<String, Range> byCode = new LinkedHashMap<>();
            points.forEach((code, rows) -> {
                List<Point> selected = rows.stream().filter(p -> !p.date().isBefore(cutoff)).toList();
                if (!selected.isEmpty()) byCode.put(code, range(selected));
            });
            ranges.put(key, byCode);
        });
        return new CommodityPriceSummary(latest, ranges);
    }

    private static List<Point> points(List<Map<String, Object>> rows) {
        if (rows == null) return List.of();
        return rows.stream()
                .map(row -> new Point(date(row.get("priceDate")),
                        SnapshotEnricher.toBigDecimal(row.get("closePrice"))))
                .filter(point -> point.date() != null && point.close() != null)
                .toList();
    }

    /** 無法解析的日期視同缺值，該列不計入，避免單列壞資料使整頁失敗。 */
    private static LocalDate date(Object value) {
        try {
            return value == null ? null : LocalDate.parse(value.toString());
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    /** 保留順序的不可變複本。 */
    private static <T> Map<String, T> copy(Map<String, T> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static Latest latest(List<Point> rows) {
        Point last = rows.getLast();
        BigDecimal previous = rows.size() > 1 ? rows.get(rows.size() - 2).close() : last.close();
        return new Latest(last.close(), last.date(), last.close().subtract(previous), changePct(previous, last.close()));
    }

    private static Range range(List<Point> rows) {
        List<BigDecimal> closes = rows.stream().map(Point::close).toList();
        BigDecimal sum = closes.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Range(closes.getLast(),
                closes.stream().max(BigDecimal::compareTo).orElseThrow(),
                closes.stream().min(BigDecimal::compareTo).orElseThrow(),
                sum.divide(BigDecimal.valueOf(closes.size()), SCALE, RoundingMode.HALF_UP),
                changePct(closes.getFirst(), closes.getLast()));
    }

    private static BigDecimal changePct(BigDecimal from, BigDecimal to) {
        if (from.signum() == 0) return BigDecimal.ZERO;
        return to.subtract(from).multiply(BigDecimal.valueOf(100)).divide(from, SCALE, RoundingMode.HALF_UP);
    }
}
