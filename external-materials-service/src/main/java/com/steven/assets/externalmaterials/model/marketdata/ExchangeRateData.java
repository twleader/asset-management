package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 歷史匯率的純資料。 */
public final class ExchangeRateData {
    private ExchangeRateData() {}

    public record RateBar(LocalDate rateDate, BigDecimal buyRate, BigDecimal sellRate, FxSourceEvidence evidence) {
        public RateBar(LocalDate date, BigDecimal buy, BigDecimal sell) {
            this(date, buy, sell, null);
        }
    }
}
