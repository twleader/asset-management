package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.PriceBarData.HistoricalBar;
import com.steven.assets.externalmaterials.model.marketdata.PriceBarData.KrIntradayQuote;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 韓股日線與盤中報價來源。 */
public interface KrPriceSourcePort {
    List<HistoricalBar> fetchKrHistoricalRange(String stockCode, LocalDate start, LocalDate end);
    Optional<KrIntradayQuote> fetchKrIntradayQuote(String yahooSymbol);
}
