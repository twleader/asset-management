package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 證交所公開資訊與三大法人的純資料。 */
public final class TwsePublicInfoData {
    private TwsePublicInfoData() {}

    public static final String INSTITUTIONAL_PROVIDER = "TWSE_BFI82U";

    public static final String INSTITUTIONAL_AVAILABLE = "AVAILABLE";

    public static final String INSTITUTIONAL_UNAVAILABLE = "UNAVAILABLE";

    public static final String INSTITUTIONAL_AVAILABILITY_BASIS =
            "OBSERVED_AT_NO_PUBLISHED_TIMESTAMP";

    /**
     * BFI82U 的 typed numeric 結果。這份 record 是法人數值落庫的唯一來源；新聞標題只是
     * 同一份結果的顯示 projection，永遠不得再反向解析成數值。
     */
    public record InstitutionalObservation(
            LocalDate tradingDate,
            BigDecimal foreignNet,
            BigDecimal trustNet,
            BigDecimal dealerNet,
            BigDecimal totalNet,
            String provider,
            String sourceUrl,
            Instant observedAt,
            Instant sourceAvailableAt,
            String availabilityBasis,
            String status,
            String errorReason,
            String detail) {

        public boolean available() {
            return INSTITUTIONAL_AVAILABLE.equals(status)
                    && tradingDate != null
                    && foreignNet != null
                    && trustNet != null
                    && dealerNet != null
                    && totalNet != null;
        }
    }

    /** One TWSE request bundle so callers can persist typed evidence without re-fetching or parsing news. */
    public record FetchResult(
            List<NewsRow> newsRows,
            InstitutionalObservation institutionalObservation) {
        public FetchResult {
            newsRows = newsRows == null ? List.of() : List.copyOf(newsRows);
        }
    }
}
