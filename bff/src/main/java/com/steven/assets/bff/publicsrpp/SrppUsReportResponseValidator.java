package com.steven.assets.bff.publicsrpp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.MediaType;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;

/** Independent transport/identity/source integrity checks; never calculates investment rules. */
final class SrppUsReportResponseValidator {
 private SrppUsReportResponseValidator() {}
 static void validate(SrppUsReportQuery q,Long owner,MediaType type,byte[] bytes){
  if(type==null||!"application".equalsIgnoreCase(type.getType())||!"json".equalsIgnoreCase(type.getSubtype()))fail();
  JsonNode r=SrppDailyContextResponseValidator.parseStrict(bytes);SrppUsSchemaValidator.validate(r);
  fields(r,"schemaVersion","apiScope","status","calculationRunId","identity","calculatorVersion","capturedAt","publishedAt","displayReportTime","session","inputBundle","sourceVector","inputSnapshotSha256","modules","tradeAuthorization","placesOrders","contentSha256");
  if(!r.path("schemaVersion").isIntegralNumber()||r.path("schemaVersion").intValue()!=1||!"US_REPORT_CALCULATIONS".equals(text(r,"apiScope"))||!"FINAL".equals(text(r,"status")))fail();
  falseValue(r,"tradeAuthorization");falseValue(r,"placesOrders");sha(r,"contentSha256");sha(r,"inputSnapshotSha256");
  if(!text(r,"calculationRunId").matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||q.calculationRunId()!=null&&!q.calculationRunId().equals(text(r,"calculationRunId")))fail();
  if(!"US_REPORT_CALCULATOR_V1".equals(text(r,"calculatorVersion")))fail();
  JsonNode i=r.get("identity");fields(i,"ownerUserId","consumer","market","sessionDate","reportSlot","policyBundleSha256","swaggerSha256");
  if(owner==null||!i.path("ownerUserId").isIntegralNumber()||i.path("ownerUserId").longValue()!=owner||!q.consumer().equals(text(i,"consumer"))||!q.market().equals(text(i,"market"))||!q.sessionDate().equals(text(i,"sessionDate"))||!q.reportSlot().equals(text(i,"reportSlot"))||!q.policyBundleSha256().equals(text(i,"policyBundleSha256"))||!q.swaggerSha256().equals(text(i,"swaggerSha256")))fail();
  var captured=time(r,"capturedAt");var published=time(r,"publishedAt");
  if(published.isBefore(captured)||!captured.atZoneSameInstant(ZoneId.of("America/New_York")).toLocalDate().toString().equals(q.sessionDate()))fail();
  String display=text(r,"displayReportTime");if(!Set.of("21:45","22:45").contains(display))fail();
  int offset=captured.atZoneSameInstant(ZoneId.of("America/New_York")).getOffset().getTotalSeconds();if(!(offset==-14400?"21:45":"22:45").equals(display))fail();
  JsonNode session=r.get("session");fields(session,"timezone","open","close","calendarVersion");if(!"America/New_York".equals(text(session,"timezone")))fail();text(session,"calendarVersion");
  var open=time(session,"open");var close=time(session,"close");
  var ny=ZoneId.of("America/New_York");var day=java.time.LocalDate.parse(q.sessionDate());var early=Set.of("2026-11-27","2026-12-24","2027-11-26","2028-07-03","2028-11-24").contains(q.sessionDate());if(day.getYear()<2026||day.getYear()>2028||!open.toInstant().equals(day.atTime(9,30).atZone(ny).toInstant())||!close.toInstant().equals(day.atTime(early?13:16,0).atZone(ny).toInstant())||!"NYSE_CASH_2026_2028_V1".equals(text(session,"calendarVersion")))fail();
  if(!close.isAfter(open)||captured.isBefore(open)||!captured.isBefore(close)||!open.atZoneSameInstant(ZoneId.of("America/New_York")).toLocalDate().toString().equals(q.sessionDate()))fail();
  JsonNode b=r.get("inputBundle");fields(b,"ownerUserId","market","sessionDate","reportSlot","capturedAt","sources","stateBefore");
  if(!b.get("ownerUserId").equals(i.get("ownerUserId"))||!q.market().equals(text(b,"market"))||!q.sessionDate().equals(text(b,"sessionDate"))||!q.reportSlot().equals(text(b,"reportSlot"))||!text(r,"capturedAt").equals(text(b,"capturedAt")))fail();
  if(!text(r,"inputSnapshotSha256").equals(SrppJcs.sha256Hex(SrppJcs.canonicalize(b))))fail();
  JsonNode sources=b.get("sources"),v=r.get("sourceVector");if(!sources.isObject()||!v.isObject()||sources.size()!=v.size()||sources.isEmpty())fail();
  Set<String> ids=new HashSet<>(),verified=new HashSet<>();
  v.fields().forEachRemaining(e->{JsonNode receipt=e.getValue();fields(receipt,"sourceId","revision","capturedAt","sha256","coverage","validation");if(!e.getKey().equals(text(receipt,"sourceId"))||!ids.add(e.getKey())||!sources.has(e.getKey()))fail();text(receipt,"revision");sha(receipt,"sha256");if(time(receipt,"capturedAt").isAfter(captured)||!Set.of("COMPLETE","PARTIAL","NONE").contains(text(receipt,"coverage"))||!Set.of("VERIFIED","UNAVAILABLE").contains(text(receipt,"validation"))||!text(receipt,"sha256").equals(SrppJcs.sha256Hex(SrppJcs.canonicalize(sources.get(e.getKey())))))fail();if("VERIFIED".equals(text(receipt,"validation")))verified.add(e.getKey());});
  if(!ids.containsAll(Set.of("assets","policy","swagger","core-state")))fail();
  JsonNode policy=sources.get("policy");if(!q.policyBundleSha256().equals(text(policy,"bundleHash"))||!q.swaggerSha256().equals(text(sources.get("swagger"),"sha256")))fail();
  JsonNode state=b.get("stateBefore");if(!state.equals(sources.get("core-state"))||!state.path("ownerUserId").equals(i.path("ownerUserId"))||!q.consumer().equals(state.path("consumer").asText())||!"US".equals(state.path("market").asText()))fail();
  boolean d236=SrppZeroTargetExitValidator.current(policy);
  JsonNode model=SrppZeroTargetExitValidator.parse(policy.path("rawModelBytes"));
  validatePlanning(sources,v,i,model,captured);
  JsonNode modules=r.get("modules");if(!modules.isArray()||modules.size()!=(d236?3:2))fail();Set<String> seen=new HashSet<>();
  SrppZeroTargetExitValidator.routes(modules,new SrppZeroTargetExitValidator.Context(model,sources,v,owner,q.sessionDate(),q.policyBundleSha256(),captured,true,q.reportSlot()));
  for(JsonNode m:modules){fields(m,"moduleId","coverage","data","reasonCodes","inputRefs");String id=text(m,"moduleId"),coverage=text(m,"coverage");if(!(d236?Set.of("CORE_SELL_GUARD","US_TACTICAL","ZERO_TARGET_EXIT"):Set.of("CORE_SELL_GUARD","US_TACTICAL")).contains(id)||!seen.add(id)||!Set.of("COMPLETE","PARTIAL","UNAVAILABLE").contains(coverage)||!m.get("data").isObject())fail();texts(m.get("reasonCodes"));texts(m.get("inputRefs"));for(JsonNode ref:m.get("inputRefs"))if(!ids.contains(ref.textValue())||"COMPLETE".equals(coverage)&&!verified.contains(ref.textValue()))fail();if(!"COMPLETE".equals(coverage)&&m.get("reasonCodes").isEmpty())fail();if(!coverage.equals(m.get("data").path("coverage").asText())||!m.get("reasonCodes").equals(m.get("data").path("reasonCodes")))fail();if("COMPLETE".equals(coverage)&&!m.get("reasonCodes").isEmpty())fail();if("CORE_SELL_GUARD".equals(id)&&"COMPLETE".equals(coverage)&&(!verified.contains("core-state")||!"VERIFIED".equals(state.path("status").asText())||!state.path("ledger").isObject()||!state.path("importLedgerSha256").isTextual()))fail();
   if("ZERO_TARGET_EXIT".equals(id)){SrppZeroTargetExitValidator.moduleData(m.get("data"),new SrppZeroTargetExitValidator.Context(model,sources,v,owner,q.sessionDate(),q.policyBundleSha256(),captured,true,q.reportSlot()));fields(m.get("data"),"coverage","reasonCodes","legs","facts","receipts","missing");if(!m.get("data").path("legs").isArray()||!m.get("data").path("facts").isArray()||!m.get("data").path("receipts").isArray()||!m.get("data").path("missing").isArray())fail();}
   if("CORE_SELL_GUARD".equals(id))for(JsonNode row:m.get("data").path("results"))if(row.path("timing_pass").asBoolean()!= "CORE_SELL_READY".equals(row.path("status").asText()))fail();
   if("US_TACTICAL".equals(id))for(JsonNode row:m.get("data").path("results")){Set<String> blocking=new HashSet<>(),supported=new HashSet<>();row.path("blockingReasons").forEach(x->blocking.add(x.asText()));for(JsonNode gate:row.path("gateEvidence"))if("BLOCKED".equals(gate.path("status").asText())){if(gate.path("sourceRefs").isEmpty()||gate.path("reasons").isEmpty())fail();gate.path("reasons").forEach(x->supported.add(x.asText()));}if(!blocking.equals(supported))fail();if(!"PASS_FOR_REPORT_REVIEW".equals(row.path("status").asText()))for(String key:Set.of("units","amount_usd","fees_usd","settlement_twd"))if(!row.path(key).isNull())fail();}}
  ObjectNode projection=((ObjectNode)r).deepCopy();projection.remove("contentSha256");if(!text(r,"contentSha256").equals(SrppJcs.sha256Hex(SrppJcs.canonicalize(projection))))fail();
 }
 private static void validatePlanning(JsonNode sources,JsonNode vector,JsonNode identity,JsonNode model,OffsetDateTime captured){
  String id="cathay-funding-planning";
  JsonNode config=model.path("execution_policy").path("cathay_us_funding_planning");
  JsonNode option=config.path("enabled");
  boolean enabled=option.isBoolean()&&option.booleanValue();
  if(enabled!=sources.has(id))fail();
  if(!enabled)return;
  JsonNode plan=sources.path(id),receipt=vector.path(id),fx=plan.path("bankFx");
  if(!plan.path("ownerUserId").equals(identity.path("ownerUserId"))||!plan.path("sessionDate").equals(identity.path("sessionDate"))
     ||!time(receipt,"capturedAt").isEqual(captured))fail();
  boolean assets=plan.path("settledTwd").isTextual(),live=fx.isObject();
  String expectedCoverage=assets?(live?"COMPLETE":"PARTIAL"):"NONE";
  if(!expectedCoverage.equals(text(receipt,"coverage"))||!(assets?"VERIFIED":"UNAVAILABLE").equals(text(receipt,"validation")))fail();
  if((assets&&sources.path("assets").isNull())||(!assets&&live))fail();
  for(String amount:Set.of("settledTwd","settledUsd","knownPayablesTwd","knownPayablesUsd","termDepositsTwd","termFloorTwd",
      "totalFloorTwd","twdUpperBoundBeforeCommitments","usdUpperBoundBeforeCommitments"))if(assets!=plan.path(amount).isTextual())fail();
  Set<String> reasons=new HashSet<>();plan.path("reasonCodes").forEach(value->reasons.add(value.asText()));
  boolean uncovered=reasons.contains("CATHAY_KNOWN_PAYABLES_NOT_COVERED");
  if(uncovered&&!assets||(live&&!uncovered)!=plan.path("combinedTwdUpperBoundBeforeCommitments").isTextual())fail();
  if(!reasons.contains("CATHAY_PENDING_AND_RESERVATIONS_UNVERIFIED")||assets==reasons.contains("CATHAY_PLANNING_ASSETS_UNAVAILABLE")
     ||live==reasons.contains("CATHAY_PLANNING_BANK_FX_UNAVAILABLE"))fail();
  if(live){
   ZoneId taipei=ZoneId.of("Asia/Taipei");var valuationDate=captured.atZoneSameInstant(taipei).toLocalDate();var polled=time(fx,"polledAt");
   if(!valuationDate.toString().equals(text(fx,"date"))||polled.isAfter(captured)||Duration.between(polled,captured).compareTo(Duration.ofSeconds(6))>0)fail();
   if("BANK_OF_TAIWAN".equals(text(fx,"source"))){if(!fx.path("sourceUpdatedAt").isNull())fail();}
   else {var providerTime=time(fx,"sourceUpdatedAt");if(providerTime.isAfter(captured)||!valuationDate.equals(providerTime.atZoneSameInstant(taipei).toLocalDate()))fail();}
  }
  // Legacy plans predate settlement_currency. Declared modes must carry the frozen funding evidence.
  if(config.has("settlement_currency")){
   if(!Set.of("TWD","TWD_OR_USD").contains(text(config,"settlement_currency")))fail();
   falseValue(config,"report_candidates_are_reservations");
   if(live&&(new BigDecimal(text(fx,"buyRate")).signum()<=0
      ||new BigDecimal(text(fx,"sellRate")).compareTo(new BigDecimal(text(fx,"buyRate")))<0))fail();
   validateTwdEvidence(sources,vector,identity,captured,fx);
  }
 }
 private static void validateTwdEvidence(JsonNode sources,JsonNode vector,JsonNode identity,OffsetDateTime captured,JsonNode bankFx){
  for(String id:Set.of("report-reservations","fx")){
   JsonNode source=sources.path(id),receipt=vector.path(id);
   String coverage=text(receipt,"coverage"),validation=text(receipt,"validation");
   if(!time(receipt,"capturedAt").isEqual(captured)||!text(receipt,"revision").equals(text(receipt,"sha256")))fail();
   if("fx".equals(id)&&bankFx.isObject()){
    if(!source.equals(bankFx)||!"COMPLETE".equals(coverage)||!"VERIFIED".equals(validation))fail();
    continue;
   }
   if(!source.path("ownerUserId").equals(identity.path("ownerUserId"))||!source.path("tradingDate").equals(identity.path("sessionDate"))
      ||!source.path("policyBundleSha256").equals(identity.path("policyBundleSha256"))
      ||!coverage.equals(text(source,"coverage"))||!validation.equals(text(source,"status"))
      ||!source.path("verified").isBoolean()||source.path("verified").booleanValue()!="VERIFIED".equals(validation))fail();
   if("NONE".equals(coverage)){
    if(!"UNAVAILABLE".equals(validation)||text(source,"reason").isBlank()||source.has("rows"))fail();
    continue;
   }
   boolean complete="COMPLETE".equals(coverage);
   if(!"report-reservations".equals(id)||!source.path("rows").isArray()||!source.path("missing").isArray()
      ||complete!="VERIFIED".equals(validation)||complete!=source.path("missing").isEmpty())fail();
   Set<String> ids=new HashSet<>();
   for(JsonNode row:source.path("rows")){
    sha(row,"reservationId");sha(row,"policyBundleSha256");
    if(!ids.add(text(row,"reservationId"))||!"ACTIVE".equals(text(row,"status"))||!Set.of("BUY","SELL").contains(text(row,"action"))
       ||!Set.of("台股","美股").contains(text(row,"market"))
       ||LocalDate.parse(text(row,"tradingDate")).isAfter(LocalDate.parse(text(identity,"sessionDate")))
       ||!Set.of("09:05","12:00").contains(text(row,"reportSlot")))fail();
    if(complete&&"BUY".equals(text(row,"action"))){
     if(!"TWD".equals(text(row,"currency"))&&!("美股".equals(text(row,"market"))&&"USD".equals(text(row,"currency"))))fail();
     for(String field:Set.of("amount","fees")){
      String amount=text(row,field);
      if(amount.length()>80||!amount.matches("(0|[1-9][0-9]*)(\\.[0-9]*[1-9])?")||"amount".equals(field)&&"0".equals(amount))fail();
     }
    }
   }
  }
 }
 private static void fields(JsonNode n,String...keys){if(n==null||!n.isObject()||n.size()!=keys.length)fail();for(String k:keys)if(!n.has(k))fail();}
 private static String text(JsonNode n,String k){JsonNode v=n==null?null:n.get(k);if(v==null||!v.isTextual()||v.textValue().isEmpty())fail();return v.textValue();}
 private static void texts(JsonNode n){if(n==null||!n.isArray())fail();Set<String>s=new HashSet<>();for(JsonNode v:n)if(!v.isTextual()||v.textValue().isEmpty()||!s.add(v.textValue()))fail();}
 private static OffsetDateTime time(JsonNode n,String k){try{return OffsetDateTime.parse(text(n,k));}catch(RuntimeException e){throw new SrppPayloadException("US source timestamp invalid");}}
 private static void sha(JsonNode n,String k){if(!text(n,k).matches("[0-9a-f]{64}"))fail();}
 private static void falseValue(JsonNode n,String k){if(!n.path(k).isBoolean()||n.path(k).booleanValue())fail();}
 private static void fail(){throw new SrppPayloadException("SRPP US report response invalid");}
}
