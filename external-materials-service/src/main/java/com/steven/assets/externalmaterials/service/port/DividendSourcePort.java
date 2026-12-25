package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendFetchResult;
import java.time.Instant;
import java.util.List;

/** 股利事件來源與配額恢復時點。 */
public interface DividendSourcePort {
    List<DividendFetchResult> fetchObservations(String code, String market, int years);
    boolean quotaRetryReady();
    Instant nextQuotaRetryAt();
}
