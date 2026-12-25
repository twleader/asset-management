package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.ExchangeRateData.RateBar;
import com.steven.assets.externalmaterials.model.marketdata.FxRateQuote;
import java.time.LocalDate;
import java.util.List;

/** 歷史匯率來源。 */
public interface ExchangeRateHistorySourcePort {
    List<RateBar> fetchRange(String currency, LocalDate since);
    List<FxRateQuote> fetchQuotedRange(String currency, LocalDate since);
}
