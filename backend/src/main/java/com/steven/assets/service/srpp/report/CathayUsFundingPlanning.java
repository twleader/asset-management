package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.service.UsdTwdLiveRateService;
import com.steven.assets.service.UsdTwdLiveRateService.LiveRate;
import com.steven.assets.service.srpp.decision.DailyDecisionCalculator;
import com.steven.assets.srpp.SrppDecimal;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

/** Read-only, before-commitments planning quantities for Cathay US sub-brokerage. */
public final class CathayUsFundingPlanning {
    public static final String SOURCE = "cathay-funding-planning";
    private static final String PENDING = "CATHAY_PENDING_AND_RESERVATIONS_UNVERIFIED";
    private static final String ASSETS = "CATHAY_PLANNING_ASSETS_UNAVAILABLE";
    private static final String TERM = "CATHAY_TWD_TERM_FLOOR_UNMET";
    private static final String PAYABLE = "CATHAY_KNOWN_PAYABLES_NOT_COVERED";
    private static final String FX = "CATHAY_PLANNING_BANK_FX_UNAVAILABLE";
    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private static final Set<String> BANKS = Set.of("BANK_OF_TAIWAN", "MEGA_BANK");
    private static final Set<String> FX_FIELDS = Set.of("pair", "baseCurrency", "quoteCurrency", "date", "buyRate",
            "sellRate", "source", "polledAt", "sourceUpdatedAt", "liveUpdateStatus", "quoteStatus");

    private CathayUsFundingPlanning() {}

    public static boolean enabled(JsonNode model) {
        JsonNode enabled = model.path("execution_policy").path("cathay_us_funding_planning").path("enabled");
        return enabled.isBoolean() && enabled.booleanValue();
    }

    /** Both settlement modes share the same TWD pool and exclude sizing candidates from reservations. */
    public static boolean twdSettlement(JsonNode model) {
        JsonNode policy = model.path("execution_policy").path("cathay_us_funding_planning");
        String mode = policy.path("settlement_currency").textValue();
        JsonNode reserveCandidates = policy.path("report_candidates_are_reservations");
        return enabled(model) && ("TWD".equals(mode) || "TWD_OR_USD".equals(mode))
                && reserveCandidates.isBoolean() && !reserveCandidates.booleanValue();
    }

    public static ObjectNode evaluate(long owner, LocalDate session, Instant cutoff, JsonNode assets, JsonNode model,
                                      JsonNode bankRate) {
        LocalDate valuationDate = cutoff.atZone(TAIPEI).toLocalDate();
        JsonNode execution = model.path("execution_policy"), funding = execution.path("stock_purchase_funding_policy_d150");
        LocalDate baseDate = LocalDate.parse(execution.path("twd_policy_amount_basis_d150").path("base_date").asText());
        return evaluate(owner, session, cutoff, assets, bankRate, valuationDate,
                funding.path("twd_term_deposit_floor_twd").decimalValue(),
                funding.path("twd_total_deposit_floor_twd").decimalValue(),
                DailyDecisionCalculator.inflation(execution.path("annual_inflation_rate").decimalValue(), baseDate, valuationDate));
    }

    private static ObjectNode evaluate(long owner, LocalDate session, Instant cutoff, JsonNode assets, JsonNode bankRate,
                                       LocalDate valuationDate, BigDecimal termFloor, BigDecimal totalFloor, BigDecimal factor) {
        var output = JsonNodeFactory.instance.objectNode().put("ownerUserId", owner).put("sessionDate", session.toString())
                .put("broker", "CATHAY_SECURITIES").put("scope", "US_SUB_BROKERAGE_PLANNING")
                .put("pendingAndReservationsVerified", false).putNull("executableBuyCapacity").put("tradeAuthorization", false);
        var reasons = output.putArray("reasonCodes").add(PENDING);
        var twd = SrppPooledFunding.evaluate(assets, valuationDate, "TWD", termFloor, totalFloor, factor);
        var usd = SrppPooledFunding.evaluate(assets, valuationDate, "USD", termFloor, totalFloor, factor);
        boolean haveAssets = assets != null && assets.path("snapshot").path("deposits").isArray()
                && twd.settled() != null && usd.settled() != null;
        boolean coveredPayables = haveAssets && twd.settled().add(twd.knownPayables()).signum() >= 0
                && usd.settled().add(usd.knownPayables()).signum() >= 0;
        BigDecimal twdUpper = null, usdUpper = null;
        if (haveAssets) {
            twdUpper = "BLOCK".equals(twd.status()) ? BigDecimal.ZERO : twd.headroom();
            usdUpper = "BLOCK".equals(usd.status()) ? BigDecimal.ZERO : usd.headroom();
            if (SrppPooledFunding.TERM_BELOW_FLOOR.equals(twd.reason())) reasons.add(TERM);
        } else {
            reasons.add(ASSETS);
        }
        if (haveAssets && !coveredPayables) reasons.add(PAYABLE);
        JsonNode fx = haveAssets && qualified(bankRate, cutoff, valuationDate) ? bankRate.deepCopy() : NullNode.instance;
        if (fx.isNull()) reasons.add(FX);
        amount(output, "settledTwd", haveAssets ? twd.settled() : null);
        amount(output, "settledUsd", haveAssets ? usd.settled() : null);
        amount(output, "knownPayablesTwd", haveAssets ? twd.knownPayables() : null);
        amount(output, "knownPayablesUsd", haveAssets ? usd.knownPayables() : null);
        amount(output, "termDepositsTwd", haveAssets ? twd.term() : null);
        amount(output, "termFloorTwd", haveAssets ? twd.termFloor() : null);
        amount(output, "totalFloorTwd", haveAssets ? twd.totalFloor() : null);
        amount(output, "twdUpperBoundBeforeCommitments", twdUpper);
        amount(output, "usdUpperBoundBeforeCommitments", usdUpper);
        amount(output, "combinedTwdUpperBoundBeforeCommitments", fx.isNull() || !coveredPayables ? null
                : twdUpper.add(usdUpper.multiply(new BigDecimal(fx.path("buyRate").textValue()))));
        output.set("bankFx", fx);
        return output;
    }

