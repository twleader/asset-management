package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.IndexDayData.DailyOhlc;
import com.steven.assets.externalmaterials.model.marketdata.IndexDayData.TwseReturnIndexPoint;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 總體經濟與指數日線來源。 */
public interface MacroDataSourcePort extends TwseIndexSourcePort {
    Map<Integer, BigDecimal> fetchImf(String indicator, String countryCode, int scale) throws Exception;
    Map<String, Map<Integer, BigDecimal>> fetchDgbasNationalIncome();
    List<DailyOhlc> fetchUsIndexDaily(String indexCode);
    TwseReturnIndexPoint fetchTwseReturnIndexDaily(LocalDate date);
}
