package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.TreasuryCurveData.CurveBatch;
import com.steven.assets.externalmaterials.service.port.TreasuryYieldSourcePort;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 美債殖利率曲線查詢；來源選擇與備援由來源端處理。 */
@Service
@RequiredArgsConstructor
public class TreasuryYieldService {
    private final TreasuryYieldSourcePort source;

    public List<CurveBatch> fetchYear(int year) {
        return source.fetchYear(year);
    }
}
