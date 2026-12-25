package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.TreasuryCurveData.CurveBatch;
import java.util.List;

/** 美債殖利率曲線來源。 */
public interface TreasuryYieldSourcePort {
    List<CurveBatch> fetchYear(int year);
}
