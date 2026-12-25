package com.steven.assets.bff.publicsrpp;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;

/** Independent, I/O-free D236 evidence validation. Never creates a recommendation. */
final class SrppZeroTargetExitValidator {
 static final String STRATEGY="ZERO_TARGET_HIGH_ZONE_EXIT_D236";
 static final Set<String> GATES=Set.of("D236_HIGH_ZONE_PATH","D236_TARGET_ZERO","QUOTE","RADAR","POSITION","PENDING","RESERVATIONS","DEDUPLICATION","CORE_RETENTION","D152_BATCH","COOLDOWN","DEPTH","EXECUTION_ACCOUNT","COSTS","TRADABILITY");
 private static final BigDecimal Z=BigDecimal.ZERO,O=BigDecimal.ONE;
 private static final java.math.MathContext MC=java.math.MathContext.DECIMAL128;
 record Context(JsonNode model,JsonNode sources,JsonNode vector,long owner,String date,String policyHash,OffsetDateTime captured,boolean us,String slot){
  Context(JsonNode model,JsonNode sources,JsonNode vector,long owner,String date,String policyHash,OffsetDateTime captured,boolean us){this(model,sources,vector,owner,date,policyHash,captured,us,captured.atZoneSameInstant(ZoneId.of("Asia/Taipei")).toLocalTime().isBefore(LocalTime.of(10,0))?"09:05":"12:00");}
 }
 private SrppZeroTargetExitValidator(){}
 /** US policy sources carry their own expected hashes. */
 static boolean current(JsonNode policy){return current(policy,policy);}
 /** Task 644: TW producer policy sources carry only raw bytes; expected hashes come from the package authorityRevision. */
 static boolean current(JsonNode policy,JsonNode hashes){
  JsonNode model=parse(policy.path("rawModelBytes")),manifest=parse(policy.path("rawManifestBytes"));
  boolean d236="D-236".equals(model.path("decision").asText())||"D-236".equals(manifest.path("decision").asText())||model.path("execution_policy").has("zero_target_high_zone_exit_d236");
  require(manifest.isObject()&&manifest.has("POLICY_BUNDLE_SHA256"));
  require(text(manifest,"POLICY_BUNDLE_SHA256").equals(text(policy,"bundleHash")));
  var projection=((com.fasterxml.jackson.databind.node.ObjectNode)manifest).deepCopy();projection.remove("POLICY_BUNDLE_SHA256");require(SrppJcs.sha256Hex(SrppJcs.canonicalize(projection)).equals(text(policy,"bundleHash")));
  if(d236){
   require(SrppJcs.sha256Hex(text(policy,"rawModelBytes")).equals(manifest.path("files").path("assumptions/model_inputs.json").asText()));
   require(model.path("decision").equals(manifest.path("decision")));
   require(SrppJcs.sha256Hex(text(policy,"rawModelBytes")).equals(text(hashes,"modelInputsSha256"))&&SrppJcs.sha256Hex(text(policy,"rawManifestBytes")).equals(text(hashes,"policyManifestSha256")));
  }
  if(d236){require("D-236".equals(model.path("decision").asText())&&"D-236".equals(manifest.path("decision").asText()));
   policyConfig(model);
  }
  return d236;
 }
 static JsonNode parse(JsonNode n){if(!n.isTextual())return com.fasterxml.jackson.databind.node.MissingNode.getInstance();return SrppDailyContextResponseValidator.parseStrict(n.asText().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
 static void routes(JsonNode modules,Context c){
  if(c.us&&c.sources.path("policy").has("rawManifestBytes"))current(c.sources.path("policy"));
  boolean d236="D-236".equals(c.model.path("decision").asText())||c.model.path("execution_policy").has("zero_target_high_zone_exit_d236");
  Set<String> scopes=new HashSet<>(),physicalSells=new HashSet<>();
  for(JsonNode module:modules)for(JsonNode leg:module.path("data").path("legs")){
   String strategy=leg.path("strategy").asText(),symbol=leg.path("symbol").asText(),market=leg.path("market").asText();
   if(STRATEGY.equals(strategy)){
    require((c.us?"ZERO_TARGET_EXIT":"STRATEGIC_BUY_GATES").equals(module.path("moduleId").asText()));
    validateInternal(leg,c);
    if(!leg.path("planId").isNull()){
     JsonNode plan=plan(c,leg,false);String physical=key(plan);
     require(scopes.add(physical+"|"+text(plan,"planId")));
     if("ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText()))require(physicalSells.add(physical));
    }
   }else if(d236&&"SELL".equals(leg.path("action").asText())&&"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText())&&declared(c.model,symbol)&&highSelected(c,symbol,market))fail();
  }
  completeness(modules,c);
  List<JsonNode> sells=new ArrayList<>();for(JsonNode module:modules)for(JsonNode leg:module.path("data").path("legs"))if("SELL".equals(leg.path("action").asText())&&"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText()))sells.add(leg);floorCollection(sells,c);
 }
 private static void completeness(JsonNode modules,Context c){
  if(!"D-236".equals(c.model.path("decision").asText())&&!c.model.path("execution_policy").has("zero_target_high_zone_exit_d236"))return;
  JsonNode holdings=c.sources.path("assets").path("liveAssets").path("stocks");if(!holdings.isArray())return;String market=c.us?"美股":"台股";Set<String> expected=new HashSet<>(),seen=new HashSet<>(),plansSeen=new HashSet<>();
  for(JsonNode row:holdings)if(market.equals(row.path("market").asText())&&nonnegative(row.path("shares")).signum()>0&&declared(c.model,text(row,"stockCode")))expected.add(text(row,"stockCode"));
  for(JsonNode module:modules)for(JsonNode leg:module.path("data").path("legs"))if(STRATEGY.equals(leg.path("strategy").asText())){require(market.equals(text(leg,"market"))&&expected.contains(text(leg,"symbol")));seen.add(text(leg,"symbol"));if(leg.hasNonNull("planId"))require(plansSeen.add(text(leg,"planId")));}
  require(seen.equals(expected));JsonNode state=c.sources.path("zero-target-exit-state"),attrs=state.path("positionAttributions");
  if(bool(state,"verified")&&"COMPLETE".equals(state.path("coverage").asText())&&bool(attrs,"verified")&&"COMPLETE".equals(attrs.path("coverage").asText()))for(JsonNode plan:state.path("plans"))if(market.equals(plan.path("market").asText())&&expected.contains(plan.path("symbol").asText())){BigDecimal core=Z;for(JsonNode attr:attrs.path("rows"))if(same(attr,plan))core=core.add(nonnegative(attr.path("coreShares")));if(core.signum()>0)require(plansSeen.contains(text(plan,"planId")));}
 }
 static boolean declared(JsonNode model,String symbol){JsonNode rows=model.path("zero_target_do_not_rebuy").path("zero_target");if(rows.isMissingNode())return false;return strings(rows).contains(symbol);}
 private static boolean highSelected(Context c,String symbol,String market){JsonNode body=market(c,symbol,market),stock=body.path("radar").path("stock");try{return bool(stock,"distributionAdjusted")&&number(stock.path("week52Position")).compareTo(new BigDecimal("0.95"))>=0;}catch(RuntimeException e){return Set.of("HOLD","HOLD_CAUTION").contains(stock.path("action").asText());}}
 static void validate(JsonNode leg,Context c){validateInternal(leg,c);if("ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText()))floorCollection(List.of(leg),c);}
 private static void validateInternal(JsonNode leg,Context c){
  fields(leg,"symbol","market","broker","subaccount","strategy","status","action","lots","units","limitPrice","amount","currency","fees","netProfitSpace","rankingReason","blockingReasons","receipts","planId");
  String symbol=text(leg,"symbol"),market=text(leg,"market"),currency=c.us?"USD":"TWD";
  require(STRATEGY.equals(text(leg,"strategy"))&&(c.us?"美股":"台股").equals(market)&&currency.equals(text(leg,"currency"))&&"SELL".equals(text(leg,"action")));
  require(Set.of("ACTIONABLE_FOR_REPORT","BLOCKED","NOT_EVALUATED").contains(text(leg,"status")));
  require(leg.path("lots").isNull());canonical(leg.path("units"),true);for(String field:Set.of("limitPrice","amount","fees","netProfitSpace"))canonical(leg.path(field),true);
  require(leg.path("blockingReasons").isArray()&&leg.path("receipts").isArray());
  Map<String,JsonNode> gates=new HashMap<>();String ref=c.us?"market":"market:台股:"+symbol;
  for(JsonNode r:leg.path("receipts")){
   fields(r,"ruleId","calculatorVersion","inputRefs","status","reason","values","scope");String id=text(r,"ruleId");require(gates.put(id,r)==null&&GATES.contains(id));require((c.us?"US_REPORT_CALCULATOR_V1":"SRPP_REPORT_CALCULATIONS_V1").equals(text(r,"calculatorVersion")));text(r,"reason");require("CORE_RETENTION".equals(id)?(!"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText())&&r.path("scope").isNull()||Set.of("STOCK_ROTATION_RESERVE","BOND_ROTATION_RESERVE").contains(r.path("scope").asText())):r.path("scope").isNull());
   require(Set.of("PASS","BLOCK","UNAVAILABLE","NOT_EVALUATED").contains(text(r,"status")));
   if(d239(c)&&"PENDING".equals(id))require("PASS".equals(text(r,"status"))&&"D239_PENDING_ORDERS_NOT_QUERIED".equals(text(r,"reason")));
   Set<String> expected=d239(c)&&"PENDING".equals(id)?Set.of("policy"):Set.of("D236_HIGH_ZONE_PATH","QUOTE","RADAR","DEPTH").contains(id)?Set.of("policy",ref):"D236_TARGET_ZERO".equals(id)?Set.of("policy","assets","classifications"):new HashSet<>(Set.of("policy","assets","classifications","zero-target-exit-state","report-reservations",ref));
   if(c.us&&"COOLDOWN".equals(id))expected.add("calendar");if(c.us&&"CORE_RETENTION".equals(id)&&!bondPlan(c,leg))expected.add("fx");require(strings(r.path("inputRefs")).equals(expected));for(String source:expected)require(c.sources.has(source)&&c.vector.has(source));
   Set<String> names=new HashSet<>();require(r.path("values").isArray());for(JsonNode f:r.path("values")){
    fields(f,"name","subject","value","unit","quality","reason");require(names.add(text(f,"name")));text(f,"unit");require(Set.of("EXACT","UNAVAILABLE","LOWER_BOUND").contains(text(f,"quality")));canonical(f.path("value"),true);
    require(f.path("value").isNull()=="UNAVAILABLE".equals(f.path("quality").asText()));
   }
  }
  require(gates.keySet().equals(GATES));
  // D-239 applies to zero legs too: an order-based block reason is a contract error.
  if(d239(c))for(JsonNode reason:leg.path("blockingReasons"))require(!SrppReportResponseValidator.d239OrderReason(reason.asText()));
  boolean active="ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText());
  if(!active){require((leg.path("units").isNull()||number(leg.path("units")).signum()==0)&&leg.path("amount").isNull()&&leg.path("limitPrice").isNull());if("BLOCKED".equals(leg.path("status").asText()))require(!leg.path("blockingReasons").isEmpty());if(!leg.path("planId").isNull())text(leg,"planId");return;}
  text(leg,"planId");require(leg.path("blockingReasons").isEmpty());
  boolean fallback=false;
  for(var e:gates.entrySet()){
   JsonNode r=e.getValue();boolean narrow="TRADABILITY".equals(e.getKey())&&"UNAVAILABLE".equals(r.path("status").asText())&&"D144_OFFICIAL_SOURCE_UNAVAILABLE_BEST_LEVEL_LIMIT_ONLY".equals(r.path("reason").asText());
   require("PASS".equals(r.path("status").asText())||narrow);fallback|=narrow;
   for(String source:strings(r.path("inputRefs")))verified(c,source);
  }
  require(declared(c.model,symbol));JsonNode detail=c.model.path("detailed_target_allocation_2027").get(symbol);if(detail!=null)require(detail.isNumber()&&number(detail).signum()==0);
  eq(fact(gates,"D236_TARGET_ZERO","zeroTargetDeclared","BOOLEAN",symbol),O);eq(fact(gates,"D236_TARGET_ZERO","targetWeight","RATIO",symbol),Z);
  JsonNode state=owner(c,"zero-target-exit-state"),reservations=owner(c,"report-reservations");
  JsonNode plan=plan(c,leg,true),account=account(state,plan,c.owner);String physical=key(plan);
  require(text(leg,"broker").equals(text(account,"broker")));
  JsonNode instrument=plan.path("instrument");require(bool(instrument,"verified"));eq(positive(instrument.path("regularLotSize")),new BigDecimal(c.us?"1":"1000"));text(instrument,"source_ref");String security=text(instrument,"securityType");require(Set.of("COMMON_STOCK","EQUITY_ETF","BOND_ETF").contains(security));
  JsonNode classes=c.sources.path("classifications").path("resolvedStockClasses");String cls=classes.path(symbol+":"+market).asText();require(("BOND_ETF".equals(security)?"BOND":"STOCK").equals(cls));
  BigDecimal units=positive(leg.path("units")),limit=positive(leg.path("limitPrice")),gross=positive(leg.path("amount"));units.longValueExact();require(units.compareTo(new BigDecimal("9007199254740991"))<=0);eq(gross,units.multiply(limit));
  JsonNode body=market(c,symbol,market);verifyMarket(c,body,symbol,market,gates);
  BigDecimal held=Z,core=Z,settled=Z,sellable=Z;Set<String> holdingIds=new HashSet<>();
  JsonNode attrs=complete(state.path("positionAttributions")),sells=complete(state.path("sellablePositions"));
  require(attrs.path("rows").isArray()&&sells.path("rows").isArray());
  JsonNode holdings=c.sources.path("assets").path("liveAssets").path("stocks");require(holdings.isArray());
  for(JsonNode attr:attrs.path("rows")){
   require(holdingIds.add(id(attr,"holdingId")));text(attr,"source_ref");JsonNode h=unique(holdings,"holdingId",attr.path("holdingId").asText());JsonNode snapshot=unique(c.sources.path("assets").path("snapshot").path("stocks"),"id",attr.path("holdingId").asText());
   require(text(h,"stockCode").equals(text(attr,"symbol"))&&text(h,"market").equals(text(attr,"market"))&&id(snapshot,"brokerId").equals(id(attr,"brokerId")));
   BigDecimal all=nonnegative(h.path("shares")),corePart=nonnegative(attr.path("coreShares"));eq(all,corePart.add(nonnegative(attr.path("protectedShares"))));
   if(same(attr,plan)){require(text(attr,"subaccount").equals(text(plan,"subaccount")));held=held.add(all);core=core.add(corePart);JsonNode s=unique(sells.path("rows"),"holdingId",id(attr,"holdingId"));require(same(s,plan));text(s,"source_ref");BigDecimal se=nonnegative(s.path("settledShares")),sa=nonnegative(s.path("sellableShares"));require(se.compareTo(all)<=0&&sa.compareTo(all)<=0);settled=settled.add(se);sellable=sellable.add(sa);}
  }
  require(core.signum()>0&&holdingIds.size()==holdings.size());core.longValueExact();held.longValueExact();settled.longValueExact();sellable.longValueExact();
  // D-239: unfilled broker orders are never queried; linked reservations count as plain reservations.
  boolean d239=d239(c);JsonNode pending=d239?NO_PENDING:complete(state.path("pending"));require(pending.path("orders").isArray()&&reservations.path("rows").isArray());
  BigDecimal pendingTotal=Z,reservedTotal=Z;Map<String,JsonNode> orders=new HashMap<>();
  for(JsonNode row:pending.path("orders")){require(orders.put(text(row,"orderId"),row)==null);if(relevant(row,symbol,market,"side")){knownAccount(c,row);if(same(row,plan))pendingTotal=pendingTotal.add(nonnegative(row.path("remainingShares")));}}
  Set<String> reservationIds=new HashSet<>();Map<String,BigDecimal> linked=new HashMap<>();
  for(JsonNode row:reservations.path("rows")){
   require(reservationIds.add(text(row,"reservationId")));if(!"ACTIVE".equals(text(row,"status"))||!relevant(row,symbol,market,"action"))continue;knownAccount(c,row);
   if(!d239&&linkedOrderId(row)!=null){String id=linkedOrderId(row);require(orders.containsKey(id));JsonNode order=orders.get(id);require(same(row,order)&&"SELL".equals(text(order,"side")));require(linked.merge(id,reservationShares(row,c.us),BigDecimal::add).compareTo(nonnegative(order.path("remainingShares")))<=0);}
   else if(same(row,plan))reservedTotal=reservedTotal.add(reservationShares(row,c.us));
  }
  eq(fact(gates,"POSITION","settledShares","SHARES",symbol),settled);eq(fact(gates,"POSITION","officialSellableShares","SHARES",symbol),sellable);eq(fact(gates,"POSITION","pendingSellShares","SHARES",symbol),pendingTotal);eq(fact(gates,"POSITION","unlinkedReservedSellShares","SHARES",symbol),reservedTotal);
  BigDecimal commitment=pendingTotal.add(reservedTotal);require(units.compareTo(core.subtract(commitment).max(Z).min(settled.subtract(commitment).max(Z)).min(sellable))<=0);
  JsonNode baseline=plan.path("baselineSnapshot"),fills=complete(plan.path("fills"));id(baseline,"id");LocalDate baseDate=LocalDate.parse(text(baseline,"snapshotDate"));require(!baseDate.isAfter(LocalDate.parse(c.date)));require(baseline.path("stocks").isArray()&&fills.path("rows").isArray());
  BigDecimal original=Z,originalValue=Z;boolean openingValueKnown=true;Set<String> baseIds=new HashSet<>();for(JsonNode row:baseline.path("stocks")){require(baseIds.add(id(row,"id")));if(symbol.equals(row.path("stockCode").asText())&&market.equals(row.path("market").asText())&&id(plan,"brokerId").equals(row.path("brokerId").asText())){original=original.add(nonnegative(row.path("coreShares")));if(row.hasNonNull("currentValueTwd"))originalValue=originalValue.add(nonnegative(row.path("currentValueTwd")));else openingValueKnown=false;}}
  Set<String> batches=new HashSet<>(),fillIds=new HashSet<>();BigDecimal filled=Z;LocalDate latest=null;
  for(JsonNode row:fills.path("rows")){fill(row,plan,baseDate,LocalDate.parse(c.date));require(fillIds.add(text(row,"fillId")));batches.add(text(row,"batchId"));filled=filled.add(positive(row.path("shares")));LocalDate date=LocalDate.parse(text(row,"tradeDate"));if(latest==null||date.isAfter(latest))latest=date;}
  original.longValueExact();eq(original.subtract(filled),core);eq(fact(gates,"D152_BATCH","baselineShares","SHARES",symbol),original);eq(fact(gates,"D152_BATCH","confirmedBatches","COUNT",symbol),BigDecimal.valueOf(batches.size()));eq(fact(gates,"D152_BATCH","firstBatchSmallClearAllowed","BOOLEAN",symbol),Z);
  BigDecimal lot=positive(instrument.path("regularLotSize")),capability=positive(instrument.path("minimumShareStep"));capability.longValueExact();require(capability.compareTo(O)==0||!c.us&&capability.compareTo(lot)==0);require(units.remainder(capability).signum()==0);
  boolean small=openingValueKnown&&smallException(c.model,originalValue)&&original.compareTo(lot.multiply(new BigDecimal("5")))<=0;BigDecimal firstStep=original.compareTo(lot.multiply(new BigDecimal("3")))<0?O:lot,step=!batches.isEmpty()&&small?lot:firstStep;
  eq(fact(gates,"D152_BATCH","nativeShareStep","SHARES",symbol),step);boolean clear=units.compareTo(core)==0;require(units.remainder(step).signum()==0||!batches.isEmpty()&&clear&&(small||batches.size()>=2));
  BigDecimal tranche=original.divide(new BigDecimal("3"),0,RoundingMode.DOWN).divide(step,0,RoundingMode.DOWN).multiply(step).max(step);
  if(batches.isEmpty())require(units.compareTo(tranche)<=0&&!clear);else if(batches.size()<2&&!small)require(units.compareTo(tranche)<=0&&!clear);
  cooldown(c,state,plan,body,latest,fillIds,fills.path("rows"));
  book(c,body,symbol,market,security,step,units,limit,fallback);
  costs(account.path("costsByInstrument").path(market+":"+symbol),c,symbol,market,currency,security,units,gross,leg,gates);
  JsonNode tradability=null;for(JsonNode row:state.path("tradability"))if(symbol.equals(row.path("symbol").asText())&&market.equals(row.path("market").asText())){require(tradability==null);tradability=row;}
  if(!fallback)require(tradability!=null&&bool(tradability,"verified")&&"PASS".equals(text(tradability,"status")));else require(tradability==null||!tradability.path("verified").asBoolean());
  if("2330".equals(symbol))require(tsmcReleased(c.model,state.path("protections").path("tsmc"),LocalDate.parse(c.date)));
 }
 private static void verifyMarket(Context c,JsonNode body,String symbol,String market,Map<String,JsonNode> gates){
  JsonNode cfg=policyConfig(c.model);require(bool(cfg,"enabled")&&"D-236".equals(text(cfg,"decision"))&&!LocalDate.parse(c.date).isBefore(LocalDate.parse(text(cfg,"effective_date"))));
  for(String f:Set.of("require_distribution_adjusted","first_batch_disallow_small_clear","pause_outside_high_zone","requires_llm_adoption"))require(bool(cfg,f));
  eq(number(cfg.path("minimum_week52_position_inclusive")),new BigDecimal("0.95"));
  require(symbol.equals(text(body,c.us?"stockCode":"symbol"))&&(c.us?!body.has("market")||market.equals(text(body,"market")):market.equals(text(body,"market"))));
  JsonNode radar=body.path("radar"),stock=radar.path("stock"),quote=body.path("quote");
  require(symbol.equals(text(stock,"stockCode"))&&bool(stock,"dataComplete")&&bool(stock,"distributionAdjusted"));
  require(Set.of("HOLD","HOLD_CAUTION","EXIT_CANDIDATE","REDUCE_CANDIDATE").contains(text(stock,"action")));
  BigDecimal pos=number(stock.path("week52Position"));require(pos.compareTo(new BigDecimal("0.95"))>=0&&pos.compareTo(O)<=0);
  eq(fact(gates,"D236_HIGH_ZONE_PATH","d236Week52Position","RATIO",symbol),pos);eq(fact(gates,"D236_HIGH_ZONE_PATH","d236Threshold","RATIO",symbol),new BigDecimal("0.95"));eq(fact(gates,"D236_HIGH_ZONE_PATH","d236DistributionAdjusted","BOOLEAN",symbol),O);
  text(quote,"source");require(symbol.equals(text(quote,"stockCode"))&&market.equals(text(quote,"market"))&&"LIVE".equals(text(quote,"quoteStatus"))&&positive(quote.path("price")).signum()>0);
  require(c.date.equals(text(quote,"tradingDate"))&&quote.path("closed").isBoolean()&&!quote.path("closed").booleanValue());quoteFresh(c,body,quote);fresh(c,text(radar,"generatedAt"),3600);
  require(radar.path("ruleVersion").isTextual()&&!text(radar,"ruleVersion").isBlank()&&Set.of("EVIDENCE_GATE_V1","EVIDENCE_GATE_V2").contains(text(radar,"actionPolicyVersion"))&&market.equals(text(stock,"market"))&&c.date.equals(text(stock,"asOfDate"))&&"LIVE".equals(text(stock,"quoteStatus")));
  if("EVIDENCE_GATE_V2".equals(radar.path("actionPolicyVersion").asText())){JsonNode v=stock.path("officialSma20Verification");require(Set.of("CONFIRMED","NOT_COMPARABLE","UNAVAILABLE").contains(v.path("status").asText())&&v.path("gateApplied").isBoolean()&&!v.path("gateApplied").booleanValue());}
  if(c.us){JsonNode session=c.sources.path("calendar").path("session");require("America/New_York".equals(text(session,"timezone")));OffsetDateTime open=OffsetDateTime.parse(text(session,"open")),close=OffsetDateTime.parse(text(session,"close"));require(!c.captured.isBefore(open)&&c.captured.isBefore(close)&&open.atZoneSameInstant(ZoneId.of("America/New_York")).toLocalDate().toString().equals(c.date));}
  else {var local=c.captured.atZoneSameInstant(ZoneId.of("Asia/Taipei"));require(!local.toLocalTime().isBefore(LocalTime.of(9,0))&&local.toLocalTime().isBefore(LocalTime.of(13,30)));}
 }
 private static void book(Context c,JsonNode body,String symbol,String market,String security,BigDecimal step,BigDecimal units,BigDecimal limit,boolean fallback){
  boolean odd=!c.us&&units.remainder(new BigDecimal("1000")).signum()!=0;require(!odd||units.compareTo(new BigDecimal("1000"))<0);JsonNode book=body.path(odd?"oddLotBook":"book");require(bool(book,"available")&&symbol.equals(text(book,"stockCode"))&&market.equals(text(book,"market"))&&"OPEN".equals(text(book,"marketStatus")));text(book,"source");long age=c.us?300:c.model.path("execution_policy").path("bond_trade_price_policy").path("quote_freshness_policy").path("default_final_limit_max_minutes").asLong()*60;require(age>0);fresh(c,text(book,"sourceTime"),age);fresh(c,text(book,"fetchedAt"),age);
  boolean shares=c.us||odd;require((shares?"SHARES":"LOTS").equals(text(book,"volumeUnit")));if(shares)require((c.us?"REGULAR":"ODD_LOT").equals(text(book,"bookType")));
  JsonNode levels=book.path("levels");require(levels.isArray()&&levels.size()==5);BigDecimal prev=null,depth=Z,remaining=units,worst=null,best=null;
  for(JsonNode row:levels){BigDecimal price=positive(row.path("bidPrice")),volume=nonnegative(row.path(shares?"bidVolumeShares":"bidVolumeLots"));volume.longValueExact();require(prev==null||price.compareTo(prev)<0);prev=price;if(best==null)best=price;require(grid(price,security,c.us));BigDecimal qty=shares?volume:volume.multiply(new BigDecimal("1000"));if(price.compareTo(limit)>=0)depth=depth.add(qty);if(remaining.signum()>0&&qty.signum()>0){worst=price;remaining=remaining.subtract(qty).max(Z);}}
  require(grid(limit,security,c.us)&&remaining.signum()==0&&depth.compareTo(units)>=0&&limit.compareTo(worst)<=0);if(fallback)eq(limit,best);
  if("00882".equals(symbol))require(limit.compareTo(new BigDecimal("16"))>0&&worst.compareTo(new BigDecimal("16"))>0);
 }
 private static boolean grid(BigDecimal price,String security,boolean us){BigDecimal tick;if(us)tick=price.compareTo(O)>=0?new BigDecimal("0.01"):new BigDecimal("0.0001");else if(!"COMMON_STOCK".equals(security))tick=price.compareTo(new BigDecimal("50"))<0?new BigDecimal("0.01"):new BigDecimal("0.05");else tick=price.compareTo(new BigDecimal("10"))<0?new BigDecimal("0.01"):price.compareTo(new BigDecimal("50"))<0?new BigDecimal("0.05"):price.compareTo(new BigDecimal("100"))<0?new BigDecimal("0.1"):price.compareTo(new BigDecimal("500"))<0?new BigDecimal("0.5"):price.compareTo(new BigDecimal("1000"))<0?O:new BigDecimal("5");return price.remainder(tick).signum()==0;}
 private static void costs(JsonNode cost,Context c,String symbol,String market,String currency,String security,BigDecimal units,BigDecimal gross,JsonNode leg,Map<String,JsonNode> gates){
  require(bool(cost,"verified")&&"COMPLETE".equals(text(cost,"coverage"))&&symbol.equals(text(cost,"symbol"))&&market.equals(text(cost,"market"))&&currency.equals(text(cost,"currency"))&&security.equals(text(cost,"securityType")));text(cost,"source_ref");LocalDate day=LocalDate.parse(c.date);require(!LocalDate.parse(text(cost,"effectiveFrom")).isAfter(day)&&!LocalDate.parse(text(cost,"validUntil")).isBefore(day));
  BigDecimal brokerage=rate(cost,"brokerageRate"),taxRate=rate(cost,"sellTaxRate"),regRate=rate(cost,"regulatoryRate");if(!c.us&&!"BOND_ETF".equals(security))eq(taxRate,number(c.model.path("execution_policy").path("tactical_profit_policy").path("COMMON_STOCK".equals(security)?"stock_sell_tax":"equity_etf_sell_tax")));
  BigDecimal commission=gross.multiply(brokerage).max(nonnegative(cost.path("minimumFee"))).setScale(2,RoundingMode.CEILING),tax=gross.multiply(taxRate).setScale(2,RoundingMode.CEILING),reg=gross.multiply(regRate).add(units.multiply(nonnegative(cost.path("regulatoryPerShare")))).max(nonnegative(cost.path("minimumRegulatoryFee")));
  require(cost.has("maximumRegulatoryFee"));if(!cost.path("maximumRegulatoryFee").isNull()){BigDecimal cap=nonnegative(cost.path("maximumRegulatoryFee"));require(cap.compareTo(nonnegative(cost.path("minimumRegulatoryFee")))>=0);reg=reg.min(cap);}reg=reg.setScale(2,RoundingMode.CEILING);
  BigDecimal fees=commission.add(tax).add(reg),net=gross.subtract(fees);require(net.signum()>0);eq(number(leg.path("fees")),fees);
  eq(fact(gates,"COSTS","sellCommission",currency,symbol),commission);eq(fact(gates,"COSTS","sellTax",currency,symbol),tax);eq(fact(gates,"COSTS","sellRegulatoryFees",currency,symbol),reg);eq(fact(gates,"COSTS","netProceeds",currency,symbol),net);
 }
 private static void cooldown(Context c,JsonNode state,JsonNode plan,JsonNode body,LocalDate latest,Set<String> fillIds,JsonNode fills){
  TreeSet<LocalDate> sessions=new TreeSet<>();LocalDate today=LocalDate.parse(c.date);
  if(c.us){verified(c,"calendar");LocalDate prev=null;for(JsonNode d:c.sources.path("calendar").path("days")){LocalDate date=LocalDate.parse(text(d,"date"));require(prev==null||date.equals(prev.plusDays(1)));prev=date;require(d.path("us").isBoolean());if(date.equals(today))require(d.path("us").booleanValue());if(d.path("us").booleanValue()&&date.isBefore(today))require(sessions.add(date));}require(prev!=null&&!prev.isBefore(today));}
  else {require(bool(body,"calendarVerified"));LocalDate prev=null;for(JsonNode d:body.path("completedSessions")){require(d.isTextual());LocalDate date=LocalDate.parse(d.asText());require(date.isBefore(today)&&(prev==null||date.isAfter(prev)));require(sessions.add(date));prev=date;}LocalDate start=LocalDate.parse(text(body,"calendarCoverageStart")),end=LocalDate.parse(text(body,"calendarCoverageEnd"));require(!end.isBefore(today.minusDays(1))&&!start.isAfter(end)&&!start.isAfter(sessions.isEmpty()?today:sessions.first())&&(sessions.isEmpty()||!end.isBefore(sessions.last())));}
  require(sessions.size()>=5);JsonNode cooldown=null;for(JsonNode row:state.path("cooldowns"))if(text(plan,"symbol").equals(row.path("symbol").asText())&&text(plan,"market").equals(row.path("market").asText())){require(cooldown==null);cooldown=row;}
  require(cooldown!=null);complete(cooldown);require("OWNER_ALL_BROKERS_SAME_SYMBOL_DIRECTION".equals(text(cooldown,"scope"))&&"SELL".equals(text(cooldown,"side")));text(cooldown,"source_ref");LocalDate start=LocalDate.parse(text(cooldown,"coverageStart")),end=LocalDate.parse(text(cooldown,"coverageEnd"));require(!start.isAfter(sessions.stream().skip(sessions.size()-5).findFirst().orElseThrow())&&!end.isBefore(today));
  Set<String> ids=new HashSet<>();Map<String,JsonNode> rows=new HashMap<>();require(cooldown.path("rows").isArray());
  for(JsonNode row:cooldown.path("rows")){String id=text(row,"fillId");require(ids.add(id));rows.put(id,row);require(bool(row,"confirmed")&&"SELL".equals(text(row,"side"))&&text(plan,"symbol").equals(text(row,"symbol"))&&text(plan,"market").equals(text(row,"market")));id(row,"brokerId");text(row,"accountFingerprint");text(row,"source_ref");positive(row.path("shares"));LocalDate date=LocalDate.parse(text(row,"tradeDate"));require(!date.isBefore(start)&&!date.isAfter(today));if(latest==null||date.isAfter(latest))latest=date;}
  for(JsonNode fill:fills){LocalDate date=LocalDate.parse(text(fill,"tradeDate"));if(!date.isBefore(start)){require(rows.containsKey(text(fill,"fillId")));require(rows.get(text(fill,"fillId")).equals(fill));}}
  if(latest!=null){final LocalDate last=latest;require(sessions.stream().filter(d->d.isAfter(last)).count()>=5);}
 }
 private static boolean bondPlan(Context c,JsonNode leg){if(!leg.path("planId").isTextual())return false;JsonNode found=null;for(JsonNode p:c.sources.path("zero-target-exit-state").path("plans"))if(leg.path("planId").asText().equals(p.path("planId").asText())){if(found!=null)return false;found=p;}return found!=null&&"BOND_ETF".equals(found.path("instrument").path("securityType").asText());}
 private static JsonNode plan(Context c,JsonNode leg,boolean required){JsonNode match=null;Set<String> ids=new HashSet<>(),physical=new HashSet<>();for(JsonNode p:c.sources.path("zero-target-exit-state").path("plans")){require(ids.add(text(p,"planId"))&&physical.add(key(p)));if(leg.path("planId").asText().equals(text(p,"planId"))){require(match==null);match=p;}}
  require(match!=null);require(text(leg,"symbol").equals(text(match,"symbol"))&&text(leg,"market").equals(text(match,"market"))&&text(leg,"subaccount").equals(text(match,"subaccount")));if(required){require(bool(match,"verified"));text(match,"source_ref");}return match;}
 private static JsonNode account(JsonNode state,JsonNode plan,long owner){JsonNode found=null;Set<String> keys=new HashSet<>();for(JsonNode row:state.path("executionAccounts")){require(keys.add(id(row,"brokerId")+"|"+text(row,"accountFingerprint")+"|"+text(row,"subaccount")));if(id(plan,"brokerId").equals(id(row,"brokerId"))&&text(plan,"accountFingerprint").equals(text(row,"accountFingerprint"))&&text(plan,"subaccount").equals(text(row,"subaccount"))){require(found==null);found=row;}}
  require(found!=null&&bool(found,"verified")&&found.path("ownerUserId").isIntegralNumber()&&found.path("ownerUserId").longValue()==owner);text(found,"source_ref");return found;}
 private static JsonNode owner(Context c,String name){verified(c,name);JsonNode s=c.sources.path(name);require(bool(s,"verified")&&"COMPLETE".equals(text(s,"coverage"))&&s.path("ownerUserId").isIntegralNumber()&&s.path("ownerUserId").longValue()==c.owner&&c.date.equals(text(s,"tradingDate"))&&c.policyHash.equals(text(s,"policyBundleSha256")));if("zero-target-exit-state".equals(name))text(s,"source_ref");return s;}
 private static final JsonNode NO_PENDING=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("verified",true).put("coverage","COMPLETE").set("orders",com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode());
 private static boolean d239(Context c){JsonNode cfg=c.model.path("execution_policy").path("self_managed_funding_d238");return cfg.path("enabled").isBoolean()&&cfg.path("enabled").booleanValue()&&cfg.path("d218_stage_budget_required").isBoolean()&&!cfg.path("d218_stage_budget_required").booleanValue()&&cfg.path("pending_orders_never_required_all_legs_d239").isBoolean()&&cfg.path("pending_orders_never_required_all_legs_d239").booleanValue();}
 private static String linkedOrderId(JsonNode row){JsonNode value=row.get("linkedOrderId");if(value==null||value.isNull())return null;require(value.isTextual());if(value.textValue().isEmpty())return null;return text(row,"linkedOrderId");}
 private static void verified(Context c,String name){JsonNode s=c.sources.get(name),v=c.vector.path(name);require(s!=null&&name.equals(text(v,"sourceId"))&&"VERIFIED".equals(text(v,"validation"))&&("COMPLETE".equals(text(v,"coverage"))||((c.us?name.equals("market"):name.startsWith("market:台股:"))&&"PARTIAL".equals(text(v,"coverage"))))&&text(v,"sha256").equals(SrppJcs.sha256Hex(SrppJcs.canonicalize(s)))&&!OffsetDateTime.parse(text(v,"capturedAt")).isAfter(c.captured));}
 private static JsonNode market(Context c,String symbol,String market){if(!c.us)return c.sources.path("market:"+market+":"+symbol);JsonNode found=null;for(JsonNode row:c.sources.path("market").path("symbols"))if(symbol.equals(row.path("stockCode").asText())){require(found==null);found=row;}return found==null?com.fasterxml.jackson.databind.node.MissingNode.getInstance():found;}
 private static void fill(JsonNode row,JsonNode plan,LocalDate start,LocalDate end){require(bool(row,"confirmed")&&"SELL".equals(text(row,"side"))&&same(row,plan)&&text(plan,"planId").equals(text(row,"planId")));text(row,"source_ref");LocalDate date=LocalDate.parse(text(row,"tradeDate"));require(!date.isBefore(start)&&!date.isAfter(end));positive(row.path("shares")).longValueExact();}
 private static boolean same(JsonNode a,JsonNode b){return text(a,"symbol").equals(text(b,"symbol"))&&text(a,"market").equals(text(b,"market"))&&id(a,"brokerId").equals(id(b,"brokerId"))&&text(a,"accountFingerprint").equals(text(b,"accountFingerprint"));}
 private static String key(JsonNode n){return text(n,"symbol")+"|"+text(n,"market")+"|"+id(n,"brokerId")+"|"+text(n,"accountFingerprint");}
 private static void knownAccount(Context c,JsonNode row){requireAccount(row);boolean known=false;for(JsonNode account:c.sources.path("zero-target-exit-state").path("executionAccounts"))if(id(row,"brokerId").equals(id(account,"brokerId"))&&text(row,"accountFingerprint").equals(text(account,"accountFingerprint"))&&bool(account,"verified")&&account.path("ownerUserId").isIntegralNumber()&&account.path("ownerUserId").longValue()==c.owner){text(account,"source_ref");known=true;}require(known);}
 private static void requireAccount(JsonNode row){id(row,"brokerId");text(row,"accountFingerprint");}
 private static boolean relevant(JsonNode r,String symbol,String market,String direction){require(Set.of("BUY","SELL").contains(text(r,direction)));text(r,"symbol");require(Set.of("台股","美股").contains(text(r,"market")));return "SELL".equals(r.path(direction).asText())&&symbol.equals(r.path("symbol").asText())&&market.equals(r.path("market").asText());}
 private static BigDecimal reservationShares(JsonNode row,boolean us){if(row.hasNonNull("units")){require(!row.hasNonNull("lots"));return nonnegative(row.path("units"));}require(!us&&row.hasNonNull("lots"));return nonnegative(row.path("lots")).multiply(new BigDecimal("1000"));}
 private static JsonNode unique(JsonNode rows,String field,String id){JsonNode found=null;for(JsonNode row:rows)if(id.equals(row.path(field).asText())){require(found==null);found=row;}require(found!=null);return found;}
 private static JsonNode complete(JsonNode n){require(bool(n,"verified")&&"COMPLETE".equals(text(n,"coverage")));return n;}
 private static boolean smallException(JsonNode model,BigDecimal originalValue){JsonNode p=model.path("execution_policy").path("zero_target_liquidation_d152");require(number(p.path("minimum_batches")).intValueExact()==3&&number(p.path("large_share_threshold_lots")).intValueExact()==5);eq(number(p.path("large_market_value_twd")),new BigDecimal("1000000"));return originalValue.compareTo(number(p.path("large_market_value_twd")))<0;}
 private record Portfolio(BigDecimal total,BigDecimal equity,BigDecimal floor){}
 private static Portfolio portfolio(Context c){
  JsonNode assets=c.sources.path("assets"),classes=c.sources.path("classifications");BigDecimal total=positive(assets.path("liveAssets").path("liveTotalAssets")),equity=Z;
  require(assets.path("liveAssets").path("stocks").isArray()&&assets.path("snapshot").path("funds").isArray());
  for(JsonNode row:assets.path("liveAssets").path("stocks")){String cls=classes.path("resolvedStockClasses").path(text(row,"stockCode")+":"+text(row,"market")).asText();require(Set.of("STOCK","BOND","CASH").contains(cls));BigDecimal v=nonnegative(row.path("liveValue"));if("STOCK".equals(cls))equity=equity.add(v);}
  for(JsonNode row:assets.path("snapshot").path("funds")){String cls=fundClass(classes,assets.path("snapshot").path("funds"),row);require(Set.of("STOCK","BOND","CASH").contains(cls));BigDecimal v=nonnegative(row.path("currentValue"));if("STOCK".equals(cls))equity=equity.add(v);}
  require(equity.compareTo(total)<=0);JsonNode policy=c.model.path("execution_policy_overrides").path("rotation_equity_floor_d141");BigDecimal transition=number(policy.path("pre_retirement_rotation_equity_floor"));eq(transition,new BigDecimal("0.4"));require(policy.path("ordinary_rebalancing_band").isArray()&&policy.path("ordinary_rebalancing_band").size()==2);BigDecimal ordinary=number(policy.path("ordinary_rebalancing_band").get(0));eq(ordinary,new BigDecimal("0.5"));eq(number(policy.path("ordinary_rebalancing_band").get(1)),new BigDecimal("0.6"));
  return new Portfolio(total,equity,rotationFloor(c,transition,ordinary));
 }
 static BigDecimal rotationFloor(Context c, BigDecimal transition, BigDecimal ordinary) {
  LocalDate date=LocalDate.parse(c.date);
  JsonNode policy=c.model.at("/execution_policy_overrides/rotation_equity_floor_d141");
  String retirement=text(c.model,"retirement_start_date");
  LocalDate retired,end;
  if (!policy.has("pre_retirement_end") && !policy.has("active_end") && "2027-06-30".equals(retirement)) {
   retired=LocalDate.of(2027,6,30);
   end=LocalDate.of(2028,6,30);
  } else {
   try {
    retired=LocalDate.parse(text(policy,"pre_retirement_end"));
    end=LocalDate.parse(text(policy,"active_end"));
   } catch (DateTimeException invalid) {
    throw new SrppPayloadException("D236_EQUITY_FLOOR_POLICY_INVALID");
   }
   require(retired.isBefore(end) && retired.toString().equals(retirement)
           && end.toString().equals(text(c.model.at("/execution_policy/retirement_transition_policy"),"conditional_extension_end")));
  }
  if (!date.isAfter(retired)) return transition;
  if (date.isAfter(end)) return ordinary;
  return completionFloor(c,transition,ordinary);
 }
 static BigDecimal completionFloor(Context c,BigDecimal transition,BigDecimal ordinary){
  JsonNode proof=owner(c,"zero-target-exit-state").path("rotationCompletion");if(!proof.isObject())throw new SrppPayloadException("D236_ROTATION_COMPLETION_SOURCE_UNAVAILABLE");
  fields(proof,"verified","coverage","ownerUserId","tradingDate","policyBundleSha256","scope","source_ref","completionSnapshot","targetAuthority");require(bool(proof,"verified")&&"COMPLETE".equals(text(proof,"coverage"))&&proof.path("ownerUserId").isIntegralNumber()&&proof.path("ownerUserId").longValue()==c.owner&&c.date.equals(text(proof,"tradingDate"))&&c.policyHash.equals(text(proof,"policyBundleSha256"))&&"FULL_MANAGED_ROTATION_SUBSET_EXCLUDING_VOO_SGOV_24B2".equals(text(proof,"scope")));text(proof,"source_ref");
  JsonNode snapshot=proof.path("completionSnapshot"),assets=snapshot.path("assets"),classes=snapshot.path("classifications"),authority=proof.path("targetAuthority");LocalDate date=LocalDate.parse(text(snapshot,"snapshotDate"));require(!date.isAfter(LocalDate.parse(c.date)));require(date.toString().equals(text(assets.path("snapshot"),"snapshotDate"))&&date.toString().equals(text(assets.path("liveAssets"),"snapshotDate")));require(assets.isObject()&&assets.path("snapshot").hasNonNull("id")&&assets.path("liveAssets").hasNonNull("snapshotId")&&id(assets.path("snapshot"),"id").equals(id(assets.path("liveAssets"),"snapshotId")));
  fields(authority,"source_ref","rawModelBytes","marketCandidates");require("policy".equals(text(authority,"source_ref"))&&text(authority,"rawModelBytes").equals(text(c.sources.path("policy"),"rawModelBytes"))&&parse(authority.path("rawModelBytes")).equals(c.model));
  require(assets.path("snapshot").path("stocks").isArray()&&assets.path("liveAssets").path("stocks").isArray()&&assets.path("snapshot").path("funds").isArray());BigDecimal total=positive(assets.path("liveAssets").path("liveTotalAssets"));Map<String,BigDecimal> values=new TreeMap<>(),shares=new TreeMap<>();Set<String> heldIds=new HashSet<>();
  for(JsonNode row:assets.path("liveAssets").path("stocks")){String symbol=text(row,"stockCode"),market=text(row,"market"),holding=id(row,"holdingId");require(heldIds.add(holding));JsonNode saved=unique(assets.path("snapshot").path("stocks"),"id",holding);require(symbol.equals(text(saved,"stockCode"))&&market.equals(text(saved,"market")));eq(nonnegative(row.path("shares")),nonnegative(saved.path("shares")));String cls=classes.path("resolvedStockClasses").path(symbol+":"+market).asText();require(Set.of("STOCK","BOND","CASH").contains(cls));values.merge(symbol,nonnegative(row.path("liveValue")),(a,b)->a.add(b,MC));shares.merge(symbol,nonnegative(row.path("shares")),(a,b)->a.add(b,MC));}
  require(heldIds.size()==assets.path("snapshot").path("stocks").size());for(JsonNode row:assets.path("snapshot").path("funds")){require(Set.of("STOCK","BOND","CASH").contains(fundClass(classes,assets.path("snapshot").path("funds"),row)));values.merge(text(row,"fundCode"),nonnegative(row.path("currentValue")),(a,b)->a.add(b,MC));}
  Set<String> zero=strings(c.model.path("zero_target_do_not_rebuy").path("zero_target"));for(String code:zero)if(shares.getOrDefault(code,Z).signum()>0){if(date.toString().equals(c.date))return transition;throw new SrppPayloadException("D236_ROTATION_COMPLETION_SOURCE_UNAVAILABLE");}
  // Emergency and strategic 00865B cannot be merged to assert managed completion.
  if(values.getOrDefault("00865B",Z).signum()>0)values.put("00865B",values.get("00865B").subtract(completionEmergency(c,snapshot,assets,date),MC));
  Map<String,BigDecimal> targets=new TreeMap<>();for(var e:c.model.path("detailed_target_allocation_2027").properties())targets.put(e.getKey(),nonnegative(e.getValue()));
  if(SrppCompletionReserveAllocation.enabled(c.model())){
   JsonNode candidates=authority.path("marketCandidates");if(candidates.isTextual())candidates=parse(candidates);
   JsonNode selection=SrppCompletionReserveAllocation.selectMarketAdjustment(c.model(),total,date,candidates);SrppCompletionReserveAllocation.Projection projection;
   if("NO_ADJUSTMENT".equals(selection.path("status").asText()))projection=SrppCompletionReserveAllocation.project(c.model(),total,date);
   else {if(!"ALLOCATION_REVIEW".equals(selection.path("status").asText())||nonnegative(selection.path("remaining_adjustment_twd")).compareTo(new BigDecimal("0.000001"))>0)throw new SrppPayloadException("D236_ROTATION_COMPLETION_TARGET_AUTHORITY_UNAVAILABLE");Map<String,BigDecimal> allocation=new TreeMap<>();selection.path("allocation_twd").fields().forEachRemaining(e->allocation.put(e.getKey(),nonnegative(e.getValue())));boolean sell="SELL".equals(selection.path("side").asText());projection=SrppCompletionReserveAllocation.project(c.model(),total,date,sell?allocation:null,sell?null:allocation);}
   require("TARGETS_READY".equals(projection.status()));targets=projection.weights();
  }
  Set<String> excluded=Set.of("VOO","SGOV","24B2","0050:BRIDGE","00881:BRIDGE","TWD_term_deposits","demand_deposits_and_cash","emergency_00865B");BigDecimal tolerance=nonnegative(c.model.path("simulation_contract").path("transition_completion_tolerance_total_weight"));eq(tolerance,new BigDecimal("0.01"));Set<String> codes=new TreeSet<>(targets.keySet());codes.addAll(values.keySet());codes.addAll(zero);
  for(String code:codes){if(excluded.contains(code)||zero.contains(code))continue;BigDecimal target=targets.get(code);if(target==null)throw new SrppPayloadException("D236_ROTATION_COMPLETION_TARGET_AUTHORITY_UNAVAILABLE");if(values.getOrDefault(code,Z).divide(total,MC).subtract(target,MC).abs().compareTo(tolerance)>0){if(date.toString().equals(c.date))return transition;throw new SrppPayloadException("D236_ROTATION_COMPLETION_SOURCE_UNAVAILABLE");}}
  return ordinary;
 }
 private static BigDecimal completionEmergency(Context c,JsonNode snapshot,JsonNode assets,LocalDate date){
  JsonNode proof=snapshot.path("subaccounts");if(!bool(proof,"verified")||!"COMPLETE".equals(proof.path("coverage").asText()))throw new SrppPayloadException("D236_ROTATION_COMPLETION_SUBACCOUNT_SOURCE_UNAVAILABLE");require(proof.path("ownerUserId").isIntegralNumber()&&proof.path("ownerUserId").longValue()==c.owner&&date.toString().equals(text(proof,"tradingDate"))&&c.policyHash.equals(text(proof,"policyBundleSha256")));text(proof,"source_ref");require(proof.path("rows").isArray());Map<String,JsonNode> held=new HashMap<>();for(JsonNode row:assets.path("liveAssets").path("stocks"))if("00865B".equals(row.path("stockCode").asText()))require(held.put(id(row,"holdingId"),row)==null);
  Map<String,BigDecimal> shares=new HashMap<>(),values=new HashMap<>();Set<String> unique=new HashSet<>();BigDecimal emergency=Z;
  for(JsonNode row:proof.path("rows")){String holding=id(row,"holdingId"),role=text(row,"subaccount"),fingerprint=text(row,"accountFingerprint");require(held.containsKey(holding)&&Set.of("EMERGENCY_CATHAY","STRATEGIC_FUBON").contains(role)&&unique.add(holding+"|"+role+"|"+fingerprint)&&"00865B".equals(text(row,"symbol"))&&"台股".equals(text(row,"market")));text(row,"source_ref");JsonNode saved=unique(assets.path("snapshot").path("stocks"),"id",holding),live=held.get(holding);require(id(saved,"brokerId").equals(id(row,"brokerId"))&&"00865B".equals(text(saved,"stockCode"))&&"台股".equals(text(saved,"market"))&&"台股".equals(text(live,"market")));BigDecimal qty=nonnegative(row.path("shares")),value=nonnegative(row.path("valueTwd"));shares.merge(holding,qty,(a,b)->a.add(b,MC));values.merge(holding,value,(a,b)->a.add(b,MC));if(role.equals("EMERGENCY_CATHAY"))emergency=emergency.add(value,MC);}
  for(var e:held.entrySet()){require(shares.containsKey(e.getKey())&&values.containsKey(e.getKey()));eq(shares.get(e.getKey()),nonnegative(e.getValue().path("shares")));eq(values.get(e.getKey()),nonnegative(e.getValue().path("liveValue")));}return emergency;
 }
 private static String fundClass(JsonNode classes,JsonNode funds,JsonNode row){JsonNode exact=classes.path("resolvedFundHoldingClasses").get(row.path("id").asText());if(exact!=null)return exact.asText();String name=text(row,"fundName");int count=0;for(JsonNode f:funds)if(name.equals(f.path("fundName").asText()))count++;require(count==1);return classes.path("resolvedFundClasses").path(name).asText();}
 private static BigDecimal fxUpper(Context c){
  verified(c,"fx");JsonNode fx=c.sources.path("fx");require("USD/TWD".equals(text(fx,"pair"))&&"USD".equals(text(fx,"baseCurrency"))&&"TWD".equals(text(fx,"quoteCurrency"))&&"LIVE".equals(text(fx,"quoteStatus")));text(fx,"source");require("ACTIVE".equals(text(fx,"liveUpdateStatus"))&&c.captured.atZoneSameInstant(ZoneId.of("Asia/Taipei")).toLocalDate().toString().equals(text(fx,"date")));BigDecimal buy=positive(fx.path("buyRate")),sell=positive(fx.path("sellRate"));require(buy.compareTo(sell)<=0);for(String key:Set.of("polledAt","sourceUpdatedAt")){OffsetDateTime at=OffsetDateTime.parse(text(fx,key));require(!at.isAfter(c.captured)&&Duration.between(at,c.captured).getSeconds()<=300&&(!"sourceUpdatedAt".equals(key)||at.atZoneSameInstant(ZoneId.of("Asia/Taipei")).toLocalDate().toString().equals(text(fx,"date"))));}BigDecimal rate=positive(c.sources.path("assets").path("liveAssets").path("exchangeRate"));require(rate.compareTo(buy)>=0&&rate.compareTo(sell)<=0);return sell;
 }
 private record Mark(BigDecimal twd,BigDecimal nativePrice){}
 private static Mark mark(Context c,JsonNode identity){String symbol=text(identity,"symbol"),market=text(identity,"market");knownAccount(c,identity);JsonNode state=c.sources.path("zero-target-exit-state");BigDecimal shares=Z,value=Z;Set<String> ids=new HashSet<>();
  for(JsonNode a:state.path("positionAttributions").path("rows"))if(same(a,identity)){String holding=id(a,"holdingId");require(ids.add(holding));JsonNode live=unique(c.sources.path("assets").path("liveAssets").path("stocks"),"holdingId",holding),snapshot=unique(c.sources.path("assets").path("snapshot").path("stocks"),"id",holding);require(symbol.equals(text(live,"stockCode"))&&market.equals(text(live,"market"))&&id(snapshot,"brokerId").equals(id(a,"brokerId")));shares=shares.add(nonnegative(live.path("shares")));value=value.add(nonnegative(live.path("liveValue")));}
  require(shares.signum()>0);BigDecimal twd=value.divide(shares,MC);return new Mark(twd,"美股".equals(market)?twd.divide(positive(c.sources.path("assets").path("liveAssets").path("exchangeRate")),MC):twd);
 }
 private static BigDecimal upper(Context c,JsonNode identity,BigDecimal limit,Mark mark){BigDecimal p=limit.max(mark.nativePrice);JsonNode body=marketForFloor(c,text(identity,"symbol"),text(identity,"market"));JsonNode quote=body.path("quote");if(quote.path("price").isNumber()||quote.path("price").isTextual()){require(text(identity,"symbol").equals(text(quote,"stockCode"))&&text(identity,"market").equals(text(quote,"market")));p=p.max(positive(quote.path("price")));}for(String key:Set.of("book","oddLotBook")){JsonNode book=body.path(key);if(book.path("available").asBoolean()&&book.path("levels").isArray()&&!book.path("levels").isEmpty()){require(text(identity,"symbol").equals(text(book,"stockCode"))&&text(identity,"market").equals(text(book,"market")));p=p.max(positive(book.path("levels").get(0).path("bidPrice")));}}return "美股".equals(text(identity,"market"))?p.multiply(fxUpper(c),MC):p;}
 private static JsonNode marketForFloor(Context c,String symbol,String market){JsonNode direct=c.sources.path("market:"+market+":"+symbol);if(!direct.isMissingNode())return direct;for(JsonNode row:c.sources.path("market").path("symbols"))if(symbol.equals(row.path("stockCode").asText())&&(!row.has("market")||market.equals(text(row,"market")))&&(market.equals(row.path("quote").path("market").asText())||market.equals(row.path("book").path("market").asText())))return row;return com.fasterxml.jackson.databind.node.MissingNode.getInstance();}
 private static BigDecimal debit(Context c,JsonNode identity,BigDecimal units,BigDecimal limit,Portfolio p){Mark mark=mark(c,identity);BigDecimal marked=units.multiply(mark.twd,MC),proceeds=units.multiply(upper(c,identity,limit,mark),MC);return marked.add(p.floor.multiply(proceeds.subtract(marked,MC).max(Z),MC),MC);}
 private static String classification(Context c,JsonNode row){String cls=c.sources.path("classifications").path("resolvedStockClasses").path(text(row,"symbol")+":"+text(row,"market")).asText();require(Set.of("STOCK","BOND","CASH").contains(cls));return cls;}
 private static void floorCollection(List<JsonNode> sells,Context c){
  List<JsonNode> equity=new ArrayList<>(),other=new ArrayList<>();for(JsonNode leg:sells){boolean d236=STRATEGY.equals(leg.path("strategy").asText());JsonNode core=null;if(d236){for(JsonNode r:leg.path("receipts"))if("CORE_RETENTION".equals(r.path("ruleId").asText()))core=r;require(core!=null);String cls=classification(c,leg);require(("BOND".equals(cls)?"BOND_ROTATION_RESERVE":"STOCK_ROTATION_RESERVE").equals(text(core,"scope")));if("STOCK".equals(cls))equity.add(leg);}else other.add(leg);}
  if(equity.isEmpty())return;Portfolio p=portfolio(c);boolean d239=d239(c);JsonNode state=owner(c,"zero-target-exit-state"),pending=d239?NO_PENDING:complete(state.path("pending")),reservations=owner(c,"report-reservations");BigDecimal room=p.equity.subtract(p.floor.multiply(p.total,MC),MC),marked=Z,extra=Z;
  Map<String,JsonNode> orders=new HashMap<>();for(JsonNode row:pending.path("orders")){require(orders.put(text(row,"orderId"),row)==null);if(!"SELL".equals(text(row,"side")))continue;requireAccount(row);String cls=classification(c,row);if(!"STOCK".equals(cls))continue;require(("美股".equals(text(row,"market"))?"USD":"TWD").equals(text(row,"currency")));BigDecimal q=nonnegative(row.path("remainingShares")),limit=positive(row.path("limitPrice"));room=room.subtract(debit(c,row,q,limit,p),MC);Mark m=mark(c,row);BigDecimal v=q.multiply(m.twd,MC);marked=marked.add(v,MC);extra=extra.add(q.multiply(upper(c,row,limit,m),MC).subtract(v,MC).max(Z),MC);}
  Set<String> ids=new HashSet<>();Map<String,BigDecimal> linked=new HashMap<>();for(JsonNode row:reservations.path("rows")){require(ids.add(text(row,"reservationId")));if(!"ACTIVE".equals(text(row,"status"))||!"SELL".equals(text(row,"action")))continue;requireAccount(row);BigDecimal q=reservationShares(row,"美股".equals(text(row,"market")));if(!d239&&linkedOrderId(row)!=null){String id=linkedOrderId(row);require(orders.containsKey(id));JsonNode order=orders.get(id);require(same(row,order)&&"SELL".equals(text(order,"side")));BigDecimal sum=linked.merge(id,q,BigDecimal::add);require(sum.compareTo(nonnegative(order.path("remainingShares")))<=0);continue;}if(!"STOCK".equals(classification(c,row)))continue;require(("美股".equals(text(row,"market"))?"USD":"TWD").equals(text(row,"currency")));BigDecimal limit=positive(row.path("limitPrice"));room=room.subtract(debit(c,row,q,limit,p),MC);Mark m=mark(c,row);BigDecimal v=q.multiply(m.twd,MC);marked=marked.add(v,MC);extra=extra.add(q.multiply(upper(c,row,limit,m),MC).subtract(v,MC).max(Z),MC);}
  for(JsonNode leg:other)if("STOCK".equals(classification(c,leg))){JsonNode id=identityForLeg(c,leg);BigDecimal q=leg.hasNonNull("units")?positive(leg.path("units")):positive(leg.path("lots")).multiply(new BigDecimal("1000"));room=room.subtract(debit(c,id,q,positive(leg.path("limitPrice")),p),MC);Mark m=mark(c,id);BigDecimal v=q.multiply(m.twd,MC);marked=marked.add(v,MC);extra=extra.add(q.multiply(upper(c,id,positive(leg.path("limitPrice")),m),MC).subtract(v,MC).max(Z),MC);}
  equity.sort((a,b)->{JsonNode pa=plan(c,a,true),pb=plan(c,b,true);int n=number(marketForFloor(c,text(a,"symbol"),text(a,"market")).path("radar").path("stock").path("week52Position")).compareTo(number(marketForFloor(c,text(b,"symbol"),text(b,"market")).path("radar").path("stock").path("week52Position")));if(n!=0)return -n;BigDecimal av=coreMark(c,pa),bv=coreMark(c,pb);n=bv.compareTo(av);if(n!=0)return n;n=text(a,"symbol").compareTo(text(b,"symbol"));if(n!=0)return n;for(String field:List.of("brokerId","accountFingerprint","subaccount","planId")){n=id(pa,field).compareTo(id(pb,field));if(n!=0)return n;}return 0;});
  for(JsonNode leg:equity){String symbol=text(leg,"symbol");JsonNode identity=plan(c,leg,true);Map<String,JsonNode> gates=new HashMap<>();for(JsonNode r:leg.path("receipts"))gates.put(text(r,"ruleId"),r);BigDecimal q=positive(leg.path("units")),limit=positive(leg.path("limitPrice")),cost=debit(c,identity,q,limit,p),before=room.max(Z);require(cost.compareTo(before)<=0);Mark m=mark(c,identity);BigDecimal v=q.multiply(m.twd,MC);marked=marked.add(v,MC);extra=extra.add(q.multiply(upper(c,identity,limit,m),MC).subtract(v,MC).max(Z),MC);BigDecimal projectedEquity=p.equity.subtract(marked,MC),projectedTotal=p.total.add(extra,MC);require(projectedEquity.compareTo(p.floor.multiply(projectedTotal,MC))>=0);
   eq(fact(gates,"CORE_RETENTION","portfolioEquityBeforeTwd","TWD",symbol),p.equity);eq(fact(gates,"CORE_RETENTION","portfolioTotalBeforeTwd","TWD",symbol),p.total);eq(fact(gates,"CORE_RETENTION","applicableEquityFloor","RATIO",symbol),p.floor);eq(fact(gates,"CORE_RETENTION","sharedEquityRoomBeforeTwd","TWD",symbol),before);eq(fact(gates,"CORE_RETENTION","equityDebitTwd","TWD",symbol),cost);eq(fact(gates,"CORE_RETENTION","projectedEquityAfterTwd","TWD",symbol),projectedEquity);eq(fact(gates,"CORE_RETENTION","projectedTotalUpperTwd","TWD",symbol),projectedTotal);if(c.us)eq(fact(gates,"CORE_RETENTION","floorFxUpperBoundTwdPerUsd","RATIO",symbol),fxUpper(c));room=room.subtract(cost,MC);
  }
 }
 private static BigDecimal coreMark(Context c,JsonNode plan){BigDecimal shares=Z;for(JsonNode a:c.sources.path("zero-target-exit-state").path("positionAttributions").path("rows"))if(same(a,plan))shares=shares.add(nonnegative(a.path("coreShares")));return shares.multiply(mark(c,plan).twd,MC);}
 private static JsonNode identityForLeg(Context c,JsonNode leg){JsonNode found=null;for(JsonNode a:c.sources.path("zero-target-exit-state").path("executionAccounts"))if(text(a,"broker").equals(text(leg,"broker"))&&text(a,"subaccount").equals(text(leg,"subaccount"))){require(found==null);var n=((com.fasterxml.jackson.databind.node.ObjectNode)a).deepCopy();n.put("symbol",text(leg,"symbol"));n.put("market",text(leg,"market"));found=n;}require(found!=null);return found;}
 static void moduleData(JsonNode data,Context c){
  fields(data,"coverage","reasonCodes","legs","facts","receipts","missing");strings(data.path("missing"));strings(data.path("reasonCodes"));require(data.path("legs").isArray()&&data.path("facts").isArray()&&data.path("receipts").isArray());Set<String> identities=new HashSet<>();
  for(JsonNode f:data.path("facts")){factShape(f);require(identities.add(text(f,"name")+"|"+f.path("subject").toString()));}
  for(JsonNode r:data.path("receipts")){fields(r,"ruleId","calculatorVersion","inputRefs","status","reason","values","scope");text(r,"ruleId");text(r,"calculatorVersion");text(r,"reason");require(r.path("scope").isNull()&&Set.of("PASS","BLOCK","UNAVAILABLE","NOT_EVALUATED").contains(text(r,"status"))&&r.path("values").isArray());for(String ref:strings(r.path("inputRefs")))require(c.sources.has(ref));for(JsonNode f:r.path("values"))factShape(f);}
  for(JsonNode leg:data.path("legs")){require(STRATEGY.equals(leg.path("strategy").asText()));if("UNAVAILABLE".equals(data.path("coverage").asText()))require(!"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText()));}
 }
 private static void factShape(JsonNode f){fields(f,"name","subject","value","unit","quality","reason");text(f,"name");require(f.path("subject").isNull()||f.path("subject").isTextual()&&!f.path("subject").asText().isBlank());String unit=text(f,"unit");require(Set.of("PERCENT","RATIO","LOTS","SHARES","BOOLEAN","YEARS","COUNT").contains(unit)||unit.matches("[A-Z]{3}"));require(Set.of("EXACT","UNAVAILABLE","LOWER_BOUND").contains(text(f,"quality")));canonical(f.path("value"),true);require(f.path("value").isNull()=="UNAVAILABLE".equals(f.path("quality").asText()));if(f.path("value").isNull())text(f,"reason");else require(f.path("reason").isNull()||f.path("reason").isTextual());}
 private static JsonNode policyConfig(JsonNode model){JsonNode cfg=model.path("execution_policy").path("zero_target_high_zone_exit_d236");fields(cfg,"enabled","decision","effective_date","eligible_asset_type","eligible_markets","target_authority","minimum_week52_position_inclusive","require_distribution_adjusted","radar_actions","first_batch_disallow_small_clear","pause_outside_high_zone","requires_llm_adoption");require("D-236".equals(text(cfg,"decision"))&&"2026-11-26".equals(text(cfg,"effective_date"))&&"STOCK".equals(text(cfg,"eligible_asset_type"))&&"zero_target_do_not_rebuy.zero_target".equals(text(cfg,"target_authority"))&&strings(cfg.path("eligible_markets")).equals(Set.of("台股","美股"))&&strings(cfg.path("radar_actions")).equals(Set.of("HOLD","HOLD_CAUTION","EXIT_CANDIDATE","REDUCE_CANDIDATE")));for(String key:Set.of("enabled","require_distribution_adjusted","first_batch_disallow_small_clear","pause_outside_high_zone","requires_llm_adoption"))require(bool(cfg,key));eq(number(cfg.path("minimum_week52_position_inclusive")),new BigDecimal("0.95"));return cfg;}
 private static void quoteFresh(Context c,JsonNode body,JsonNode quote){
  if(c.us){fresh(c,text(quote,"updatedAt"),300);OffsetDateTime at=OffsetDateTime.parse(text(quote,"updatedAt"));require(!at.isBefore(OffsetDateTime.parse(text(c.sources.path("calendar").path("session"),"open"))));return;}
  JsonNode p=c.model.path("execution_policy").path("bond_trade_price_policy").path("quote_freshness_policy");
  ZoneId taipei=ZoneId.of("Asia/Taipei");
  OffsetDateTime updated=sourceTime(c,text(quote,"updatedAt"));
  require(!updated.isAfter(c.captured)&&updated.atZoneSameInstant(taipei).toLocalDate().toString().equals(c.date)
          &&c.captured.atZoneSameInstant(taipei).toLocalDate().toString().equals(c.date));
  BigDecimal lots=optionalNumber(quote.path("volume")),previous=optionalNumber(quote.path("previousClose"));
  if(lots!=null&&"SHARES".equals(body.path("volumeUnit").asText()))lots=lots.divide(new BigDecimal("1000"));
  else if(!"LOTS".equals(body.path("volumeUnit").asText()))lots=null;
  if(("09:05".equals(c.slot)||"12:00".equals(c.slot))&&lots!=null&&lots.signum()>0&&lots.stripTrailingZeros().scale()<=0
          &&lots.compareTo(number(p.path("early_volume_below_lots")))<0&&previous!=null&&previous.signum()>0
          &&previous.compareTo(positive(quote.path("price")))!=0)return;
  long minutes=p.path("default_final_limit_max_minutes").asLong();
  require(minutes>0&&Duration.between(updated,c.captured).compareTo(Duration.ofMinutes(minutes))<=0);
 }
 private static BigDecimal optionalNumber(JsonNode n){
  if(!n.isNumber()&&!n.isTextual())return null;
  try{return new BigDecimal(n.asText());}catch(NumberFormatException invalid){return null;}
 }
 private static OffsetDateTime sourceTime(Context c,String raw){try{return OffsetDateTime.parse(raw);}catch(java.time.format.DateTimeParseException invalid){require(!c.us);return LocalDateTime.parse(raw).atZone(ZoneId.of("Asia/Taipei")).toOffsetDateTime();}}
 private static void fresh(Context c,String raw,long seconds){OffsetDateTime time=sourceTime(c,raw);require(!time.isAfter(c.captured)&&Duration.between(time,c.captured).getSeconds()<=seconds&&time.atZoneSameInstant(ZoneId.of(c.us?"America/New_York":"Asia/Taipei")).toLocalDate().toString().equals(c.date));}
 private static BigDecimal rate(JsonNode n,String key){BigDecimal d=nonnegative(n.path(key));require(d.compareTo(O)<0);return d;}
 private static BigDecimal fact(Map<String,JsonNode> gates,String gate,String name,String unit,String symbol){JsonNode found=null;for(JsonNode f:gates.get(gate).path("values"))if(name.equals(text(f,"name"))){require(found==null);found=f;}require(found!=null&&symbol.equals(text(found,"subject"))&&unit.equals(text(found,"unit"))&&"EXACT".equals(text(found,"quality")));return number(found.path("value"));}
 private static void canonical(JsonNode n,boolean nullable){require(n!=null&&!n.isMissingNode());if(n.isNull()){require(nullable);return;}require(n.isTextual()&&n.asText().matches("-?(0|[1-9][0-9]*)(\\.[0-9]*[1-9])?")&&!"-0".equals(n.asText()));}
 private static BigDecimal number(JsonNode n){require(n!=null&&!n.isBoolean()&&(n.isNumber()||n.isTextual()));try{return new BigDecimal(n.asText());}catch(NumberFormatException e){throw invalid();}}
 private static BigDecimal nonnegative(JsonNode n){BigDecimal d=number(n);require(d.signum()>=0);return d;}
 private static BigDecimal positive(JsonNode n){BigDecimal d=number(n);require(d.signum()>0);return d;}
 private static Set<String> strings(JsonNode n){require(n.isArray());Set<String> result=new HashSet<>();for(JsonNode v:n)require(v.isTextual()&&!v.asText().isBlank()&&result.add(v.asText()));return result;}
 private static String text(JsonNode n,String key){JsonNode v=n==null?null:n.get(key);require(v!=null&&v.isTextual()&&!v.asText().isBlank());return v.asText();}
 private static String id(JsonNode n,String key){JsonNode v=n.path(key);require(v.isIntegralNumber()||v.isTextual()&&!v.asText().isBlank());return v.asText();}
 private static boolean bool(JsonNode n,String key){return n.path(key).isBoolean()&&n.path(key).booleanValue();}
 private static void fields(JsonNode n,String...keys){require(n.isObject()&&n.size()==keys.length);for(String key:keys)require(n.has(key));}
 private static void eq(BigDecimal a,BigDecimal b){require(a.compareTo(b)==0);}
 private static void require(boolean ok){if(!ok)fail();}
 private static SrppPayloadException invalid(){return new SrppPayloadException("D236 raw evidence invalid");}
 private static void fail(){throw invalid();}
 private static boolean tsmcReleased(JsonNode model,JsonNode proof,LocalDate day){
  JsonNode cfg=model.path("execution_policy").path("bull_correction_dip_d212"),aiRule=cfg.path("ai_cycle_break");int active=0;
  var signals=aiRule.path("signals").fields();while(signals.hasNext()){var e=signals.next();JsonNode spec=e.getValue(),item=proof.path("aiEvidence").path("signals").path(e.getKey());boolean present;
   if(spec.has("companies")){int count=0;for(JsonNode company:spec.path("companies"))if(signalActive(item.path("companies").path(company.asText()),day,aiRule.path("signal_validity_days").intValue()))count++;present=count>=spec.path("minimum_companies_cut").intValue();}
   else present=signalActive(item,day,aiRule.path("signal_validity_days").intValue());if(present)active++;
  }
  if(aiRule.path("minimum_signals_present").isIntegralNumber()&&aiRule.path("minimum_signals_present").intValue()>=2&&active>=aiRule.path("minimum_signals_present").intValue())return true;
  JsonNode catchRule=cfg.path("tsmc_exposure_waiver").path("catch_up"),ev=proof.path("catchUpEvidence").path("signals");boolean event=false;for(JsonNode name:catchRule.path("competitive_events"))event|=signalActive(ev.path(name.asText()),day,catchRule.path("signal_validity_days").asInt());
  JsonNode price=ev.path(catchRule.path("price_confirmation").asText());if(!event||!bool(price,"attributed_to_event")||!checked(price,day,catchRule.path("maximum_source_age_days").asInt()))return false;
  try{BigDecimal pre=positive(price.path("pre_event_close")),last=positive(price.path("latest_close")),drop=number(catchRule.path("minimum_price_drop"));return last.compareTo(pre.multiply(O.subtract(drop).subtract(new BigDecimal("0.000000000001"))))<0;}catch(RuntimeException invalid){return false;}
 }
 private static boolean signalActive(JsonNode n,LocalDate day,int validity){if(!bool(n,"present"))return false;String date=n.path("event_date").asText(n.path("source_date").asText());return recent(date,day,validity);}
 private static boolean checked(JsonNode n,LocalDate day,int age){return bool(n,"checked")&&n.path("source").isTextual()&&!n.path("source").asText().isBlank()&&recent(n.path("source_date").asText(),day,age);}
 private static boolean recent(String raw,LocalDate day,int age){try{LocalDate date=LocalDate.parse(raw.substring(0,10));long days=java.time.temporal.ChronoUnit.DAYS.between(date,day);return age>0&&days>=0&&days<=age;}catch(RuntimeException invalid){return false;}}
}
