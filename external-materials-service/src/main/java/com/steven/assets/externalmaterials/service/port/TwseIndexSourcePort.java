package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.IndexDayData.DailyOhlc;

import java.util.List;

/** TWSE 加權指數每日 OHLC 與成交量月報來源。 */
public interface TwseIndexSourcePort {
    List<DailyOhlc> fetchTwseMonthlyDaily(int year, int month);
}
