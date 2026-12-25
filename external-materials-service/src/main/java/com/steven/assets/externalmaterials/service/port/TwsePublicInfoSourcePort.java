package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.TwsePublicInfoData.FetchResult;

/** 證交所公開資訊來源。 */
public interface TwsePublicInfoSourcePort {
    FetchResult fetchAllTyped();
}
