package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendFetchResult;
import java.time.LocalDate;

/** One independent, dated calendar response per background round. Lookup never performs I/O. */
public interface UsDividendDaySource {
    String PROVIDER = "NASDAQ_DIVIDEND_CALENDAR";

    Day fetchSessionDay(LocalDate date);

    interface Day {
        DividendFetchResult forSymbol(String symbol);
    }
}
