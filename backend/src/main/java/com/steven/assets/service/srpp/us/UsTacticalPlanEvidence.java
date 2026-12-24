package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.srpp.SrppDecimal;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.*;
import java.util.*;

import static com.steven.assets.service.srpp.us.UsCoreSellCalculator.n;
import static com.steven.assets.service.srpp.us.UsTacticalCalculator.digest;

/** White-list projection after the account port verifies the owner and source bytes. */
final class UsTacticalPlanEvidence {
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    // Yahoo does not identify the exchange of a trade, so it cannot corroborate a Cboe trade.
    private static final Set<String> PRIMARY_FEEDS = Set.of("NASDAQ", "CNBC");
    private UsTacticalPlanEvidence() {}

    private static boolean hash(JsonNode value) {
        return value.isTextual() && value.asText().matches("[0-9a-f]{64}");
    }

    private static boolean text(JsonNode value) {
        return value.isTextual() && !value.textValue().isBlank();
    }

    // The optional private source is untrusted. Bound scale and expansion before decimal normalization.
    private static BigDecimal price(JsonNode value) {
        if (!value.isNumber() && !SrppDecimal.isCanonical(value.asText())) throw new IllegalArgumentException("US_INVALID_PRICE");
        BigDecimal amount = n(value);
        if (amount.precision() > SrppDecimal.MAX_LENGTH || amount.scale() < -SrppDecimal.MAX_LENGTH
                || amount.scale() > SrppDecimal.MAX_LENGTH) throw new IllegalArgumentException("US_INVALID_PRICE");
        return amount;
    }

    static ObjectNode exitPlan(long owner, LocalDate day, Instant cutoff, String symbol,
                               JsonNode positions, JsonNode plan) {
        if (!symbol.equals(plan.path("symbol").asText()) || !positions.isArray()
                || !hash(plan.path("evidenceSha256")) || !plan.path("tradeId").asText().matches("[a-zA-Z0-9_.:-]{1,96}")
                || !text(plan.path("invalidationConditions")) || !plan.path("thesisStillValid").isBoolean()
                || !plan.path("notAveragingDown").isBoolean()) return null;
        try {
            LocalDate opened = LocalDate.parse(plan.path("openedDate").asText());
            LocalDate review = LocalDate.parse(plan.path("reviewDueDate").asText());
            Instant asOf = Instant.parse(plan.path("asOf").asText());
            LocalDate expiry = LocalDate.parse(plan.path("expiresOn").asText());
            BigDecimal fair = price(plan.path("fairPriceUsd")), low = price(plan.path("pessimisticPriceUsd"));
            if (opened.isAfter(day) || review.isBefore(opened) || review.isAfter(opened.plusMonths(12))
                    || asOf.isAfter(cutoff) || expiry.isBefore(day)
                    || low.signum() <= 0 || fair.compareTo(low) <= 0) return null;
            boolean existing = false;
            for (JsonNode position : positions) {
                if (symbol.equals(position.path("symbol").asText())) {
                    if (existing || !plan.path("tradeId").equals(position.path("tradeId"))
                            || !plan.path("openedDate").equals(position.path("openedDate"))) return null;
                    existing = true;
                } else if (plan.path("tradeId").equals(position.path("tradeId"))) return null;
            }
            if (!existing && !day.equals(opened)) return null;
            ObjectNode result = J.objectNode().put("ownerUserId", owner).put("sessionDate", day.toString())
                    .put("symbol", symbol).put("positionStatus", existing ? "OPEN" : "PROPOSED")
                    .put("thesisEvidenceSha256", plan.path("evidenceSha256").asText())
                    .put("fairPriceUsd", fair).put("pessimisticPriceUsd", low);
            for (String key : List.of("tradeId", "openedDate", "reviewDueDate", "asOf", "expiresOn",
                    "invalidationConditions", "thesisStillValid", "notAveragingDown")) result.set(key, plan.get(key));
            JsonNode extension = plan.path("extension");
            if (existing && extension.path("acceptedByUser").equals(BooleanNode.TRUE)
                    && hash(extension.path("decisionSourceSha256")) && text(extension.path("until"))) {
                result.putObject("extension").put("acceptedByUser", true)
                        .put("until", extension.path("until").asText())
                        .put("decisionSourceSha256", extension.path("decisionSourceSha256").asText());
            }
            return result;
        } catch (RuntimeException invalid) { return null; }
    }

