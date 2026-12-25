package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.PriceBarData.HistoricalBar;
import com.steven.assets.externalmaterials.model.marketdata.PriceData.PriceResult;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 收盤補齊所需的單日收盤來源。 */
public interface ClosingPriceSourcePort {
    Optional<PriceResult> getTwClosingPriceFromFinMind(String stockCode, LocalDate expectedDate);
    Optional<PriceResult> getUsClosingPriceFromFinMind(String stockCode, LocalDate startDate);
    List<HistoricalBar> fetchUkHistoricalRange(String stockCode, LocalDate start, LocalDate end);
}
