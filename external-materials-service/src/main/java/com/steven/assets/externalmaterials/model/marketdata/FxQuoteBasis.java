package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.util.Map;

/** 匯率查詢新增三幣所需的來源欄位。美元由原本的原文憑證流程處理。 */
public final class FxQuoteBasis {
    public static final String SPOT = "SPOT";
    public static final String CASH = "CASH";
    public static final Map<String, String> REQUIRED = Map.of("JPY", SPOT, "CNY", SPOT, "KRW", CASH);

    private FxQuoteBasis() {}

    public static boolean validPair(BigDecimal buy, BigDecimal sell) {
        return buy != null && sell != null && buy.signum() > 0 && sell.compareTo(buy) > 0
                && sell.compareTo(BigDecimal.valueOf(1_000_000)) < 0;
    }
}
