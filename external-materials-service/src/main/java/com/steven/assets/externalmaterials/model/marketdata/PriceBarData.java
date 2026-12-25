package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 歷史、盤中與韓股報價的純資料。 */
public final class PriceBarData {
    private PriceBarData() {}

    public record HistoricalBar(
            LocalDate tradingDate,
            BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
            Long volume,
            String resolvedCode  // FinMind 部分 ETF 需後綴 (00642U/L/R/B)，回傳實際抓到的 code 供 log
    ) {}

    /** 盤中 5 分鐘 K 線：Yahoo Finance chart API range=Nd / interval=5m，用於警示觸發補抓精確時點。 */
    public record IntradayBar(
            String time,        // ISO LocalDateTime（exchangeTimezone 當地時區）
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal close
    ) {}

    /**
     * FinMind TaiwanStockKBar 5 分鐘 K 線：盤後抓當日完整資料覆寫 Redis tick LIST 用。
     * 回傳 (time, close)；time 為 ISO LocalDateTime（"YYYY-MM-DDTHH:mm:ss"，UTC+8 wall clock）。
     * 用 close 而非 OHLC 是因為「當日」分時走勢 series 只畫一條 price 線。
     */
    public record TickBar(String time, BigDecimal price) {}

    /**
     * 韓股盤中報價（Task 193）：現價＋當日開盤價＋對前一交易日收盤漲跌%（單位為百分點），
     * 另附資料所屬 KST 交易日供呼叫端做交易日閘門。缺料欄位為 null（逐項 graceful）。
     */
    public record KrIntradayQuote(
            String symbol,
            String name,
            BigDecimal price,
            BigDecimal open,
            BigDecimal prevClose,
            BigDecimal changePct,
            LocalDate sessionDate
    ) {}
}
