package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.StockFundamentalData.Bundle;
import java.time.Instant;

/** 個股估值、財報與月營收來源。 */
public interface StockFundamentalSourcePort {
    Bundle fetchOfficial();
    Bundle fetchYahoo(String code, String market, Instant observedAt);
    Bundle fetchSecEdgarFacts(String stockCode);
    Bundle fetchWantGoo(String code, Instant observedAt);
    Bundle fetchFinMind(String code, Instant observedAt);
}
