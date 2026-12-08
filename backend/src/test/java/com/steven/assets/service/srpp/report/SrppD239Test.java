package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.srpp.decision.SrppD239;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Task 655: D-239 never queries, deducts, deduplicates on or blocks on unfilled broker orders. */
class SrppD239Test {
    static final JsonNodeFactory F=JsonNodeFactory.instance;

    static ObjectNode model(boolean d239){
        ObjectNode m=F.objectNode();ObjectNode c=m.putObject("execution_policy").putObject("self_managed_funding_d238");
        c.put("enabled",true).put("d218_stage_budget_required",false).put("pending_orders_never_required_all_legs_d239",d239);return m;
    }

    @Test void flagRequiresD238AndExplicitTrue()throws Exception{
        assertThat(SrppD239.enabled(model(true))).isTrue();
        assertThat(SrppD239.enabled(model(false))).isFalse();
        ObjectNode noD238=model(true);((ObjectNode)noD238.path("execution_policy").path("self_managed_funding_d238")).put("d218_stage_budget_required",true);
        assertThat(SrppD239.enabled(noD238)).isFalse();
        ObjectNode text=model(true);((ObjectNode)text.path("execution_policy").path("self_managed_funding_d238")).put("pending_orders_never_required_all_legs_d239","true");
        assertThat(SrppD239.enabled(text)).isFalse();
        assertThat(SrppD239.enabled(F.objectNode())).isFalse();
        assertThat(SrppD239.enabledRaw(new ObjectMapper().writeValueAsString(model(true)))).isTrue();
        assertThat(SrppD239.enabledRaw("not json")).isFalse();
    }

    @Test void currentEmbeddedBundleEnablesD239()throws Exception{
        try(var in=SrppD239Test.class.getResourceAsStream("/srpp/decision/model_inputs.json")){
            assertThat(SrppD239.enabled(new ObjectMapper().readTree(in))).isTrue();
        }
    }

    @Test void d223BudgetExcludesBrokerOrdersAndCountsLinkedReservationPlainly(){
        ObjectNode cfg=SrppNamedCashBuyBudgetTest.cfg().put("budget_includes_pending_orders",false);
        ObjectNode r=SrppNamedCashBuyBudgetTest.source("rows");
        SrppNamedCashBuyBudgetTest.reserve(r,"linked").put("linkedOrderId","not-queried");
        // No pending source at all: it must never be read.
        JsonNode n=SrppNamedCashBuyBudget.evaluate(cfg,SrppNamedCashBuyBudgetTest.plan(),NullNode.instance,r,SrppNamedCashBuyBudgetTest.DAY);
        assertThat(n.path("status").asText()).isEqualTo("PASS");
        assertThat(n.path("committedTwd").asText()).isEqualTo("40057");
        assertThat(n.path("remainingTwd").asText()).isEqualTo("359943");
        for(JsonNode e:n.path("accountingEntries"))assertThat(e.path("id").asText()).doesNotStartWith("PENDING:");
        // The legacy true policy still requires the pending source (unchanged behavior).
        JsonNode legacy=SrppNamedCashBuyBudget.evaluate(SrppNamedCashBuyBudgetTest.cfg(),SrppNamedCashBuyBudgetTest.plan(),NullNode.instance,r,SrppNamedCashBuyBudgetTest.DAY);
        assertThat(legacy.path("status").asText()).isEqualTo("UNAVAILABLE");
        // D-239 takes precedence over a true budget flag: all four combinations.
        ObjectNode orders=SrppNamedCashBuyBudgetTest.source("orders");SrppNamedCashBuyBudgetTest.order(orders,"open");
        for(boolean d239:new boolean[]{true,false})for(boolean include:new boolean[]{true,false}){
            ObjectNode c=SrppNamedCashBuyBudgetTest.cfg().put("budget_includes_pending_orders",include);
            JsonNode out=SrppNamedCashBuyBudget.evaluate(c,SrppNamedCashBuyBudgetTest.plan(),orders,SrppNamedCashBuyBudgetTest.source("rows"),SrppNamedCashBuyBudgetTest.DAY,d239);
            assertThat(out.path("committedTwd").asText()).as(d239+"/"+include).isEqualTo(!d239&&include?"40057":"0");
        }
        // A non-boolean policy value is not a policy.
        JsonNode bad=SrppNamedCashBuyBudget.evaluate(SrppNamedCashBuyBudgetTest.cfg().put("budget_includes_pending_orders","false"),SrppNamedCashBuyBudgetTest.plan(),NullNode.instance,r,SrppNamedCashBuyBudgetTest.DAY);
        assertThat(bad.path("reason").asText()).isEqualTo("D223_BUDGET_POLICY_UNAVAILABLE");
    }

