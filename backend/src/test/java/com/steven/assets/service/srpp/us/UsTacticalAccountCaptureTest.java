package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class UsTacticalAccountCaptureTest {
    private static final long OWNER = 19;
    private static final String POS = "US_TACTICAL_POSITIONS", FUND = "CATHAY_TWD_US_TACTICAL";
    private static final LocalDate DAY = LocalDate.parse("2026-12-16");
    private static final Instant NOW = Instant.parse("2026-12-16T14:45:00Z");
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private final ObjectNode assets = J.objectNode(), plan = J.objectNode(), model = J.objectNode();
    private final ObjectNode reserved = J.objectNode(), input = J.objectNode();
    private final ArrayNode candidates = J.arrayNode();
    @TempDir Path dir;
    private UsTacticalAccountCapture adapter;
    private Path file;
    private ObjectNode positions, terms, route;

    private String proof(String data) throws IOException {
        String hash = SrppJcs.sha256Hex(data);
        Files.writeString(dir.resolve("us-tactical-" + hash + ".bin"), data);
        return hash;
    }

    private ObjectNode assignment(String code, int holding, String cost) {
        ObjectNode held = assets.withArray("/snapshot/stocks").addObject().put("id", holding)
                .put("market", "美股").put("brokerId", 7).put("brokerDisplayName", "國泰證券")
                .put("stockCode", code).put("currency", "USD").put("transactionDate", "2026-10-20")
                .put("shares", "1").put("investmentCost", cost).put("investmentCostTwd", cost + "0");
        assets.withArray("/liveAssets/stocks").addObject().put("holdingId", holding).put("stockCode", code)
                .put("market", "美股").put("shares", "1");
        var row = held.deepCopy().retain("brokerId", "currency", "transactionDate", "shares", "investmentCost", "investmentCostTwd");
        row.put("symbol", code).put("attribution", "OTHER_ALLOCATION");
        positions.withArray("/rows").add(row);
        return row;
    }

    private static void tactical(ObjectNode row, String trade, String batch, String fill) {
        row.put("attribution", "US_TACTICAL").put("tradeId", trade).put("batchId", batch)
                .putArray("confirmedFillIds").add(fill);
    }

    @BeforeEach void init() throws IOException {
        adapter = new UsTacticalAccountCapture(dir.resolve("attributions.json").toString());
        file = dir.resolve("us-tactical.json");
        input.put("ownerUserId", OWNER).put("schemaVersion", 1);
        positions = input.putObject("positions").put("asOf", "2026-11-06T10:00:00-05:00")
                .put("evidenceSha256", proof("attributions"));
        terms = input.putObject("terms").put("asOf", "2026-11-07T14:01:00Z")
                .put("validFrom", "2026-11-09").put("validThrough", DAY.toString()).put("brokerId", 7)
                .put("channel", "ONLINE").put("commissionEachSidePct", "0.1").put("minimumCommissionUsd", "2")
                .put("platformFeeUsd", "1").put("taxOnGainPct", "10").put("sellLevyPct", "0.002")
                .put("evidenceSha256", proof("fee terms"));
        terms.putArray("coveredSymbols").add("GOOG");
        route = input.withObject("/symbols/GOOG/settlement").put("asOf", NOW.minusSeconds(300).toString())
                .put("symbol", "GOOG").put("sessionDate", DAY.toString()).put("brokerId", 7)
                .put("channel", "ONLINE").put("currency", "USD").put("brokerFxTwdPerUsd", "30")
                .put("fxSpreadEachSidePct", "0.03").put("settlementDate", DAY.plusDays(1).toString())
                .put("available", "580").put("evidenceSha256", proof("broker evidence"));
        assets.putObject("snapshot").put("id", 42).put("snapshotDate", DAY.toString());
        assets.putObject("liveAssets").put("snapshotId", 42).put("snapshotDate", DAY.toString());
        assignment("GOOGL", 1, "100");
        assignment("NVDA", 2, "200");
        plan.put("ownerUserId", OWNER).put("sessionDate", DAY.toString()).put("broker", "CATHAY_SECURITIES")
                .put("settledTwd", "5000000").put("knownPayablesTwd", "-10000").put("termDepositsTwd", "1000000")
                .put("twdUpperBoundBeforeCommitments", "200000").put("usdUpperBoundBeforeCommitments", "500")
                .putArray("reasonCodes");
        model.withObject("/execution_policy/cathay_us_funding_planning").put("enabled", true)
                .put("settlement_currency", "TWD_OR_USD").put("report_candidates_are_reservations", false);
        reserved.put("ownerUserId", OWNER).put("tradingDate", DAY.toString()).put("status", "VERIFIED")
                .put("verified", true).put("coverage", "COMPLETE").putArray("missing");
        for (String currency : List.of("TWD", "USD")) {
            reserved.withArray("/rows").addObject().put("reservationId", "TWD".equals(currency) ? "a".repeat(64) : "b".repeat(64))
                    .put("status", "ACTIVE").put("action", "BUY").put("market", "TWD".equals(currency) ? "台股" : "美股")
                    .put("currency", currency).put("amount", "110").put("fees", "4");
        }
        for (String code : List.of("GOOG", "OTHER")) {
            ObjectNode item = candidates.addObject().put("stock_code", code);
            item.putObject("session").put("open", "2026-12-16T14:30:00Z").put("close", "2026-12-16T21:00:00Z");
            item.putObject("quote").put("stockCode", code).put("currency", "USD").put("market", "美股")
                    .put("asOf", "2026-12-16T22:40:00").put("tradingDate", DAY.toString())
                    .put("closed", false).put("quoteStatus", "LIVE").put("source", "NASDAQ")
                    .put("bid", "99").put("ask", "101").put("last", "100");
        }
    }

    private UsTacticalAccountPort.Frozen read() throws IOException {
        Files.writeString(file, input.toString());
        return adapter.read(OWNER);
    }

    private JsonNode capture(UsTacticalAccountPort.Frozen frozen, long owner) {
        return frozen.capture(owner, DAY, NOW, assets, model, candidates, plan, reserved);
    }

    private JsonNode row() throws IOException { return capture(read(), OWNER).path("GOOG"); }

    @Test void exactOtherAllocationsAndBidAskOnlyWhereCovered() throws IOException {
        var data = capture(read(), OWNER);
        JsonNode row = data.path("GOOG");
        assertThat(row.path(POS).path("positions").isEmpty()).isTrue();
        assertThat(row.path(POS).path("rows").size()).isEqualTo(2);
        assertThat(row.path("open_tactical_total_twd").asText()).isEqualTo("0");
        assertThat(row.at("/costs/commission_each_side_pct").asText()).isEqualTo("0.1");
        assertThat(row.at("/costs/spread_each_side_pct").asText()).isEqualTo("1");
        assertThat(row.at("/costs/tax_on_gain_pct").asText()).isEqualTo("10");
        assertThat(row.at("/costs/fx_spread_each_side_pct").asText()).isEqualTo("0.03");
        assertThat(data.at("/OTHER/costs/commission_each_side_pct").isNull()).isTrue();
        assertThat(data.path("OTHER").has(FUND)).isFalse();
    }

    @Test void feesIncludedOnceInNativeReservationsAndBoundByActualAvailable() throws IOException {
        var usd = row().path(FUND);
        assertThat(usd.path("availableUsd").asText()).isEqualTo("386");
        assertThat(usd.path("sellLevyPct").asText()).isEqualTo("0.002");
        assertThat(usd.has("availableTwd")).isFalse();
        route.put("currency", "TWD").put("available", "300000");
        var twd = row().path(FUND);
        assertThat(twd.path("availableTwd").asText()).isEqualTo("199886");
        assertThat(twd.path("totalDepositsTwd").asText()).isEqualTo("4989886");
        assertThat(twd.has("availableUsd")).isFalse();
        route.put("available", "40");
        assertThat(row().path(FUND).path("availableTwd").asText()).isEqualTo("40");
        reserved.put("coverage", "PARTIAL");
        assertThat(row().has(FUND)).isFalse();
        reserved.put("coverage", "COMPLETE");
        reserved.withArray("/rows").add(reserved.at("/rows/0").deepCopy());
        assertThat(row().has(FUND)).isFalse();
    }

    @Test void verifiedBatchesAndClassShareCostsReconcileFromUniqueFillsOnly() throws IOException {
        tactical((ObjectNode)positions.at("/rows/0"), "trade-a", "b1", "private-fill-1");
        tactical((ObjectNode)positions.at("/rows/1"), "trade-b", "b1", "private-fill-2");
        tactical(assignment("GOOGL", 3, "101"), "trade-a", "b2", "private-fill-3");
        var out = row();
        assertThat(out.path("existing_company_cost_twd").asText()).isEqualTo("2010");
        assertThat(out.path("open_tactical_total_twd").asText()).isEqualTo("4010");
        assertThat(out.path(POS).at("/positions/0/batchCount").asInt()).isEqualTo(2);
        assertThat(out.toString()).doesNotContain("private-fill-");
        tactical((ObjectNode)positions.at("/rows/2"), "trade-a", "b2", "private-fill-1");
        assertThat(row().has(POS)).isFalse();
        assertThat(row().path("existing_company_cost_twd").isNull()).isTrue();
    }

    @Test void changedSharesBasisOwnershipAndMissingOrDuplicateRowsAreUnknown() throws IOException {
        for (String field : List.of("shares", "investmentCost", "investmentCostTwd", "currency", "transactionDate")) {
            ObjectNode row = (ObjectNode) positions.at("/rows/0");
            JsonNode saved = row.get(field);
            row.put(field, "15");
            assertThat(row().has(POS)).as(field).isFalse();
            row.set(field, saved);
        }
        var rows = positions.withArray("/rows");
        rows.add(rows.get(0).deepCopy());
        assertThat(row().has(POS)).isFalse();
        rows.remove(2);
        rows.remove(1);
        assertThat(row().path("open_tactical_total_twd").isNull()).isTrue();
        rows.removeAll();
        assertThat(row().has(POS)).isFalse();
        assertThat(capture(read(), OWNER + 1).isEmpty()).isTrue();
        input.put("ownerUserId", OWNER + 1);
        assertThat(row().has(FUND)).isFalse();
        assertThat(row().has(POS)).isFalse();
        assertThat(row().at("/costs/spread_each_side_pct").asText()).isEqualTo("1");
    }

    @Test void physicalInventoryAndLedgerReconcileSeparately() throws IOException {
        ((ObjectNode) assets.at("/liveAssets/stocks/0")).put("shares", "3");
        assertThat(row().has(POS)).isFalse();
        assertThat(row().has(FUND)).isFalse();
        ((ObjectNode) assets.at("/liveAssets/stocks/0")).put("shares", "1");
        ((ObjectNode) assets.at("/snapshot/stocks/0")).put("brokerId", 22);
        assertThat(row().has(POS)).isFalse();
        assertThat(row().has(FUND)).isFalse();
    }

    @Test void unknownOrMismatchedChannelAndIncompleteCostsCannotEstablishSettlement() throws IOException {
        terms.put("channel", "BOTH");
        assertThat(row().at("/accountEvidence/terms").has("minimumCommissionUsd")).isFalse();
        assertThat(row().at("/costs/commission_each_side_pct").asText()).isEqualTo("0.1");
        assertThat(row().has(FUND)).isFalse();
        terms.put("channel", "MANUAL");
        assertThat(row().has(FUND)).isFalse();
        terms.put("channel", "ONLINE");
        terms.remove("sellLevyPct");
        assertThat(row().has(FUND)).isFalse();
        assertThat(row().at("/accountEvidence/terms/minimumCommissionUsd").asText()).isEqualTo("2");
        terms.remove("taxOnGainPct");
        assertThat(row().at("/costs/tax_on_gain_pct").isNull()).isTrue();
    }

    @Test void dynamicStalenessAndStaticExpiryInvalidateOnlyTheirSource() throws IOException {
        route.put("asOf", NOW.minusSeconds(301).toString());
        assertThat(row().has(FUND)).isFalse();
        assertThat(row().at("/costs/fx_spread_each_side_pct").isNull()).isTrue();
        assertThat(row().at("/costs/tax_on_gain_pct").asText()).isEqualTo("10");
        route.put("asOf", NOW.plusSeconds(1).toString());
        assertThat(row().has(FUND)).isFalse();
        terms.put("validThrough", DAY.minusDays(1).toString());
        assertThat(row().at("/costs/tax_on_gain_pct").isNull()).isTrue();
        assertThat(row().has(POS)).isTrue();
        positions.put("asOf", NOW.plusSeconds(1).toString());
        assertThat(row().has(POS)).isFalse();
        var quote = (ObjectNode) candidates.at("/0/quote");
        quote.put("asOf", NOW.minusSeconds(301).toString());
        assertThat(row().at("/costs/spread_each_side_pct").isNull()).isTrue();
        quote.put("asOf", NOW.toString()).put("bid", "102");
        assertThat(row().at("/costs/spread_each_side_pct").isNull()).isTrue();
    }

    @Test void damagedOrLinkedOriginalCannotValidateOrChangeFrozenData() throws IOException {
        var frozen = read();
        Path proof = dir.resolve("us-tactical-" + terms.path("evidenceSha256").asText() + ".bin");
        Files.writeString(proof, "different fees");
        assertThat(capture(frozen, OWNER).path("GOOG").has(FUND)).isTrue();
        assertThat(row().has(FUND)).isFalse();
        assertThat(row().has(POS)).isTrue();
        Files.delete(proof);
        Files.createSymbolicLink(proof, Files.writeString(dir.resolve("other"), "fee terms"));
        assertThat(row().has(FUND)).isFalse();
        Files.writeString(file, "{\"schemaVersion\":1," + input.toString().substring(1));
        assertThat(capture(adapter.read(OWNER), OWNER).path("GOOG").has(POS)).isFalse();
        Files.delete(file);
        Files.createSymbolicLink(file, Files.writeString(dir.resolve("linked"), input.toString()));
        assertThat(capture(adapter.read(OWNER), OWNER).path("GOOG").has(POS)).isFalse();
    }
}
