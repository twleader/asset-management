package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.service.UsdTwdLiveRateService.LiveRate;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CathayUsFundingPlanningTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Instant CUTOFF = Instant.parse("2026-11-04T01:30:00Z");
    private static final LocalDate NY_SESSION = LocalDate.parse("2026-11-03");
    private static final LocalDate TAIPEI_DATE = LocalDate.parse("2026-11-04");

    @Test void bothSharedTwdModesKeepStrategyEvidenceAndOnlyExemptAuthenticatedCandidates() {
        var model = JSON.objectNode();
        var execution = model.putObject("execution_policy");
        execution.putObject("self_managed_funding_d238").put("enabled", true).put("d218_stage_budget_required", false)
                .put("pending_orders_never_required_all_legs_d239", true);
        var policy = execution.putObject("cathay_us_funding_planning").put("enabled", true);
        assertThat(CathayUsFundingPlanning.twdSettlement(model)).isFalse();
        for (String mode : List.of("TWD", "TWD_OR_USD", "USD", "UNKNOWN")) {
            boolean shared = "TWD".equals(mode) || "TWD_OR_USD".equals(mode);
            policy.put("settlement_currency", mode).put("report_candidates_are_reservations", false);
            assertThat(CathayUsFundingPlanning.twdSettlement(model)).as(mode).isEqualTo(shared);
            assertThat(SrppStrategyAccountRules.enabled(model)).as(mode).isEqualTo(shared);
            var manifest = JSON.objectNode();
            manifest.putObject("files").put("assumptions/model_inputs.json", SrppJcs.sha256Hex(model.toString()));
            String bundle = SrppJcs.hash(manifest);
            manifest.put("POLICY_BUNDLE_SHA256", bundle);
            var input = JSON.objectNode();
            input.putObject("sources").putObject("policy").put("bundleHash", bundle)
                    .put("rawModelBytes", model.toString()).put("rawManifestBytes", manifest.toString());
            var snapshot = JSON.objectNode().put("inputBundleJcs", SrppJcs.canonicalize(input));
            assertThat(SrppReportReservationCapture.nonReservingPolicy(snapshot, bundle)).as(mode).isEqualTo(shared);
            policy.put("report_candidates_are_reservations", true);
            assertThat(CathayUsFundingPlanning.twdSettlement(model)).isFalse();
            policy.put("report_candidates_are_reservations", "false");
            assertThat(CathayUsFundingPlanning.twdSettlement(model)).isFalse();
        }
    }

    @Test void projectsOriginalCurrencyBalancesKnownPayablesAndBankBuySide() {
        var plan = plan(assets("-500"), quote("BANK_OF_TAIWAN", CUTOFF.minusSeconds(6), null));
        assertThat(plan.path("ownerUserId").longValue()).isEqualTo(7L);
        assertThat(plan.path("sessionDate").asText()).isEqualTo(NY_SESSION.toString());
        assertThat(plan.path("bankFx").path("date").asText()).isEqualTo(TAIPEI_DATE.toString());
        assertThat(plan.path("settledTwd").asText()).isEqualTo("5000000");
        assertThat(plan.path("settledUsd").asText()).isEqualTo("2000");
        assertThat(plan.path("knownPayablesTwd").asText()).isEqualTo("-50000");
        assertThat(plan.path("knownPayablesUsd").asText()).isEqualTo("-500");
        assertThat(plan.path("termDepositsTwd").asText()).isEqualTo("1000000");
        assertThat(plan.path("termFloorTwd").asText()).isEqualTo("800000");
        assertThat(plan.path("totalFloorTwd").asText()).isEqualTo("3050000");
        assertThat(plan.path("twdUpperBoundBeforeCommitments").asText()).isEqualTo("1900000");
        assertThat(plan.path("usdUpperBoundBeforeCommitments").asText()).isEqualTo("1500");
        assertThat(plan.path("combinedTwdUpperBoundBeforeCommitments").asText()).isEqualTo("1946875");
        assertThat(plan.path("pendingAndReservationsVerified").booleanValue()).isFalse();
        assertThat(plan.path("tradeAuthorization").booleanValue()).isFalse();
        assertThat(plan.path("executableBuyCapacity").isNull()).isTrue();
        assertThat(CathayUsFundingPlanning.coverage(plan)).isEqualTo("COMPLETE");
        assertThat(CathayUsFundingPlanning.validation(plan)).isEqualTo("VERIFIED");
        var matched = ((ObjectNode) quote("BANK_OF_TAIWAN", CUTOFF, null)).put("sellRate", "31.25");
        assertThat(plan(assets("-500"),matched).path("combinedTwdUpperBoundBeforeCommitments").asText()).isEqualTo("1946875");
    }

    @Test void deficientOriginalCurrencyObligationPreventsCombinedFigureThoughFxIsVerified() {
        var plan = plan(assets("-3000"), quote("MEGA_BANK", CUTOFF, CUTOFF.minusSeconds(8)));
        assertThat(plan.path("twdUpperBoundBeforeCommitments").asText()).isEqualTo("1900000");
        assertThat(plan.path("usdUpperBoundBeforeCommitments").asText()).isEqualTo("0");
        assertThat(plan.path("bankFx").isObject()).isTrue();
        assertThat(plan.path("combinedTwdUpperBoundBeforeCommitments").isNull()).isTrue();
        assertThat(plan.path("reasonCodes")).extracting(JsonNode::asText).containsExactly(
                "CATHAY_PENDING_AND_RESERVATIONS_UNVERIFIED", "CATHAY_KNOWN_PAYABLES_NOT_COVERED");
        assertThat(CathayUsFundingPlanning.coverage(plan)).isEqualTo("COMPLETE");
    }

    @Test void absentOrUnqualifiedBankFxDoesNotZeroOrEraseTheSeparateBounds() {
        var valid = (ObjectNode) quote("MEGA_BANK", CUTOFF, CUTOFF.minusSeconds(3));
        for (JsonNode fx : List.of(NullNode.instance, quote("YAHOO", CUTOFF, null),
                quote("BANK_OF_TAIWAN", CUTOFF, CUTOFF.minusSeconds(2)), quote("MEGA_BANK", CUTOFF, null),
                quote("MEGA_BANK", CUTOFF, CUTOFF.minusSeconds(86400)), quote("MEGA_BANK", CUTOFF, CUTOFF.plusNanos(1)),
                quote("BANK_OF_TAIWAN", CUTOFF.minusSeconds(6).minusNanos(1), null),
                quote("BANK_OF_TAIWAN", CUTOFF.plusNanos(1), null),
                valid.deepCopy().put("buyRate", "0"), valid.deepCopy().put("sellRate", "31"), valid.deepCopy().put("quoteStatus", "INDICATIVE"))) {
            var plan = plan(assets("-500"), fx);
            assertThat(plan.path("bankFx").isNull()).isTrue();
            assertThat(plan.path("combinedTwdUpperBoundBeforeCommitments").isNull()).isTrue();
            assertThat(plan.path("twdUpperBoundBeforeCommitments").asText()).isEqualTo("1900000");
            assertThat(plan.path("usdUpperBoundBeforeCommitments").asText()).isEqualTo("1500");
            assertThat(plan.path("reasonCodes")).extracting(JsonNode::asText).containsExactly(
                    "CATHAY_PENDING_AND_RESERVATIONS_UNVERIFIED", "CATHAY_PLANNING_BANK_FX_UNAVAILABLE");
            assertThat(CathayUsFundingPlanning.coverage(plan)).isEqualTo("PARTIAL");
            assertThat(CathayUsFundingPlanning.validation(plan)).isEqualTo("VERIFIED");
        }
    }

    @Test void protectsTermAndDoesNotTreatUnboundAssetsAsEmptyCash() {
        var withoutTerm = assets("-500");
        ((ObjectNode)withoutTerm.path("snapshot").path("deposits").get(0)).put("depositType", "活存");
        var fx = quote("BANK_OF_TAIWAN", CUTOFF, null);
        var restricted = plan(withoutTerm, fx);
        assertThat(restricted.path("twdUpperBoundBeforeCommitments").asText()).isEqualTo("0");
        assertThat(restricted.path("combinedTwdUpperBoundBeforeCommitments").asText()).isEqualTo("46875");
        assertThat(restricted.path("reasonCodes")).extracting(JsonNode::asText).contains("CATHAY_TWD_TERM_FLOOR_UNMET");
        for (JsonNode unknown : List.of(NullNode.instance, assets("-500").put("generatedAt", "2026-11-03T15:59:59Z"))) {
            var plan = plan(unknown, fx);
            assertThat(plan.path("settledTwd").isNull()).isTrue();
            assertThat(plan.path("settledUsd").isNull()).isTrue();
            assertThat(plan.path("bankFx").isNull()).isTrue();
            assertThat(CathayUsFundingPlanning.coverage(plan)).isEqualTo("NONE");
            assertThat(CathayUsFundingPlanning.validation(plan)).isEqualTo("UNAVAILABLE");
        }
    }

    private static JsonNode quote(String source, Instant polled, Instant updated) {
        return CathayUsFundingPlanning.quote(new LiveRate("USD/TWD", "USD", "TWD", TAIPEI_DATE,
                new BigDecimal("31.25"), new BigDecimal("31.45"), source, polled, updated, "ACTIVE", "LIVE"));
    }

    private static ObjectNode plan(JsonNode assets, JsonNode rate) {
        ObjectNode model = JSON.objectNode();
        var exec = model.putObject("execution_policy").put("annual_inflation_rate", 0);
        exec.putObject("stock_purchase_funding_policy_d150").put("twd_term_deposit_floor_twd", 800000)
                .put("twd_total_deposit_floor_twd", 3050000);
        exec.putObject("twd_policy_amount_basis_d150").put("base_date", "2026-08-31");
        return CathayUsFundingPlanning.evaluate(7, NY_SESSION, CUTOFF, assets, model, rate);
    }

    private static ObjectNode assets(String usdPayable) {
        var assets = JSON.objectNode().put("generatedAt", CUTOFF.minusSeconds(120).toString());
        var deposits = assets.putObject("snapshot").putArray("deposits");
        deposits.addObject().put("id", 1).put("currency", "TWD").put("depositType", "定存").put("amount", "1000000");
        deposits.addObject().put("id", 2).put("currency", "TWD").put("depositType", "活存").put("amount", "4000000");
        deposits.addObject().put("id", 3).put("currency", "USD").put("depositType", "活存").put("amount", "64000").put("originalAmount", "2000");
        deposits.addObject().put("id", 4).put("currency", "TRANSIT_TWD").put("amount", "-50000");
        deposits.addObject().put("id", 5).put("currency", "TRANSIT_USD").put("amount", "-96000").put("originalAmount", usdPayable);
        deposits.addObject().put("id", 6).put("currency", "TRANSIT_TWD").put("amount", "800000");
        deposits.addObject().put("id", 7).put("currency", "TRANSIT_USD").put("amount", "19200").put("originalAmount", "600");
        return assets;
    }
}
