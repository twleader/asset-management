package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** Immutable market contract shared by core and IO adapters. */
public final class IndexDayData {
    private IndexDayData() {}

    /**
     * 大盤/指數每日 OHLC ＋成交量（從 MI_5MINS_HIST 月報拆出 OHLC，FMTQIK 月報拆出成交量）。
     * volume=成交股數(股)；value=成交金額(元)，僅 TWSE 有 turnover；TPEX 與其餘 code-keyed 指數的 value 恆 null。
     */
    public record DailyOhlc(LocalDate tradingDate,
                             BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
                             Long volume, BigDecimal value) {}

    /**
     * 指數當日 5 分 K 摘要（Task 263）：date 為該批點位所屬的交易所當地日期，呼叫端據此守門。
     * 四個數值欄各自獨立判 null（某陣列整日皆 null 時該欄為 null，不影響其餘欄位）。
     */
    public record DayQuote(java.time.LocalDate date, BigDecimal open, BigDecimal high,
                           BigDecimal low, BigDecimal latestClose,
                           java.time.Instant freshnessInstant) {
        /** Source-compatible fixture constructor; production always supplies the final 5m timestamp. */
        public DayQuote(java.time.LocalDate date, BigDecimal open, BigDecimal high,
                        BigDecimal low, BigDecimal latestClose) {
            this(date, open, high, low, latestClose,
                    date == null ? null : date.atStartOfDay(java.time.ZoneId.of("Asia/Taipei")).toInstant());
        }
    }

    /** TWSE 發行量加權股價報酬指數（含息）單日收盤點：tradingDate 為 ISO 日期字串。 */
    public record TwseReturnIndexPoint(String tradingDate, BigDecimal close) {}
}
