package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 美債殖利率曲線的純資料。 */
public final class TreasuryCurveData {
    private TreasuryCurveData() {}

    /** 完整 curve batch；tenors 與其內 record 均 immutable。 */
    public record CurveBatch(LocalDate curveDate, String provider, String sourceUrl,
                             Instant availableAt, String availabilityBasis, Instant fetchedAt,
                             boolean complete, String contentHash, List<TenorQuote> tenors) {
        public CurveBatch {
            tenors = tenors == null ? List.of() : List.copyOf(tenors);
        }
    }

    public record TenorQuote(String tenor, BigDecimal yieldPercent, String sourceUrl) {}
}