    public static String coverage(JsonNode plan) {
        if (plan.path("settledTwd").isNull()) return "NONE";
        return plan.path("bankFx").isNull() ? "PARTIAL" : "COMPLETE";
    }

    public static String validation(JsonNode plan) {
        return plan.path("settledTwd").isNull() ? "UNAVAILABLE" : "VERIFIED";
    }

    public static JsonNode quote(LiveRate rate) {
        if (rate == null) return NullNode.instance;
        var bank = JsonNodeFactory.instance.objectNode().put("pair", rate.pair()).put("baseCurrency", rate.baseCurrency())
                .put("quoteCurrency", rate.quoteCurrency()).put("date", iso(rate.date())).put("source", rate.source())
                .put("polledAt", iso(rate.polledAt())).put("sourceUpdatedAt", iso(rate.sourceUpdatedAt()))
                .put("liveUpdateStatus", rate.liveUpdateStatus()).put("quoteStatus", rate.quoteStatus());
        amount(bank, "buyRate", rate.buyRate());
        amount(bank, "sellRate", rate.sellRate());
        return bank;
    }

    private static boolean qualified(JsonNode fx, Instant cutoff, LocalDate valuationDate) {
        if (fx == null || !fx.isObject() || fx.size() != FX_FIELDS.size() || !FX_FIELDS.stream().allMatch(fx::has)
                || !"USD/TWD".equals(fx.path("pair").asText()) || !"USD".equals(fx.path("baseCurrency").asText())
                || !"TWD".equals(fx.path("quoteCurrency").asText()) || !valuationDate.toString().equals(fx.path("date").asText())
                || !BANKS.contains(fx.path("source").asText()) || !"LIVE".equals(fx.path("quoteStatus").asText())
                || !"ACTIVE".equals(fx.path("liveUpdateStatus").asText())) return false;
        String buy = fx.path("buyRate").textValue(), sell = fx.path("sellRate").textValue();
        if (!SrppDecimal.isCanonical(buy) || !SrppDecimal.isCanonical(sell)) return false;
        var bid = new BigDecimal(buy);
        if (bid.signum() <= 0 || new BigDecimal(sell).compareTo(bid) < 0) return false;
        try {
            Instant polled = Instant.parse(fx.path("polledAt").asText());
            boolean providerTimeValid = providerTimeValid(fx, cutoff, valuationDate);
            return !polled.isAfter(cutoff) && UsdTwdLiveRateService.isFresh(polled, cutoff) && providerTimeValid;
        } catch (DateTimeException invalid) {
            return false;
        }
    }

    private static boolean providerTimeValid(JsonNode fx, Instant cutoff, LocalDate valuationDate) {
        JsonNode updated = fx.path("sourceUpdatedAt");
        if ("BANK_OF_TAIWAN".equals(fx.path("source").asText())) return updated.isNull();
        Instant sourceTime = Instant.parse(updated.asText());
        return !sourceTime.isAfter(cutoff) && sourceTime.atZone(TAIPEI).toLocalDate().equals(valuationDate);
    }

    private static String iso(Object value) { return value == null ? null : value.toString(); }

    private static void amount(ObjectNode out, String key, BigDecimal amount) {
        if (amount == null) out.putNull(key);
        else out.put(key, SrppDecimal.format(amount));
    }
}
