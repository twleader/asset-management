package com.steven.assets.externalmaterials.service.port;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** Temporary chart projection, deliberately separate from the latest-price and tick stores. */
public interface TaiexChartStore {
    record Sample(Instant providerTime, BigDecimal close) {}

    record Bar(Instant providerTime, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {
        public Bar(Instant providerTime, BigDecimal first) {
            this(providerTime, first, first, first, first);
        }
    }

    void advance(String symbol, LocalDate day, int slot, Sample sample);
    Map<Integer, Bar> read(String symbol, LocalDate day);
}
