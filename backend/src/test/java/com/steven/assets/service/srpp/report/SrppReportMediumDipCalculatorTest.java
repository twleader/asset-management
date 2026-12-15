package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.srpp.decision.*;
import com.steven.assets.srpp.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class SrppReportMediumDipCalculatorTest {
    private static final JsonNodeFactory F=JsonNodeFactory.instance;
    private static final LocalDate DAY=LocalDate.parse("2026-11-19");
    private static final Instant AT=Instant.parse("2026-11-19T04:25:00Z");
    private static BigDecimal n(String s){return new BigDecimal(s);}
    private static ObjectNode model(){return SrppReportFixtures.AUTHORITY.model().deepCopy();}
    @Test void cathayReportAccountCanBeReplayedWhenOnlyPlanAttributionIsMissing() {
        ObjectNode m = model();
        m.withObject("execution_policy").withObject("cathay_us_funding_planning").put("enabled", true)
                .put("settlement_currency", "TWD").put("report_candidates_are_reservations", false);
        for (boolean tamper : List.of(false, true)) {
            var f = frame(m, s -> {
                for (JsonNode h : s.path("assets").path("snapshot").path("stocks"))
                    ((ObjectNode) h).put("brokerId", 7).put("brokerDisplayName", "國泰證券").put("currency", "TWD");
                ObjectNode accounts = SrppStrategyAccountRules.accounts(7, s.path("assets"));
                if (tamper) accounts.withObject("CORE_D215").put("accountFingerprint", "wrong-owner");
                ObjectNode state = s.withObject("topup-state");
                state.remove(List.of("pending", "tradability", "namedCashRotation"));
                state.put("scope", SrppStrategyAccountRules.SCOPE).put("coverage", "PARTIAL")
                        .put("verified", false).put("status", "PARTIAL").set("executionAccounts", accounts);
            });
            ObjectNode vector = f.sourceVector();
            vector.withObject("topup-state").put("coverage", "PARTIAL");
            JsonNode module = run(m, new DecisionInputCapturePort.Frozen(f.facts(), f.input(), vector,
                    f.assetSnapshotId(), f.assetGeneratedAt()));
            JsonNode direct = leg(module, "00881");
            if (tamper) assertThat(direct.path("blockingReasons").toString()).contains("D215_EXECUTION_ACCOUNT_UNAVAILABLE");
            else assertThat(direct.path("lots").asInt()).as(direct.toString()).isPositive();
            assertThat(planLeg(module).path("blockingReasons").toString()).contains("D223_BUDGET_PLAN_SOURCE_UNAVAILABLE");
        }
    }
    private static void seal(ObjectNode vector,String id,JsonNode body){vector.putObject(id).put("sourceId",id).put("revision",SrppJcs.hash(body)).put("capturedAt",AT.toString()).put("sha256",SrppJcs.hash(body)).put("coverage","COMPLETE").put("validation","VERIFIED");}
    private static DecisionInputCapturePort.Frozen frame(ObjectNode model,java.util.function.Consumer<ObjectNode> mutate){
        var policy=SrppReportFixtures.AUTHORITY.decision().policy();BigDecimal total=n("23000000");
        ObjectNode input=F.objectNode().put("ownerUserId",7).put("tradingDate",DAY.toString()).put("slot","12:00").put("capturedAt",AT.toString()),sources=input.putObject("sources"),vector=F.objectNode();
        sources.setAll((ObjectNode)SrppReportFixtures.frozen(7,AT,"12:00","SYNTHETIC_ONLY").input().path("sources"));sources.putObject("market:台股:2881").put("symbol","2881").put("market","台股").put("status","UNAVAILABLE").put("reason","SYNTHETIC_NO_SELLER_SOURCE");
        ObjectNode assets=sources.putObject("assets").put("generatedAt",AT.toString()).put("targetPriceComplete",true),snapshot=assets.putObject("snapshot").put("id",1).put("snapshotDate",DAY.toString()),live=assets.putObject("liveAssets").put("snapshotId",1).put("snapshotDate",DAY.toString());
        snapshot.putArray("funds");snapshot.put("totalFundValue","0");live.put("totalFundValue","0");ArrayNode deposits=snapshot.putArray("deposits");
        deposits.addObject().put("id",1).put("bankId",1).put("bankDisplayName","SYNTHETIC_BANK_A").put("depositDisplayName","定存").put("annualInterestRate","0").putNull("notes").put("currency","TWD").put("depositType","TERM_DEPOSIT").put("amount","3000000").put("originalAmount","3000000").put("estimatedAnnualInterest","0");
        deposits.addObject().put("id",2).put("bankId",2).put("bankDisplayName","SYNTHETIC_BANK_B").put("depositDisplayName","活存").put("annualInterestRate","0").putNull("notes").put("currency","TWD").put("depositType","SAVINGS").put("amount","7000000").put("originalAmount","7000000").put("estimatedAnnualInterest","0");
        ArrayNode stocks=snapshot.putArray("stocks"),holdings=live.putArray("stocks");BigDecimal bond=total.subtract(n("10120000"));int id=0;
        for(String code:List.of("0050","00881","00865B")){id++;String price=code.equals("0050")?"80":code.equals("00881")?"40":"10";BigDecimal value=code.equals("00865B")?bond:n(price).multiply(n("1000")),shares=value.divide(n(price));stocks.addObject().put("id",id).put("stockCode",code).put("market","台股").put("shares",shares.toPlainString()).put("currentValue",value.toPlainString());holdings.addObject().put("holdingId",id).put("stockCode",code).put("market","台股").put("shares",shares.toPlainString()).put("liveValue",value.toPlainString()).put("currentPrice",price).put("tradingDate",DAY.toString()).put("targetTradingDate",DAY.toString()).put("valuationSource","TARGET_SESSION_PRICE").put("source","SYNTHETIC_TEST").put("quoteStatus","LIVE").put("updatedAt",AT.toString());}
        for(ObjectNode node:List.of(snapshot,live)){node.put("totalDeposit","10000000").put("totalAssets",total.toPlainString()).put("totalStockValue",total.subtract(n("10000000")).toPlainString());}live.put("exchangeRate","33").put("liveTotalAssets",total.toPlainString()).put("liveStockValue",total.subtract(n("10000000")).toPlainString());
        ObjectNode classes=sources.putObject("classifications"),resolved=classes.putObject("resolvedStockClasses");resolved.put("0050:台股","STOCK").put("00881:台股","STOCK").put("00865B:台股","BOND");classes.putObject("resolvedFundClasses");
        sources.putObject("fx").put("sellRate","33").put("quoteStatus","LIVE").put("liveUpdateStatus","ACTIVE").put("source","BANK_OF_TAIWAN").put("baseCurrency","USD").put("quoteCurrency","TWD").put("date",DAY.toString()).put("polledAt",AT.toString());sources.putObject("subaccounts").put("status","PASS").put("reason","SYNTHETIC_KNOWN_SUBACCOUNTS_ONLY").put("emergencyValue","800000");sources.withObject("policy").put("bundleHash",policy.bundleHash());sources.putArray("ledger");sources.putArray("reservations");
        ObjectNode commitments=sources.putObject("report-reservations").put("verified",true).put("status","VERIFIED").put("coverage","COMPLETE").put("ownerUserId",7).put("tradingDate",DAY.toString()).put("policyBundleSha256",policy.bundleHash());commitments.putArray("rows");
        ObjectNode state=sources.putObject("topup-state").put("verified",true).put("status","VERIFIED").put("coverage","COMPLETE").put("ownerUserId",7).put("tradingDate",DAY.toString()).put("policyBundleSha256",policy.bundleHash());state.putObject("pending").put("verified",true).put("coverage","COMPLETE").putArray("orders");state.putObject("executionAccounts").putObject("CORE_D215").put("verified",true).put("ownerUserId",7).put("broker","國泰證券").put("subaccount","CORE_D215").put("accountFingerprint","SYNTHETIC_TEST_ONLY");for(String code:List.of("0050","00881"))state.withObject("tradability").putObject(code).put("verified",true).put("status","PASS");
        for(String code:List.of("VOO","0050","00881")){
            boolean us=code.equals("VOO");String market=us?"美股":"台股",price=us?"180":code.equals("0050")?"80":"40",high=us?"200":code.equals("0050")?"120":"80",low=us?"100":code.equals("0050")?"40":"35",quoteDay=us?DAY.minusDays(1).toString():DAY.toString();
            ObjectNode body=sources.putObject("market:"+market+":"+code).put("symbol",code).put("market",market).put("volumeUnit","SHARES").put("calendarVerified",true).put("lookbackComplete",true)
                    .put("calendarCoverageStart",DAY.minusDays(540).toString()).put("calendarCoverageEnd",DAY.minusDays(1).toString());
            body.putObject("quote").put("stockCode",code).put("market",market).put("price",price).put("tradingDate",quoteDay).put("quoteStatus",us?"VERIFIED_CLOSE":"LIVE").put("closed",us).put("source","SYNTHETIC_TEST").put("updatedAt",AT.toString()).put("volume","2000000").put("previousClose",price);
            ObjectNode radar=body.putObject("radar").put("generatedAt",AT.toString()).put("ruleVersion","TW_RULES_V28").put("actionPolicyVersion","EVIDENCE_GATE_V1"),stock=radar.putObject("stock").put("stockCode",code).put("market",market).put("price",price).put("quoteStatus",us?"VERIFIED_CLOSE":"LIVE").put("asOfDate",quoteDay).put("dataComplete",true).put("distributionAdjusted",true).put("action","ADD_CANDIDATE");stock.withObject("evidence").putObject("assetProfile").put("instrumentKind","EQUITY_ETF");
            ArrayNode sessions=body.putArray("completedSessions"),daily=body.putArray("daily"),ind=body.putArray("indicators");for(LocalDate d=DAY.minusDays(540);d.isBefore(DAY);d=d.plusDays(1)){if(d.getDayOfWeek().getValue()>5)continue;sessions.add(d.toString());daily.addObject().put("stockCode",code).put("market",market).put("tradingDate",d.toString()).put("trusted",true).put("highPrice",high).put("lowPrice",low).put("closePrice",price);ind.addObject().put("tradingDate",d.toString()).put("k","20").put("d","30").put("rsi5","30").put("bias10","-5").put("wr9","90");}
            body.set("priceOnlyDaily",daily.deepCopy());body.set("adjustedDaily",daily.deepCopy());body.put("priceOnlyBasisStatus","AVAILABLE").put("priceOnlyBasis",us?"STORED_PRICE_ONLY":"TW_SPLIT_STOCK_PRICE").put("adjustedBasisStatus","AVAILABLE");if(us){var data=new com.steven.assets.service.UsdFxPurchaseContext.MarketData("LIVE",n("33"),AT,"BANK_OF_TAIWAN",com.steven.assets.service.UsdFxPurchaseContext.HistoryRange.unavailable(DAY,DAY.minusDays(1),"SYNTHETIC_RANGE_NOT_USED"),null);var context=new com.steven.assets.service.UsdFxPurchaseContext("VOO","美股","USD",com.steven.assets.service.TradingRadarAssetProfileResolver.InstrumentKind.EQUITY_ETF,true,data,true);body.set("usdFxPurchase",SrppReportModuleCalculator.normalize(SrppReportFixtures.MAPPER.valueToTree(context)));}
            body.putArray("dividends").addObject().put("stockCode",code).put("market",market).put("source","SYNTHETIC_TEST").put("exDividendDate",DAY.minusDays(300).toString()).put("cashDividend","0").put("stockDividend","0");
            ObjectNode book=body.putObject("book").put("stockCode",code).put("market",market).put("available",true).put("marketStatus","OPEN").put("source","FUBON_BOOKS").put("sourceTime",AT.toString()).put("fetchedAt",AT.toString());ArrayNode levels=book.putArray("levels");for(int i=1;i<=5;i++){BigDecimal ask=n(price).add(n(price).compareTo(n("50"))<0?n(".01").multiply(BigDecimal.valueOf(i)):n(".05").multiply(BigDecimal.valueOf(i)));BigDecimal bid=n(price).subtract(n(price).compareTo(n("50"))<0?n(".01").multiply(BigDecimal.valueOf(i)):n(".05").multiply(BigDecimal.valueOf(i)));levels.addObject().put("level",i).put("askPrice",ask.toPlainString()).put("askVolumeLots",1).put("bidPrice",bid.toPlainString()).put("bidVolumeLots",1);}
        }
        mutate.accept(sources);for(String code:List.of("0050","00881","2881")){JsonNode market=sources.path("market:台股:"+code);if(market.path("quote").isObject()&&market.path("book").path("levels").size()==5)completeDirectQuote((ObjectNode)market);}
        sources.fields().forEachRemaining(e->{seal(vector,e.getKey(),e.getValue());if("UNAVAILABLE".equals(e.getValue().path("status").asText()))vector.withObject(e.getKey()).put("coverage","NONE").put("validation","UNAVAILABLE");});
        var yes=new DecisionFacts.Evidence("PASS","SYNTHETIC_TEST_ONLY");var no=new DecisionFacts.Evidence("UNAVAILABLE","NOT_USED");
        BigDecimal capturedBonds=BigDecimal.ZERO;for(JsonNode h:live.path("stocks"))if("BOND".equals(sources.path("classifications").path("resolvedStockClasses").path(h.path("stockCode").asText()+":"+h.path("market").asText()).asText()))capturedBonds=capturedBonds.add(n(h.path("liveValue").asText()));
        var facts=new DecisionFacts.Input(DAY,"12:00",AT,List.of(),total,n("10000000"),n("3000000"),capturedBonds,n("33"),yes,no,Map.of(),new DecisionFacts.Budget(0,0,0,true,BigDecimal.ZERO,Map.of(),BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO),yes,n("800000"));
        input.put("schemaVersion",1);input.set("facts",SrppReportModuleCalculator.normalize(SrppReportFixtures.MAPPER.valueToTree(facts)));
        return SrppSatelliteBuildFixtures.producerSatelliteSources(new DecisionInputCapturePort.Frozen(facts,input,vector,1,AT.toString()),model);
    }
    private static JsonNode run(ObjectNode model,DecisionInputCapturePort.Frozen f){ArrayNode modules=SrppReportModuleCalculator.calculateShared(f,SrppReportFixtures.AUTHORITY.decision().policy(),model,SrppReportFixtures.supported(),f.input().path("sources"));for(JsonNode m:modules)if(m.path("moduleId").asText().equals("STRATEGIC_BUY_GATES"))return m;throw new AssertionError();}
    private static JsonNode leg(JsonNode module,String code){for(JsonNode l:module.path("data").path("legs"))if(code.equals(l.path("symbol").asText()))return l;throw new AssertionError();}
    @Test void completeSourcesProducePositiveMediumCeilingsIncluding00881Above38(){ObjectNode m=model();var f=frame(m,s->{});JsonNode module=run(m,f);for(String code:List.of("0050","00881")){JsonNode l=leg(module,code);assertThat(l.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(l.path("lots").asInt()).isPositive();assertThat(l.path("receipts")).hasSize(14);assertThat(l.path("blockingReasons")).isEmpty();}assertThat(n(leg(module,"00881").path("limitPrice").asText())).isGreaterThan(n("38"));}
    @Test void targetSelectionUsesOriginalMarketFactsBeforeOrderFundingAndNeverAuthorizesTrade(){ObjectNode m=model();var f=frame(m,s->{((ObjectNode)s.path("topup-state")).put("verified",false).put("status","UNAVAILABLE");});var t=SrppReportMediumDipCalculator.targets(f,m);assertThat(t.ready()).isTrue();assertThat(t.selected()).isEqualTo("00881");assertThat(t.adjustment()).isCloseTo(SrppReserveAllocation.project(m,f.facts().totalAssets(),DAY).delta(),within(n(".000001")));assertThat(leg(run(m,f),"00881").path("lots").asInt()).isZero();}
    @Test void d239UnverifiedBrokerOrdersAreNeverReadOrBlocking(){ObjectNode m=model();var f=frame(m,s->((ObjectNode)s.path("topup-state").path("pending")).put("verified",false));JsonNode l=leg(run(m,f),"0050");JsonNode pending=null;for(JsonNode r:l.path("receipts"))if("PENDING".equals(r.path("ruleId").asText()))pending=r;assertThat(pending.path("status").asText()).isEqualTo("PASS");assertThat(pending.path("reason").asText()).isEqualTo(com.steven.assets.service.srpp.decision.SrppD239.REASON);assertThat(pending.path("inputRefs").toString()).isEqualTo("[\"policy\"]");assertThat(l.path("blockingReasons").toString()).doesNotContain("PENDING");assertThat(l.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");}
    /** Pre-D-239 bundle behavior is unchanged. */
    @Test void missingPendingDoesNotSkipPriceDepthOrThesisEvaluation(){ObjectNode m=model();((ObjectNode)m.path("execution_policy").path("self_managed_funding_d238")).put("pending_orders_never_required_all_legs_d239",false);var f=frame(m,s->((ObjectNode)s.path("topup-state").path("pending")).put("verified",false));JsonNode l=leg(run(m,f),"0050");assertThat(l.path("status").asText()).isEqualTo("BLOCKED");Map<String,String> statuses=new HashMap<>();l.path("receipts").forEach(r->statuses.put(r.path("ruleId").asText(),r.path("status").asText()));assertThat(statuses).containsEntry("D215_NAMED_PATH","PASS").containsEntry("QUOTE","PASS").containsEntry("DEPTH","PASS").containsEntry("THESIS","PASS").containsEntry("PENDING","UNAVAILABLE");assertThat(l.path("blockingReasons").toString()).doesNotContain("ANALYSIS_NOT_COMPLETED");}
    @Test void verifiedRadarWaitIsPreservedEvenWhenDrawdownQualifies(){ObjectNode m=model();var f=frame(m,s->((ObjectNode)s.path("market:台股:00881").path("radar").path("stock")).put("action","WAIT"));JsonNode l=leg(run(m,f),"00881");assertThat(l.path("lots").asInt()).isZero();assertThat(l.path("blockingReasons").toString()).contains("D215_RADAR_DIRECTION_BLOCK");}
    @Test void activePriorRecommendationIsNotReusedOrTreatedAsZero(){ObjectNode m=model();var f=frame(m,s->((ArrayNode)s.path("report-reservations").path("rows")).addObject().put("reservationId","prior-medium").put("status","ACTIVE").put("action","BUY").put("symbol","00881").put("market","台股").put("currency","TWD").put("amount","40000").put("fees","60"));JsonNode l=leg(run(m,f),"00881");assertThat(l.path("lots").asInt()).isZero();assertThat(l.path("blockingReasons").toString()).contains("D215_PRIOR_REPORT_BUY_ALREADY_RESERVED");}
    @Test void alteredFrozenOriginalCannotBeAdoptedWithAnOldSourceHash(){ObjectNode m=model();var f=frame(m,s->{});ObjectNode changed=f.input();changed.withObject("/sources/market:台股:00881/quote").put("price","30");var tampered=new DecisionInputCapturePort.Frozen(f.facts(),changed,f.sourceVector(),1,AT.toString());assertThat(leg(run(m,tampered),"00881").path("status").asText()).isEqualTo("BLOCKED");}
    @Test void targetTieCannotInventAnAllocation(){ObjectNode m=model();var f=frame(m,s->{((ObjectNode)s.path("market:台股:0050").path("quote")).put("price","48.88888888888888888888888888888889");});assertThat(SrppReportMediumDipCalculator.targets(f,m).ready()).isFalse();}
    @Test void finalPriceAndDepthRemainFreshnessBound(){ObjectNode m=model();var f=frame(m,s->((ObjectNode)s.path("market:台股:0050").path("book")).put("sourceTime",AT.minusSeconds(3600).toString()));JsonNode l=leg(run(m,f),"0050");assertThat(l.path("lots").asInt()).isZero();assertThat(l.path("blockingReasons").toString()).contains("OPPOSITE_BEST_FIVE_STALE");}
    @Test void d144MissingOfficialSourceTightensLimitWithoutChangingQualifiedQuantity(){ObjectNode m=model();var f=frame(m,s->((ObjectNode)s.path("topup-state")).remove("tradability"));JsonNode module=run(m,f),l=leg(module,"00881");assertThat(l.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(l.path("lots").asInt()).isEqualTo(5);assertThat(l.path("limitPrice").asText()).isEqualTo("40.01");assertThat(SrppReportMediumDipCalculator.independent(module,l)).isTrue();}
    @Test void d144ConfirmedBanStillBlocks(){ObjectNode m=model();var f=frame(m,s->((ObjectNode)s.path("topup-state").path("tradability").path("00881")).put("status","BLOCKED"));JsonNode l=leg(run(m,f),"00881");assertThat(l.path("lots").asInt()).isZero();assertThat(l.path("blockingReasons").toString()).contains("D144_OFFICIAL_TRADABILITY_BLOCK");}
    @Test void missingVerifiedSplitBasisIsNotReplacedWithRawHistory(){ObjectNode m=model();var f=frame(m,s->((ObjectNode)s.path("market:台股:00881")).put("priceOnlyBasisStatus","UNAVAILABLE"));assertThat(leg(run(m,f),"00881").path("blockingReasons").toString()).contains("D215_SPLIT_PRICE_BASIS_UNAVAILABLE");}
    @Test
    void namedWindowIgnoresDirtBeforeBoundaryAndOnConfirmedClosures() {
        ObjectNode model = model();
        var f = frame(model, sources -> {
            ObjectNode market = (ObjectNode) sources.path("market:台股:00881");
            ArrayNode prices = (ArrayNode) market.path("priceOnlyDaily");
            ((ObjectNode) prices.get(0)).put("trusted", false).remove("highPrice");

            LocalDate confirmedClosure = DAY.minusDays(2);
            ArrayNode sessions = (ArrayNode) market.path("completedSessions");
            sessions.remove(indexOfDate(sessions, confirmedClosure, false));
            ObjectNode closurePrice = (ObjectNode) prices.get(indexOfDate(prices, confirmedClosure, true));
            closurePrice.put("trusted", false).remove("highPrice");
        });
        assertThat(namedReceipt(leg(run(model, f), "00881")).path("status").asText()).isEqualTo("PASS");
    }

    @Test
    void namedWindowRejectsMissingUnverifiedOrDuplicateRequiredPrices() {
        ObjectNode model = model();
        LocalDate windowBoundary = DAY.minusDays(1).minusWeeks(52);
        for (String defect : List.of("missing-session", "untrusted-boundary", "duplicate", "wrong-market", "future")) {
            var f = frame(model, sources -> {
                ArrayNode prices = (ArrayNode) sources.path("market:台股:00881").path("priceOnlyDaily");
                int latest = prices.size() - 1;
                switch (defect) {
                    case "missing-session" -> prices.remove(latest);
                    case "untrusted-boundary" -> ((ObjectNode) prices.get(indexOfDate(prices, windowBoundary, true))).put("trusted", false);
                    case "duplicate" -> prices.add(prices.get(latest).deepCopy());
                    case "wrong-market" -> ((ObjectNode) prices.get(latest)).put("market", "美股");
                    case "future" -> ((ObjectNode) prices.get(latest)).put("tradingDate", DAY.toString());
                    default -> throw new AssertionError(defect);
                }
            });
            JsonNode receipt = namedReceipt(leg(run(model, f), "00881"));
            assertThat(receipt.path("reason").asText()).as(defect).isEqualTo(
                    defect.equals("future") ? "D215_FUTURE_COMPLETED_PRICE" : "D215_PRICE_HISTORY_UNVERIFIED");
        }
    }

    @Test
    void namedWindowRejectsUnconfirmedCalendarCoverageEvenWithPrices() {
        ObjectNode model = model();
        var f = frame(model, sources -> ((ObjectNode) sources.path("market:台股:00881"))
                .put("calendarCoverageEnd", DAY.minusDays(2).toString()));
        assertThat(namedReceipt(leg(run(model, f), "00881")).path("reason").asText())
                .isEqualTo("D215_COMPLETED_SESSION_UNVERIFIED");
    }

    private static JsonNode namedReceipt(JsonNode leg) {
        for (JsonNode receipt : leg.path("receipts")) {
            if ("D215_NAMED_PATH".equals(receipt.path("ruleId").asText())) return receipt;
        }
        throw new AssertionError("missing named path receipt");
    }

    private static int indexOfDate(ArrayNode values, LocalDate date, boolean prices) {
        for (int index = 0; index < values.size(); index++) {
            JsonNode node = values.get(index);
            if (date.toString().equals((prices ? node.path("tradingDate") : node).asText())) return index;
        }
        throw new AssertionError("missing fixture date " + date);
    }

    @Test void exportCompleteSyntheticEnvelopeForIndependentConsumerVerification()throws Exception{exportEnvelope(false);}
    @Test void exportIndependentPlanEnvelopeWhenD215Zero()throws Exception{exportEnvelope(true);}
    private void exportEnvelope(boolean planCase)throws Exception{
        ObjectNode model=model();var f=frame(model,s->{if(planCase)planSources(s,model);if(model.path("execution_policy").path("named_cash_rotation_d223").has("sell_radar_actions"))sellerSources(s);});var authority=SrppReportFixtures.AUTHORITY;ObjectNode input=f.input(),vector=f.sourceVector();
        ObjectNode state=new UnavailableSrppReportConsumerState().read(7,"Codex",DAY,"12:00");input.set("stateBefore",state);input.withObject("sources").set("core-state",state);seal(vector,"core-state",state);vector.withObject("core-state").put("coverage","NONE").put("validation","UNAVAILABLE");
        ObjectNode revision=authority.revision("SYNTHETIC_D215_TEST_ONLY");input.set("authority",revision);String swagger=new String(getClass().getResourceAsStream("/srpp/9090-api-swagger.md").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);String swaggerHash=SrppJcs.sha256Hex(swagger);input.withObject("/sources/swagger").put("sha256",swaggerHash);seal(vector,"swagger",input.path("sources").path("swagger"));
        // The D236 core module records this missing source even when the tested D215 legs are complete.
        ObjectNode missingExit=input.withObject("sources").putObject("zero-target-exit-state").put("status","UNAVAILABLE").put("reason","SYNTHETIC_D215_NO_EXIT_LEDGER");
        seal(vector,"zero-target-exit-state",missingExit);vector.withObject("zero-target-exit-state").put("coverage","NONE").put("validation","UNAVAILABLE");
        var complete=new DecisionInputCapturePort.Frozen(f.facts(),input,vector,1,AT.toString());ArrayNode shared=SrppReportModuleCalculator.calculateShared(complete,authority.decision().policy(),model,SrppReportFixtures.supported(),input.path("sources"));ObjectNode core=SrppReportModuleCalculator.calculateCore(complete,model,state,"Codex");ArrayNode modules=SrppReportModuleCalculator.compose(shared,core);
        ObjectNode envelope=F.objectNode().put("schemaVersion",1).put("status","FINAL").put("calculationRunId",UUID.randomUUID().toString()).put("sharedCalculationId",UUID.randomUUID().toString()).put("executionScope","REPORT_RECOMMENDATION_ONLY").put("tradeAuthorization",false).put("placesOrders",false);envelope.putObject("identity").put("ownerUserId",7).put("consumer","Codex").put("tradingDate",DAY.toString()).put("reportSlot","12:00").put("policyBundleSha256",authority.decision().policy().bundleHash()).put("swaggerSha256",swaggerHash);envelope.set("authorityRevision",revision);
        String jcs=SrppJcs.canonicalize(input);envelope.putObject("inputSnapshot").put("capturedAt",AT.toString()).put("assetGeneratedAt",AT.toString()).put("assetSnapshotId",1).put("valuationCaptureId",UUID.randomUUID().toString()).put("inputBundleJcs",jcs).put("inputSnapshotSha256",SrppJcs.sha256Hex(jcs)).set("sourceVector",vector);envelope.set("modules",modules);Map<String,Integer> counts=new HashMap<>();modules.forEach(r->counts.merge(r.path("status").asText(),1,Integer::sum));envelope.putObject("coverage").put("requestedCount",12).put("completeCount",counts.getOrDefault("COMPLETE",0)).put("partialCount",counts.getOrDefault("PARTIAL",0)).put("unavailableCount",counts.getOrDefault("UNAVAILABLE",0)).put("notEvaluatedCount",counts.getOrDefault("NOT_EVALUATED",0));envelope.put("contentSha256",SrppJcs.hash(envelope));String raw=SrppJcs.canonicalize(envelope);SrppReportEnvelopeValidator.validate(raw);
        java.nio.file.Path dir=java.nio.file.Path.of(planCase?"target/named-plan-synthetic":"target/medium-dip-synthetic");java.nio.file.Files.createDirectories(dir);java.nio.file.Files.writeString(dir.resolve("report.json"),raw);java.nio.file.Files.writeString(dir.resolve("assets.json"),SrppReportFixtures.MAPPER.writeValueAsString(directAssets(input.path("sources").path("assets"))));for(String code:List.of("0050","00881")){java.nio.file.Files.writeString(dir.resolve("quote-"+code+".json"),SrppReportFixtures.MAPPER.writeValueAsString(directAssets(input.path("sources").path("market:台股:"+code).path("quote"))));java.nio.file.Files.writeString(dir.resolve("radar-"+code+".json"),SrppJcs.canonicalize(input.path("sources").path("market:台股:"+code).path("radar")));}if(planCase){JsonNode strategic=run(model,complete);assertThat(leg(strategic,"00881").path("lots").asInt()).isZero();JsonNode adopted=null;for(JsonNode l:strategic.path("data").path("legs"))if(SrppReportMediumDipCalculator.PLAN_STRATEGY.equals(l.path("strategy").asText()))adopted=l;assertThat(adopted).isNotNull();assertThat(adopted.path("lots").asInt()).withFailMessage(adopted.toPrettyString()).isPositive();}else assertThat(leg(run(model,complete),"00881").path("lots").asInt()).isPositive();
        if(model.path("execution_policy").path("named_cash_rotation_d223").has("sell_radar_actions")){JsonNode sell=leg(run(model,complete),"2881");assertThat(sell.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");java.nio.file.Files.writeString(dir.resolve("quote-2881.json"),SrppReportFixtures.MAPPER.writeValueAsString(directAssets(input.path("sources").path("market:台股:2881").path("quote"))));java.nio.file.Files.writeString(dir.resolve("radar-2881.json"),SrppJcs.canonicalize(input.path("sources").path("market:台股:2881").path("radar")));}
    }

    private static JsonNode planLeg(JsonNode module){for(JsonNode l:module.path("data").path("legs"))if(SrppReportMediumDipCalculator.PLAN_STRATEGY.equals(l.path("strategy").asText()))return l;throw new AssertionError("missing plan leg");}
    @Test void independentPlanMissingLedgerDoesNotLeaveOtherConditionsUnevaluated(){ObjectNode m=model();JsonNode l=planLeg(run(m,frame(m,s->planSources(s,m))));assertThat(l.path("lots").asInt()).isPositive();var f=frame(m,s->{planSources(s,m);((ObjectNode)s.path("topup-state")).remove("namedCashRotation");});JsonNode blocked=planLeg(run(m,f));assertThat(blocked.path("lots").asInt()).isZero();assertThat(blocked.path("receipts").size()).isGreaterThanOrEqualTo(14);assertThat(blocked.path("receipts").toString()).contains("D223_BUDGET_PLAN_SOURCE_UNAVAILABLE");}
    @Test void independentPlanUsesRemainingLifetimeBudgetIncludingFeesAndAllowsDifferentRadarTick(){ObjectNode m=model();var f=frame(m,s->{planSources(s,m);ObjectNode fill=(ObjectNode)s.path("topup-state").path("namedCashRotation").path("fills").path("rows").get(0);fill.put("shares","8000").put("amount","320000").put("fees","456");((ObjectNode)s.path("market:台股:00881").path("radar").path("stock")).put("price","40.02");});JsonNode l=planLeg(run(m,f));assertThat(l.path("lots").asInt()).withFailMessage(l.toPrettyString()).isEqualTo(1);assertThat(new BigDecimal(l.path("amount").asText()).add(new BigDecimal(l.path("fees").asText()))).isLessThanOrEqualTo(new BigDecimal("79544"));}
    @Test void positiveD215HasOnlyCurrentReportPriorityWithoutConsumingPlanLedger(){ObjectNode m=model();var f=frame(m,s->{planSources(s,m);for(String code:List.of("0050","00881"))for(JsonNode row:s.path("market:台股:"+code).path("priceOnlyDaily"))((ObjectNode)row).put("closePrice","150").put("highPrice","150");});JsonNode module=run(m,f),plan=planLeg(module);assertThat(leg(module,"00881").path("lots").asInt()).isPositive();assertThat(plan.path("lots").asInt()).isZero();assertThat(plan.path("blockingReasons").toString()).contains("D215_CURRENT_REPORT_CROSS_PATH_DUPLICATE_BUY");for(JsonNode r:plan.path("receipts"))if("D223_PLAN_BUDGET".equals(r.path("ruleId").asText()))assertThat(r.path("values").toString()).contains("40057");}

    private static void planSources(ObjectNode s,ObjectNode model){
        ObjectNode top=(ObjectNode)s.path("topup-state");ObjectNode account=top.withObject("executionAccounts").withObject("CORE_D215").deepCopy();account.put("subaccount","CORE_D226_BUY");top.withObject("executionAccounts").set("CORE_D226_BUY",account);
        String plan=model.path("execution_policy").path("named_cash_rotation_d223").path("plan_id").asText();ObjectNode ledger=top.putObject("namedCashRotation").put("verified",true).put("coverage","COMPLETE").put("planId",plan).put("source_ref","synthetic:complete-plan-ledger");ObjectNode fills=ledger.putObject("fills").put("verified",true).put("coverage","COMPLETE").put("startDate","2026-11-18").put("endDate",DAY.toString());fills.putArray("rows").addObject().put("fillId","prior-1").put("planId",plan).put("symbol","00881").put("market","台股").put("side","BUY").put("confirmed",true).put("tradeDate","2026-11-18").put("shares","1000").put("price","40").put("amount","40000").put("fees","57").put("source_ref","synthetic:confirmed-prior-fill");
        for(String code:List.of("0050","00881")){ObjectNode body=(ObjectNode)s.path("market:台股:"+code);for(JsonNode row:body.path("priceOnlyDaily"))((ObjectNode)row).put("closePrice",code.equals("0050")?"85":"42").put("highPrice",code.equals("0050")?"85":"42");}
    }

    private static JsonNode directAssets(JsonNode source){
        ObjectNode result=source.deepCopy();java.util.Set<String> numeric=Set.of("amount","originalAmount","annualInterestRate","estimatedAnnualInterest","shares","currentValue","liveValue","currentPrice","exchangeRate","totalDeposit","totalFundValue","totalStockValue","totalAssets","liveTotalAssets","liveStockValue","price","previousClose","openPrice","highPrice","lowPrice","buyPrice","sellPrice","volume","size","bidPrice","askPrice","bidVolumeLots","askVolumeLots");
        convertDirect(result,numeric);return result;
    }
    private static void convertDirect(JsonNode value,Set<String> numeric){if(value.isArray()){value.forEach(v->convertDirect(v,numeric));return;}if(!value.isObject())return;ObjectNode o=(ObjectNode)value;List<String> keys=new ArrayList<>();o.fieldNames().forEachRemaining(keys::add);for(String key:keys){JsonNode v=o.path(key);if(numeric.contains(key)&&v.isTextual())o.set(key,F.numberNode(new BigDecimal(v.asText())));else convertDirect(v,numeric);}}

    @Test void d222UsesExactlyTheLast252VooSessionsEvenWhenRadarHasMoreHistory() {
        ObjectNode model = model();
        assertThat(model.path("execution_policy").path("strategic_buy_high_gate_d188")
                .path("position_sessions").asInt()).isEqualTo(252);
        var extended = frame(model, sources -> {
            ObjectNode voo = (ObjectNode) sources.path("market:美股:VOO");
            ArrayNode sessions = voo.withArray("completedSessions"), rows = voo.withArray("adjustedDaily");
            while (sessions.size() > 320) sessions.remove(0);
            while (rows.size() > 320) rows.remove(0);
            ((ObjectNode) rows.get(67)).put("lowPrice", "1").put("highPrice", "900");
        });
        var targets = SrppReportMediumDipCalculator.targets(extended, model);
        assertThat(targets.ready()).isTrue();
        assertThat(targets.ranges().get("VOO")[0]).isEqualByComparingTo("100");
        assertThat(targets.ranges().get("VOO")[1]).isEqualByComparingTo("200");

        var shortWindow = frame(model, sources -> {
            ArrayNode sessions = ((ObjectNode) sources.path("market:美股:VOO")).withArray("completedSessions");
            while (sessions.size() > 251) sessions.remove(0);
        });
        var missing = SrppReportMediumDipCalculator.targets(shortWindow, model);
        assertThat(missing.ready()).isFalse();
        assertThat(missing.reason()).contains("COMPLETED_CLOSES_UNVERIFIED:VOO");
    }

    @Test void missingFxPreferenceCannotBeInferredFromRadarAddOrCurrentSpot(){ObjectNode m=model();var f=frame(m,s->((ObjectNode)s.path("market:美股:VOO")).remove("usdFxPurchase"));var selected=SrppReportMediumDipCalculator.targets(f,m);assertThat(selected.ready()).isFalse();assertThat(selected.reason()).contains("FX_SELECTION_CONTEXT_UNAVAILABLE");}
    @Test void vooPriceOnlyAndFxDoNotReplaceRequiredD222TotalReturnBasis() {
        ObjectNode model = model();
        var frozen = frame(model, sources -> {
            ObjectNode voo = (ObjectNode) sources.path("market:美股:VOO");
            voo.put("adjustedBasisStatus", "UNAVAILABLE");
            voo.remove("adjustedDaily");
        });
        var result = SrppReportMediumDipCalculator.targets(frozen, model);
        assertThat(result.ready()).isFalse();
        assertThat(result.selected()).isNull();
        assertThat(result.reason()).contains("D222_ADJUSTED_PRICE_BASIS_UNAVAILABLE:VOO");
    }

    @Test void vooMalformedPriceOnlyDateBecomesAnFxBasisGap() {
        ObjectNode model = model();
        var frozen = frame(model, sources -> {
            ObjectNode price = (ObjectNode) sources.path("market:美股:VOO").path("priceOnlyDaily").get(0);
            price.put("tradingDate", "synthetic-malformed");
        });
        var result = SrppReportMediumDipCalculator.targets(frozen, model);
        assertThat(result.ready()).isFalse();
        assertThat(result.selected()).isNull();
        assertThat(result.reason()).contains("D222_FX_PRICE_EXCEPTION_BASIS_UNAVAILABLE:VOO");
    }

    @Test void highFxWithoutOwnPriceExceptionExcludesVooEvenWhenItsRangePositionIsLowest(){ObjectNode m=model();var f=frame(m,s->{ObjectNode voo=(ObjectNode)s.path("market:美股:VOO");voo.withObject("quote").put("price","191");voo.withObject("/radar/stock").put("price","191");for(String key:List.of("adjustedDaily","priceOnlyDaily"))for(JsonNode r:voo.path(key))((ObjectNode)r).put("lowPrice","190").put("highPrice","200").put("closePrice","191");});var selected=SrppReportMediumDipCalculator.targets(f,m);assertThat(selected.ready()).isTrue();assertThat(selected.selected()).isEqualTo("00881");}

    private static void sellerSources(ObjectNode sources){
        ObjectNode assets=(ObjectNode)sources.path("assets"),snapshot=(ObjectNode)assets.path("snapshot"),live=(ObjectNode)assets.path("liveAssets");BigDecimal value=n("1260000");
        ObjectNode bond=(ObjectNode)snapshot.path("stocks").get(2),liveBond=(ObjectNode)live.path("stocks").get(2);BigDecimal next=n(bond.path("currentValue").asText()).subtract(value);bond.put("currentValue",next.toPlainString()).put("shares",next.divide(n("10")).toPlainString());liveBond.put("liveValue",next.toPlainString()).put("shares",next.divide(n("10")).toPlainString());
        ObjectNode held=((ArrayNode)snapshot.path("stocks")).addObject().put("id",4).put("stockCode","2881").put("market","台股").put("shares","9000").put("currentValue","1260000").put("brokerId",10).put("brokerDisplayName","富邦證券");((ArrayNode)live.path("stocks")).addObject().put("holdingId",4).put("stockCode","2881").put("market","台股").put("shares","9000").put("liveValue","1260000").put("currentPrice","140").put("tradingDate",DAY.toString()).put("targetTradingDate",DAY.toString()).put("valuationSource","TARGET_SESSION_PRICE").put("source","SYNTHETIC_TEST").put("quoteStatus","LIVE").put("updatedAt",AT.toString());
        sources.withObject("/classifications/resolvedStockClasses").put("2881:台股","STOCK");ObjectNode state=(ObjectNode)sources.path("topup-state"),account=state.withObject("executionAccounts").putObject("CORE_D226").put("verified",true).put("ownerUserId",7).put("brokerId",10).put("broker","富邦證券").put("subaccount","CORE_D226").put("accountFingerprint","SYNTHETIC_FUBON_ONLY");account.putObject("costs").put("verified",true).put("brokerageRate","0.001425").put("minimumFeeTwd","20").put("sellTaxRate","0.003").put("source_ref","SYNTHETIC_EXECUTION_COSTS_ONLY");
        state.putObject("sellablePositions").put("verified",true).put("coverage","COMPLETE").putArray("rows").addObject().put("holdingId",4).put("symbol","2881").put("market","台股").put("brokerId",10).put("accountFingerprint","SYNTHETIC_FUBON_ONLY").put("settledShares","9000").put("sellableShares","9000").put("source_ref","SYNTHETIC_OFFICIAL_POSITION_ONLY");state.withObject("tradability").putObject("2881").put("verified",true).put("status","PASS");state.withObject("rotationCooldown").putObject("2881").put("verified",true).put("coverage","COMPLETE").put("scope","OWNER_ALL_BROKERS_SAME_SYMBOL_DIRECTION").put("symbol","2881").put("market","台股").put("side","SELL").put("coverageStart",DAY.minusDays(30).toString()).put("coverageEnd",DAY.toString()).put("source_ref","SYNTHETIC_COMPLETE_COOLDOWN_ONLY").putArray("rows");
        ObjectNode plan=state.withObject("rotationExit").putObject("2881").put("verified",true).put("planId",SrppNamedRadarSellCalculator.PLAN_ID).put("source_ref","SYNTHETIC_BASELINE_ONLY");plan.putObject("baselineSnapshot").put("id",2).put("snapshotDate",DAY.minusDays(10).toString()).putArray("stocks").add(held.deepCopy());plan.putObject("fills").put("verified",true).put("coverage","COMPLETE").putArray("rows");
        ObjectNode market=(ObjectNode)sources.path("market:台股:0050").deepCopy();market.put("symbol","2881");ObjectNode q=market.withObject("quote");q.put("stockCode","2881").put("price","140").put("previousClose","141").put("buyPrice","139.5").put("sellPrice","140.5");ObjectNode stock=market.withObject("/radar/stock");stock.put("stockCode","2881").put("price","140").put("action","EXIT_CANDIDATE");stock.withObject("/evidence/assetProfile").put("instrumentKind","STOCK");for(String key:List.of("daily","adjustedDaily","priceOnlyDaily"))for(JsonNode row:market.path(key))((ObjectNode)row).put("stockCode","2881").put("highPrice","146").put("lowPrice","130").put("closePrice","140");for(JsonNode row:market.path("dividends"))((ObjectNode)row).put("stockCode","2881");ObjectNode book=market.withObject("book");book.put("stockCode","2881");ArrayNode levels=book.putArray("levels"),bids=q.putArray("bidLevels"),asks=q.putArray("askLevels");for(int i=1;i<=5;i++){String bid=dec(n("140").subtract(n(".5").multiply(BigDecimal.valueOf(i)))),ask=dec(n("140").add(n(".5").multiply(BigDecimal.valueOf(i))));levels.addObject().put("level",i).put("bidPrice",bid).put("bidVolumeLots",1).put("askPrice",ask).put("askVolumeLots",1);bids.addObject().put("price",bid).put("size",1);asks.addObject().put("price",ask).put("size",1);}q.set("quoteDetail",book.deepCopy());q.putObject("marketData").set("quoteDetail",book.deepCopy());sources.set("market:台股:2881",market);
    }
    private static String dec(BigDecimal n){return n.stripTrailingZeros().toPlainString();}

    private static void completeDirectQuote(ObjectNode market){ObjectNode q=market.withObject("quote"),book=market.withObject("book");String code=market.path("symbol").asText();q.put("stockName","SYNTHETIC_"+code).put("openPrice",q.path("price").asText()).put("highPrice",q.path("price").asText()).put("lowPrice",q.path("price").asText()).putNull("priceChange").putNull("changePercent").putNull("premiumDiscountPct");book.put("stockName","SYNTHETIC_"+code).put("supported",true).putNull("message");ArrayNode bids=q.putArray("bidLevels"),asks=q.putArray("askLevels");for(JsonNode row:book.path("levels")){bids.addObject().set("price",row.path("bidPrice"));((ObjectNode)bids.get(bids.size()-1)).set("size",row.path("bidVolumeLots"));asks.addObject().set("price",row.path("askPrice"));((ObjectNode)asks.get(asks.size()-1)).set("size",row.path("askVolumeLots"));}q.set("buyPrice",book.path("levels").get(0).path("bidPrice"));q.set("sellPrice",book.path("levels").get(0).path("askPrice"));q.set("quoteDetail",book.deepCopy());q.withObject("marketData").set("quoteDetail",book.deepCopy());q.putNull("dividendHistory").putNull("fubonSupported").putNull("fubonAvailable").putNull("fubonMessage").putNull("fubonReceivedAt").putNull("fubonBatchId").putNull("fubonResponseStatus").putNull("fubonFailureReason").putNull("fubonReturnedOrderBook");}

}
