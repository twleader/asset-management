package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.PriceBarData.IntradayBar;
import com.steven.assets.externalmaterials.model.marketdata.PriceBarData.TickBar;
import java.time.LocalDate;
import java.util.List;

/** 盤中五分鐘線來源。 */
public interface IntradayBarSourcePort {
    List<IntradayBar> fetchIntraday5m(String stockCode, String market, int daysBack);
    List<TickBar> fetchTwKBar5m(String stockCode, LocalDate date);
}
