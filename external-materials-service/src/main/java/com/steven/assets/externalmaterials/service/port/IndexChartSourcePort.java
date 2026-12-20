package com.steven.assets.externalmaterials.service.port;

import java.math.BigDecimal;
import java.util.List;

/** Complete intraday series from the existing market-specific sources. */
public interface IndexChartSourcePort {
    /** Exchange-local ISO timestamp and the latest close within its five-minute slot. */
    record IndexIntradayPoint(String time, BigDecimal close) {}

    List<IndexIntradayPoint> fetchIndexIntraday(String market);
}
