package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.FxSpotQuote;
import java.math.BigDecimal;
import java.util.Optional;

/** 美元兌台幣市場報價來源。 */
public interface UsdTwdMarketQuoteSourcePort {
    /** 只有中間價，沒有買賣價。 */
    Optional<BigDecimal> fetchUsdTwdMid();

    Optional<FxSpotQuote> fetchUsdTwdQuote();
}
