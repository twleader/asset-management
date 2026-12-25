package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;

/** ETF 淨值與折溢價的純資料。 */
public final class EtfNavData {
    private EtfNavData() {}

    /**
     * 單一 ETF 的淨值與折溢價。{@code premiumDiscountPct} 為百分比數值（例 1.2 表示溢價 1.2%）。
     *
     * @param navAsOf 淨值資料時點（台股取 {@code i}+{@code j}；美股取該筆報價日）
     */
    public record EtfNav(String stockCode, String market, BigDecimal nav,
                         BigDecimal premiumDiscountPct, String navAsOf, String source) {}
}
