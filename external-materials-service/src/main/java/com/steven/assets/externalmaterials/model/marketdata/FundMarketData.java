package com.steven.assets.externalmaterials.model.marketdata;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Immutable fund contracts shared by core and IO adapters. */
public final class FundMarketData {
    private FundMarketData() {}

    public record NavResult(LocalDate navDate, BigDecimal nav, String currency) {}

    public record DividendRow(LocalDate baseDate, BigDecimal amount, String currency, String frequency) {}
}
