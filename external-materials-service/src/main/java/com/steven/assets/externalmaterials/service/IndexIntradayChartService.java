package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData.CanonicalIndex;
import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData.ReadStatus;
import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort;
import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort.IndexIntradayPoint;
import com.steven.assets.externalmaterials.service.port.StockMarketRepository;
import com.steven.assets.externalmaterials.service.port.TaiexCanonicalRepository;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore.Bar;
import com.steven.assets.externalmaterials.service.port.TaiexStreamStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** A chart always comes from a single provider. The existing source retains non-TWSE routing. */
@Slf4j
@Service
public class IndexIntradayChartService {
    private final IndexChartSourcePort fallback;
    private final TaiexChartStore charts;
    private final MarketClock clock;
    private final MarketCalendar calendar;
    private final TaiexStreamStatus stream;
    private final StockMarketRepository daily;
    private final TaiexCanonicalRepository latest;
    private final String symbol;

    public IndexIntradayChartService(IndexChartSourcePort fallback, TaiexChartStore charts,
                                     MarketClock clock, MarketCalendar calendar, TaiexStreamStatus stream,
                                     StockMarketRepository daily, TaiexCanonicalRepository latest,
                                     @Value("${fubon.taiex-index-stream.symbol:}") String symbol) {
        this.fallback = fallback;
        this.charts = charts;
        this.clock = clock;
        this.calendar = calendar;
        this.stream = stream;
        this.daily = daily;
        this.latest = latest;
        this.symbol = symbol == null ? "" : symbol.trim();
    }

    public List<IndexIntradayPoint> read(String market) {
        if ("TWSE".equals(market) && stream.isRunning() && FubonTaiexIndexContract.validSymbol(symbol)) {
            try {
                Instant now = clock.instant();
                LocalDate day = now.atZone(MarketClock.TW_ZONE).toLocalDate();
                if (calendar.isTwTradingDayKnown(day).orElse(false)) {
                    var bars = charts.read(symbol, day);
                    var points = TaiexChartSeries.render(now, bars);
                    // Only a complete, validated series at or after 13:30 has a non-null terminal close.
                    if (!points.isEmpty() && points.getLast().close() != null) {
                        points = verifyClose(day, now, bars.get(points.size() - 1), points);
                    }
                    if (!points.isEmpty()) return points;
                }
            } catch (RuntimeException failure) {
                log.warn("富邦分時圖讀取失敗，改用 Yahoo：{}", failure.getClass().getSimpleName());
            }
        }
        return fallback.fetchIndexIntraday(market);
    }

    private List<IndexIntradayPoint> verifyClose(LocalDate day, Instant now, Bar terminal,
                                                 List<IndexIntradayPoint> points) {
        var closes = daily.loadRecentTaiexCloses(1);
        if (closes == null || closes.size() > 1) return List.of();
        if (closes.isEmpty()) return points;
        var official = closes.getFirst();
        if (official == null || official.date() == null || official.date().isAfter(day)) return List.of();
        if (official.date().isBefore(day)) return points;
        if (official.close() == null || official.close().signum() <= 0) return List.of();
        if (terminal.close().compareTo(official.close()) == 0) {
            log.info("TWSE chart day={} source=FUBON_INDICES result=VERIFIED_BAR providerTime={}",
                    day, terminal.providerTime());
            return points;
        }

        var result = latest.findForTradingDate(day);
        if (result == null || result.status() != ReadStatus.FOUND) return List.of();
        var row = result.canonical();
        BigDecimal point = verifiedPoint(row, day, terminal.providerTime(), now);
        if (point == null || point.compareTo(official.close()) != 0) return List.of();

        // The exchange close is evidence only. Keep the 13:30 slot label and the original Redis bar.
        var corrected = new ArrayList<>(points);
        corrected.set(points.size() - 1, new IndexIntradayPoint(points.getLast().time(), point));
        log.info("TWSE chart day={} source=FUBON_INDICES result=VERIFIED_LATEST barTime={} providerTime={}",
                day, terminal.providerTime(), row.providerUpdatedAt());
        return List.copyOf(corrected);
    }

    private BigDecimal verifiedPoint(CanonicalIndex row, LocalDate day, Instant original, Instant now) {
        if (row == null || !"0000".equals(row.indexCode()) || !symbol.equals(row.providerSymbol())
                || !"TWSE".equals(row.exchange()) || !"FUBON_INDICES".equals(row.source())
                || !day.equals(row.tradingDate())) return null;
        Instant time = row.providerUpdatedAt();
        if (time == null || time.getNano() % 1_000 != 0 || !time.isAfter(original) || time.isAfter(now)
                || !day.equals(time.atZone(MarketClock.TW_ZONE).toLocalDate())) return null;
        BigDecimal point = row.indexPoint();
        if (point == null || point.scale() < 0 || point.scale() > 10 || point.precision() > 30) return null;
        // PostgreSQL NUMERIC(30,10) pads the original Fubon decimal with trailing zeroes.
        if (point.scale() == 10) point = point.stripTrailingZeros();
        return FubonTaiexIndexContract.parsePositiveCanonicalIndex(point.toPlainString());
    }
}
