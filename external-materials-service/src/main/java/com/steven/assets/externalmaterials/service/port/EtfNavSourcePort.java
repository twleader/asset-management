package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.EtfNavData.EtfNav;
import java.util.Map;

/** 台股 ETF 淨值來源。 */
public interface EtfNavSourcePort {
    Map<String, EtfNav> fetchTwAll();
}
