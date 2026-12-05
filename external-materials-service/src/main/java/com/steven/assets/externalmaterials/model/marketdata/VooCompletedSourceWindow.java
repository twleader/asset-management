package com.steven.assets.externalmaterials.model.marketdata;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Exact requests and credential-free provenance for a complete VOO evidence window. */
public record VooCompletedSourceWindow(LocalDate first, LocalDate target) {
    public static final int SESSION_COUNT = 320;
    private static final ZoneId NY = ZoneId.of("America/New_York");

    public Map<String, String> urls() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("yahoo", "https://query2.finance.yahoo.com/v8/finance/chart/VOO?period1="
                + first.atStartOfDay(NY).toEpochSecond() + "&period2=" + target.plusDays(1).atStartOfDay(NY).toEpochSecond()
                + "&interval=1d&events=div%2Csplits");
        sources.put("nasdaq", "https://api.nasdaq.com/api/quote/VOO/historical?assetclass=etf&fromdate="
                + first + "&todate=" + target + "&limit=" + SESSION_COUNT);
        sources.put("finmind", "https://api.finmindtrade.com/api/v4/data?dataset=USStockPrice&data_id=VOO&start_date="
                + target + "&end_date=" + target);
        String vanguard = "https://advisors.vanguard.com/investments/products/api/funds/0968";
        sources.put("vanguardIdentity", vanguard);
        sources.put("vanguardProfile", vanguard + "/profile");
        sources.put("vanguardDistributions", vanguard + "/pricing/distributions?hasDistributionYield=false");
        return Collections.unmodifiableMap(sources);
    }
}
