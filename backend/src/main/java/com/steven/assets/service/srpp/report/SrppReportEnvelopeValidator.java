package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.srpp.*;
import java.time.*;
import java.util.*;

/** Pure semantic guard before publication and before exposing saved packages. No calculation or source I/O. */
public final class SrppReportEnvelopeValidator {
    private SrppReportEnvelopeValidator() {}
    public static final Set<String> MODULES=Set.of("ASSET_RECONCILIATION","ALLOCATION_GAP","FUNDING_CAPACITY","CASH_INCOME","PAYROLL_CASHFLOW","BOND_D130_D195","DIVIDEND_TOPUP","CORE_SELL_GUARD","STRATEGIC_BUY_GATES","GLOBAL_EQUITY_PACE","ROTATION_AND_REGIME_CAPACITY","SHORT_TERM_AND_US_TACTICAL");
    public static JsonNode validate(String raw) {
        try {
            JsonNode n=SrppJcs.parseStrict(raw);keys(n,Set.of("schemaVersion","calculationRunId","status","identity","authorityRevision","sharedCalculationId","inputSnapshot","modules","coverage","executionScope","tradeAuthorization","placesOrders","contentSha256"));
            require(n.path("schemaVersion").isIntegralNumber()&&n.path("schemaVersion").asInt()==1&&"FINAL".equals(text(n,"status"))&&"REPORT_RECOMMENDATION_ONLY".equals(text(n,"executionScope"))&&n.path("tradeAuthorization").isBoolean()&&!n.path("tradeAuthorization").booleanValue()&&n.path("placesOrders").isBoolean()&&!n.path("placesOrders").booleanValue());uuid(n,"calculationRunId");uuid(n,"sharedCalculationId");hash(n,"contentSha256");ObjectNode unhashed=((ObjectNode)n).deepCopy();unhashed.remove("contentSha256");require(SrppJcs.hash(unhashed).equals(n.path("contentSha256").asText()));
            JsonNode identity=n.path("identity");keys(identity,Set.of("ownerUserId","consumer","tradingDate","reportSlot","policyBundleSha256","swaggerSha256"));safePositive(identity.path("ownerUserId"));require(Set.of("Codex","Claude").contains(text(identity,"consumer"))&&Set.of("09:05","12:00").contains(text(identity,"reportSlot")));LocalDate.parse(text(identity,"tradingDate"));hash(identity,"policyBundleSha256");hash(identity,"swaggerSha256");
            JsonNode revision=n.path("authorityRevision");keys(revision,Set.of("serviceBuild","databaseSchema","calculatorVersion","modelInputsSha256","policyManifestSha256","targetAllocationSha256"));for(String k:List.of("serviceBuild","databaseSchema","calculatorVersion"))require(!text(revision,k).isBlank());for(String k:List.of("modelInputsSha256","policyManifestSha256","targetAllocationSha256"))hash(revision,k);
            JsonNode snapshot=n.path("inputSnapshot");keys(snapshot,Set.of("capturedAt","assetGeneratedAt","assetSnapshotId","valuationCaptureId","inputBundleJcs","inputSnapshotSha256","sourceVector"));Instant at=Instant.parse(text(snapshot,"capturedAt"));require(!Instant.parse(text(snapshot,"assetGeneratedAt")).isAfter(at));safePositive(snapshot.path("assetSnapshotId"));uuid(snapshot,"valuationCaptureId");hash(snapshot,"inputSnapshotSha256");String inputRaw=text(snapshot,"inputBundleJcs");JsonNode input=SrppJcs.parseStrict(inputRaw);require(input.isObject()&&inputRaw.equals(SrppJcs.canonicalize(input))&&SrppJcs.sha256Hex(inputRaw).equals(snapshot.path("inputSnapshotSha256").asText()));
            require(input.path("ownerUserId").equals(identity.path("ownerUserId"))&&input.path("tradingDate").equals(identity.path("tradingDate"))&&input.path("slot").equals(identity.path("reportSlot"))&&input.path("authority").equals(revision));
            JsonNode state=input.path("stateBefore");require(state.isObject()&&state.path("ownerUserId").equals(identity.path("ownerUserId"))&&state.path("consumer").equals(identity.path("consumer"))&&state.path("tradingDate").equals(identity.path("tradingDate"))&&state.path("reportSlot").equals(identity.path("reportSlot"))&&Set.of("VERIFIED","UNAVAILABLE").contains(text(state,"status")));
            JsonNode sources=input.path("sources"),vector=snapshot.path("sourceVector");require(sources.isObject()&&vector.isObject()&&names(sources).equals(names(vector))&&sources.has("assets")&&sources.has("policy")&&sources.has("reservations")&&sources.has("core-state"));
            require(state.equals(sources.path("core-state")));JsonNode rawPolicy=sources.path("policy");require(SrppJcs.sha256Hex(text(rawPolicy,"rawModelBytes")).equals(revision.path("modelInputsSha256").asText())&&SrppJcs.sha256Hex(text(rawPolicy,"rawManifestBytes")).equals(revision.path("policyManifestSha256").asText()));
            vector.fields().forEachRemaining(e->{JsonNode v=e.getValue();keys(v,Set.of("sourceId","revision","capturedAt","sha256","coverage","validation"));require(e.getKey().equals(text(v,"sourceId"))&&!text(v,"revision").isBlank());hash(v,"sha256");require(!Instant.parse(text(v,"capturedAt")).isAfter(at)&&SrppJcs.hash(sources.path(e.getKey())).equals(v.path("sha256").asText())&&Set.of("COMPLETE","PARTIAL","NONE").contains(text(v,"coverage"))&&Set.of("VERIFIED","UNAVAILABLE").contains(text(v,"validation")));});
            JsonNode modules=n.path("modules");require(modules.isArray()&&modules.size()==12);Set<String> seen=new HashSet<>();Map<String,Integer> counts=new HashMap<>();
            for(JsonNode m:modules){keys(m,Set.of("moduleId","status","formulaVersion","scope","data","missing","reasonCodes","inputRefs","receipts"));String id=text(m,"moduleId"),status=text(m,"status");require(MODULES.contains(id)&&seen.add(id)&&Set.of("COMPLETE","PARTIAL","UNAVAILABLE","NOT_EVALUATED").contains(status)&&!text(m,"formulaVersion").isBlank()&&m.path("data").isObject()&&m.path("missing").isArray()&&m.path("reasonCodes").isArray()&&m.path("inputRefs").isArray()&&m.path("receipts").isArray());counts.merge(status,1,Integer::sum);references(m.path("inputRefs"),vector);require(m.path("scope").isArray());if("COMPLETE".equals(status)){require(m.path("missing").isEmpty());for(JsonNode ref:m.path("inputRefs"))require("VERIFIED".equals(vector.path(ref.asText()).path("validation").asText()));}keys(m.path("data"),Set.of("facts","legs","ranking","eventEvidenceIntegrationStatus"));require("NOT_BOUND".equals(m.path("data").path("eventEvidenceIntegrationStatus").asText()));validateFacts(m.path("data").path("facts"));walkRefs(m.path("receipts"),vector);walkRefs(m.path("data").path("legs"),vector);walkLegs(m.path("data"));d238Legs(id,m.path("data").path("legs"),SrppJcs.parseStrict(text(rawPolicy,"rawModelBytes")),vector);if("GLOBAL_EQUITY_PACE".equals(id))satelliteLegs(m.path("data").path("legs"));}
            validatePublicationContext(input,snapshot,identity,modules);
            require(seen.equals(MODULES));JsonNode coverage=n.path("coverage");keys(coverage,Set.of("requestedCount","completeCount","partialCount","unavailableCount","notEvaluatedCount"));require(coverage.path("requestedCount").asInt(-1)==12);Map<String,String> fields=Map.of("COMPLETE","completeCount","PARTIAL","partialCount","UNAVAILABLE","unavailableCount","NOT_EVALUATED","notEvaluatedCount");fields.forEach((status,field)->require(coverage.path(field).isIntegralNumber()&&coverage.path(field).asInt(-1)==counts.getOrDefault(status,0)));
            safeJson(n);return n;
        } catch(RuntimeException invalid){if(invalid instanceof SrppReportProblem p)throw p;SrppReportProblem problem=new SrppReportProblem("UPSTREAM_INVALID");problem.initCause(invalid);throw problem;}
    }
    private static void validatePublicationContext(JsonNode input,JsonNode snapshot,JsonNode identity,JsonNode modules){
        JsonNode context=input.path("sources").path("publication-context");if(context.isMissingNode())return;
        keys(context,Set.of("mode","tradingDate","reportSlot","capturedAt"));
        require("AFTER_CLOSE_INITIALIZATION".equals(text(context,"mode"))&&"12:00".equals(text(context,"reportSlot"))&&context.path("reportSlot").equals(identity.path("reportSlot"))&&context.path("tradingDate").equals(identity.path("tradingDate")));
        String captured=text(context,"capturedAt");ZonedDateTime local=Instant.parse(captured).atZone(SrppTime.TW_ZONE);
        require(captured.equals(text(snapshot,"capturedAt"))&&captured.equals(text(input,"capturedAt"))&&captured.equals(text(input.path("facts"),"capturedAt"))&&local.toLocalDate().toString().equals(text(identity,"tradingDate"))&&!local.toLocalTime().isBefore(LocalTime.of(14,0)));
        JsonNode receipt=snapshot.path("sourceVector").path("publication-context");require(captured.equals(text(receipt,"capturedAt"))&&"COMPLETE".equals(text(receipt,"coverage"))&&"VERIFIED".equals(text(receipt,"validation")));
        for(JsonNode module:modules)requireNonExecutable(module.path("data"));
    }
    private static void requireNonExecutable(JsonNode n){
        if(n.isArray()){n.forEach(SrppReportEnvelopeValidator::requireNonExecutable);return;}if(!n.isObject())return;
        require(!"ACTIONABLE_FOR_REPORT".equals(n.path("status").asText()));
        // Do not rely on a status field: a partial/malformed recommendation must not hide executable values.
        for(String key:List.of("lots","units","limitPrice","amount"))if(n.hasNonNull(key)){
            JsonNode value=n.path(key);require(value.isIntegralNumber()||value.isTextual()&&SrppDecimal.isCanonical(value.asText()));require(new java.math.BigDecimal(value.asText()).signum()==0);
        }
        n.forEach(SrppReportEnvelopeValidator::requireNonExecutable);
    }
    /** Task 623: GLOBAL_EQUITY_PACE legs are only the two fixed satellite build identities; VT TWD conversion must reconcile exactly. */
    static void satelliteLegs(JsonNode legs){
        for(JsonNode leg:legs){
            String strategy=text(leg,"strategy");
            if(SrppReportModuleCalculator.SATELLITE_009826_STRATEGY.equals(strategy))require("009826".equals(text(leg,"symbol"))&&"台股".equals(text(leg,"market"))&&"TWD".equals(text(leg,"currency"))&&leg.path("units").isNull()&&"富邦證券".equals(text(leg,"broker"))&&"CORE_D143".equals(text(leg,"subaccount")));
            else if(SrppReportModuleCalculator.SATELLITE_VT_STRATEGY.equals(strategy)){
                require("VT".equals(text(leg,"symbol"))&&"美股".equals(text(leg,"market"))&&"USD".equals(text(leg,"currency"))&&leg.path("lots").isNull()&&leg.path("units").isTextual()&&leg.path("units").asText().matches("0|[1-9][0-9]*")&&"國泰證券".equals(text(leg,"broker"))&&"CORE_D234".equals(text(leg,"subaccount")));
                if("ACTIONABLE_FOR_REPORT".equals(text(leg,"status"))){
                    JsonNode conversion=null;for(JsonNode r:leg.path("receipts"))if("FX_CONVERSION".equals(r.path("ruleId").asText())){require(conversion==null);conversion=r;}
                    require(conversion!=null&&"PASS".equals(text(conversion,"status")));Map<String,java.math.BigDecimal> values=new HashMap<>();
                    for(JsonNode v:conversion.path("values"))if(v.path("value").isTextual())values.put(v.path("name").asText(),new java.math.BigDecimal(v.path("value").asText()));
                    java.math.BigDecimal spot=values.get("spotSellingRate"),amount=values.get("twdAmount"),fee=values.get("twdFee");require(spot!=null&&amount!=null&&fee!=null);
                    java.math.BigDecimal units=new java.math.BigDecimal(text(leg,"units")),limit=new java.math.BigDecimal(text(leg,"limitPrice"));
                    require(amount.compareTo(units.multiply(limit).multiply(spot))==0&&fee.compareTo(new java.math.BigDecimal("3").multiply(spot))==0);
                }
            }else require(false);
        }
    }
    /** D-238 exemptions are scoped to the published module, symbol and strategy. */
    /** D-239: reasons that can only come from reading unfilled broker orders (decision prefix like D215_/D236_ stripped). */
    static final java.util.Set<String> D239_ORDER_REASON_BASES=java.util.Set.of("PENDING_BUY_ALREADY_PRESENT","OFFICIAL_PENDING_UNAVAILABLE","PENDING_IDENTITY_UNVERIFIED","OFFICIAL_SHARED_PENDING_OR_RESERVATION_SOURCE_UNAVAILABLE","OFFICIAL_ALL_CURRENCY_PENDING_ORDERS_UNAVAILABLE","OFFICIAL_PENDING_ORDERS_UNAVAILABLE","EXACT_UNLINKED_PENDING_CAPACITY_UNVERIFIED","PENDING_ORDERS_UNAVAILABLE","PENDING_EXACT_LINK_UNAVAILABLE","BUDGET_LINKED_ORDER_UNAVAILABLE","LINKED_RESERVATION_ORDER_UNAVAILABLE","LINKED_RESERVATION_UNVERIFIED","LINKED_RESERVATION_OVERFLOW","LINKED_ORDER_UNAVAILABLE","LINKED_ORDER_SCOPE_MISMATCH","LINKED_RESERVATION_EXCEEDS_PENDING","DUPLICATE_PENDING_UNVERIFIED","PENDING_DUPLICATE","PENDING_ACCOUNT_UNAVAILABLE","EXACT_PENDING_BUY_EXISTS","PENDING_ORDERS_UNVERIFIED");
    static boolean d239OrderReason(String reason){String base=reason.split(":")[0].replaceFirst("^D[0-9]{3}_","").replaceFirst("^US_","").replaceFirst("^SHORT_TERM_EXIT","SHORT_TERM_EXIT");return D239_ORDER_REASON_BASES.contains(base)||D239_ORDER_REASON_BASES.contains(reason.split(":")[0]);}
    static void d239Contract(JsonNode leg){
        for(JsonNode r:leg.path("receipts"))if("PENDING".equals(r.path("ruleId").asText())){java.util.Set<String> refs=new java.util.HashSet<>();r.path("inputRefs").forEach(v->refs.add(v.asText()));require(refs.equals(java.util.Set.of("policy"))&&"PASS".equals(r.path("status").asText())&&com.steven.assets.service.srpp.decision.SrppD239.REASON.equals(r.path("reason").asText()));}
        for(JsonNode reason:leg.path("blockingReasons"))require(!d239OrderReason(reason.asText()));
    }
    static void d238Legs(String module,JsonNode legs,JsonNode model,JsonNode vector){
        JsonNode cfg=model.path("execution_policy").path("self_managed_funding_d238");
        boolean enabled=cfg.path("enabled").isBoolean()&&cfg.path("enabled").booleanValue()
                &&cfg.path("d218_stage_budget_required").isBoolean()&&!cfg.path("d218_stage_budget_required").booleanValue();
        if(!enabled)return;
        boolean d239=com.steven.assets.service.srpp.decision.SrppD239.enabled(model);
        for(JsonNode leg:legs){
            // D-239 applies to zero legs too: no order-based PENDING receipt or block reason may be adopted.
            if(d239&&!"DIVIDEND_TOPUP".equals(module))d239Contract(leg);
            if(!"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText()))continue;
            String symbol=leg.path("symbol").asText(),strategy=leg.path("strategy").asText();
            boolean topup="DIVIDEND_TOPUP".equals(module)&&"DIVIDEND_TOPUP".equals(strategy)&&Set.of("0056","00713","00878","00919").contains(symbol);
            boolean bond="BOND_D130_D195".equals(module)&&"00865B".equals(symbol)&&Set.of("STRATEGIC_FUBON","EMERGENCY_CATHAY").contains(strategy);
            Set<String> shared=topup||bond||d239?Set.of("assets","report-reservations","policy"):Set.of("assets","report-reservations","topup-state","policy");
            Set<String> seen=new HashSet<>();
            for(JsonNode r:leg.path("receipts")){
                String rule=text(r,"ruleId");require(seen.add(rule));Set<String> refs=new HashSet<>();r.path("inputRefs").forEach(v->require(refs.add(v.asText())));
                if("SHARED_CURRENCY_CAPACITY".equals(rule))require(refs.equals(shared)&&"PASS".equals(text(r,"status")));
                // D-239: every non-topup PENDING receipt is a policy receipt; unfilled broker orders are never queried.
                if(d239&&!topup&&"PENDING".equals(rule))require(refs.equals(Set.of("policy"))&&"PASS".equals(text(r,"status"))&&com.steven.assets.service.srpp.decision.SrppD239.REASON.equals(text(r,"reason")));
                if(!(topup||bond))continue;
                if(bond&&!d239&&"PENDING".equals(rule))require(refs.equals(Set.of("policy"))&&"PASS".equals(text(r,"status"))&&"D238_SELF_MANAGED_PENDING".equals(text(r,"reason")));
                if(bond&&"SUBACCOUNTS".equals(rule))require(refs.equals(Set.of("subaccounts"))&&"PASS".equals(text(r,"status")));
                if(topup){
                    require(refs.equals("SHARED_CURRENCY_CAPACITY".equals(rule)?shared:Set.of("market:台股:"+symbol,"assets","policy","ledger","report-reservations","classifications")));
                    boolean optional="TRADABILITY".equals(rule)&&"UNAVAILABLE".equals(text(r,"status"))&&"D144_OFFICIAL_SOURCE_UNAVAILABLE_BEST_LEVEL_LIMIT_ONLY".equals(text(r,"reason"));
                    require(optional||"PASS".equals(text(r,"status")));
                    if("D218_STABILIZATION".equals(rule)){
                        require(!"00919".equals(symbol)&&r.path("values").size()==1);JsonNode v=r.path("values").get(0);
                        require("d218Stabilized".equals(text(v,"name"))&&symbol.equals(text(v,"subject"))&&"BOOLEAN".equals(text(v,"unit"))&&"EXACT".equals(text(v,"quality"))&&"1".equals(text(v,"value")));
                    }
                }
                if(topup||Set.of("SHARED_CURRENCY_CAPACITY","PENDING","SUBACCOUNTS").contains(rule))for(String ref:refs)require("VERIFIED".equals(vector.path(ref).path("validation").asText()));
            }
            if(topup||bond)require("BUY".equals(leg.path("action").asText())&&seen.contains("SHARED_CURRENCY_CAPACITY")&&seen.contains("PENDING"));
            if(bond)require(seen.contains("SUBACCOUNTS"));
            if(topup){
                Set<String> required=new HashSet<>(Set.of("QUOTE","RADAR","STRATEGIC_PRICE","TIER","STOP","REGIME","TRADABILITY","QUOTAS","PENDING","RESERVATIONS","SCHEDULED_DCA","FUNDING","DEPTH","ALLOCATION","CLASSIFICATION","EXECUTION_ACCOUNT","SHARED_CURRENCY_CAPACITY"));
                if(!"00919".equals(symbol))required.add("D218_STABILIZATION");require(seen.equals(required));
            }
        }
    }
    private static void references(JsonNode values,JsonNode vector){require(values.isArray());for(JsonNode v:values){require(v.isTextual());if(!vector.has(v.textValue()))throw new IllegalArgumentException("Missing report source reference: "+v.textValue());}}
    private static void validateFacts(JsonNode facts){require(facts.isArray());Set<String> identities=new HashSet<>();for(JsonNode fact:facts){keys(fact,Set.of("name","subject","value","unit","quality","reason"));require(!text(fact,"name").isBlank()&&!text(fact,"unit").isBlank()&&(fact.path("subject").isNull()||fact.path("subject").isTextual())&&identities.add(fact.path("name").asText()+"\u0000"+fact.path("subject").toString()));boolean unknown="UNAVAILABLE".equals(text(fact,"quality"));require(unknown==fact.path("value").isNull());if(unknown)require(fact.path("reason").isTextual());else require("EXACT".equals(fact.path("quality").asText())&&fact.path("value").isTextual()&&SrppDecimal.isCanonical(fact.path("value").asText()));}}
    private static void walkRefs(JsonNode n,JsonNode vector){walkRefs(n,vector,null);}
    private static void walkRefs(JsonNode n,JsonNode vector,String parentStrategy){
        if(n.isObject()){
            String strategy=n.has("strategy")?n.path("strategy").asText():parentStrategy;
            if(n.has("ruleId")){
                keys(n,Set.of("ruleId","calculatorVersion","inputRefs","status","reason","values","scope"));require(!text(n,"ruleId").isBlank()&&!text(n,"calculatorVersion").isBlank()&&n.path("reason").isTextual()&&Set.of("PASS","BLOCK","UNAVAILABLE","NOT_EVALUATED").contains(text(n,"status")));
                String rule=n.path("ruleId").asText();if(rule.equals("INTRADAY"))require("SHORT_ONLY".equals(n.path("scope").asText()));
                else if(rule.equals("CORE_RETENTION")&&SrppZeroTargetHighZoneExitCalculator.STRATEGY.equals(strategy))require(n.path("scope").isNull()||Set.of("STOCK_ROTATION_RESERVE","BOND_ROTATION_RESERVE").contains(n.path("scope").asText()));
                else require(n.path("scope").isNull());validateFacts(n.path("values"));
            }
            for(var entry:n.properties())if(entry.getKey().equals("inputRefs"))references(entry.getValue(),vector);else walkRefs(entry.getValue(),vector,strategy);
        }else if(n.isArray())for(JsonNode child:n)walkRefs(child,vector,parentStrategy);
    }
    private static void walkLegs(JsonNode n){if(n.isArray()){n.forEach(SrppReportEnvelopeValidator::walkLegs);return;}if(!n.isObject())return;
        if(n.has("strategy")&&n.has("symbol")&&n.has("status")){String status=text(n,"status");require(Set.of("ACTIONABLE_FOR_REPORT","BLOCKED","NOT_EVALUATED").contains(status));require(n.has("lots")||n.has("units"));for(String k:List.of("lots","units"))if(n.has(k)&&!n.path(k).isNull()){JsonNode qty=n.path(k);require(qty.isIntegralNumber()||qty.isTextual()&&SrppDecimal.isCanonical(qty.asText()));java.math.BigDecimal d=new java.math.BigDecimal(qty.asText());require(d.signum()>=0);if(!"ACTIONABLE_FOR_REPORT".equals(status))require(d.signum()==0);}
            for(String k:List.of("limitPrice","amount"))if(n.has(k)){if(!"ACTIONABLE_FOR_REPORT".equals(status))require(n.path(k).isNull());else require(n.path(k).isTextual()&&SrppDecimal.isCanonical(n.path(k).asText())&&new java.math.BigDecimal(n.path(k).asText()).signum()>0);}
        }n.forEach(SrppReportEnvelopeValidator::walkLegs);
    }
    private static void safeJson(JsonNode n){if(n.isFloatingPointNumber())throw new IllegalArgumentException();if(n.isIntegralNumber())require(n.canConvertToLong()&&n.longValue()>=-9007199254740991L&&n.longValue()<=9007199254740991L);if(n.isObject())n.fields().forEachRemaining(e->{require(!Set.of("password","accessToken","secretKey","internalToken","refreshToken").contains(e.getKey()));safeJson(e.getValue());});else if(n.isArray())n.forEach(SrppReportEnvelopeValidator::safeJson);}
    private static void safePositive(JsonNode n){require(n.isIntegralNumber()&&n.canConvertToLong()&&n.longValue()>0&&n.longValue()<=9007199254740991L);}
    private static String text(JsonNode n,String k){require(n.path(k).isTextual());return n.path(k).textValue();}
    private static void hash(JsonNode n,String k){require(text(n,k).matches("[a-f0-9]{64}"));}
    private static void uuid(JsonNode n,String k){require(text(n,k).matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"));UUID.fromString(n.path(k).asText());}
    private static Set<String> names(JsonNode n){HashSet<String> names=new HashSet<>();n.fieldNames().forEachRemaining(names::add);return names;}
    private static void keys(JsonNode n,Set<String> expected){require(n.isObject()&&names(n).equals(expected));}
    private static void require(boolean condition){if(!condition)throw new IllegalArgumentException("Invalid report envelope");}
}
