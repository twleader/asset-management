package com.steven.assets.util;

import com.fasterxml.jackson.databind.util.StdConverter;

import java.time.Instant;
import java.time.LocalDateTime;

/** 時刻欄位的 JSON 輸出維持不含時區的台北時間；null 不經過轉換，照常輸出 null。 */
public final class TaipeiTimestampConverter extends StdConverter<Instant, LocalDateTime> {
    @Override
    public LocalDateTime convert(Instant value) {
        return MarketZones.toTaipei(value);
    }
}
