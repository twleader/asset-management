package com.steven.assets.service.srpp.decision;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class D238SubaccountsTest {
 ObjectNode model(){ObjectNode m=JsonNodeFactory.instance.objectNode();var c=m.putObject("execution_policy").putObject("self_managed_funding_d238");c.put("enabled",true).put("d218_stage_budget_required",false);c.putObject("subaccount_00865B_broker_roles").put("國泰證券","EMERGENCY").put("富邦證券","STRATEGIC");return m;}
 ObjectNode assets(){ObjectNode a=JsonNodeFactory.instance.objectNode();var s=a.putObject("snapshot");s.put("id",1);var rows=s.putArray("stocks");var l=a.putObject("liveAssets");l.put("snapshotId",1);var live=l.putArray("stocks");for(int i=1;i<=2;i++){rows.addObject().put("id",i).put("stockCode","00865B").put("market","台股").put("shares",1000).put("brokerDisplayName",i==1?"國泰證券":"富邦證券");live.addObject().put("holdingId",i).put("stockCode","00865B").put("market","台股").put("shares",1000).put("liveValue",10000*i).put("valuationSource","TARGET_SESSION_PRICE");}return a;}
 @Test void calculatorPendingRefsArePolicyOnlyForD23800865B(){for(boolean enabled:new boolean[]{true,false}){var r=DailyDecisionCalculator.calculate(DailyDecisionCalculatorTest.POLICY,DailyDecisionCalculatorTest.input(),enabled);for(var c:r.candidates())for(var receipt:c.receipts())if(receipt.ruleId().equals("PENDING")){assertThat(receipt.inputRefs()).containsExactly(enabled&&c.symbol().equals("00865B")?"policy":"pending:"+c.symbol());assertThat(receipt.status()).isEqualTo("PASS");assertThat(receipt.reason()).isEqualTo(enabled&&c.symbol().equals("00865B")?"D238_SELF_MANAGED_PENDING":"VERIFIED");}}}
 @Test void reconcilesBothBrokersWithoutPendingSource(){var r=D238Subaccounts.resolve(assets(),model());assertThat(r.evidence().verified()).isTrue();assertThat(r.emergencyValue()).isEqualByComparingTo("10000");assertThat(r.source().path("holdings").size()).isEqualTo(2);}
 @Test void splitMustBePositiveIntegralPairedAndMatchFubonTotal() {
     var a = assets();
     var row = (ObjectNode) a.at("/snapshot/stocks/1");
     row.put("cashShares", 250);
     assertThat(D238Subaccounts.resolve(a, model()).evidence().verified()).isFalse();
     row.put("lentShares", 750);
     assertThat(D238Subaccounts.resolve(a, model()).evidence().verified()).isTrue();
     row.put("lentShares", 749);
     assertThat(D238Subaccounts.resolve(a, model()).evidence().verified()).isFalse();
     row.put("cashShares", 1000).put("lentShares", 0);
     assertThat(D238Subaccounts.resolve(a, model()).evidence().verified()).isFalse();
     row.put("cashShares", 250.5).put("lentShares", 749.5);
     assertThat(D238Subaccounts.resolve(a, model()).evidence().verified()).isFalse();
     row.put("cashShares", 250).put("lentShares", 750);
     ((ObjectNode) a.at("/snapshot/stocks/0")).put("cashShares", 500).put("lentShares", 500);
     assertThat(D238Subaccounts.resolve(a, model()).evidence().verified()).isFalse();
 }
 @Test void malformedDecimalTextNeverQualifies(){for(String bad:new String[]{"01","1.0","1e3","NaN","-0"," 1000","1,000","","9".repeat(81)})for(String field:new String[]{"shares","liveValue"}){var a=assets();((ObjectNode)a.path("liveAssets").path("stocks").get(0)).put(field,bad);assertThat(D238Subaccounts.resolve(a,model()).evidence().verified()).as(field+":"+bad).isFalse();}}
 @Test void missingBrokerDoesNotMeanZero(){var a=assets();((ArrayNode)a.path("snapshot").path("stocks")).remove(0);((ArrayNode)a.path("liveAssets").path("stocks")).remove(0);assertThat(D238Subaccounts.resolve(a,model()).evidence().verified()).isFalse();}
 @Test void unknownBrokerAndMismatchedSharesAndSnapshotAreRejected(){for(int mode=0;mode<3;mode++){var a=assets();if(mode==0)((ObjectNode)a.path("snapshot").path("stocks").get(0)).put("brokerDisplayName","其他券商");if(mode==1)((ObjectNode)a.path("liveAssets").path("stocks").get(0)).put("shares",999);if(mode==2)((ObjectNode)a.path("liveAssets")).put("snapshotId",2);assertThat(D238Subaccounts.resolve(a,model()).evidence().verified()).isFalse();}}
 @Test void oldOrIncompletePolicyNeverEnables(){var m=model();((ObjectNode)m.path("execution_policy").path("self_managed_funding_d238")).remove("d218_stage_budget_required");assertThat(D238Subaccounts.resolve(assets(),m).evidence().verified()).isFalse();assertThat(D238Subaccounts.resolve(assets(),JsonNodeFactory.instance.objectNode()).evidence().verified()).isFalse();}
 @Test void missingOrStaleLiveValuationRejected(){var a=assets();((ObjectNode)a.path("liveAssets").path("stocks").get(0)).put("valuationSource","FALLBACK");assertThat(D238Subaccounts.resolve(a,model()).evidence().verified()).isFalse();}
}
