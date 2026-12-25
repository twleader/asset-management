package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.PriceBarData.HistoricalBar;
import java.time.LocalDate;
import java.util.List;

/** 台、美、英股歷史日線來源。 */
public interface HistoricalPriceSourcePort {
    List<HistoricalBar> fetchTwHistoricalRange(String stockCode, LocalDate start, LocalDate end);
    List<HistoricalBar> fetchUsHistoricalRange(String stockCode, LocalDate start, LocalDate end);
    List<HistoricalBar> fetchUkHistoricalRange(String stockCode, LocalDate start, LocalDate end);
}
