package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.PriceData.TwSessionReference;
import java.time.LocalDate;
import java.util.Optional;

/** 台股當日參考價來源。 */
public interface TwSessionReferenceSourcePort {
    Optional<TwSessionReference> fetchTwSessionReference(String stockCode, LocalDate expectedDate);
}
