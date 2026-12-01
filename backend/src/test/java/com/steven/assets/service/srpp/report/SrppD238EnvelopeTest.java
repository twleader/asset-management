package com.steven.assets.service.srpp.report;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class SrppD238EnvelopeTest {
 @Test void actualTopupAllowsUnavailableLegacyStateAndRejectsGateMutations()throws Exception{
  var f=SrppD238TopupTest.frame();var model=SrppD238TopupTest.model();var module=SrppD238TopupTest.topup(SrppD238TopupTest.calculate(f,model));
  var legs=module.path("data").path("legs");var vector=f.frozen().sourceVector();
  SrppReportEnvelopeValidator.d238Legs("DIVIDEND_TOPUP",legs,model,vector);
  for(String mutation:java.util.List.of("legacyRefs","stabilized","tradability","source")){
   ArrayNode changed=(ArrayNode)legs.deepCopy();ObjectNode leg=(ObjectNode)SrppD238TopupTest.actionable(new ObjectMapper().createObjectNode().set("data",new ObjectMapper().createObjectNode().set("legs",changed)));
   ObjectNode changedVector=vector.deepCopy();
   for(JsonNode r:leg.path("receipts")){
    if(mutation.equals("legacyRefs")&&r.path("ruleId").asText().equals("SHARED_CURRENCY_CAPACITY"))((ArrayNode)r.path("inputRefs")).add("topup-state");
    if(mutation.equals("stabilized")&&r.path("ruleId").asText().equals("D218_STABILIZATION"))((ObjectNode)r.path("values").get(0)).put("value","0");
    if(mutation.equals("tradability")&&r.path("ruleId").asText().equals("TRADABILITY"))((ObjectNode)r).put("reason","UNKNOWN");
   }
   if(mutation.equals("source"))((ObjectNode)changedVector.path("assets")).put("validation","UNAVAILABLE");
   assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs("DIVIDEND_TOPUP",changed,model,changedVector)).as(mutation).isInstanceOf(IllegalArgumentException.class);
  }
 }
 @Test void bondPendingIsPolicyOnlyAndSubaccountsRemainRequired()throws Exception{
  var mapper=new ObjectMapper();var model=SrppD238TopupTest.model();ObjectNode vector=mapper.createObjectNode();
  for(String ref:java.util.List.of("assets","policy","report-reservations","subaccounts"))vector.putObject(ref).put("validation","VERIFIED");
  vector.putObject("pending:00865B").put("validation","UNAVAILABLE");vector.putObject("topup-state").put("validation","UNAVAILABLE");
  for(String strategy:java.util.List.of("STRATEGIC_FUBON","EMERGENCY_CATHAY")){
   ArrayNode legs=mapper.createArrayNode();ObjectNode leg=legs.addObject().put("status","ACTIONABLE_FOR_REPORT").put("action","BUY").put("symbol","00865B").put("strategy",strategy);ArrayNode receipts=leg.putArray("receipts");
   receipts.addObject().put("ruleId","PENDING").put("status","PASS").put("reason","D238_SELF_MANAGED_PENDING").putArray("inputRefs").add("policy");
   receipts.addObject().put("ruleId","SUBACCOUNTS").put("status","PASS").putArray("inputRefs").add("subaccounts");
   receipts.addObject().put("ruleId","SHARED_CURRENCY_CAPACITY").put("status","PASS").putArray("inputRefs").add("assets").add("report-reservations").add("policy");
   SrppReportEnvelopeValidator.d238Legs("BOND_D130_D195",legs,model,vector);
   ((ObjectNode)vector.path("subaccounts")).put("validation","UNAVAILABLE");
   assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs("BOND_D130_D195",legs,model,vector)).isInstanceOf(IllegalArgumentException.class);
   ((ObjectNode)vector.path("subaccounts")).put("validation","VERIFIED");
   ((ObjectNode)receipts.get(0)).put("reason","UNKNOWN");
   assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs("BOND_D130_D195",legs,model,vector)).isInstanceOf(IllegalArgumentException.class);
   ((ObjectNode)receipts.get(0)).put("reason","D238_SELF_MANAGED_PENDING");leg.put("symbol","00719B");
   assertThatThrownBy(()->SrppReportEnvelopeValidator.d238Legs("BOND_D130_D195",legs,model,vector)).isInstanceOf(IllegalArgumentException.class);
  }
 }

}
