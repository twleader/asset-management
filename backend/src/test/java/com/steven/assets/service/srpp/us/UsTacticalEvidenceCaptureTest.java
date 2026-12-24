package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.UsIndexDailyHistory;
import com.steven.assets.repository.UsIndexDailyHistoryRepository;
import com.steven.assets.service.*;
import com.steven.assets.service.srpp.report.CathayUsFundingPlanning;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static com.steven.assets.service.srpp.us.UsReportFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class UsTacticalEvidenceCaptureTest {
    static final String CODE = "SYNTH";
    static final JsonNodeFactory J = JsonNodeFactory.instance;
    static final JsonNode MODEL = AUTHORITY.model();
    static final String PRIMARY = AT.minusSeconds(60).toString();
    static final String D = DAY.toString();
    static final String HASH = SrppJcs.sha256Hex("synthetic source document");

    final ObjectNode original = J.objectNode(), vectors = J.objectNode(), input = J.objectNode();
    final ObjectNode candidate = parity().at("/tactical/0/item").deepCopy();
    final ObjectNode symbol = J.objectNode().put("stockCode", CODE).put("historyTrusted", true);
    final ObjectNode market = J.objectNode();
    final TradingRadarSessionCalendarPort calendar = new MarketDataTradingCalendarAdapter(new MarketDataService(null,null,null));
    final List<LocalDate> days = UsTacticalMarketFacts.calendar(DAY, calendar);
    final List<UsIndexDailyHistory> prices = new ArrayList<>();
    final UsIndexDailyHistoryRepository indices = mock(UsIndexDailyHistoryRepository.class);
    @TempDir Path dir;

    UsTacticalEvidenceCaptureTest() {
        ObjectNode assets = assets();
        assets.withObject("/snapshot/stocks/0").put("brokerDisplayName", "國泰證券").put("stockCode", "VOO");
        assets.withObject("/liveAssets/stocks/0").put("holdingId",1).put("stockCode", "VOO");
        assets.withObject("liveAssets").put("liveTotalAssets", 40_000_000);
        UsReportCaptureAdapter.source(original, vectors, "assets", assets, AT, "COMPLETE","VERIFIED");
        var funding = original.putObject(CathayUsFundingPlanning.SOURCE).put("ownerUserId",7).put("sessionDate", D)
                .put("broker", "CATHAY_SECURITIES").put("usdUpperBoundBeforeCommitments","10000");
        funding.putArray("reasonCodes");
        ObjectNode reservations = original.putObject("report-reservations").put("ownerUserId",7).put("tradingDate", D)
                .put("status", "VERIFIED").put("coverage", "COMPLETE").put("verified", true);
        reservations.putArray("rows");
        reservations.putArray("missing");

        ObjectNode list = market.putObject("radarList").put("generatedAt", PRIMARY).put("ruleVersion","SYNTHETIC");
        list.putObject("usMarket").put("dataComplete", true).put("stale",false).put("regime","RISK_ON")
                .put("asOfDate", days.getLast().toString()).put("quoteStatus","VERIFIED_CLOSE");
        list.putArray("stocks").addObject().put("stockCode", CODE).put("market","美股");
        market.putArray("symbols").add(symbol);
        symbol.putArray("reasonCodes").add("US_QUOTE_CROSSCHECK_CANONICAL_SOURCE_UNAVAILABLE");
        ObjectNode stock = candidate.withObject("radar").put("quoteStatus","LIVE");
        stock.putObject("dailyCandle").put("asOfDate", days.getLast().toString());
        symbol.putObject("radar").put("generatedAt",PRIMARY).put("ruleVersion","SYNTHETIC")
                .put("actionPolicyVersion","EVIDENCE_GATE_V1").set("stock",stock);
        ObjectNode q = candidate.withObject("quote").put("source", "NASDAQ").deepCopy();
        q.put("updatedAt",PRIMARY).put("price",100).put("volume",5000);
        q.set("buyPrice", q.remove("bid"));
        q.set("sellPrice", q.remove("ask"));
        q.remove(List.of("asOf","last"));
        symbol.set("quote", q);
        ArrayNode bars = symbol.putArray("priceHistory");
        ObjectNode daily = q.withObject("/marketData/chart/series/daily");
        for (int i=0; i<days.size(); i++) {
            LocalDate date = days.get(i);
            int close = i == days.size()-1 ? 99 : 98, high = i == days.size()-4 ? 140 : 105;
            bars.addObject().put("symbol",CODE).put("market","美股").put("tradingDate",date.toString())
                    .put("open",97).put("close",close).put("high",high).put("low",96).put("closeSource","SYNTHETIC");
            daily.withArray("dates").add(date.toString());
            daily.withArray("closes").add(close);
            daily.withArray("highs").add(high);
            daily.withArray("opens").add(97);
            daily.withArray("lows").add(96);
            prices.add(new UsIndexDailyHistory("SPX",date,null,null,null,BigDecimal.valueOf(5000+i),null));
        }
        when(indices.findByIndexCodeAndTradingDateBetweenOrderByTradingDateAsc("SPX",days.getFirst(),days.getLast()))
                .thenReturn(prices);
        UsReportCaptureAdapter.source(original,vectors,"market",market,AT,"PARTIAL","VERIFIED");
        ObjectNode tactical = original.putObject("us-tactical").put("asof", AT.toString())
                .put("trading_date", D).put("total_assets_twd",40_000_000);
        tactical.putArray("reasonCodes");
        tactical.putArray("candidates").add(candidate);
        for (String name : List.of("target_price","target_price_basis","existing_company_cost_twd",
                "open_tactical_total_twd","proposed_notional_twd")) candidate.putNull(name);
        candidate.putObject("formalSources");
        candidate.putObject("costs");

        input.put("schemaVersion",1).put("ownerUserId",7);
        proof(input.putObject("positions")).putArray("rows");
        proof(input.putObject("terms")).put("validFrom", D).put("validThrough",D)
                .put("brokerId",1).put("channel","ONLINE").put("commissionEachSidePct","0.1")
                .put("minimumCommissionUsd","0.01").put("platformFeeUsd","0").put("taxOnGainPct","0")
                .put("sellLevyPct","0.00206").putArray("coveredSymbols").add(CODE);
        ObjectNode privateData = input.putObject("symbols").putObject(CODE);
        proof(privateData.putObject("settlement")).put("symbol",CODE).put("sessionDate",D)
                .put("brokerId",1).put("channel","ONLINE").put("currency","USD").put("brokerFxTwdPerUsd","30")
                .put("fxSpreadEachSidePct","0").put("settlementDate",DAY.plusDays(1).toString()).put("available","10000");
        proof(privateData.putObject("exitPlan")).put("symbol",CODE).put("tradeId","SYNTH_PLAN")
                .put("openedDate", D).put("reviewDueDate",DAY.plusMonths(12).toString()).put("expiresOn",D)
                .put("invalidationConditions","SYNTHETIC_THESIS_INVALIDATED").put("thesisStillValid",true)
                .put("notAveragingDown",true).put("fairPriceUsd","130").put("pessimisticPriceUsd","80");
        proof(privateData.putObject("crossCheck")).put("symbol",CODE).put("sessionDate",D)
                .put("primaryAt",PRIMARY).put("primaryPrice","100").put("consistent",true)
                .put("maximumUnitsByVolumeAndSpread",100).put("asOf",AT.toString())
                .putObject("cboe").put("url","https://www.cboe.com/us/equities/market_statistics/book/synth/?mkt=bzx")
                .put("http",200).put("startedAt",PRIMARY).put("acquiredAt",AT.minusSeconds(5).toString())
                .putObject("payload").put("venue","BZX").put("symbol",CODE).put("currency","USD")
                .put("tradeAt",PRIMARY).put("snapshotAt",PRIMARY).put("serverAt",PRIMARY)
                .put("price","100.01").put("browserResponseUrl","https://www.cboe.com/json/bzx/book/SYNTH");
    }

    private ObjectNode proof(ObjectNode body) { return body.put("evidenceSha256",HASH).put("asOf",PRIMARY); }

    UsReportCapturePort.Frozen capture() throws Exception {
        Files.writeString(dir.resolve("us-tactical-"+HASH+".bin"),"synthetic source document");
        Files.writeString(dir.resolve("us-tactical.json"),SrppJcs.canonicalize(input));
        var service = new UsTacticalEvidenceCapture(indices,calendar,
                new UsTacticalAccountCapture(dir.resolve("attributions.json").toString()));
        return service.read(7,DAY).bind(new UsReportCapturePort.Frozen(original,vectors,AT),MODEL);
    }

    static JsonNode item(UsReportCapturePort.Frozen snapshot) {
        return snapshot.sources().at("/us-tactical/candidates/0");
    }

    static JsonNode result(UsReportCapturePort.Frozen snapshot) {
        return UsTacticalCalculator.calculate(snapshot.sources().get("us-tactical"),MODEL,
                snapshot.sources().get("market")).at("/results/0");
    }

    @Test void fullySourcedCandidateUsesAllSevenReceiptsAndARealisticLevyWithoutTrading() throws Exception {
        var frozen = capture();
        var candidate = item(frozen);
        var result = result(frozen);
        assertThat(result.path("status").asText()).as(result.toString()).isEqualTo("PASS_FOR_REPORT_REVIEW");
        assertThat(result.path("places_orders").asBoolean()).isFalse();
        assertThat(frozen.sourceVector().at("/us-tactical/coverage").asText()).isEqualTo("COMPLETE");
        assertThat(candidate.path("formalSources")).hasSize(7);
        assertThat(result.has("price_difference_pct")).isFalse();
        assertThat(candidate.at("/formalSources/US_QUOTE_CROSSCHECK/body/priceDifferencePct").decimalValue())
                .isEqualByComparingTo("0.01");
        assertThat(candidate.at("/formalSources/US_TACTICAL_EXIT_PLAN/body/positionStatus").asText()).isEqualTo("PROPOSED");
        assertThat(candidate.path("target_price_basis").asText()).isEqualTo("VERIFIED_12M_FAIR_VALUE");
        assertThat(candidate.path("proposed_notional_twd").decimalValue()).isEqualByComparingTo("100000");
        assertThat(result.path("units").asInt()).isEqualTo(33);
        assertThat(result.path("settlement_twd").isNull()).isTrue();
        var net = new BigDecimal(result.path("actual_size_net_profit_space_pct").asText());
        // 33 shares, 0.11% each side, sell-only 0.00206% on $4290 rounded up to $0.09.
        var expected = new BigDecimal("981.561").divide(new BigDecimal("3303.63"), java.math.MathContext.DECIMAL128)
                .multiply(BigDecimal.valueOf(100));
        assertThat(net).isEqualByComparingTo(expected);
        assertThat(this.candidate.path("formalSources")).isEmpty();
    }

    @Test void nasdaqAndCnbcCanBeCrossCheckedWithCboeButYahooCannot() throws Exception {
        for (String feed : List.of("NASDAQ","CNBC")) {
            symbol.withObject("quote").put("source",feed);
            var check = item(capture()).at("/formalSources/US_QUOTE_CROSSCHECK");
            assertThat(check.path("source").asText()).isEqualTo(feed+"_AND_CBOE_PRICE_AND_VOLUME_REVIEW");
            assertThat(check.at("/body/primaryFeedIds")).hasSize(1);
            assertThat(check.at("/body/primaryFeedIds/0").asText()).isEqualTo(feed);
            assertThat(check.at("/body/secondaryFeedIds/0").asText()).isEqualTo("CBOE_BZX");
        }
        for (String feed : List.of("YAHOO","OTHER")) {
            symbol.withObject("quote").put("source",feed);
            var frozen = capture();
            assertThat(item(frozen).path("formalSources").has("US_QUOTE_CROSSCHECK")).isFalse();
            assertThat(item(frozen).at("/formalSources/D186_CANDIDATE/body/quoteComparison").isNull()).isTrue();
            assertThat(result(frozen).path("units").isNull()).isTrue();
        }
    }

    @Test void blockedAndPartialEvidenceCannotOfferAQuantityOrReplaceTheRadar() throws Exception {
        input.withObject("/symbols/SYNTH/crossCheck").put("consistent",false);
        var mismatch = result(capture());
        assertThat(mismatch.path("blockingReasons").toString()).contains("US_QUOTE_PRICE_DISAGREEMENT");
        assertThat(mismatch.path("units").isNull()).isTrue();
        input.withObject("/symbols/SYNTH/crossCheck").put("consistent",true).put("primaryPrice","101");
        input.withObject("terms").remove("sellLevyPct");
        var partial = capture();
        assertThat(item(partial).at("/formalSources/D186_CANDIDATE/body/quoteComparison/sourceIndependence").asText())
                .isEqualTo("VERIFIED");
        assertThat(result(partial).path("missingSources").toString()).contains("US_QUOTE_CROSSCHECK","CATHAY_TWD_US_TACTICAL");
        assertThat(result(partial).path("units").isNull()).isTrue();
    }

    @Test void validPeakSurvivesAbsentLedgerButMissingDataNeverCreatesZeroPositions() throws Exception {
        input.remove("positions");
        var partial = capture();
        var candidate = item(partial);
        assertThat(candidate.path("target_price_basis").asText()).isEqualTo("STORED_52_WEEK_HIGH");
        assertThat(candidate.path("target_price").decimalValue()).isEqualByComparingTo("140");
        assertThat(candidate.at("/formalSources/D186_CANDIDATE/body/targetEvidence/highDate").asText())
                .isEqualTo(days.get(days.size()-4).toString());
        assertThat(candidate.path("proposed_notional_twd").isNull()).isTrue();
        assertThat(candidate.path("existing_company_cost_twd").isNull()).isTrue();
        assertThat(result(partial).path("units").isNull()).isTrue();
        ((ArrayNode)symbol.get("priceHistory")).remove(days.size()-5);
        assertThat(item(capture()).path("target_price").isNull()).isTrue();
    }

    @Test void stockReversalIsOnlyPositiveEvidenceAndMissingIndexCannotBorrowTaiwanRisk() throws Exception {
        market.withObject("/radarList/usMarket").put("regime","RISK_OFF");
        market.withObject("/radarList/market").put("regime","RISK_ON");
        symbol.withObject("quote").put("price",95);
        candidate.withObject("quote").put("last",95);
        var blocked = capture();
        assertThat(result(blocked).path("blockingReasons").toString()).contains("US_RISK_OFF");
        assertThat(result(blocked).path("missingSources").toString()).contains("US_BULL_DRAWDOWN_STABILIZATION_UNVERIFIED");
        prices.remove(9);
        var incomplete = capture();
        assertThat(item(incomplete).path("formalSources").has("US_MARKET_REGIME")).isFalse();
        assertThat(result(incomplete).path("units").isNull()).isTrue();
    }

    @Test void staleComparisonsUnreviewedClaimsAndUnboundPlansCannotPass() throws Exception {
        var evidence = input.withObject("/symbols/SYNTH");
        var review = evidence.withObject("crossCheck");
        review.withObject("/cboe/payload").put("tradeAt",AT.minusSeconds(181).toString());
        evidence.withObject("exitPlan").put("openedDate",DAY.minusDays(1).toString());
        var invalid = capture();
        assertThat(item(invalid).path("formalSources").has("US_QUOTE_CROSSCHECK")).isFalse();
        assertThat(item(invalid).path("formalSources").has("US_TACTICAL_EXIT_PLAN")).isFalse();
        assertThat(result(invalid).path("units").isNull()).isTrue();
        review.withObject("/cboe/payload").put("tradeAt",PRIMARY);
        review.remove("evidenceSha256");
        assertThat(item(capture()).path("formalSources").has("US_QUOTE_CROSSCHECK")).isFalse();
        review.put("evidenceSha256",HASH).put("maximumUnitsByVolumeAndSpread",5001);
        assertThat(item(capture()).path("formalSources").has("US_QUOTE_CROSSCHECK")).isFalse();
    }

    @Test void unsafeNumericDeclarationsAreIsolatedAndCannotGrantReview() throws Exception {
        input.withObject("/symbols/SYNTH/exitPlan").put("fairPriceUsd", "1e1000");
        input.withObject("/symbols/SYNTH/crossCheck/cboe/payload").put("price","1e1000");
        var frozen = capture();
        assertThat(item(frozen).path("target_price_basis").asText()).isEqualTo("STORED_52_WEEK_HIGH");
        assertThat(item(frozen).path("formalSources").has("US_QUOTE_CROSSCHECK")).isFalse();
        assertThat(result(frozen).path("units").isNull()).isTrue();
    }

    @Test void actualSizeLevyIsRoundedUpAndChargedBeforeTheProfitGate() throws Exception {
        input.withObject("/symbols/SYNTH/exitPlan").put("fairPriceUsd","115.26");
        input.withObject("terms").put("sellLevyPct","0.5");
        var result = result(capture());
        assertThat(result.path("blockingReasons").toString()).contains("ACTUAL_SIZE_PROFIT_SPACE_BELOW_15PCT");
        assertThat(result.has("price_difference_pct")).isFalse();
        assertThat(result.path("units").isNull()).isTrue();
    }

    @Test void receiptTransportTimeDoesNotDefeatIdempotencyAndBodyMutationFailsVerification() throws Exception {
        var frozen = capture();
        var sources = (ObjectNode)SrppJcs.parseStrict(SrppJcs.canonicalize(
                com.steven.assets.service.srpp.report.SrppReportModuleCalculator.normalize(frozen.sources())));
        var initial = UsReportFingerprint.hash(sources, frozen.sourceVector());
        String key = "/us-tactical/candidates/0/formalSources/D186_CANDIDATE";
        sources.withObject(key).put("capturedAt",AT.minusSeconds(1).toString());
        assertThat(UsReportFingerprint.hash(sources, frozen.sourceVector())).isEqualTo(initial);
        sources.withObject(key+"/body").put("target_price","900");
        assertThat(UsReportFingerprint.hash(sources, frozen.sourceVector())).isNotEqualTo(initial);
        var changed = new UsReportCapturePort.Frozen(sources, frozen.sourceVector(), AT);
        assertThat(result(changed).path("missingSources").toString()).contains("D186_CANDIDATE");
        assertThat(result(changed).path("units").isNull()).isTrue();
    }
}
