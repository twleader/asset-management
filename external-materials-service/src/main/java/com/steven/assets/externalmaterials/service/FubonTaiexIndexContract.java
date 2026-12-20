package com.steven.assets.externalmaterials.service;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.regex.Pattern;

/** Shared fail-closed wire/domain validation for the normalized TAIEX stream. */
public final class FubonTaiexIndexContract {

    public static final int FRESH_SECONDS = 90;

    /** Provider time only. Receipt, connection and cache lifetimes are not evidence of a new point. */
    public static boolean isFresh(Instant providerTime, Instant now) {
        return providerTime != null && !providerTime.isBefore(now.minusSeconds(FRESH_SECONDS))
                && !providerTime.isAfter(now.plusSeconds(30))
                && providerTime.atZone(MarketClock.TW_ZONE).toLocalDate()
                        .equals(now.atZone(MarketClock.TW_ZONE).toLocalDate());
    }

    private static final Pattern SYMBOL = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");
    private static final Pattern CANONICAL_DECIMAL = Pattern.compile("^(0|[1-9][0-9]*)(?:\\.[0-9]+)?$");

    private FubonTaiexIndexContract() {
    }

    public static boolean validSymbol(String symbol) {
        return symbol != null && SYMBOL.matcher(symbol).matches();
    }

    public static BigDecimal parsePositiveCanonicalIndex(String raw) {
        if (raw == null || !CANONICAL_DECIMAL.matcher(raw).matches()) return null;
        try {
            BigDecimal value = new BigDecimal(raw);
            if (value.signum() <= 0 || value.precision() > 20 || value.scale() < 0 || value.scale() > 10) {
                return null;
            }
            return value;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    public static Instant instantFromMicros(long micros) {
        if (micros <= 0) return null;
        try {
            return Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L),
                    Math.floorMod(micros, 1_000_000L) * 1_000L);
        } catch (DateTimeException invalid) {
            return null;
        }
    }
}