    @Test void d215RefsDropTopupStateOnlyForPendingFundingReservationsAndDeduplication(){
        assertThat(SrppReportMediumDipCalculator.refs("PENDING","0050",true)).containsExactly("policy");
        for(String rule:List.of("FUNDING","RESERVATIONS","DEDUPLICATION"))
            assertThat(SrppReportMediumDipCalculator.refs(rule,"0050",true)).doesNotContain("topup-state").contains("report-reservations","assets","policy","classifications","market:台股:0050");
        assertThat(SrppReportMediumDipCalculator.refs("EXECUTION_ACCOUNT","0050",true)).contains("topup-state");
        assertThat(SrppReportMediumDipCalculator.refs("PENDING","0050",false)).contains("topup-state");
    }

    static ArrayNode legs(String module,String symbol,String strategy,String pendingReason,List<String> pendingRefs){
        ArrayNode legs=F.arrayNode();ObjectNode leg=legs.addObject().put("status","ACTIONABLE_FOR_REPORT").put("action","BUY").put("symbol",symbol).put("strategy",strategy);ArrayNode receipts=leg.putArray("receipts");
        ArrayNode refs=receipts.addObject().put("ruleId","PENDING").put("status","PASS").put("reason",pendingReason).putArray("inputRefs");pendingRefs.forEach(refs::add);
        if("00865B".equals(symbol))receipts.addObject().put("ruleId","SUBACCOUNTS").put("status","PASS").putArray("inputRefs").add("subaccounts");
        receipts.addObject().put("ruleId","SHARED_CURRENCY_CAPACITY").put("status","PASS").putArray("inputRefs").add("assets").add("report-reservations").add("policy");
        return legs;
    }

