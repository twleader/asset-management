package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.node.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDate;

/** Backward-compatible unavailable envelope. A gap never creates a new watch. */
public class UnavailableSrppReportConsumerState implements SrppReportConsumerStatePort {
    @Override public ObjectNode read(long ownerId, String consumer, LocalDate date, String slot, Instant cutoff, JsonNode policy) {
        return read(ownerId, consumer, date, slot);
    }
    public ObjectNode read(long ownerId, String consumer, LocalDate date, String reportSlot) {
        ObjectNode n = JsonNodeFactory.instance.objectNode(); n.put("ownerUserId", ownerId); n.put("consumer", consumer); n.put("tradingDate", date.toString()); n.put("reportSlot", reportSlot); n.put("status", "UNAVAILABLE"); n.put("reason", "CONSUMER_STATE_SOURCE_UNAVAILABLE"); n.putNull("stateBefore"); return n;
    }
}
