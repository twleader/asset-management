package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.FundMarketData.DividendRow;

import java.util.List;

/** 信託基金配息來源。 */
public interface FundDividendSourcePort {
    /** 近 N 個月配息，由新到舊；失敗為空清單。 */
    List<DividendRow> fetchRecent(String site, String fcOrg, String fcFund, String fcClass, int monthsBack);

    /** [今日 - monthsBackFrom, 今日 - monthsBackTo] 區間的配息。 */
    List<DividendRow> fetchRange(String site, String fcOrg, String fcFund,
                                 String fcClass, int monthsBackFrom, int monthsBackTo);
}
