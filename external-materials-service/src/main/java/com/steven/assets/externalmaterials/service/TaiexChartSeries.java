package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort.IndexIntradayPoint;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore.Bar;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore.Sample;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 台北交易時段 54 個五分鐘格及 13:30 收盤點；只讀來源時間，不用接收時間補格。 */
final class TaiexChartSeries {
    private static final LocalTime OPEN = LocalTime.of(9, 0);
    private static final LocalTime CLOSE = LocalTime.of(13, 30);
    private static final int LAST_SLOT = (int) ChronoUnit.MINUTES.between(OPEN, CLOSE) / 5;

    private TaiexChartSeries() {}

    static int slot(LocalDate day, Instant providerTime) {
        var local = providerTime.atZone(MarketClock.TW_ZONE);
        LocalTime time = local.toLocalTime();
        if (!day.equals(local.toLocalDate()) || time.isBefore(OPEN) || !time.isBefore(CLOSE.plusMinutes(1))) {
            return -1;
        }
        return (int) ChronoUnit.MINUTES.between(OPEN, time) / 5;
    }

    static Bar advance(Bar previous, Sample sample) {
        if (previous != null && !sample.providerTime().isAfter(previous.providerTime())) return previous;
        // NUMERIC(30,10) pads decimals. Restore the original precision, including whole multiples of ten.
        BigDecimal point = sample.close().stripTrailingZeros();
        if (point.scale() < 0) point = point.setScale(0);
        if (!validPoint(point)) throw new IllegalArgumentException("Invalid chart point");
        if (previous == null) return new Bar(sample.providerTime(), point);
        return new Bar(sample.providerTime(), previous.open(), previous.high().max(point),
                previous.low().min(point), point);
    }

    static boolean valid(LocalDate day, int index, Bar bar) {
        return index >= 0 && bar != null && bar.providerTime() != null && bar.providerTime().getNano() % 1_000 == 0
                && slot(day, bar.providerTime()) == index && validPoint(bar.open()) && validPoint(bar.high())
                && validPoint(bar.low()) && validPoint(bar.close())
                && bar.high().compareTo(bar.open().max(bar.close())) >= 0
                && bar.low().compareTo(bar.open().min(bar.close())) <= 0;
    }

    private static boolean validPoint(BigDecimal point) {
        return point != null && point.signum() > 0 && point.precision() <= 20
                && point.scale() >= 0 && point.scale() <= 10;
    }

    static List<IndexIntradayPoint> render(Instant now, Map<Integer, Bar> bars) {
        var local = now.atZone(MarketClock.TW_ZONE);
        LocalDate day = local.toLocalDate();
        if (local.toLocalTime().isBefore(OPEN) || bars.isEmpty() || bars.size() > LAST_SLOT + 1) {
            return List.of();
        }
        boolean closed = !local.toLocalTime().isBefore(CLOSE);
        int current = closed ? LAST_SLOT : slot(day, now);
        // A new slot can be empty only until the last genuine point ages out. Never forward-fill it.
        if (closed ? bars.size() != LAST_SLOT + 1
                   : bars.size() < current || bars.size() > current + 1) {
            return List.of();
        }
        List<IndexIntradayPoint> result = new ArrayList<>(LAST_SLOT + 1);
        for (int i = 0; i <= LAST_SLOT; i++) {
            var start = day.atTime(OPEN).plusMinutes(5L * i);
            if (i >= bars.size()) {
                result.add(new IndexIntradayPoint(start.toString(), null));
                continue;
            }
            Bar point = bars.get(i);
            if (!valid(day, i, point) || point.providerTime().isAfter(now)) {
                return List.of();
            }
            if (i < current) {
                Instant end = start.plusMinutes(5).atZone(MarketClock.TW_ZONE).toInstant();
                if (point.providerTime().isBefore(end.minusSeconds(FubonTaiexIndexContract.FRESH_SECONDS))) {
                    return List.of();
                }
            }
            if (!closed && i == bars.size() - 1 && !FubonTaiexIndexContract.isFresh(point.providerTime(), now)) {
                return List.of();
            }
            result.add(new IndexIntradayPoint(start.toString(), point.close()));
        }
        return List.copyOf(result);
    }
}
