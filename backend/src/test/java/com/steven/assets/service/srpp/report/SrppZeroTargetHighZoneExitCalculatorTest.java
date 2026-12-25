package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.srpp.SrppJcs;
import java.time.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class SrppZeroTargetHighZoneExitCalculatorTest {
    static final JsonNodeFactory J=JsonNodeFactory.instance;
    static ObjectNode fixture(boolean us)throws Exception{
        try(var stream=SrppZeroTargetHighZoneExitCalculatorTest.class.getResourceAsStream("/srpp/d236-raw-synthetic-"+(us?"us":"tw")+".json")){return (ObjectNode)new com.fasterxml.jackson.databind.ObjectMapper().readTree(stream);}
    }
    static SrppZeroTargetExitContext context(ObjectNode x)throws Exception{return context(x,false);}
    /** legacy=true replays a pre-D-239 bundle, where unfilled broker orders were still read. */
    static SrppZeroTargetExitContext context(ObjectNode x,boolean legacy)throws Exception{
        ObjectNode model=(ObjectNode)SrppReportFixtures.AUTHORITY.model().deepCopy();if(legacy)model.withObject("execution_policy").withObject("self_managed_funding_d238").put("pending_orders_never_required_all_legs_d239",false);model.put("decision","D-236").put("policy_version","2.78.0");model.withObject("execution_policy").set("zero_target_high_zone_exit_d236",x.path("model").path("execution_policy").path("zero_target_high_zone_exit_d236"));
        boolean us=x.path("identity").path("market").asText().equals("US");String date=x.path("identity").path(us?"sessionDate":"tradingDate").asText();Instant at=Instant.parse(x.path("capturedAt").asText());String rawModel=model.toString();ObjectNode manifest=J.objectNode().put("schema_version",1).put("decision","D-236").put("policy_version","2.78.0").put("model_version","3.25.0");manifest.putObject("files").put("assumptions/model_inputs.json",SrppJcs.sha256Hex(rawModel));String hash=SrppJcs.hash(manifest);manifest.put("POLICY_BUNDLE_SHA256",hash);
        ObjectNode sources=x.withObject("sources");sources.set("policy",J.objectNode().put("bundleHash",hash).put("rawModelBytes",rawModel).put("rawManifestBytes",manifest.toString()).put("modelInputsSha256",SrppJcs.sha256Hex(rawModel)).put("policyManifestSha256",SrppJcs.sha256Hex(manifest.toString())));
        for(String key:List.of("zero-target-exit-state","report-reservations"))sources.withObject(key).put("policyBundleSha256",hash);
        sources=(ObjectNode)SrppReportModuleCalculator.normalize(sources);ObjectNode vector=J.objectNode();for(var e:sources.properties()){String digest=SrppJcs.hash(e.getValue());vector.putObject(e.getKey()).put("sourceId",e.getKey()).put("revision",digest).put("sha256",digest).put("capturedAt",at.toString()).put("coverage","COMPLETE").put("validation","VERIFIED");}
        return new SrppZeroTargetExitContext(model,sources,vector,7,LocalDate.parse(date),at,us?"美股":"台股",us?"22:45":"12:00",hash);
    }
    @Test void nativeTaiwanAndUsFirstBatchHaveActualPositiveCeilings()throws Exception{
        for(boolean us:List.of(false,true)){var c=context(fixture(us));JsonNode result=SrppZeroTargetHighZoneExitCalculator.calculate(c),leg=result.path("legs").get(0);assertThat(leg.path("blockingReasons").toString()).isEqualTo("[]");assertThat(leg.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(leg.path("units").asText()).isEqualTo("300");assertThat(leg.path("currency").asText()).isEqualTo(us?"USD":"TWD");
            String out=System.getProperty("srpp.d236.core.export");if(out!=null){Path dir=Path.of(out);Files.createDirectories(dir);ObjectNode wire=J.objectNode();wire.set("result",result);wire.set("sources",c.sources());wire.set("sourceVector",c.sourceVector());wire.set("model",SrppReportModuleCalculator.normalize(c.model()));wire.put("ownerUserId",c.ownerUserId()).put("tradingDate",c.date().toString()).put("capturedAt",c.capturedAt().toString()).put("market",c.market()).put("policyBundleSha256",c.policyHash()).put("synthetic",true);Files.writeString(dir.resolve(us?"core-us.json":"core-tw.json"),SrppJcs.canonicalize(wire)+"\n");}
        }
    }
    @Test void taiwanNoonExitUsesExactLotsAndDefaultFinalAge() throws Exception {
        for (String volume : List.of("599000", "599001", "600000", "1000000", "1500000", "599")) {
            ObjectNode raw = fixture(false);
            ObjectNode market = raw.withObject("sources").withObject("market:台股:2881").put("volumeUnit", "SHARES");
            if (volume.equals("599")) market.remove("volumeUnit");
            market.withObject("quote").put("updatedAt","2026-11-26T11:49:59").put("volume",volume).put("previousClose","99");
            JsonNode leg = SrppZeroTargetHighZoneExitCalculator.calculate(context(raw)).path("legs").get(0);
            if (volume.equals("599000")) {
                assertThat(leg.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");
            } else {
                assertThat(leg.path("blockingReasons").toString()).contains("QUOTE_STALE");
            }
        }
    }
    @Test void taiwanLocalQuoteClockRetainsFutureAndStalenessChecks() throws Exception {
        for (String time : List.of("12:00:00.000000000", "12:00:01", "09:00:00", "bad")) {
            ObjectNode raw = fixture(false);
            raw.withObject("sources").withObject("market:台股:2881").withObject("quote")
                    .put("updatedAt", "2026-11-26T" + time);
            JsonNode leg = SrppZeroTargetHighZoneExitCalculator.calculate(context(raw)).path("legs").get(0);
            if (time.startsWith("12:00:00")) {
                assertThat(leg.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");
            } else {
                assertThat(leg.path("status").asText()).isEqualTo("BLOCKED");
                assertThat(leg.path("blockingReasons").toString()).contains(
                        time.startsWith("09:") ? "QUOTE_STALE" : "TIMESTAMP_UNVERIFIED");
            }
        }
    }
    @Test void unavailableUsStateReportsOneBlockingReasonAndRetainsEveryGateReceipt()throws Exception{
        var context=context(fixture(true));
        ((ObjectNode)context.sourceVector().path("zero-target-exit-state"))
                .put("coverage","NONE").put("validation","UNAVAILABLE");

        JsonNode result=SrppZeroTargetHighZoneExitCalculator.calculate(context);
        assertThat(result.path("coverage").asText()).isEqualTo("PARTIAL");
        JsonNode leg=result.path("legs").get(0);
        assertThat(leg.path("status").asText()).isEqualTo("BLOCKED");
        assertThat(leg.path("units").asText()).isEqualTo("0");
        for(String field:List.of("amount","limitPrice","fees"))assertThat(leg.path(field).isNull()).as(field).isTrue();

        String sharedReason="D236_SOURCE_UNAVAILABLE:zero-target-exit-state";
        List<String> reasons=new ArrayList<>();
        leg.path("blockingReasons").forEach(reason->reasons.add(reason.asText()));
        assertThat(reasons).doesNotHaveDuplicates().contains(sharedReason);

        List<String> affectedRules=new ArrayList<>();
        for(JsonNode receipt:leg.path("receipts")){
            if(!sharedReason.equals(receipt.path("reason").asText()))continue;
            assertThat(receipt.path("status").asText()).isEqualTo("UNAVAILABLE");
            affectedRules.add(receipt.path("ruleId").asText());
        }
        // D-239: PENDING is a policy receipt and never reads the unavailable state.
        assertThat(affectedRules).doesNotHaveDuplicates().contains("POSITION","EXECUTION_ACCOUNT").doesNotContain("PENDING");
        JsonNode pending=null;for(JsonNode receipt:leg.path("receipts"))if("PENDING".equals(receipt.path("ruleId").asText()))pending=receipt;
        assertThat(pending.path("status").asText()).isEqualTo("PASS");assertThat(pending.path("reason").asText()).isEqualTo(com.steven.assets.service.srpp.decision.SrppD239.REASON);
        assertThat(leg.path("receipts").size()).isEqualTo(SrppZeroTargetHighZoneExitCalculator.GATES.size());
    }
    @Test void belowHighAndConsumedCoreWaitLocally()throws Exception{
        ObjectNode x=fixture(false);x.withObject("/sources/market:台股:2881/radar/stock").put("week52Position","0.9499");assertThat(SrppZeroTargetHighZoneExitCalculator.calculate(context(x)).path("legs").get(0).path("units").asText()).isEqualTo("0");
        x=fixture(false);JsonNode plan=x.path("sources").path("zero-target-exit-state").path("plans").get(0);ObjectNode order=x.withObject("/sources/zero-target-exit-state/pending").withArray("orders").addObject();order.put("orderId","PENDING").put("symbol","2881").put("market","台股").put("side","SELL").put("brokerId",3).put("accountFingerprint","A").put("remainingShares","900").put("limitPrice","100").put("currency","TWD");assertThat(SrppZeroTargetHighZoneExitCalculator.calculate(context(x,true)).path("legs").get(0).path("units").asText()).isEqualTo("0");  // pre-D-239 bundle
    }
    private static JsonNode first(ObjectNode x)throws Exception{return first(x,false);}
    private static JsonNode first(ObjectNode x,boolean legacy)throws Exception{return SrppZeroTargetHighZoneExitCalculator.calculate(context(x,legacy)).path("legs").get(0);}
    private static void noQuantityLegacy(ObjectNode x,String reason)throws Exception{JsonNode l=first(x,true);assertThat(l.path("units").asText()).isEqualTo("0");assertThat(l.path("blockingReasons").toString()).contains(reason);}
    private static void noQuantity(ObjectNode x,String reason)throws Exception{JsonNode l=first(x);assertThat(l.path("units").asText()).isEqualTo("0");assertThat(l.path("blockingReasons").toString()).contains(reason);}
    @Test void fallbackKeepsQuantityButBlocksWhenBestLevelCannotExecuteIt()throws Exception{
        ObjectNode x=fixture(false);x.withObject("/sources/zero-target-exit-state").putArray("tradability");((ObjectNode)x.path("sources").path("market:台股:2881").path("oddLotBook").path("levels").get(0)).put("bidVolumeShares",1);
        noQuantity(x,"D144_BEST_LIMIT_DEPTH_INSUFFICIENT");
    }
    @Test void unknownPendingAccountCannotDisappearEvenForBondInventory()throws Exception{  // pre-D-239 bundle: unfilled broker orders were still read
        ObjectNode x=(ObjectNode)SrppReportFixtures.MAPPER.readTree(fixture(false).toString().replace("2881","00679B"));x.withObject("/sources/classifications/resolvedStockClasses").put("00679B:台股","BOND");((ObjectNode)x.path("sources").path("zero-target-exit-state").path("plans").get(0).path("instrument")).put("securityType","BOND_ETF");x.withObject("/sources/zero-target-exit-state/executionAccounts/0/costsByInstrument/台股:00679B").put("securityType","BOND_ETF").put("sellTaxRate","0");
        x.withObject("/sources/zero-target-exit-state/pending").withArray("orders").addObject().put("orderId","UNKNOWN_ACCOUNT").put("symbol","00679B").put("market","台股").put("brokerId",3).put("accountFingerprint","UNKNOWN").put("side","SELL").put("remainingShares","300").put("limitPrice","100").put("currency","TWD");noQuantityLegacy(x,"COMMITMENT_ACCOUNT_UNAVAILABLE");
    }
    @Test void mixedProtectedInventoryCannotRecommitAlreadyPendingCore()throws Exception{  // pre-D-239 bundle: unfilled broker orders were still read
        ObjectNode x=fixture(false);ObjectNode state=x.withObject("/sources/zero-target-exit-state");((ObjectNode)state.path("positionAttributions").path("rows").get(0)).put("coreShares","300").put("protectedShares","600");((ObjectNode)state.path("plans").get(0).path("baselineSnapshot").path("stocks").get(0)).put("coreShares","300").put("currentValueTwd","30000");((ObjectNode)state.path("sellablePositions").path("rows").get(0)).put("sellableShares","600");state.withObject("pending").withArray("orders").addObject().put("orderId","ALL_CORE_PENDING").put("symbol","2881").put("market","台股").put("brokerId",3).put("accountFingerprint","A").put("side","SELL").put("remainingShares","300").put("limitPrice","100").put("currency","TWD");noQuantityLegacy(x,"NO_CORE_UNCOMMITTED_CAPACITY");
    }
    @Test void usdUpperBoundIncludesNativeL0AtCurrentSellRate()throws Exception{
        ObjectNode x=fixture(true);x.withObject("/sources/fx").put("buyRate","31").put("sellRate","33");ObjectNode body=(ObjectNode)x.path("sources").path("market").path("symbols").get(0);body.withObject("quote").put("price","90");int price=90;for(JsonNode r:body.path("book").path("levels"))((ObjectNode)r).put("bidPrice",Integer.toString(price--));var c=context(x);var budget=SrppZeroTargetPortfolioFloor.budget(c,J.arrayNode());var q=budget.quote("GOOGL","美股","3",new java.math.BigDecimal("90"));assertThat(q.upperUnitTwd()).isEqualByComparingTo("3300");assertThat(budget.consume(1,q).debit()).isEqualByComparingTo("3240");
    }
    @Test void regularTaiwanBookCannotClaimSharesThenMultiplyByThousand()throws Exception{
        ObjectNode x=fixture(false);ObjectNode source=x.withObject("sources"),state=source.withObject("zero-target-exit-state");((ObjectNode)source.path("assets").path("snapshot").path("stocks").get(0)).put("shares","3000");((ObjectNode)source.path("assets").path("liveAssets").path("stocks").get(0)).put("shares","3000").put("liveValue","300000");source.withObject("/assets/liveAssets").put("liveTotalAssets","400000");((ObjectNode)state.path("positionAttributions").path("rows").get(0)).put("coreShares","3000");((ObjectNode)state.path("sellablePositions").path("rows").get(0)).put("settledShares","3000").put("sellableShares","3000");((ObjectNode)state.path("plans").get(0).path("baselineSnapshot").path("stocks").get(0)).put("coreShares","3000").put("currentValueTwd","300000");ObjectNode book=source.path("market:台股:2881").path("oddLotBook").deepCopy();book.put("bookType","REGULAR").put("volumeUnit","SHARES");for(JsonNode r:book.path("levels")){((ObjectNode)r).remove("bidVolumeShares");((ObjectNode)r).put("bidVolumeLots",10);}source.withObject("market:台股:2881").set("book",book);noQuantity(x,"NATIVE_BOOK_UNIT_UNVERIFIED");book.put("volumeUnit","LOTS");source.withObject("market:台股:2881").set("book",book);assertThat(first(x).path("units").asText()).isEqualTo("1000");
    }
    private static ObjectNode twoAccountFixture()throws Exception{
        ObjectNode x=fixture(false),source=x.withObject("sources"),state=source.withObject("zero-target-exit-state");ObjectNode old=(ObjectNode)source.path("assets").path("snapshot").path("stocks").get(0).deepCopy();old.put("id",2);source.withObject("/assets/snapshot").withArray("stocks").add(old);ObjectNode live=(ObjectNode)source.path("assets").path("liveAssets").path("stocks").get(0).deepCopy();live.put("holdingId",2);source.withObject("/assets/liveAssets").withArray("stocks").add(live);source.withObject("/assets/liveAssets").put("liveTotalAssets","300000");
        ObjectNode attr=(ObjectNode)state.path("positionAttributions").path("rows").get(0).deepCopy();attr.put("holdingId",2).put("accountFingerprint","B");state.withObject("positionAttributions").withArray("rows").add(attr);ObjectNode pos=(ObjectNode)state.path("sellablePositions").path("rows").get(0).deepCopy();pos.put("holdingId",2).put("accountFingerprint","B");state.withObject("sellablePositions").withArray("rows").add(pos);ObjectNode account=(ObjectNode)state.path("executionAccounts").get(0).deepCopy();account.put("accountFingerprint","B");state.withArray("executionAccounts").add(account);ObjectNode plan=(ObjectNode)state.path("plans").get(0).deepCopy();plan.put("planId","PLAN_B").put("accountFingerprint","B");((ObjectNode)plan.path("baselineSnapshot").path("stocks").get(0)).put("id",2);state.withArray("plans").add(plan);return x;
    }
    @Test void twoAccountsWithSameLogicalSubaccountRemainIndependent()throws Exception{ObjectNode x=twoAccountFixture();JsonNode result=SrppZeroTargetHighZoneExitCalculator.calculate(context(x));assertThat(result.path("legs").size()).isEqualTo(2);for(JsonNode leg:result.path("legs")){assertThat(leg.path("blockingReasons").toString()).isEqualTo("[]");assertThat(leg.path("units").asText()).isEqualTo("300");}}
    @Test void missingTruePlanIsAVisibleLocalBlockedEvaluation()throws Exception{ObjectNode x=fixture(false);x.withObject("/sources/zero-target-exit-state").putArray("plans");JsonNode l=first(x);assertThat(l.path("planId").isNull()).isTrue();assertThat(l.path("units").asText()).isEqualTo("0");}
    @Test void currentStockTaxCannotBeReplacedByExplicitZero()throws Exception{ObjectNode x=fixture(false);x.withObject("/sources/zero-target-exit-state/executionAccounts/0/costsByInstrument/台股:2881").put("sellTaxRate","0");noQuantity(x,"SELL_TAX_AUTHORITY_MISMATCH");}

    @Test void inclusiveAdjustedThresholdAndFourActionsNeverUseFirstSmallClear()throws Exception{
        for(String action:List.of("HOLD","HOLD_CAUTION","EXIT_CANDIDATE","REDUCE_CANDIDATE")){
            ObjectNode x=fixture(false);x.withObject("/sources/market:台股:2881/radar/stock").put("week52Position","0.95").put("action",action);
            JsonNode leg=first(x);assertThat(leg.path("blockingReasons").toString()).isEqualTo("[]");assertThat(leg.path("units").asText()).isEqualTo("300");
        }
        ObjectNode x=fixture(false);x.withObject("/sources/market:台股:2881/radar/stock").put("distributionAdjusted",false);assertThat(first(x).path("units").asText()).isEqualTo("0");
        x=fixture(false);x.withObject("/sources/market:台股:2881/radar/stock").put("week52Position","1.01");assertThat(first(x).path("units").asText()).isEqualTo("0");
    }
    @Test void existingTsmcWaiverAnd00882StrictWorstDepthFloorStayHard()throws Exception{
        ObjectNode tsmc=(ObjectNode)SrppReportFixtures.MAPPER.readTree(fixture(false).toString().replace("2881","2330"));assertThat(first(tsmc).path("units").asText()).isEqualTo("0");
        ObjectNode x=(ObjectNode)SrppReportFixtures.MAPPER.readTree(fixture(false).toString().replace("2881","00882"));x.withObject("/sources/zero-target-exit-state/executionAccounts/0/costsByInstrument/台股:00882").put("securityType","EQUITY_ETF").put("sellTaxRate","0.001");((ObjectNode)x.path("sources").path("zero-target-exit-state").path("plans").get(0).path("instrument")).put("securityType","EQUITY_ETF");
        ObjectNode book=x.withObject("/sources/market:台股:00882/oddLotBook");int index=0;for(JsonNode r:book.path("levels"))((ObjectNode)r).put("bidPrice",new java.math.BigDecimal("16").subtract(new java.math.BigDecimal(".01").multiply(java.math.BigDecimal.valueOf(index++))).toPlainString());assertThat(first(x).path("units").asText()).isEqualTo("0");
        index=0;for(JsonNode r:book.path("levels"))((ObjectNode)r).put("bidPrice",new java.math.BigDecimal("16.05").subtract(new java.math.BigDecimal(".01").multiply(java.math.BigDecimal.valueOf(index++))).toPlainString());assertThat(first(x).path("units").asText()).withFailMessage(first(x).toString()).isEqualTo("300");
    }

    @Test void duplicatePlansCannotReuseOnePhysicalInventory()throws Exception{
        ObjectNode x=fixture(false),state=x.withObject("/sources/zero-target-exit-state");JsonNode original=state.path("plans").get(0).deepCopy();for(int i=0;i<3;i++)state.withArray("plans").add(((ObjectNode)original.deepCopy()).put("planId","DUP_"+i));
        JsonNode result=SrppZeroTargetHighZoneExitCalculator.calculate(context(x));assertThat(result.path("legs").size()).isEqualTo(4);for(JsonNode leg:result.path("legs")){assertThat(leg.path("units").asText()).isEqualTo("0");assertThat(leg.path("blockingReasons").toString()).contains("DUPLICATE_PHYSICAL_PLAN_UNVERIFIED");}
    }
    @Test void fingerprintSortWinsOverOpposingPlanNameWhenFloorOnlyFundsOneAccount()throws Exception{
        ObjectNode x=twoAccountFixture();x.withObject("/sources/assets/liveAssets").put("liveTotalAssets","375000");ArrayNode plans=(ArrayNode)x.at("/sources/zero-target-exit-state/plans");((ObjectNode)plans.get(0)).put("planId","Z");((ObjectNode)plans.get(1)).put("planId","A");JsonNode result=SrppZeroTargetHighZoneExitCalculator.calculate(context(x));Map<String,String> quantities=new HashMap<>();for(JsonNode leg:result.path("legs"))quantities.put(leg.path("planId").asText(),leg.path("units").asText());assertThat(quantities).containsEntry("Z","300").containsEntry("A","0");
    }
    @Test void laterOrdinarySellLotsConsumeTheSamePortfolioFloorBeforeGenericLegs()throws Exception{
        var c=context(fixture(false));ObjectNode other=J.objectNode().put("status","ACTIONABLE_FOR_REPORT").put("action","SELL").put("symbol","2881").put("market","台股").put("lots","1").put("limitPrice","100");JsonNode result=SrppZeroTargetHighZoneExitCalculator.calculate(c,J.arrayNode().add(other));assertThat(result.path("legs").get(0).path("units").asText()).isEqualTo("0");assertThat(result.path("legs").get(0).path("blockingReasons").toString()).contains("SHARED_EQUITY_FLOOR_CAPACITY");
    }
    @Test void actualCompletedDayCalendarEndsYesterdayAndCannotOmitItsRange()throws Exception{
        ObjectNode x=fixture(false);x.withObject("/sources/market:台股:2881").put("calendarCoverageEnd","2026-11-25");assertThat(first(x).path("units").asText()).isEqualTo("300");x.withObject("/sources/market:台股:2881").put("calendarCoverageEnd","2026-11-24");assertThat(first(x).path("units").asText()).isEqualTo("0");
    }

    @Test void finalModuleCollectionSeesSellAfterStrategicModule()throws Exception{
        var c=context(fixture(false));var evidence=new com.steven.assets.service.srpp.decision.DecisionFacts.Evidence("UNAVAILABLE","SYNTHETIC_NOT_NEEDED");var facts=new com.steven.assets.service.srpp.decision.DecisionFacts.Input(c.date(),c.slot(),c.capturedAt(),List.of(),new java.math.BigDecimal("100000"),java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO,new java.math.BigDecimal("32"),evidence,evidence,Map.of(),new com.steven.assets.service.srpp.decision.DecisionFacts.Budget(0,0,0,false,java.math.BigDecimal.ZERO,Map.of(),java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO),evidence,null);
        ObjectNode input=J.objectNode().put("ownerUserId",7);input.set("sources",c.sources());var frame=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(facts,input,(ObjectNode)c.sourceVector(),1,c.capturedAt().toString());var policy=org.mockito.Mockito.mock(com.steven.assets.service.srpp.decision.DecisionFacts.Policy.class);org.mockito.Mockito.when(policy.bundleHash()).thenReturn(c.policyHash());
        ArrayNode modules=J.arrayNode();ObjectNode strategic=modules.addObject().put("moduleId","STRATEGIC_BUY_GATES").put("status","COMPLETE");strategic.putObject("data").putArray("legs");for(String key:List.of("inputRefs","missing","reasonCodes"))strategic.putArray(key);ObjectNode later=modules.addObject().put("moduleId","SHORT_TERM_AND_US_TACTICAL");later.putObject("data").putArray("legs").addObject().put("status","ACTIONABLE_FOR_REPORT").put("action","SELL").put("symbol","2881").put("market","台股").put("lots","1").put("limitPrice","100");
        SrppReportModuleCalculator.appendZeroTargetExits(frame,policy,c.model(),modules);JsonNode leg=strategic.path("data").path("legs").get(0);assertThat(leg.path("units").asText()).isEqualTo("0");assertThat(leg.path("blockingReasons").toString()).contains("SHARED_EQUITY_FLOOR_CAPACITY");assertThat(later.path("data").path("legs").get(0).path("lots").asText()).isEqualTo("1");
    }

    @Test void oddNativeBestIsIncludedInSharedFloorUpperPrice()throws Exception{
        ObjectNode x=fixture(false);x.withObject("/sources/assets/liveAssets").put("liveTotalAssets","207250");((ObjectNode)x.at("/sources/assets/liveAssets/stocks/0")).put("liveValue","126000");x.withObject("/sources/market:台股:2881/quote").put("price","140");ObjectNode market=x.withObject("/sources/market:台股:2881");ObjectNode regular=market.path("oddLotBook").deepCopy();regular.put("bookType","REGULAR").put("volumeUnit","LOTS");int i=0;for(JsonNode row:regular.path("levels")){((ObjectNode)row).put("bidPrice",new java.math.BigDecimal("140").subtract(new java.math.BigDecimal(".5").multiply(java.math.BigDecimal.valueOf(i++))).toPlainString()).put("bidVolumeLots",1);((ObjectNode)row).remove("bidVolumeShares");}market.set("book",regular);i=0;for(JsonNode row:market.path("oddLotBook").path("levels"))((ObjectNode)row).put("bidPrice",new java.math.BigDecimal("150").subtract(new java.math.BigDecimal(".5").multiply(java.math.BigDecimal.valueOf(i++))).toPlainString()).put("bidVolumeShares",100);
        var c=context(x);var budget=SrppZeroTargetPortfolioFloor.budget(c,J.arrayNode());var quote=budget.quote("2881","台股","3",new java.math.BigDecimal("149"));assertThat(quote.upperUnitTwd()).isEqualByComparingTo("150");assertThat(budget.capacity(quote)).isEqualTo(299);assertThat(first(x).path("units").asText()).isEqualTo("299");
    }
    @Test void onlyActualMarketCompositeMayCarryPartialVectorCoverage()throws Exception{
        for(boolean us:List.of(false,true)){var c=context(fixture(us));((ObjectNode)c.sourceVector().path(c.marketRef(us?"GOOGL":"2881"))).put("coverage","PARTIAL");assertThat(SrppZeroTargetHighZoneExitCalculator.calculate(c).path("legs").get(0).path("units").asText()).isEqualTo("300");List<String> mandatory=new ArrayList<>(List.of("assets","policy","classifications","zero-target-exit-state","report-reservations"));if(us)mandatory.addAll(List.of("calendar","fx"));for(String key:mandatory){var bad=context(fixture(us));((ObjectNode)bad.sourceVector().path(key)).put("coverage","PARTIAL");assertThat(SrppZeroTargetHighZoneExitCalculator.calculate(bad).path("legs").get(0).path("units").asText()).as(key).isEqualTo("0");}}
    }
    @Test void multipleLinkedReservationsCountOneOfficialOrderAndRejectDanglingOrOverflow()throws Exception{  // pre-D-239 bundle: unfilled broker orders were still read
        ObjectNode x=fixture(false),state=x.withObject("/sources/zero-target-exit-state");state.withObject("pending").withArray("orders").addObject().put("orderId","ORDER").put("symbol","2881").put("market","台股").put("side","SELL").put("brokerId",3).put("accountFingerprint","A").put("remainingShares","200").put("limitPrice","100").put("currency","TWD");ArrayNode rows=x.withObject("/sources/report-reservations").withArray("rows");for(int i=0;i<2;i++)rows.addObject().put("reservationId","R"+i).put("symbol","2881").put("market","台股").put("action","SELL").put("status","ACTIVE").put("brokerId",3).put("accountFingerprint","A").put("units","100").put("currency","TWD").put("limitPrice","100").put("linkedOrderId","ORDER");assertThat(first(x,true).path("units").asText()).isEqualTo("300");((ObjectNode)rows.get(1)).put("units","101");noQuantityLegacy(x,"LINKED_RESERVATION_UNVERIFIED");((ObjectNode)rows.get(1)).put("units","100").put("linkedOrderId","MISSING");noQuantityLegacy(x,"LINKED_RESERVATION_ORDER_UNAVAILABLE");
    }
    private static SrppZeroTargetExitContext futureFloorContext(LocalDate reportDate,boolean deficient)throws Exception{
        LocalDate snapshotDate=LocalDate.parse("2028-07-01");JsonNode model=SrppReportFixtures.AUTHORITY.model();String hash="a".repeat(64),rawModel=SrppReportFixtures.AUTHORITY.decision().modelBytes();java.math.BigDecimal hundred=new java.math.BigDecimal("100"),reference=model.at("/execution_policy/reserve_allocation_d222/reference_cash_weight").decimalValue();var seed=com.steven.assets.srpp.SrppReserveAllocation.project(model,new java.math.BigDecimal("100000000"),snapshotDate);var total=seed.reserve().divide(reference,java.math.MathContext.DECIMAL128);var projection=com.steven.assets.srpp.SrppReserveAllocation.project(model,total,snapshotDate);assertThat(projection.status()).isEqualTo("TARGETS_READY");
        ObjectNode proof=J.objectNode().put("verified",true).put("coverage","COMPLETE").put("ownerUserId",7).put("tradingDate",reportDate.toString()).put("policyBundleSha256",hash).put("source_ref","SYNTHETIC_FUTURE_PROOF").put("scope","FULL_MANAGED_ROTATION_SUBSET_EXCLUDING_VOO_SGOV_24B2"),snap=proof.putObject("completionSnapshot").put("snapshotDate",snapshotDate.toString()),assets=snap.putObject("assets"),saved=assets.putObject("snapshot").put("id",99).put("snapshotDate",snapshotDate.toString()),live=assets.putObject("liveAssets").put("snapshotId",99).put("snapshotDate",snapshotDate.toString()).put("liveTotalAssets",total.toPlainString());saved.putArray("funds");ArrayNode original=saved.putArray("stocks"),stocks=live.putArray("stocks");ObjectNode classes=snap.putObject("classifications"),stockClasses=classes.putObject("resolvedStockClasses");classes.putObject("resolvedFundClasses");ObjectNode sub=J.objectNode().put("verified",true).put("coverage","COMPLETE").put("ownerUserId",7).put("tradingDate",snapshotDate.toString()).put("policyBundleSha256",hash).put("source_ref","SYNTHETIC_SUBACCOUNTS");ArrayNode parts=sub.putArray("rows");snap.set("subaccounts",sub);long id=1;
        for(var e:projection.weights().entrySet()){if(e.getValue().signum()==0||Set.of("TWD_term_deposits","demand_deposits_and_cash").contains(e.getKey()))continue;boolean emergency=e.getKey().equals("emergency_00865B");String symbol=emergency?"00865B":e.getKey(),market=Set.of("VOO","VT","SGOV").contains(symbol)?"美股":"台股";java.math.BigDecimal value=e.getValue().multiply(total);if(deficient&&symbol.equals("00919"))value=value.divide(new java.math.BigDecimal("2"));java.math.BigDecimal shares=value.divide(hundred,0,java.math.RoundingMode.FLOOR);value=shares.multiply(hundred);int broker=emergency?4:3;original.addObject().put("id",id).put("stockCode",symbol).put("market",market).put("brokerId",broker).put("shares",shares.toPlainString()).put("currentValue",value.toPlainString());stocks.addObject().put("holdingId",id).put("stockCode",symbol).put("market",market).put("shares",shares.toPlainString()).put("liveValue",value.toPlainString());stockClasses.put(symbol+":"+market,Set.of("00865B","00719B","00697B","SGOV").contains(symbol)?"BOND":"STOCK");if(symbol.equals("00865B"))parts.addObject().put("holdingId",id).put("brokerId",broker).put("accountFingerprint","F"+broker).put("symbol",symbol).put("market",market).put("subaccount",emergency?"EMERGENCY_CATHAY":"STRATEGIC_FUBON").put("shares",shares.toPlainString()).put("valueTwd",value.toPlainString()).put("source_ref","SYNTHETIC_SUBACCOUNT");id++;}
        proof.putObject("targetAuthority").put("source_ref","policy").put("rawModelBytes",rawModel).putNull("marketCandidates");ObjectNode sources=J.objectNode(),state=J.objectNode().put("verified",true).put("coverage","COMPLETE").put("ownerUserId",7).put("tradingDate",reportDate.toString()).put("policyBundleSha256",hash);state.set("rotationCompletion",proof);state.putObject("pending").put("verified",true).put("coverage","COMPLETE").putArray("orders");sources.set("zero-target-exit-state",state);ObjectNode currentAssets=assets.deepCopy();currentAssets.withObject("snapshot").put("snapshotDate",reportDate.toString());currentAssets.withObject("liveAssets").put("snapshotDate",reportDate.toString());sources.set("assets",currentAssets);sources.set("classifications",classes);sources.putObject("policy").put("rawModelBytes",rawModel);sources.putObject("report-reservations").put("verified",true).put("coverage","COMPLETE").put("ownerUserId",7).put("tradingDate",reportDate.toString()).put("policyBundleSha256",hash).putArray("rows");sources=(ObjectNode)SrppReportModuleCalculator.normalize(sources);Instant at=reportDate.atTime(4,0).toInstant(ZoneOffset.UTC);ObjectNode vector=J.objectNode();for(var e:sources.properties())vector.putObject(e.getKey()).put("sourceId",e.getKey()).put("validation","VERIFIED").put("coverage","COMPLETE").put("capturedAt",at.toString()).put("sha256",SrppJcs.hash(e.getValue()));return new SrppZeroTargetExitContext(model,sources,vector,7,reportDate,at,"台股","12:00",hash);
    }
    @Test void managedTargetDeficitOnlyProvesIncompleteForTheSameSnapshotDay()throws Exception{
        var complete=futureFloorContext(LocalDate.parse("2028-07-01"),false);assertThat(SrppZeroTargetPortfolioFloor.budget(complete,J.arrayNode()).consume(0,new SrppZeroTargetPortfolioFloor.Quote(java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,null)).floor()).isEqualByComparingTo(".5");var current=futureFloorContext(LocalDate.parse("2028-07-01"),true);assertThat(SrppZeroTargetPortfolioFloor.budget(current,J.arrayNode()).consume(0,new SrppZeroTargetPortfolioFloor.Quote(java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,null)).floor()).isEqualByComparingTo(".4");var historic=futureFloorContext(LocalDate.parse("2028-07-02"),true);assertThatThrownBy(()->SrppZeroTargetPortfolioFloor.budget(historic,J.arrayNode())).hasMessageContaining("HISTORICAL_FALSE_UNVERIFIED");
    }

}
