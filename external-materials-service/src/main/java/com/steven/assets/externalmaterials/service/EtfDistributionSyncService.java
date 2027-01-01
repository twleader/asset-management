package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendEvent;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendFetchResult;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.FetchStatus;
import com.steven.assets.externalmaterials.model.marketdata.DividendNormalization;
import com.steven.assets.externalmaterials.service.port.DividendEvidencePort;
import com.steven.assets.externalmaterials.service.port.EtfDistributionSource;
import com.steven.assets.externalmaterials.service.port.StockUniversePort;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 同步證交所 ETF 分配收益公告，只追加用來補現金發放日的 PARTIAL 證據。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EtfDistributionSyncService {

    private final EtfDistributionSource source;
    private final StockUniversePort universe;
    private final DividendEvidencePort store;
    private final MarketClock clock;
    private final AtomicBoolean inFlight = new AtomicBoolean();

    @EventListener(ApplicationReadyEvent.class)
    public void warmupOnStartup() {
        new Thread(this::sync, "etf-distribution-warmup").start();
    }

    @Scheduled(cron = "0 20 17 * * *", zone = "Asia/Taipei")
    public void scheduled() { sync(); }

    /** 失敗只記 log，等下一次排程，不重試。 */
    void sync() {
        if (!inFlight.compareAndSet(false, true)) {
            log.info("證交所 ETF 分配收益同步進行中，略過本次觸發");
            return;
        }
        try {
            perform();
        } catch (RuntimeException e) {
            log.warn("證交所 ETF 分配收益同步失敗: {}", e.getMessage());
        } finally {
            inFlight.set(false);
        }
    }

    private void perform() {
        Set<String> tw = new LinkedHashSet<>();
        universe.collectAllStockCodes(tw, new LinkedHashSet<>(), new LinkedHashSet<>());
        if (tw.isEmpty()) return;
        int year = clock.instant().atZone(MarketClock.TW_ZONE).getYear();
        LocalDate from = LocalDate.of(year - 1, 1, 1), to = LocalDate.of(year + 1, 12, 31);
        var fetched = source.fetch(from, to);
        Instant capturedAt = clock.instant();
        int saved = 0, failed = 0;
        for (String code : tw) {
            List<DividendEvent> events = fetched.eventsByCode().get(code);
            if (events == null) continue;
            try {
                store.record(code, "台股", new DividendFetchResult(EtfDistributionSource.PROVIDER, events,
                        FetchStatus.PARTIAL, from, to, null, null, List.of(fetched.sourceUrl()),
                        DividendNormalization.VERSION, DividendNormalization.NOMINAL, false), capturedAt);
                saved++;
            } catch (RuntimeException e) {
                failed++;
                log.warn("證交所 ETF 分配收益 {} 保存失敗: {}", code, e.getMessage());
            }
        }
        log.info("證交所 ETF 分配收益同步完成：保存 {} 檔、失敗 {} 檔", saved, failed);
    }
}
