package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.OfficialCloseData.OfficialCloseBatch;
import java.time.LocalDate;

/** 台股官方全市場日收盤來源。 */
public interface TwOfficialCloseSourcePort {
    OfficialCloseBatch fetch(LocalDate targetDate);
}