    @Test void envelopeRequiresPolicyPendingReceiptForEveryNonTopupLeg(){
        ObjectNode vector=F.objectNode();for(String ref:List.of("assets","policy","report-reservations","subaccounts"))vector.putObject(ref).put("validation","VERIFIED");
        vector.putObject("topup-state").put("validation","UNAVAILABLE");
        for(String[] c:new String[][]{{"BOND_D130_D195","00865B","STRATEGIC_FUBON"},{"BOND_D130_D195","00719B","STRATEGIC_FUBON"},{"STRATEGIC_BUY_GATES","0050","NAMED_DEEP_DRAWDOWN_D215"}}){
            SrppReportEnvelopeValidator.d238Legs(c[0],legs(c[0],c[1],c[2],SrppD239.REASON,List.of("policy")),model(true),vector);
            assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs(c[0],legs(c[0],c[1],c[2],"D238_SELF_MANAGED_PENDING",List.of("policy")),model(true),vector)).as(c[1]).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs(c[0],legs(c[0],c[1],c[2],SrppD239.REASON,List.of("pending:"+c[1])),model(true),vector)).as(c[1]).isInstanceOf(IllegalArgumentException.class);
            ArrayNode legacyShared=legs(c[0],c[1],c[2],SrppD239.REASON,List.of("policy"));
            for(JsonNode r:legacyShared.get(0).path("receipts"))if("SHARED_CURRENCY_CAPACITY".equals(r.path("ruleId").asText()))((ArrayNode)r.path("inputRefs")).add("topup-state");
            assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs(c[0],legacyShared,model(true),vector)).as(c[1]).isInstanceOf(IllegalArgumentException.class);
        }
        // Pre-D-239 bundle: 00865B keeps the D-238 receipt and others are not policy receipts.
        SrppReportEnvelopeValidator.d238Legs("BOND_D130_D195",legs("BOND_D130_D195","00865B","STRATEGIC_FUBON","D238_SELF_MANAGED_PENDING",List.of("policy")),model(false),vector);
        assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs("BOND_D130_D195",legs("BOND_D130_D195","00865B","STRATEGIC_FUBON",SrppD239.REASON,List.of("policy")),model(false),vector)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void envelopeRejectsOrderBasedZeroLegs(){
        ObjectNode vector=F.objectNode();for(String ref:List.of("assets","policy","report-reservations"))vector.putObject(ref).put("validation","VERIFIED");
        ArrayNode legacyReceipt=legs("STRATEGIC_BUY_GATES","0050","NAMED_DEEP_DRAWDOWN_D215","D215_OFFICIAL_PENDING_UNAVAILABLE",List.of("topup-state"));
        ((ObjectNode)legacyReceipt.get(0)).put("status","BLOCKED");((ObjectNode)legacyReceipt.get(0).path("receipts").get(0)).put("status","UNAVAILABLE");
        assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs("STRATEGIC_BUY_GATES",legacyReceipt,model(true),vector)).isInstanceOf(IllegalArgumentException.class);
        ArrayNode orderBlock=legs("STRATEGIC_BUY_GATES","0050","NAMED_DEEP_DRAWDOWN_D215",SrppD239.REASON,List.of("policy"));
        ((ObjectNode)orderBlock.get(0)).put("status","BLOCKED").putArray("blockingReasons").add("D215_PENDING_BUY_ALREADY_PRESENT");
        assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs("STRATEGIC_BUY_GATES",orderBlock,model(true),vector)).isInstanceOf(IllegalArgumentException.class);
        ArrayNode ordinaryBlock=legs("STRATEGIC_BUY_GATES","0050","NAMED_DEEP_DRAWDOWN_D215",SrppD239.REASON,List.of("policy"));
        ((ObjectNode)ordinaryBlock.get(0)).put("status","BLOCKED").putArray("blockingReasons").add("D215_RADAR_DIRECTION_BLOCK");
        SrppReportEnvelopeValidator.d238Legs("STRATEGIC_BUY_GATES",ordinaryBlock,model(true),vector);
        // Pre-D-239 bundles keep accepting their own zero-leg receipts.
        SrppReportEnvelopeValidator.d238Legs("STRATEGIC_BUY_GATES",legacyReceipt,model(false),vector);
    }

    @Test void orderReasonDetectionStripsDecisionPrefixAndKeepsLegitimateBlocks(){
        for(String r:List.of("D236_LINKED_RESERVATION_ORDER_UNAVAILABLE","D215_PENDING_BUY_ALREADY_PRESENT","US_EXACT_PENDING_BUY_EXISTS","D226_OFFICIAL_PENDING_UNAVAILABLE:2881","OFFICIAL_ALL_CURRENCY_PENDING_ORDERS_UNAVAILABLE"))
            assertThat(SrppReportEnvelopeValidator.d239OrderReason(r)).as(r).isTrue();
        for(String r:List.of("SHORT_TERM_EXIT_PENDING_OR_BLOCKED","D236_REPORT_RESERVATIONS_UNAVAILABLE","D227_LLM_SELL_EXECUTION_PENDING","D215_RADAR_DIRECTION_BLOCK",SrppD239.REASON))
            assertThat(SrppReportEnvelopeValidator.d239OrderReason(r)).as(r).isFalse();
    }

    @Test void sharedFundsUsesReservationOnlyRefsForNonExemptLegsUnderD239(){
        for(boolean d239:new boolean[]{true,false}){
            ArrayNode modules=F.arrayNode();for(int i=0;i<2;i++)modules.addObject().put("moduleId","M"+i).putObject("data").putArray("legs");
            ObjectNode funding=modules.addObject().put("moduleId","FUNDING_CAPACITY");funding.putObject("data").putArray("legs");
            ((ArrayNode)funding.path("data").withArray("facts")).addObject().put("name","deployableCapacity").put("subject","TWD").put("quality","EXACT").put("value","100000");
            ObjectNode module=modules.addObject().put("moduleId","STRATEGIC_BUY_GATES").put("status","COMPLETE");module.putArray("inputRefs");module.putArray("missing");module.putArray("reasonCodes");
            ObjectNode leg=((ArrayNode)module.putObject("data").putArray("legs")).addObject().put("status","ACTIONABLE_FOR_REPORT").put("action","BUY").put("currency","TWD").put("market","台股").put("symbol","0050").put("strategy","NAMED_DEEP_DRAWDOWN_D215").put("amount","1000").put("fees","20");leg.putArray("receipts");leg.putArray("blockingReasons");
            SrppReportModuleCalculator.sharedFunds(modules,new SrppReportModuleCalculator.SelfManagedCapacity(java.math.BigDecimal.ZERO,"PASS","X").withD239(d239));
            JsonNode shared=leg.path("receipts").get(0);Set<String> refs=new TreeSet<>();shared.path("inputRefs").forEach(v->refs.add(v.asText()));
            assertThat(shared.path("status").asText()).isEqualTo("PASS");
            if(d239)assertThat(refs).containsExactlyInAnyOrder("assets","report-reservations","policy");
            else assertThat(refs).contains("topup-state");
        }
    }
}
