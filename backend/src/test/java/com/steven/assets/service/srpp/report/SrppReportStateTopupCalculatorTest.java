package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.srpp.decision.*;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;
import java.math.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class SrppReportStateTopupCalculatorTest {
    static final ObjectMapper J=new ObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    /** Legacy wave contract regression; D238 has a separate positive and negative suite. */
    static JsonNode model()throws Exception{ObjectNode m=(ObjectNode)SrppReportModuleCalculatorTest.model();m.withObject("execution_policy").remove("self_managed_funding_d238");return m;}
    static JsonNode golden()throws Exception{return J.readTree(SrppReportStateTopupCalculatorTest.class.getResourceAsStream("/srpp/report-state-topup-golden.json"));}
    static BigDecimal n(JsonNode node){return new BigDecimal(node.asText());}
    static void compare(JsonNode actual,JsonNode expected,String label){assertThat(actual).as(label).isNotNull();if(expected.isObject()){for(var e:expected.properties())compare(actual.get(e.getKey()),e.getValue(),label+":"+e.getKey());}else if(expected.isArray()){assertThat(actual.size()).as(label).isEqualTo(expected.size());for(int i=0;i<expected.size();i++)compare(actual.get(i),expected.get(i),label+":"+i);}else if(expected.isBoolean()||expected.isNull()||expected.isTextual()&&!expected.asText().matches("-?[0-9]+(\\.[0-9]+)?"))assertThat(actual).as(label).isEqualTo(expected);else assertThat(n(actual).subtract(n(expected)).abs()).as(label).isLessThanOrEqualTo(new BigDecimal("0.000000001"));}
    @Test void originalFullStateEvolutionAndFeeDenominatorComponentsMatchSameInput()throws Exception{
        JsonNode m=model();int count=0;for(JsonNode c:golden().path("cases")){String kind=c.path("kind").asText();switch(kind){
            case "pace"->{JsonNode actual=SrppReportStateCalculator.paceAdvance(m.path("execution_policy_overrides").path("global_equity_build_cadence_d141"),c.path("before"),LocalDate.parse(c.path("date").asText()),n(c.get("fx")),c.path("fills"));compare(actual,c.path("expected"),c.path("name").asText());}
            case "ladder"->{JsonNode actual=SrppReportStateCalculator.ladderAdvance(m.path("execution_policy").path("dynamic_allocation_policy_d141"),c.path("mode").asText(),c.path("before"),c.path("event"),5);compare(actual,c.path("expected"),c.path("name").asText());}
            case "reserve"->{JsonNode actual=SrppReportStateCalculator.reserveAdvance(c.path("before"),c.path("sessions"),c.path("fills"),LocalDate.parse(c.path("date").asText()),m.path("execution_policy_overrides").path("rotation_equity_floor_d141"));compare(actual.path("settledReserve"),c.path("expected").path("settledReserve"),"reserve total");ArrayNode ages=J.createArrayNode(),amounts=J.createArrayNode();for(JsonNode lot:actual.path("stateAfter").path("lots")){ages.add(lot.path("age"));amounts.add(lot.path("amount"));}compare(ages,c.path("expected").path("ages"),"reserve ages");compare(amounts,c.path("expected").path("amounts"),"reserve FIFO");}
            case "topupRoom"->{BigDecimal total=n(c.get("total")),current=n(c.get("current")),group=n(c.get("group")),target=n(c.get("targetWeight")),cap=n(c.get("groupCap")),fee=n(c.get("feeRate"));BigDecimal room=target.multiply(total).subtract(current).divide(BigDecimal.ONE.add(target.multiply(fee)),MathContext.DECIMAL128).max(BigDecimal.ZERO).min(cap.multiply(total).subtract(group).divide(BigDecimal.ONE.add(cap.multiply(fee)),MathContext.DECIMAL128).max(BigDecimal.ZERO));assertThat(room.subtract(n(c.get("expectedRoom"))).abs()).isLessThan(new BigDecimal("0.000000001"));ObjectNode input=sizingInput();input.put("current",current.toPlainString()).put("group",group.toPlainString());JsonNode sizing=SrppReportTopupSizing.calculate(input);int expected=room.divide(new BigDecimal("10000"),0,RoundingMode.FLOOR).intValue();assertThat(sizing.path("lots").asInt()).isEqualTo(Math.min(3,expected));}
            case "reserveDeployment"->{JsonNode i=c.path("input");BigDecimal actual=SrppReportStateCalculator.reserveDeployment(n(i.get("overdue")),n(i.get("physical")),n(i.get("individualRoom")),n(i.get("groupRoom")),n(i.get("equityRoom")),n(i.get("monthlyRoom")),n(i.get("priceLevel")),n(i.get("commission")),i.path("bearPaused").asBoolean(),i.path("exactBuyGates").asBoolean());assertThat(actual.subtract(n(c.get("expected"))).abs()).isLessThan(new BigDecimal("0.000000001"));}
            default->throw new AssertionError(kind);
        }count++;}assertThat(count).isEqualTo(22);
    }
    static ObjectNode sizingInput(){ObjectNode input=J.createObjectNode();input.put("tierLots",3).put("remainingDailyLots",3).put("remainingWeeklyLots",5);Map<String,String>values=Map.ofEntries(Map.entry("total","20000000"),Map.entry("current","0"),Map.entry("group","0"),Map.entry("equity","10000000"),Map.entry("targetWeight","0.0725"),Map.entry("groupCap","0.28"),Map.entry("equityCap","0.6"),Map.entry("settledTwd","10000000"),Map.entry("payableTwd","0"),Map.entry("reservedFunds","0"),Map.entry("termTwd","1000000"),Map.entry("totalFloor","1600000"),Map.entry("termFloor","800000"),Map.entry("feeRate","0.001425"),Map.entry("reservedFees","0"),Map.entry("reservedSymbolValue","0"),Map.entry("reservedGroupValue","0"),Map.entry("reservedEquityValue","0"),Map.entry("unfilledDca","0"));values.forEach(input::put);ArrayNode levels=input.putArray("levels");for(int i=0;i<5;i++)levels.addObject().put("askPrice",new BigDecimal("10").add(new BigDecimal("0.01").multiply(BigDecimal.valueOf(i))).toPlainString()).put("askVolumeLots",i==0?10:0);return input;}
    @Test void sizingUsesCumulativeAskDepthProtectsAllCapacityAndDoesNotInventUnknowns(){ObjectNode input=sizingInput();for(JsonNode level:input.path("levels"))((ObjectNode)level).put("askVolumeLots",1);JsonNode three=SrppReportTopupSizing.calculate(input);assertThat(three.path("lots").asInt()).isEqualTo(3);assertThat(three.path("limitPrice").asText()).isEqualTo("10.02");assertThat(three.path("fees").asText()).isEqualTo("42.84");for(String block:List.of("remainingDailyLots","remainingWeeklyLots","settledTwd","termTwd")){ObjectNode b=input.deepCopy();b.put(block,0);assertThat(SrppReportTopupSizing.calculate(b).path("lots").asInt()).as(block).isZero();}ObjectNode b=input.deepCopy();b.put("unfilledDca","1450000");assertThat(SrppReportTopupSizing.calculate(b).path("lots").asInt()).isZero();b=input.deepCopy();b.remove("reservedFunds");ObjectNode unknown=b;assertThatThrownBy(()->SrppReportTopupSizing.calculate(unknown)).hasMessageContaining("CAPACITY_SOURCE_UNVERIFIED");}
    @Test void exactFixedScheduledDcaCannotExemptSgovCancelledPlanOrWrongAmount()throws Exception{ObjectNode source=J.createObjectNode();source.put("verified",true).put("ownerUserId",7).put("tradingDate","2026-10-15").put("coverage","COMPLETE");ObjectNode leg=source.putArray("items").addObject();leg.put("instructionVerified",true).put("instructionId","ISOLATED:D182:15").put("symbol","VOO").put("market","美股").put("currency","USD").put("amount","350").put("scheduledDate","2026-10-15").put("planDecision","D-182");assertThat(SrppReportModuleCalculator.scheduledDcaExemption(model(),source,7,LocalDate.parse("2026-10-15"),"VOO").path("exempt").asBoolean()).isTrue();leg.put("symbol","SGOV");assertThat(SrppReportModuleCalculator.scheduledDcaExemption(model(),source,7,LocalDate.parse("2026-10-15"),"SGOV").path("exempt").asBoolean()).isFalse();leg.put("symbol","VOO").put("currency","TWD").put("amount","500");assertThat(SrppReportModuleCalculator.scheduledDcaExemption(model(),source,7,LocalDate.parse("2026-10-15"),"VOO").path("exempt").asBoolean()).isFalse();source.put("ownerUserId",8);assertThat(SrppReportModuleCalculator.scheduledDcaExemption(model(),source,7,LocalDate.parse("2026-10-15"),"VOO").path("verified").asBoolean()).isFalse();}
    @Test void repeatedActualFillIdsAndFutureStateCannotSilentlyConsumePaceAgain()throws Exception{JsonNode c=golden().path("cases").get(1);ObjectNode before=c.path("before").deepCopy();((ArrayNode)before.path("processedFillIds")).add(c.path("fills").get(0).path("fillId"));assertThatThrownBy(()->SrppReportStateCalculator.paceAdvance(model().path("execution_policy_overrides").path("global_equity_build_cadence_d141"),before,LocalDate.parse(c.path("date").asText()),n(c.get("fx")),c.path("fills"))).hasMessage("PACE_EXACT_FILL_IDS_UNVERIFIED");}    /** Isolated frozen same-input frame for the real publisher/PG/BFF round trip; never writes official data. */
    static SrppReportModuleCalculatorTest.FrozenFixture fullFixture()throws Exception{
        var base=SrppReportModuleCalculatorTest.fixture();ObjectNode input=base.frozen().input(),sources=(ObjectNode)input.path("sources");JsonNode m=model();LocalDate date=LocalDate.parse("2026-09-22");Instant at=Instant.parse("2026-09-22T04:00:00Z");ObjectNode a=(ObjectNode)sources.path("assets"),snapshot=(ObjectNode)a.path("snapshot"),live=(ObjectNode)a.path("liveAssets");snapshot.put("snapshotDate",date.toString()).put("totalDeposit","10000000").put("totalStockValue","10000000");live.put("snapshotDate",date.toString()).put("totalDeposit","10000000").put("liveStockValue","10000000");((ObjectNode)snapshot.path("deposits").get(1)).put("amount","9000000").put("originalAmount","9000000");((ObjectNode)snapshot.path("stocks").get(0)).put("currentValue","10000000");((ObjectNode)live.path("stocks").get(0)).put("liveValue","10000000").put("currentPrice","10000").put("source","ISOLATED_FUBON").put("quoteStatus","LIVE").put("valuationSource","TARGET_SESSION_PRICE").put("tradingDate",date.toString()).put("targetTradingDate",date.toString()).put("updatedAt",at.toString());a.put("generatedAt",at.toString());
        ObjectNode res=sources.putObject("report-reservations");bind(res,base,date);res.putArray("rows");ObjectNode state=sources.putObject("topup-state");bind(state,base,date);state.put("mode","NORMAL");state.putObject("pending").put("verified",true).put("coverage","COMPLETE").putArray("orders");state.putObject("executionAccount").put("verified",true).put("ownerUserId",7).put("broker","國泰證券").put("subaccount","HIGH_DIVIDEND_TOPUP");ObjectNode stops=state.putObject("stopState");stops.put("verified",true);ObjectNode stopSymbols=stops.putObject("symbols"),tradability=state.putObject("tradability");state.putObject("scheduledUnfilled").put("verified",true).putArray("items");
        JsonNode original=J.readTree(SrppReportStateTopupCalculatorTest.class.getResourceAsStream("/srpp/report-same-input-golden.json")).path("cases").get(4).path("body");
        for(JsonNode codeNode:m.path("execution_policy").path("high_dividend_execution_policy").path("daily_topup_d170").path("symbols")){String code=codeNode.asText();stopSymbols.put(code,false);tradability.putObject(code).put("verified",true).put("status","PASS");ObjectNode body=original.deepCopy();body.put("symbol",code).put("volumeUnit","SHARES");ObjectNode quote=(ObjectNode)body.path("quote");quote.put("stockCode",code).put("source","ISOLATED_FUBON").put("closed",false).put("updatedAt",at.toString()).put("lowPrice","90").put("price","90").put("previousClose","100").put("volume",2000000).put("premiumDiscountPct","0");for(JsonNode dividend:body.path("dividends"))((ObjectNode)dividend).put("stockCode",code);ObjectNode radar=body.putObject("radar");radar.put("generatedAt",at.toString()).put("ruleVersion","ISOLATED_RULE_V1").put("actionPolicyVersion","EVIDENCE_GATE_V1");radar.putObject("stock").put("stockCode",code).put("market","台股").put("asOfDate",date.toString()).put("quoteStatus","LIVE").put("dataComplete",true).put("action","HOLD").put("candidateAction","HOLD");ObjectNode book=body.putObject("book");book.put("stockCode",code).put("market","台股").put("marketStatus","OPEN").put("source","FUBON_BOOKS").put("available",true).put("sourceTime",at.toString()).put("fetchedAt",at.toString());for(int i=0;i<5;i++)book.withArray("levels").addObject().put("askPrice",new BigDecimal("90").add(new BigDecimal(".05").multiply(BigDecimal.valueOf(i))).toPlainString()).put("askVolumeLots",10);sources.set("market:台股:"+code,body);
            if(Set.of("0056","00713","00878").contains(code)){
                String anchor=body.path("completedSessions").get(body.path("completedSessions").size()-20).asText();
                ObjectNode wave=state.withObject("stabilization").putObject(code);
                wave.put("wave_id","isolated-wave-"+code).put("stock_code",code).put("market","台股").put("anchor_date",anchor).put("anchor_low_raw","90").put("budget_twd","3000000").put("price_basis","TW_SPLIT_STOCK_PRICE").put("coverage_start_date",anchor).put("coverage_end_date",date.toString()).put("history_complete",true).put("wave_history_complete",true).put("approval_evidence_ref","ISOLATED_APPROVED_WAVE").putNull("prior_wave_closed_evidence").put("frozen",false);wave.putArray("confirmed_fills");wave.putArray("pending_orders");
            }
        }
        JsonNode ip=J.readTree(SrppReportStateTopupCalculatorTest.class.getResourceAsStream("/srpp/report-income-payroll-golden.json"));ObjectNode tax=sources.putObject("tax");tax.put("verified",true).put("ownerUserId",7).put("tradingDate",date.toString()).put("taxYear",2026);tax.set("rules",ip.path("rules"));tax.putObject("filing").put("otherDomesticIncome","0").put("salaryIncome","0").put("incomeTaxPrepayments","0").put("age70OrOlder",false);ObjectNode payroll=sources.putObject("payroll");payroll.put("verified",true).put("ownerUserId",7).put("tradingDate",date.toString());payroll.set("config",ip.path("cases").get(13).path("config"));
        ObjectNode policy=(ObjectNode)sources.path("policy");DecisionPolicyAuthority authority=new DecisionPolicyAuthority();policy.put("rawModelBytes",authority.modelBytes()).put("rawManifestBytes",authority.manifestBytes()).put("bundleHash",base.policy().bundleHash());policy.set("typedPolicy",SrppReportModuleCalculator.normalize(J.valueToTree(base.policy())));
        var old=base.frozen().facts();var facts=new DecisionFacts.Input(date,"12:00",at,old.sessions(),old.totalAssets(),new BigDecimal("10000000"),old.termDeposits(),old.bondValue(),old.fx(),old.fxEvidence(),old.bearWindow(),old.symbols(),old.budget(),old.subaccounts(),old.emergencyValue());ObjectNode normalized=(ObjectNode)SrppReportModuleCalculator.normalize(sources);input.set("sources",normalized);ObjectNode vector=J.createObjectNode();normalized.fields().forEachRemaining(e->{ObjectNode receipt=vector.putObject(e.getKey());receipt.put("sourceId",e.getKey()).put("revision","isolated-full-fixture").put("sha256",SrppJcs.hash(e.getValue())).put("capturedAt",at.toString()).put("coverage","COMPLETE").put("validation","VERIFIED");});return new SrppReportModuleCalculatorTest.FrozenFixture(new DecisionInputCapturePort.Frozen(facts,input,vector,1,at.toString()),base.policy(),base.registered());
    }
    private static void bind(ObjectNode source,SrppReportModuleCalculatorTest.FrozenFixture base,LocalDate date){source.put("verified",true).put("ownerUserId",7).put("tradingDate",date.toString()).put("policyBundleSha256",base.policy().bundleHash()).put("coverage","COMPLETE");}
    @Test void fullTopupVerifiedFramePublishesNonzeroLegAndEveryHardGate()throws Exception{var fixture=fullFixture();JsonNode module=SrppReportModuleCalculator.calculateShared(fixture.frozen(),fixture.policy(),model(),fixture.registered(),fixture.frozen().input().path("sources")).get(6);assertThat(module.path("status").asText()).isEqualTo("COMPLETE");JsonNode leg=java.util.stream.StreamSupport.stream(module.path("data").path("legs").spliterator(),false).filter(v->"ACTIONABLE_FOR_REPORT".equals(v.path("status").asText())).findFirst().orElseThrow();assertThat(leg.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(leg.path("lots").asInt()).isEqualTo(3);Set<String>ids=new HashSet<>();for(JsonNode receipt:leg.path("receipts"))ids.add(receipt.path("ruleId").asText());assertThat(ids).containsAll(SrppReportModuleCalculator.TOPUP_REQUIRED_RECEIPTS).contains("SHARED_CURRENCY_CAPACITY");assertThat(module.path("data").path("ranking").get(0).asText()).isEqualTo("0056");}
    static SrppReportModuleCalculatorTest.FrozenFixture fullShortFixture(boolean exit) throws Exception {
        var base=fullFixture();ObjectNode input=base.frozen().input(),sources=(ObjectNode)input.path("sources");JsonNode g=J.readTree(SrppReportStateTopupCalculatorTest.class.getResourceAsStream("/srpp/report-short-us-full-golden.json"));ObjectNode bundle=g.path("cases").get(exit?4:0).path("input").deepCopy();bundle=(ObjectNode)J.readTree(bundle.toString().replace("2026-09-22T15:00:00+08:00","2026-09-22T12:00:00+08:00"));Instant at=base.frozen().facts().capturedAt();LocalDate date=base.frozen().facts().date();ObjectNode a=(ObjectNode)bundle.path("assets"),snapshot=(ObjectNode)a.path("snapshot"),live=(ObjectNode)a.path("liveAssets");snapshot.put("snapshotDate",date.toString()).put("totalDeposit","19200000").put("totalFundValue","0").put("totalStockValue","800000").put("totalAssets","20000000");snapshot.set("deposits",sources.path("assets").path("snapshot").path("deposits").deepCopy());((ObjectNode)snapshot.path("deposits").get(1)).put("amount","18200000").put("originalAmount","18200000");snapshot.putArray("funds");for(JsonNode row:snapshot.path("stocks"))((ObjectNode)row).put("currentValue","400000").put("estimatedDividend","0");live.put("snapshotDate",date.toString()).put("totalDeposit","19200000").put("totalFundValue","0").put("liveStockValue","800000").put("liveTotalAssets","20000000");for(JsonNode row:live.path("stocks"))((ObjectNode)row).put("currentPrice","50").put("source","ISOLATED_FUBON").put("quoteStatus","LIVE").put("valuationSource","TARGET_SESSION_PRICE").put("targetTradingDate",date.toString()).put("updatedAt",at.toString());sources.set("assets",a);ObjectNode classes=(ObjectNode)sources.path("classifications");classes.putObject("resolvedStockClasses").put("00881:台股","STOCK");
        bundle.put("policyKey","short_term_opportunity_d171");bundle.putObject("funding").put("verified",true).put("ownerUserId",7).put("availableTwd","1000000");ObjectNode gates=bundle.putObject("executionGates").putObject("00881");for(String key:List.of("portfolio","group","protectedCash","deduplication","intraday","aggregateFloors"))gates.putObject(key).put("verified",true).put("pass",true);gates.putObject("executionAccount").put("verified",true).put("ownerUserId",7).put("broker","富邦").put("subaccount","ISOLATED");
        ObjectNode shortSource=sources.putObject("short-sleeve");bind(shortSource,base,date);shortSource.putArray("bundles").add(bundle);sources.putObject("us-tactical").put("status","UNAVAILABLE");ObjectNode body=sources.putObject("market:台股:00881");body.put("symbol","00881").put("market","台股").put("volumeUnit","SHARES");ObjectNode quote=bundle.path("items").get(0).path("quote").deepCopy();quote.put("quoteStatus","LIVE").put("source","ISOLATED_FUBON").put("closed",false).put("volume",10000000).put("updatedAt",at.toString());body.set("quote",quote);body.set("radar",bundle.path("items").get(0).path("radar"));
        List<com.steven.assets.dto.QuoteDetailDto.OrderBookLevel> levels=new ArrayList<>();for(int i=0;i<5;i++)levels.add(new com.steven.assets.dto.QuoteDetailDto.OrderBookLevel(i+1,new BigDecimal("49.99").subtract(new BigDecimal(".01").multiply(BigDecimal.valueOf(i))),10L,new BigDecimal("50").add(new BigDecimal(".05").multiply(BigDecimal.valueOf(i))),10L));com.steven.assets.dto.QuoteDetailDto.Response book=new com.steven.assets.dto.QuoteDetailDto.Response("00881","ISOLATED","台股",true,true,"FUBON_BOOKS",null,at,at,"OPEN",new BigDecimal("50"),null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,levels);body.set("book",SrppReportModuleCalculator.normalize(J.valueToTree(book)));
        ObjectNode normalized=(ObjectNode)SrppReportModuleCalculator.normalize(sources);input.set("sources",normalized);ObjectNode vector=J.createObjectNode();normalized.fields().forEachRemaining(e->{ObjectNode r=vector.putObject(e.getKey());r.put("sourceId",e.getKey()).put("revision","isolated-full-short").put("sha256",SrppJcs.hash(e.getValue())).put("capturedAt",at.toString()).put("coverage",e.getKey().equals("us-tactical")?"NONE":"COMPLETE").put("validation",e.getKey().equals("us-tactical")?"UNAVAILABLE":"VERIFIED");});var old=base.frozen().facts();var facts=new DecisionFacts.Input(date,old.slot(),at,old.sessions(),old.totalAssets(),new BigDecimal("19200000"),old.termDeposits(),old.bondValue(),old.fx(),old.fxEvidence(),old.bearWindow(),old.symbols(),old.budget(),old.subaccounts(),old.emergencyValue());return new SrppReportModuleCalculatorTest.FrozenFixture(new DecisionInputCapturePort.Frozen(facts,input,vector,15,at.toString()),base.policy(),base.registered());
    }
    @Test void rawQuoteDetailDtoSupportsShortBuyAndSellWithoutSyntheticBookVerifiedFlag()throws Exception{for(boolean exit:List.of(false,true)){var f=fullShortFixture(exit);JsonNode all=SrppReportModuleCalculator.calculateShared(f.frozen(),f.policy(),model(),f.registered(),f.frozen().input().path("sources")),module=all.get(10);if(!exit&&com.steven.assets.srpp.SrppReserveAllocation.enabled(model())){assertThat(module.path("data").path("legs").toString()).contains("D222_MARKET_SELECTION_REQUIRED");assertThat(java.util.stream.StreamSupport.stream(module.path("data").path("legs").spliterator(),false).noneMatch(v->"ACTIONABLE_FOR_REPORT".equals(v.path("status").asText())&&"BUY".equals(v.path("action").asText()))).isTrue();continue;}JsonNode leg=java.util.stream.StreamSupport.stream(module.path("data").path("legs").spliterator(),false).filter(v->"ACTIONABLE_FOR_REPORT".equals(v.path("status").asText())&&(exit?"SELL":"BUY").equals(v.path("action").asText())).findFirst().orElseThrow(()->new AssertionError(module.toPrettyString()));assertThat(new BigDecimal(leg.path("units").asText())).isPositive();assertThat(module.path("status").asText()).isEqualTo("COMPLETE");assertThat(module.path("inputRefs").toString()).doesNotContain("us-tactical");assertThat(module.path("receipts").toString()).contains("HORIZON_NOT_APPLICABLE");}}
    @Test void settledReservePriorityBypassesOnlyTimingAndStillRespectsAllAmountCaps(){BigDecimal capacity=SrppReportStateCalculator.reserveDeployment(new BigDecimal("1000000"),new BigDecimal("500000"),new BigDecimal("900000"),new BigDecimal("800000"),new BigDecimal("700000"),new BigDecimal("100000"),BigDecimal.ONE,new BigDecimal("0.001425"),false,true);assertThat(capacity).isEqualByComparingTo("100000");assertThat(SrppReportStateCalculator.reserveDeployment(BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.ONE,BigDecimal.ZERO,true,true)).isZero();assertThat(SrppReportStateCalculator.reserveDeployment(BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.ONE,BigDecimal.ZERO,false,false)).isZero();}
    @Test void sameCaptureCurrentRecommendationsConsumeOneSharedCurrencyPool()throws Exception{var f=fullFixture();ArrayNode modules=SrppReportModuleCalculator.calculateShared(f.frozen(),f.policy(),model(),f.registered(),f.frozen().input().path("sources"));ObjectNode topup=(ObjectNode)modules.get(6);ObjectNode first=(ObjectNode)java.util.stream.StreamSupport.stream(topup.path("data").path("legs").spliterator(),false).filter(v->"ACTIONABLE_FOR_REPORT".equals(v.path("status").asText())).findFirst().orElseThrow();ObjectNode second=first.deepCopy();((ArrayNode)topup.path("data").path("legs")).add(second);BigDecimal cost=n(first.get("amount")).add(n(first.get("fees")));for(JsonNode fact:modules.get(2).path("data").path("facts"))if("deployableCapacity".equals(fact.path("name").asText())&&"TWD".equals(fact.path("subject").asText()))((ObjectNode)fact).put("value",cost.multiply(new BigDecimal("1.5")).toPlainString());SrppReportModuleCalculator.sharedFunds(modules);assertThat(first.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(second.path("status").asText()).isEqualTo("BLOCKED");assertThat(second.path("lots").asInt()).isZero();assertThat(second.path("amount").isNull()).isTrue();assertThat(second.path("blockingReasons").toString()).contains("CURRENT_REPORT_SHARED_FUNDS_EXHAUSTED");}

    private static ObjectNode d216Dynamic() throws Exception {
        ObjectNode policy = model().path("execution_policy").path("dynamic_allocation_policy_d141").deepCopy();
        policy.put("normal_equity_target", new BigDecimal("0.5653"));
        policy.putObject("daily_core_retention_d216").put("decision", "D-216").put("enabled", true)
                .put("aggregate_target_source", "normal_equity_target")
                .put("per_symbol_target_source", "detailed_target_allocation_2027");
        return policy;
    }

    private static JsonNode bullCase() throws Exception {
        for (JsonNode row : golden().path("cases"))
            if ("ladder".equals(row.path("kind").asText()) && "BULL".equals(row.path("mode").asText())) return row;
        throw new AssertionError("missing isolated bull fixture");
    }

    @Test void d216DailyBullUsesStrategicTargetWithoutChangingMonthlyProxy() throws Exception {
        ObjectNode policy = d216Dynamic();
        assertThat(n(policy.get("monthly_bull_first_equity_target"))).isEqualByComparingTo(".5");
        assertThat(SrppReportStateCalculator.bullSaleCapacity(policy, new BigDecimal("10000000"), new BigDecimal("5653000"))).isZero();
        assertThat(SrppReportStateCalculator.bullSaleCapacity(policy, new BigDecimal("10000000"), new BigDecimal("5652999"))).isZero();
        assertThat(SrppReportStateCalculator.bullSaleCapacity(policy, new BigDecimal("10000000"), new BigDecimal("6000000"))).isEqualByComparingTo("347000");
        JsonNode c = bullCase();
        JsonNode armed = SrppReportStateCalculator.ladderAdvance(policy, "BULL", c.path("before"), c.path("event"), 5);
        assertThat(n(armed.path("stateAfter").get("windowBudget"))).isEqualByComparingTo("347000");
        assertThat(n(armed.get("ladderAmount"))).isZero();
        ObjectNode correction = c.path("event").deepCopy();
        correction.put("gain", ".15").put("session", 5);
        JsonNode released = SrppReportStateCalculator.ladderAdvance(policy, "BULL", armed.path("stateAfter"), correction, 5);
        assertThat(n(released.get("ladderAmount"))).isEqualByComparingTo("27760");
        policy.remove("daily_core_retention_d216");
        JsonNode legacy = SrppReportStateCalculator.ladderAdvance(policy, "BULL", c.path("before"), c.path("event"), 5);
        assertThat(n(legacy.path("stateAfter").get("windowBudget"))).isEqualByComparingTo("1000000");
    }

    @Test void d216ExistingBullBudgetAndHighWaterStayButCurrentExcessClampsProposal() throws Exception {
        ObjectNode policy = d216Dynamic(), legacy = policy.deepCopy();
        legacy.remove("daily_core_retention_d216");
        JsonNode c = bullCase();
        ObjectNode before = SrppReportStateCalculator.ladderAdvance(legacy, "BULL", c.path("before"), c.path("event"), 5)
                .path("stateAfter").deepCopy();
        ObjectNode event = c.path("event").deepCopy();
        event.put("gain", ".15").put("equity", "5663000").put("session", 5);
        JsonNode result = SrppReportStateCalculator.ladderAdvance(policy, "BULL", before, event, 5);
        assertThat(n(result.get("ladderAmount"))).isEqualByComparingTo("10000");
        for (String key : List.of("windowBudget", "budget", "spent", "fills", "lastFill", "highWaterGain"))
            assertThat(result.path("stateAfter").get(key)).as(key).isEqualTo(before.get(key));
        before.put("lastAmount", "20000");
        assertThat(SrppReportStateCalculator.ladderAdvance(policy, "BULL", before, event, 5).path("growingFill").asBoolean()).isFalse();
        event.put("equity", "5653000");
        JsonNode noExcess = SrppReportStateCalculator.ladderAdvance(policy, "BULL", before, event, 5);
        assertThat(n(noExcess.get("ladderAmount"))).isZero();
        assertThat(noExcess.path("eligible").asBoolean()).isFalse();
    }

    @Test void d216InvalidDailyPolicyCannotOpenTheOldFiftyPercentBudget() throws Exception {
        ObjectNode policy = d216Dynamic();
        ((ObjectNode)policy.path("daily_core_retention_d216")).put("enabled", "true");
        assertThatThrownBy(() -> SrppReportStateCalculator.bullSaleCapacity(policy, new BigDecimal("10000000"), new BigDecimal("6000000")))
                .hasMessage("D216_CORE_RETENTION_POLICY_UNVERIFIED");
        ObjectNode invalid = d216Dynamic();
        invalid.put("normal_equity_target", ".4");
        assertThatThrownBy(() -> SrppReportStateCalculator.bullSaleCapacity(invalid, new BigDecimal("10000000"), new BigDecimal("6000000")))
                .hasMessage("D216_CORE_RETENTION_POLICY_UNVERIFIED");
    }

    @Test void d216SimplifiedDailyRegimeAlsoClampsLegacyLockedBudget() throws Exception {
        ObjectNode policy = d216Dynamic(), live = J.createObjectNode();
        live.put("verified", true).put("mode", "BULL").put("anchor", "100").put("highWater", "120")
                .put("price", "115").put("lockedBudget", "1000000").put("nextBatch", 0).put("cooldownVerified", true);
        JsonNode funding = model().path("execution_policy").path("stock_purchase_funding_policy_d150");
        for (String equity : new String[]{"5653000", "5663000"}) {
            JsonNode result = SrppReportModuleCalculator.regimeCapacity(live, policy, funding,
                    new BigDecimal("10000000"), new BigDecimal("3000000"), new BigDecimal("1000000"), new BigDecimal(equity), BigDecimal.ONE);
            assertThat(n(result.get("ladderAmount"))).isEqualByComparingTo(equity.equals("5653000") ? "0" : "10000");
        }
        policy.remove("daily_core_retention_d216");
        JsonNode legacy = SrppReportModuleCalculator.regimeCapacity(live, policy, funding,
                new BigDecimal("10000000"), new BigDecimal("3000000"), new BigDecimal("1000000"), new BigDecimal("5653000"), BigDecimal.ONE);
        assertThat(n(legacy.get("ladderAmount"))).isEqualByComparingTo("80000");
        policy.put("pre_retirement_rotation_equity_floor", ".4");
        live.put("preRetirementRotation", true);
        JsonNode oldTransition = SrppReportModuleCalculator.regimeCapacity(live, policy, funding,
                new BigDecimal("10000000"), new BigDecimal("3000000"), new BigDecimal("1000000"), new BigDecimal("4900000"), BigDecimal.ONE);
        assertThat(n(oldTransition.get("ladderAmount"))).isEqualByComparingTo("80000");
    }

    static ObjectNode d219BearState() {
        ObjectNode state=J.createObjectNode();
        state.put("verified",true).put("active",false).put("windowBudget","0").put("lastFill",-100)
                .put("lastAmount","0").put("initialBonds","0").put("bondsSold","0");
        for(String key:List.of("budget","spent","fills")){ArrayNode values=state.putArray(key);for(int i=0;i<5;i++)values.add("0");}
        return state;
    }
    static ObjectNode d219BearEvent(String drawdown,int session) {
        ObjectNode event=J.createObjectNode();
        event.put("verified",true).put("qualified",true).put("session",session).put("drawdown",drawdown)
                .put("total","10000000").put("equity","5000000").put("eligibleBonds","3000000")
                .put("totalBonds","3000000").put("availableCash","1000000");
        event.putArray("fills");return event;
    }
    @Test void d219CurrentModelStartsAtFifteenAndKeepsBoundaryQualificationAndCapacity()throws Exception {
        ObjectNode policy=model().path("execution_policy").path("dynamic_allocation_policy_d141").deepCopy();
        policy.remove("aggregate_equity_hard_cap_enabled");
        String[] thresholds={".15",".20",".25",".30",".35"};
        for(int i=0;i<5;i++)assertThat(n(policy.path("bear_ladder_d141").get(i).get("drawdown"))).isEqualByComparingTo(thresholds[i]);
        JsonNode below=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",d219BearState(),d219BearEvent("-.1499",10),5);
        assertThat(below.path("eligible").asBoolean()).isFalse();assertThat(n(below.get("ladderAmount"))).isZero();
        JsonNode first=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",d219BearState(),d219BearEvent("-.15",10),5);
        assertThat(first.path("eligible").asBoolean()).isTrue();assertThat(n(first.get("ladderAmount"))).isEqualByComparingTo("160000");
        assertThat(n(first.path("stateAfter").get("windowBudget"))).isEqualByComparingTo("2000000");
        for(String block:List.of("qualification","cashAndBondFloor","equityCap")) {
            ObjectNode event=d219BearEvent("-.35",10);
            if(block.equals("qualification"))event.put("qualified",false);
            if(block.equals("cashAndBondFloor"))event.put("availableCash","0").put("totalBonds",n(policy.get("total_bond_floor")).multiply(new BigDecimal("10000000")).toPlainString());
            if(block.equals("equityCap"))event.put("equity","7000000");
            JsonNode result=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",d219BearState(),event,5);
            assertThat(result.path("eligible").asBoolean()).as(block).isFalse();assertThat(n(result.get("ladderAmount"))).as(block).isZero();
        }
    }
    @Test void d224TopupIgnoresAggregateStockHeadroomButStillRequiresGroupAndCashRoom() {
        ObjectNode input = sizingInput().put("equity", "14000000");
        assertThat(SrppReportTopupSizing.calculate(input).path("lots").asInt()).isZero();
        input.remove(List.of("equity", "equityCap", "reservedEquityValue"));
        assertThat(SrppReportTopupSizing.calculate(input, false).path("lots").asInt()).isEqualTo(3);
        assertThat(SrppReportTopupSizing.calculate(input.deepCopy().put("group", "5600000"), false)
                .path("lots").asInt()).isZero();
        assertThat(SrppReportTopupSizing.calculate(input.deepCopy().put("settledTwd", "1600000"), false)
                .path("lots").asInt()).isZero();
    }

    @Test void d224BearBudgetCanArmAboveHistoricalStockCapButStillKeepsBondFloor() throws Exception {
        ObjectNode policy = model().path("execution_policy").path("dynamic_allocation_policy_d141").deepCopy();
        policy.put("aggregate_equity_hard_cap_enabled", false).put("total_bond_floor", new BigDecimal("0.05"));
        ObjectNode event = d219BearEvent("-.15", 10).put("equity", "7100000")
                .put("eligibleBonds", "600000").put("totalBonds", "600000").put("availableCash", "0");
        JsonNode funded = SrppReportStateCalculator.ladderAdvance(policy, "BEAR", d219BearState(), event, 5);
        assertThat(n(funded.path("stateAfter").get("windowBudget"))).isEqualByComparingTo("100000");
        event.put("totalBonds", "500000").put("eligibleBonds", "500000");
        JsonNode noSpend = SrppReportStateCalculator.ladderAdvance(policy, "BEAR", d219BearState(), event, 5);
        assertThat(n(noSpend.get("ladderAmount"))).isZero();
    }

    @Test void d224OverdueReserveRunsWithoutAggregateRoomAndMaintainsGroupRoom() {
        BigDecimal exhausted = SrppReportStateCalculator.reserveDeployment(BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.TEN, new BigDecimal("4"), BigDecimal.ZERO, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ZERO, false, true);
        BigDecimal permitted = SrppReportStateCalculator.reserveDeployment(BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.TEN, new BigDecimal("4"), BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ZERO, false, true);
        assertThat(exhausted).isZero();
        assertThat(permitted).isEqualByComparingTo("4");
    }

    @Test void d219FiveConfirmedBatchesKeepOneBudgetCooldownAndNoGapRelease()throws Exception {
        ObjectNode policy=model().path("execution_policy").path("dynamic_allocation_policy_d141").deepCopy();
        policy.remove("aggregate_equity_hard_cap_enabled");
        ObjectNode state=d219BearState();String[] drawdowns={"-.15","-.20","-.25","-.30","-.35"};
        String[] expected={"160000","240000","400000","500000","700000"},bondSales={"0","0","0","300000","700000"};
        BigDecimal paid=BigDecimal.ZERO;
        for(int i=0;i<5;i++) {
            int session=i*5;ObjectNode event=d219BearEvent(drawdowns[i],session);
            if(i>0) {
                JsonNode early=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",state,d219BearEvent("-.35",session-1),5);
                assertThat(n(early.get("ladderAmount"))).isZero();
            }
            JsonNode proposal=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",state,event,5);
            assertThat(proposal.path("nextBatch").asInt()).isEqualTo(i);
            assertThat(n(proposal.get("ladderAmount"))).isEqualByComparingTo(expected[i]);
            assertThat(proposal.path("growingFill").asBoolean()).isTrue();
            state=proposal.path("stateAfter").deepCopy();
            ObjectNode confirmation=d219BearEvent(drawdowns[i],session);
            confirmation.withArray("fills").addObject().put("confirmed",true).put("rung",i).put("session",session)
                    .put("deployed",expected[i]).put("bondSale",bondSales[i]);
            JsonNode filled=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",state,confirmation,5);
            state=filled.path("stateAfter").deepCopy();paid=paid.add(new BigDecimal(expected[i]));
            assertThat(n(filled.get("ladderAmount"))).isZero();
            assertThat(n(state.get("windowBudget"))).isEqualByComparingTo("2000000");
            assertThat(n(state.path("fills").get(i))).isEqualByComparingTo("1");
            if(i==0) {
                JsonNode notYetSecond=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",state,d219BearEvent("-.1999",session+5),5);
                assertThat(n(notYetSecond.get("ladderAmount"))).isZero();
            }
        }
        assertThat(paid).isEqualByComparingTo("2000000");
        JsonNode complete=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",state,d219BearEvent("-.35",100),5);
        assertThat(complete.path("eligible").asBoolean()).isFalse();assertThat(n(complete.get("ladderAmount"))).isZero();
        JsonNode gap=SrppReportStateCalculator.ladderAdvance(policy,"BEAR",d219BearState(),d219BearEvent("-.35",0),5);
        assertThat(gap.path("nextBatch").asInt()).isZero();assertThat(n(gap.get("ladderAmount"))).isEqualByComparingTo("160000");
    }

}
