package com.steven.assets.service.port;

import com.steven.assets.model.marketdata.UsPriceBasisReceipt;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Exact-session, cutoff-bounded lookup. Never filter out a later failure to find an older success. */
public interface UsCompletedPriceBasisReadPort {
    Optional<UsPriceBasisReceipt> latest(String symbol, LocalDate completedDate, Instant cutoff);

    List<UsPriceBasisReceipt.Source> sources(String finmindHash, String nasdaqHash, String yahooHash);

    String yahooChart(String receiptHash);

    List<UsPriceBasisReceipt.Dividend> activeDividends(String symbol, LocalDate after, LocalDate through);
}
