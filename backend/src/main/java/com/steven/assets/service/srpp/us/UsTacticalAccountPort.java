package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDate;

/** Owner evidence is read once, before capture. Projection performs no IO. */
public interface UsTacticalAccountPort {
    Frozen read(long owner);

    @FunctionalInterface
    interface Frozen {
        JsonNode capture(long owner, LocalDate date, Instant cutoff, JsonNode assets, JsonNode model,
                         JsonNode candidates, JsonNode planning, JsonNode reservations);
    }
}
