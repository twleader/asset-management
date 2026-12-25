package com.steven.assets.common.finance;

import java.math.BigDecimal;

/** 會計年度累計值轉單季值。 */
public final class StandaloneQuarter {

    private StandaloneQuarter() {}

    /**
     * 第 1 季直接回傳累計值並忽略前季。第 2–4 季回傳累計減前季累計，不四捨五入。
     *
     * @return 累計值為 null、季別不在 1–4，或第 2–4 季缺前季累計時回傳 null
     */
    public static BigDecimal value(int quarter, BigDecimal cumulative, BigDecimal previousCumulative) {
        if (cumulative == null) return null;
        if (quarter == 1) return cumulative;
        if (quarter < 1 || quarter > 4 || previousCumulative == null) return null;
        return cumulative.subtract(previousCumulative);
    }
}
