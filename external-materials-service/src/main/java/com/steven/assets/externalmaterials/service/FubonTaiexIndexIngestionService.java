package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.PriceData.PriceResult;
import com.steven.assets.externalmaterials.model.marketdata.PriceProjectionData;
import com.steven.assets.externalmaterials.model.marketdata.StockMarketData;
import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData;
import com.steven.assets.externalmaterials.service.port.PriceProjectionPort;
import com.steven.assets.externalmaterials.service.port.StockMarketRepository;
import com.steven.assets.externalmaterials.service.port.TaiexCanonicalRepository;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** DB-first consumer for one normalized Fubon TAIEX event. */
@Slf4j
@Service
public class FubonTaiexIndexIngestionService {

    private static final String TAIEX_CODE = "0000";
    private static final String TW_MARKET = "台股";
    private static final String EXCHANGE = "TWSE";
    private static final String TYPE = "INDEX";
    private static final String SOURCE = "FUBON_INDICES";

    private final TaiexCanonicalRepository store;
    private final PriceProjectionPort writer;
    private final StockMarketRepository source;
    private final TaiexChartStore charts;
    private final Clock clock;
    private final String configuredSymbol;
    /** Guarded by this. I/O always runs outside the lock. */
    private record Projection(Instant watermark, long generation, boolean needsRepair) {}
    private Projection latest;

    @Autowired
    public FubonTaiexIndexIngestionService(
            TaiexCanonicalRepository store,
            PriceProjectionPort writer,
            StockMarketRepository source,
            TaiexChartStore charts,
            @Value("${fubon.taiex-index-stream.symbol:}") String configuredSymbol) {
        this(store, writer, source, charts, Clock.systemUTC(), configuredSymbol);
    }

    FubonTaiexIndexIngestionService(
            TaiexCanonicalRepository store,
            PriceProjectionPort writer,
            StockMarketRepository source,
            TaiexChartStore charts,
            Clock clock,
            String configuredSymbol) {
        this.store = store;
        this.writer = writer;
        this.source = source;
        this.charts = charts;
        this.clock = clock;
        this.configuredSymbol = configuredSymbol == null ? "" : configuredSymbol.trim();
    }

    public enum IngestionOutcome {
        REJECTED,
        DB_FAILED,
        DB_APPLIED,
        DB_STALE_OR_EQUAL,
        CANONICAL_CACHE_REPAIR
    }

    /**
     * Persists first.  A raw stale/equal frame is never cached; only an exact-time reread of the
     * committed canonical row can repair a prior Redis failure.
     */
    public IngestionOutcome ingest(FubonTaiexIndexEvent event) {
        TaiexCanonicalData.Candidate candidate = validate(event);
        if (candidate == null) return IngestionOutcome.REJECTED;

        TaiexCanonicalData.PersistResult persisted = store.persist(candidate);
        if (persisted.status() == TaiexCanonicalData.PersistStatus.FAILED
                || persisted.canonical() == null) return IngestionOutcome.DB_FAILED;

        if (persisted.status() == TaiexCanonicalData.PersistStatus.APPLIED) {
            projectLatest(persisted.canonical(), false);
            projectChart(persisted.canonical());
            return IngestionOutcome.DB_APPLIED;
        }
        if (persisted.canonical().providerUpdatedAt().equals(candidate.providerUpdatedAt())
                && projectLatest(persisted.canonical(), true)) {
            return IngestionOutcome.CANONICAL_CACHE_REPAIR;
        }
        return IngestionOutcome.DB_STALE_OR_EQUAL;
    }

    private TaiexCanonicalData.Candidate validate(FubonTaiexIndexEvent event) {
        if (event == null || !FubonTaiexIndexContract.validSymbol(configuredSymbol)
                || !configuredSymbol.equals(event.symbol()) || !EXCHANGE.equals(event.exchange())
                || !TYPE.equals(event.type())) return null;
        BigDecimal point = FubonTaiexIndexContract.parsePositiveCanonicalIndex(event.index());
        Instant providerInstant = FubonTaiexIndexContract.instantFromMicros(event.timeMicros());
        if (point == null || providerInstant == null) return null;

        Instant now = clock.instant();
        LocalDate tradingDate = providerInstant.atZone(MarketClock.TW_ZONE).toLocalDate();
        if (!tradingDate.equals(LocalDate.now(clock.withZone(MarketClock.TW_ZONE)))
                || providerInstant.isAfter(now.plusSeconds(30))) return null;
        return new TaiexCanonicalData.Candidate(event.symbol(), tradingDate, providerInstant, point);
    }

    // Both projections consume the committed row. A failure of either cannot undo that commit
    // or prevent the other projection from running. Only latest-price repair permits equal replay.
    private void projectChart(TaiexCanonicalData.CanonicalIndex canonical) {
        int slot = TaiexChartSeries.slot(canonical.tradingDate(), canonical.providerUpdatedAt());
        if (slot < 0) return;
        try {
            charts.advance(canonical.providerSymbol(), canonical.tradingDate(), slot,
                    new TaiexChartStore.Sample(canonical.providerUpdatedAt(), canonical.indexPoint()));
        } catch (RuntimeException failure) {
            log.warn("富邦分時圖投影失敗：{}", failure.getClass().getSimpleName());
        }
    }

    private synchronized Projection beginProjection(Instant time, boolean repair) {
        if (repair) {
            if (latest == null || !latest.needsRepair() || !latest.watermark().equals(time)) return null;
        } else if (latest != null && !time.isAfter(latest.watermark())) {
            return null;
        }
        latest = new Projection(time, latest == null ? 1 : latest.generation() + 1, false);
        return latest;
    }

    private boolean projectLatest(TaiexCanonicalData.CanonicalIndex canonical, boolean repair) {
        Projection attempt = beginProjection(canonical.providerUpdatedAt(), repair);
        if (attempt == null) return false;
        PriceProjectionData.CacheWriteOutcome outcome;
        try {
            outcome = projectCanonical(canonical);
        } catch (RuntimeException failure) {
            log.warn("富邦大盤即時點位投影失敗：{}", failure.getClass().getSimpleName());
            outcome = PriceProjectionData.CacheWriteOutcome.FAILED;
        }
        synchronized (this) {
            if (latest == attempt && outcome == PriceProjectionData.CacheWriteOutcome.FAILED) {
                latest = new Projection(attempt.watermark(), attempt.generation(), true);
            }
        }
        return true;
    }

    private PriceProjectionData.CacheWriteOutcome projectCanonical(TaiexCanonicalData.CanonicalIndex canonical) {
        BigDecimal previousClose = previousCloseBefore(canonical.tradingDate());
        PriceResult result = new PriceResult(
                TAIEX_CODE, TW_MARKET, canonical.indexPoint(), null, null, SOURCE, "台股大盤",
                null, null, null, previousClose, null, null, null,
                canonical.tradingDate(), canonical.providerUpdatedAt());
        return writer.writeTaiwanIndexLive(result);
    }

    private BigDecimal previousCloseBefore(LocalDate tradingDate) {
        List<StockMarketData.ClosePoint> rows = source.loadRecentTaiexCloses(2);
        for (int index = rows.size() - 1; index >= 0; index--) {
            StockMarketData.ClosePoint row = rows.get(index);
            if (row != null && row.date() != null && row.date().isBefore(tradingDate)) return row.close();
        }
        return null;
    }
}
