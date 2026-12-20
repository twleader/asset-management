package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort;
import com.steven.assets.externalmaterials.service.port.IndexChartSourcePort.IndexIntradayPoint;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore;
import com.steven.assets.externalmaterials.service.port.TaiexStreamStatus;
import java.time.Instant;
import java.time.LocalDate;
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
    private final String symbol;

    public IndexIntradayChartService(IndexChartSourcePort fallback, TaiexChartStore charts,
                                     MarketClock clock, MarketCalendar calendar, TaiexStreamStatus stream,
                                     @Value("${fubon.taiex-index-stream.symbol:}") String symbol) {
        this.fallback = fallback;
        this.charts = charts;
        this.clock = clock;
        this.calendar = calendar;
        this.stream = stream;
        this.symbol = symbol.trim();
    }

    public List<IndexIntradayPoint> read(String market) {
        if ("TWSE".equals(market) && stream.isRunning() && FubonTaiexIndexContract.validSymbol(symbol)) {
            try {
                Instant now = clock.instant();
                LocalDate day = now.atZone(MarketClock.TW_ZONE).toLocalDate();
                if (calendar.isTwTradingDayKnown(day).orElse(false)) {
                    var points = TaiexChartSeries.render(now, charts.read(symbol, day));
                    if (!points.isEmpty()) return points;
                }
            } catch (RuntimeException failure) {
                log.warn("富邦分時圖讀取失敗，改用 Yahoo：{}", failure.getClass().getSimpleName());
            }
        }
        return fallback.fetchIndexIntraday(market);
    }
}
