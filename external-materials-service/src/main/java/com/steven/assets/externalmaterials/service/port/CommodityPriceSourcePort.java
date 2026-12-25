package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.CommodityData.CommodityBar;
import com.steven.assets.externalmaterials.model.marketdata.CommodityData.LiveQuote;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 商品即時報價與日線來源。 */
public interface CommodityPriceSourcePort {
    Optional<LiveQuote> fetchLiveQuote(String code);
    List<CommodityBar> fetchRange(String code, LocalDate start, LocalDate end);
}
