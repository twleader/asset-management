package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.FundMarketData.NavResult;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 信託基金淨值來源。 */
public interface FundNavSourcePort {
    /** 最新一筆淨值；查無為空。 */
    Optional<NavResult> fetchLatest(String site, String fcOrg, String fcFund, String fcClass);

    /** 區間淨值，由新到舊。 */
    Optional<List<NavResult>> fetchRange(String site, String fcOrg, String fcFund,
                                         String fcClass, LocalDate from, LocalDate to);
}