    /** A comparable Cboe trade alone does not establish an acceptable spread or an executable volume. */
    static ObjectNode compare(String symbol, LocalDate day, Instant cutoff, JsonNode session,
                              JsonNode quote, JsonNode input) {
        if (!symbol.equals(input.path("symbol").asText()) || !day.toString().equals(input.path("sessionDate").asText())
                || !PRIMARY_FEEDS.contains(quote.path("source").asText())
                || !UsTacticalMarketFacts.fresh(symbol, day, quote, session, cutoff)) return null;
        JsonNode cboe = input.path("cboe"), payload = cboe.path("payload");
        String venue = payload.path("venue").asText(), id = venue.toLowerCase(Locale.ROOT);
        if (!Set.of("BZX", "EDGX").contains(venue) || !cboe.path("http").isIntegralNumber() || cboe.path("http").asLong() != 200
                || !symbol.equals(payload.path("symbol").asText()) || !"USD".equals(payload.path("currency").asText())
                || !("https://www.cboe.com/us/equities/market_statistics/book/" + symbol.toLowerCase(Locale.ROOT)
                     + "/?mkt=" + id).equals(cboe.path("url").asText())
                || !("https://www.cboe.com/json/" + id + "/book/" + symbol).equals(payload.path("browserResponseUrl").asText()))
            return null;
        try {
            Instant trade = Instant.parse(payload.path("tradeAt").asText());
            Instant snapshot = Instant.parse(payload.path("snapshotAt").asText());
            Instant server = Instant.parse(payload.path("serverAt").asText());
            Instant started = Instant.parse(cboe.path("startedAt").asText());
            Instant acquired = Instant.parse(cboe.path("acquiredAt").asText());
            Instant primary = UsCoreSellCalculator.instant(quote.path("updatedAt").asText());
            BigDecimal price = price(payload.path("price"));
            if (price.signum() <= 0 || trade.isBefore(Instant.parse(session.path("open").asText()))
                    || trade.isAfter(snapshot) || snapshot.isAfter(server) || server.isAfter(acquired)
                    || started.isAfter(acquired) || acquired.isAfter(cutoff)
                    || trade.isBefore(cutoff.minusSeconds(300))
                    || Duration.between(trade, primary).abs().compareTo(Duration.ofSeconds(120)) > 0) return null;
            ObjectNode out = J.objectNode().put("symbol", symbol).put("sessionDate", day.toString())
                    .put("sourceIndependence", "VERIFIED").put("independenceEvidenceSha256", digest(cboe))
                    .put("priceDifferencePct", price.divide(n(quote.get("price")), MathContext.DECIMAL128)
                            .subtract(BigDecimal.ONE).abs().movePointRight(2))
                    .put("secondaryAt", trade.toString()).put("secondaryCurrency", "USD").put("secondaryPrice", price)
                    .put("snapshotAt", snapshot.toString()).put("serverAt", server.toString()).put("acquiredAt", acquired.toString())
                    .put("browserResponseUrl", payload.path("browserResponseUrl").asText())
                    .put("primaryAt", primary.toString()).put("primaryPrice", n(quote.get("price")));
            out.putArray("primaryFeedIds").add(quote.path("source").asText());
            out.putArray("secondaryFeedIds").add("CBOE_" + venue);
            return out;
        } catch (RuntimeException invalid) { return null; }
    }

    static ObjectNode crossCheck(Instant cutoff, JsonNode quote, JsonNode input, ObjectNode comparison) {
        if (comparison == null || !hash(input.path("evidenceSha256")) || !input.path("consistent").isBoolean()
                || !input.path("maximumUnitsByVolumeAndSpread").isIntegralNumber()) return null;
        try {
            Instant reviewed = Instant.parse(input.path("asOf").asText());
            Instant primary = UsCoreSellCalculator.instant(quote.path("updatedAt").asText());
            long units = n(input.path("maximumUnitsByVolumeAndSpread")).longValueExact();
            if (reviewed.isAfter(cutoff) || reviewed.isBefore(primary)
                    || reviewed.isBefore(Instant.parse(comparison.path("acquiredAt").asText()))
                    || !primary.equals(UsCoreSellCalculator.instant(input.path("primaryAt").asText()))
                    || price(input.path("primaryPrice")).compareTo(n(quote.get("price"))) != 0
                    || units < 0 || units > n(quote.get("volume")).longValueExact()
                    || units > 9007199254740991L || n(quote.get("buyPrice")).signum() <= 0
                    || n(quote.get("sellPrice")).compareTo(n(quote.get("buyPrice"))) < 0) return null;
            return comparison.deepCopy().put("reviewEvidenceSha256", input.path("evidenceSha256").asText())
                    .put("consistent", input.path("consistent").booleanValue())
                    .put("maximumUnitsByVolumeAndSpread", units).put("reviewedAt", reviewed.toString());
        } catch (RuntimeException invalid) { return null; }
    }
}
