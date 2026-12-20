package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.IndexDayData.DayQuote;
import com.steven.assets.externalmaterials.model.marketdata.PriceData.PriceResult;
import com.steven.assets.externalmaterials.model.marketdata.StockMarketData;
import com.steven.assets.externalmaterials.model.marketdata.TaiexCanonicalData;
import com.steven.assets.externalmaterials.service.port.IndexIntradaySourcePort;
import com.steven.assets.externalmaterials.service.port.PriceProjectionPort;
import com.steven.assets.externalmaterials.service.port.StockMarketRepository;
import com.steven.assets.externalmaterials.service.port.TaiexCanonicalRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 台股大盤（0000）盤中即時點位 → Redis（Task 228，Requirement 43 修訂 V6）。
 *
 * 推翻 Task 217「零外部行情抓取」的決定：改為比照個股既有機制，把大盤盤中點位寫進
 * price:台股:0000（與個股 price:{market}:{code} 同一 schema），供 TradingRadarService／
 * TechnicalIndicatorService 透過既有 PriceQueryService.getLive 讀取。twse_index_daily_history
 * 的既有盤後批次（TwseIndexPoller）完全不受影響，仍是完成日 K 的唯一權威來源；本類別只餵
 * Redis 的盤中即時層。
 *
 * Task 684：兩分鐘輪詢優先回投新鮮的富邦資料。無值或停更時，Yahoo 五分鐘備援
 * 只用當天的較新來源時間更新 Redis，不觸動日線或分時圖表專用快取。
 */
@Slf4j
@Service
public class TaiexIndexPoller {

    private static final String TAIEX_CODE = "0000";
    private static final String TW_MARKET = "台股";

    private final IndexIntradaySourcePort macroClient;
    private final PriceProjectionPort writer;
    private final StockMarketRepository source;
    private final MarketClock clock;
    private final TaiexCanonicalRepository fubonIndexStore;

    @Autowired
    public TaiexIndexPoller(
            IndexIntradaySourcePort macroClient,
            PriceProjectionPort writer,
            StockMarketRepository source,
            MarketClock clock,
            TaiexCanonicalRepository fubonIndexStore) {
        this.macroClient = macroClient;
        this.writer = writer;
        this.source = source;
        this.clock = clock;
        this.fubonIndexStore = fubonIndexStore;
    }

    /** Compatibility constructor for existing package-level unit tests. */
    TaiexIndexPoller(
            IndexIntradaySourcePort macroClient,
            PriceProjectionPort writer,
            StockMarketRepository source,
            MarketClock clock) {
        this(macroClient, writer, source, clock, null);
    }

    /** 盤中輪詢：週一～五 09:00–13:30 Asia/Taipei，每 2 分鐘；這是獨立大盤 cadence，交易雷達台股個股為每 10 秒。 */
    @Scheduled(cron = "0 0/2 9-13 * * MON-FRI", zone = "Asia/Taipei")
    public void scheduledTaiexIntradayUpdate() {
        if (!clock.isTwMarketOpenKnown().orElse(false)) return;
        try {
            updateOnce();
        } catch (Exception e) {
            log.warn("大盤盤中點位更新失敗: {}", e.getMessage());
        }
    }

    /** package-private：供測試直接呼叫，略過 cron/isTwMarketOpen 判斷。 */
    void updateOnce() {
        Instant now = clock.instant();
        LocalDate today = now.atZone(MarketClock.TW_ZONE).toLocalDate();
        Instant fubonTime = null;
        if (fubonIndexStore != null) {
            TaiexCanonicalData.FindResult current = fubonIndexStore.findForTradingDate(today);
            if (current.status() == TaiexCanonicalData.ReadStatus.FOUND && current.canonical() != null) {
                fubonTime = current.canonical().providerUpdatedAt();
                if (today.equals(current.canonical().tradingDate())
                        && FubonTaiexIndexContract.isFresh(fubonTime, now)) {
                    writer.writeTaiwanIndexLive(fubonPriceResult(current.canonical()));
                    return;
                }
            }
        }
        DayQuote quote = macroClient.fetchIndexIntradayDay("TWSE");

        // 日期守門（Task 263）：來源回傳橫跨最近五個交易日，「最新交易日」不等於「今日」——
        // Yahoo 尚未產生今日第一根 5 分格時它就是昨日，而 cron 第一輪落在 09:00:00 整、今日
        // 09:00 那格要到 09:05 才收，故每個交易日開盤都會撞到一次。原本只判「非 null」，
        // 於是把昨日點位當今日 tick 寫入，並經 IntradayHighLowTracker 污染當日最低（該聚合
        // 只取 min，錯值不會被後續正確值修正，會持續整個交易日）。
        //
        // 查無有效點位／非今日：本輪不寫，保留 Redis 上一輪真實值（比照個股 TWSE z='-' 的既有
        // 慣例，不得以昨收或空值覆寫；見 PricePoller.updatePrices 對 Optional.empty() 的處理）。
        if (quote == null || quote.latestClose() == null || quote.freshnessInstant() == null) return;
        Instant receivedAt = clock.instant();
        if (!today.equals(quote.date())
                || !today.equals(quote.freshnessInstant().atZone(MarketClock.TW_ZONE).toLocalDate())
                || !today.equals(receivedAt.atZone(MarketClock.TW_ZONE).toLocalDate())
                || quote.freshnessInstant().isAfter(receivedAt.plusSeconds(30))
                || (fubonTime != null && !quote.freshnessInstant().isAfter(fubonTime))) return;

        // 今日收盤若已落地，昨收仍須嚴格早於點位日期。
        BigDecimal previousClose = previousCloseBefore(quote.date());

        PriceResult result = new PriceResult(
                TAIEX_CODE, TW_MARKET, quote.latestClose(),
                null, null,                 // change / changePct：由 PriceProjectionPort 依 previousClose 自算
                "TWSE指數(5m)",
                "台股大盤",
                null, null,                 // buyPrice / sellPrice：指數無此概念
                quote.open(),               // 當日第一格開盤（Task 263：原本留 null，觀察清單「開盤」欄因此恆為空白）
                previousClose,
                quote.high(), quote.low(),  // 來源當日全部 5 分格的最高／最低
                null,                       // volume：指數無成交量概念
                quote.date(), quote.freshnessInstant());

        // 與富邦共用嚴格遞增檢查，避免外呼期間已進來的較新點位被覆蓋。
        writer.writeTaiwanIndexLive(result);
    }

    private PriceResult fubonPriceResult(TaiexCanonicalData.CanonicalIndex canonical) {
        return new PriceResult(
                TAIEX_CODE, TW_MARKET, canonical.indexPoint(), null, null, "FUBON_INDICES", "台股大盤",
                null, null, null, previousCloseBefore(canonical.tradingDate()), null, null, null,
                canonical.tradingDate(), canonical.providerUpdatedAt());
    }

    private BigDecimal previousCloseBefore(LocalDate tradingDate) {
        List<StockMarketData.ClosePoint> rows = source.loadRecentTaiexCloses(2);
        for (int index = rows.size() - 1; index >= 0; index--) {
            StockMarketData.ClosePoint row = rows.get(index);
            if (row.date().isBefore(tradingDate)) return row.close();
        }
        return null;
    }
}
