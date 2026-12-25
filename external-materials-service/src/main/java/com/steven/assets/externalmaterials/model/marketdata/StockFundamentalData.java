package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 個股估值、財報與月營收的純資料。 */
public final class StockFundamentalData {
    private StockFundamentalData() {}

    public static final String EXCHANGE = "EXCHANGE";

    public static final String YAHOO = "YAHOO";

    public static final String WANTGOO = "WANTGOO";

    public static final String FINMIND = "FINMIND";

    public static final String SEC_EDGAR = "SEC_EDGAR";

    /**
     * 由已入庫 SEC 官方季報「推導」出的美股歷史估值（Requirement 74 / Task 334），**不是任何來源
     * 觀測到的公告值**。本 client 不產生這個 provider 的列（沒有對應的外部端點）；常數放在這裡是
     * 因為其餘 provider 標籤都在這裡，且 {@code stock_valuation_daily.provider} 是 varchar(20)，
     * 11 字元在長度上限內。產生者為 {@code UsValuationDerivationService}。
     */
    public static final String SEC_DERIVED = "SEC_DERIVED";

    public record Valuation(
            String stockCode,
            String market,
            LocalDate tradingDate,
            BigDecimal peRatio,
            BigDecimal pbRatio,
            BigDecimal dividendYieldPct,
            Boolean peLossFlag,
            String provider,
            List<String> sourceUrls,
            Instant sourceAvailableAt,
            String availabilityBasis) {}

    /** EPS／母公司淨利採同年度累計口徑；權益為期末值。美股（{@code market="美股"}）數值單位為原始 USD，不做千元換算。 */
    public record Financial(
            String stockCode,
            String market,
            int fiscalYear,
            int fiscalQuarter,
            BigDecimal cumulativeEps,
            Long cumulativeNetIncomeParent,
            Long equityParent,
            String provider,
            List<String> sourceUrls,
            Instant sourceAvailableAt,
            String availabilityBasis) {}

    public record Revenue(
            String stockCode,
            String market,
            int revenueYear,
            int revenueMonth,
            String industryName,
            Long revenue,
            Long priorYearRevenue,
            BigDecimal revenueYoyPct,
            String provider,
            List<String> sourceUrls,
            Instant sourceAvailableAt,
            String availabilityBasis) {}

    /**
     * 一個 provider 呼叫的資料與 HTTP 健康度。成功空陣列是 successful attempt；例外／非 2xx 才列 failure。
     * 三參數建構子保留給純資料過濾與測試，不會虛構來源成功。
     */
    public record Bundle(
            List<Valuation> valuations,
            List<Financial> financials,
            List<Revenue> revenues,
            int attempts,
            int successes,
            List<String> failures) {
        public static final Bundle EMPTY = new Bundle(List.of(), List.of(), List.of(), 0, 0, List.of());

        public Bundle(List<Valuation> valuations, List<Financial> financials, List<Revenue> revenues) {
            this(valuations, financials, revenues, 0, 0, List.of());
        }
    }
}
