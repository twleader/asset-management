package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** 商品標的對照與報價的純資料。 */
public final class CommodityData {
    private CommodityData() {}

    /** commodity_code → Yahoo symbol。新增標的只改這裡。 */
    public static final Map<String, String> SYMBOLS = Map.of(
            "WTI", "CL=F",
            "BRENT", "BZ=F",
            "GOLD", "GC=F");

    /** 單日收盤價與實際抓取 provenance。 */
    public record CommodityBar(
            LocalDate priceDate,
            BigDecimal closePrice,
            String provider,
            String sourceUrl,
            Instant sourceAvailableAt,
            Instant fetchedAt) {

        /** Compatibility constructor for isolated tests/callers that intentionally lack provenance. */
        public CommodityBar(LocalDate priceDate, BigDecimal closePrice) {
            this(priceDate, closePrice, null, null, null, null);
        }
    }

    /**
     * 輕量即時報價（Requirement 77）：{@code range=1d&interval=1d} 的 {@code meta} 區塊。
     * {@code quoteTime} 一律取來源自帶的 {@code meta.regularMarketTime}，不得由呼叫端另行填入
     * 抓取當下的時刻——這是「盤中最後成交價 vs 交易所結算價」語意成立的前提（見 Task 337 背景段）。
     */
    public record LiveQuote(
            String commodityCode,
            BigDecimal price,
            BigDecimal sourcePreviousClose,
            BigDecimal dayHigh,
            BigDecimal dayLow,
            LocalDate sessionDate,
            Instant quoteTime,
            String provider,
            String sourceUrl) {
    }
}
