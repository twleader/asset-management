package com.steven.assets.service.srpp.us;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;

/** NYSE cash session times for 2026–2028. Trading-day eligibility is checked by the caller. */
public final class UsSessionTimes {
    public static final ZoneId NY = ZoneId.of("America/New_York");
    public static final Set<LocalDate> EARLY_CLOSE = Set.of(
            LocalDate.of(2026, 11, 27), LocalDate.of(2026, 12, 24), LocalDate.of(2027, 11, 26),
            LocalDate.of(2028, 7, 3), LocalDate.of(2028, 11, 24));

    private UsSessionTimes() {}

    public static Instant scheduledClose(LocalDate date) {
        LocalTime close = EARLY_CLOSE.contains(date) ? LocalTime.of(13, 0) : LocalTime.of(16, 0);
        return date.atTime(close).atZone(NY).toInstant();
    }
}
