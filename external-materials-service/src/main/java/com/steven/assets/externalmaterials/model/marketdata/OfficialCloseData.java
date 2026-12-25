package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 台股官方全市場日收盤的純資料。 */
public final class OfficialCloseData {
    private OfficialCloseData() {}

    public record OfficialClose(
            String code,
            String name,
            LocalDate tradingDate,
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal close,
            Long volume,
            String source
    ) {}

    public record OfficialCloseBatch(
            Map<String, OfficialClose> rows,
            List<String> sourceFailures
    ) {
        public OfficialCloseBatch {
            rows = Collections.unmodifiableMap(new LinkedHashMap<>(rows));
            sourceFailures = List.copyOf(sourceFailures);
        }
    }
}
