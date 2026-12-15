package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class SrppD238TopupTest {
    static ObjectNode model()throws Exception{ObjectNode m=(ObjectNode)SrppReportStateTopupCalculatorTest.model();m.withObject("execution_policy").putObject("self_managed_funding_d238").put("enabled",true).put("d218_stage_budget_required",false);return m;}
    static SrppReportModuleCalculatorTest.FrozenFixture frame()throws Exception{
        var f=SrppReportStateTopupCalculatorTest.fullFixture();ObjectNode input=f.frozen().input(),vector=f.frozen().sourceVector(),sources=(ObjectNode)input.path("sources");((ObjectNode)sources.path("assets").path("snapshot").path("deposits").get(0)).put("depositType","定存");sources.putObject("topup-state").put("status","UNAVAILABLE");((ObjectNode)vector.path("topup-state")).put("validation","UNAVAILABLE").put("coverage","NONE");sources.fields().forEachRemaining(e->((ObjectNode)vector.path(e.getKey())).put("sha256",SrppJcs.hash(e.getValue())));return rebuild(f,input,vector);
    }
    static SrppReportModuleCalculatorTest.FrozenFixture rebuild(SrppReportModuleCalculatorTest.FrozenFixture f,ObjectNode input,ObjectNode vector){return new SrppReportModuleCalculatorTest.FrozenFixture(new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(f.frozen().facts(),input,vector,f.frozen().assetSnapshotId(),f.frozen().assetGeneratedAt()),f.policy(),f.registered());}

    static JsonNode topup(ArrayNode modules){return modules.get(6);}
    static JsonNode actionable(JsonNode module){for(JsonNode leg:module.path("data").path("legs"))if("ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText()))return leg;throw new AssertionError(module.toPrettyString());}
    static ArrayNode calculate(SrppReportModuleCalculatorTest.FrozenFixture f,JsonNode m){return SrppReportModuleCalculator.calculateShared(f.frozen(),f.policy(),m,f.registered(),f.frozen().input().path("sources"));}
    @Test void missingWaveAndPendingDoNotEraseD238QualifiedTopup()throws Exception{
        var f=frame();JsonNode result=topup(calculate(f,model()));JsonNode leg=actionable(result);
        assertThat(leg.path("lots").asInt()).isPositive();assertThat(result.path("inputRefs").toString()).doesNotContain("topup-state");
        assertThat(leg.path("receipts").toString()).contains("D238_POOLED_HEADROOM_LESS_REPORT_RESERVATIONS_AND_PRIOR_BUYS","d218Stabilized","D144_OFFICIAL_SOURCE_UNAVAILABLE_BEST_LEVEL_LIMIT_ONLY").doesNotContain("d218BudgetCeiling");
        assertThat(f.frozen().sourceVector().path("topup-state").path("validation").asText()).isEqualTo("UNAVAILABLE");
    }
    @Test void legacyPolicyStillRequiresWaveAndPending()throws Exception{var f=frame();ObjectNode legacy=model();legacy.withObject("execution_policy").remove("self_managed_funding_d238");JsonNode result=topup(calculate(f,legacy));assertThat(result.toString()).doesNotContain("ACTIONABLE_FOR_REPORT").contains("STABILIZATION_STATE_UNAVAILABLE");}
    @Test void missingReservationsStillBlocksD238()throws Exception{var f=frame();ObjectNode vector=f.frozen().sourceVector();((ObjectNode)vector.path("report-reservations")).put("validation","UNAVAILABLE");f=rebuild(f,f.frozen().input(),vector);assertThat(topup(calculate(f,model())).toString()).doesNotContain("ACTIONABLE_FOR_REPORT").contains("D238_REPORT_RESERVATIONS_UNAVAILABLE");}
    @Test void brokenIntradayLowStillBlocksStabilization()throws Exception{var f=frame();ObjectNode input=f.frozen().input(),vector=f.frozen().sourceVector();for(String code:List.of("0056","00713","00878")){ObjectNode market=(ObjectNode)input.path("sources").path("market:台股:"+code);((ObjectNode)market.path("quote")).put("lowPrice","1");((ObjectNode)vector.path("market:台股:"+code)).put("sha256",SrppJcs.hash(market));}JsonNode m=topup(calculate(rebuild(f,input,vector),model()));for(JsonNode leg:m.path("data").path("legs"))if(!"00919".equals(leg.path("symbol").asText()))assertThat(leg.path("status").asText()).isNotEqualTo("ACTIONABLE_FOR_REPORT");}
    @Test void priorBuyConsumesBothPoolsAndUnexemptLegCannotUsePolicyPool()throws Exception{
        var f=frame();ArrayNode modules=calculate(f,model());ObjectNode topup=(ObjectNode)topup(modules);ObjectNode first=(ObjectNode)actionable(topup);ObjectNode second=first.deepCopy();((ArrayNode)topup.path("data").path("legs")).add(second);
        BigDecimal cost=new BigDecimal(first.path("amount").asText()).add(new BigDecimal(first.path("fees").asText()));
        for(JsonNode l:List.of(first,second)){ArrayNode rs=(ArrayNode)l.path("receipts");for(int i=rs.size()-1;i>=0;i--)if("SHARED_CURRENCY_CAPACITY".equals(rs.get(i).path("ruleId").asText()))rs.remove(i);}
        SrppReportModuleCalculator.sharedFunds(modules,new SrppReportModuleCalculator.SelfManagedCapacity(cost.multiply(new BigDecimal("1.5")),"PASS","test"));assertThat(first.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(second.path("blockingReasons").toString()).contains("CURRENT_REPORT_SHARED_FUNDS_EXHAUSTED");
        ObjectNode other=first.deepCopy();other.put("strategy","UNEXEMPT");assertThat(SrppReportModuleCalculator.selfManagedLeg("DIVIDEND_TOPUP",other)).isFalse();
    }
    @Test void verifiedDefensiveRegimeAndReachedTargetRemainBlocked()throws Exception{
        var f=frame();ObjectNode input=f.frozen().input(),vector=f.frozen().sourceVector();ObjectNode regime=input.withObject("sources").putObject("regime");regime.put("verified",true).put("ownerUserId",7).put("tradingDate",f.frozen().facts().date().toString()).put("policyBundleSha256",f.policy().bundleHash()).put("coverage","COMPLETE").put("mode","DEFENSIVE");vector.putObject("regime").put("validation","VERIFIED").put("coverage","COMPLETE").put("sha256",SrppJcs.hash(regime));JsonNode result=topup(calculate(rebuild(f,input,vector),model()));assertThat(result.toString()).doesNotContain("ACTIONABLE_FOR_REPORT").contains("DEFENSIVE_MODE_BLOCK");
        ObjectNode m=model();m.withObject("detailed_target_allocation_2027").put("0056",0);result=topup(calculate(f,m));for(JsonNode leg:result.path("data").path("legs"))if("0056".equals(leg.path("symbol").asText()))assertThat(leg.path("blockingReasons").toString()).contains("TOPUP_TARGET_REACHED");
    }
    @Test void bestLevelLimitCannotConsumeWorseAskDepth()throws Exception{
        ObjectNode sizing=SrppReportStateTopupCalculatorTest.sizingInput();for(JsonNode level:sizing.path("levels"))((ObjectNode)level).put("askVolumeLots",1);sizing.put("bestLevelOnly",true);JsonNode out=SrppReportTopupSizing.calculate(sizing);assertThat(new BigDecimal(out.path("limitPrice").asText())).isEqualByComparingTo(sizing.path("levels").get(0).path("askPrice").asText());assertThat(out.path("lots").asInt()).isEqualTo(1);
    }

    @Test void onlyVerifiedBearAliasesReplaceOrdinaryTopups() throws Exception {
        for (String alias : List.of("BEAR", "REBALANCE_BEAR_WINDOW")) {
            var f = frame();
            ObjectNode input = f.frozen().input(), vector = f.frozen().sourceVector();
            ObjectNode source = input.withObject("sources").putObject("regime").put("verified",true)
                    .put("ownerUserId",7).put("tradingDate",f.frozen().facts().date().toString())
                    .put("policyBundleSha256",f.policy().bundleHash()).put("coverage","COMPLETE").put("mode",alias);
            ObjectNode proof = vector.putObject("regime").put("validation","VERIFIED").put("coverage","COMPLETE")
                    .put("sha256",SrppJcs.hash(source));
            var modules = calculate(rebuild(f,input,vector),model());
            assertThat(topup(modules).toString()).contains("BEAR_SEQUENCE_REPLACES_TOPUP").doesNotContain("ACTIONABLE_FOR_REPORT");
            assertThat(modules.get(9).toString()).contains("BEAR_ROTATION_PAUSED");
            proof.put("validation","UNAVAILABLE");
            assertThat(actionable(topup(calculate(rebuild(f,input,vector),model()))).path("lots").asInt()).isPositive();
        }
    }
}
