package com.steven.assets.service.srpp.report;

import com.steven.assets.service.srpp.OrdinaryEquitySellGate;
import com.steven.assets.service.srpp.us.UsSessionTimes;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.srpp.decision.*;
import com.steven.assets.srpp.*;
import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static com.steven.assets.service.srpp.decision.DecisionFacts.*;

/** Current-policy pure frozen-source modules. No Spring, clock, repository, HTTP, files or broker access. */
public final class SrppReportModuleCalculator {
    public static final String VERSION="SRPP_REPORT_CALCULATIONS_V1";
    public static final List<String> MODULE_IDS=List.of("ASSET_RECONCILIATION","ALLOCATION_GAP","FUNDING_CAPACITY","CASH_INCOME","PAYROLL_CASHFLOW","BOND_D130_D195","DIVIDEND_TOPUP","CORE_SELL_GUARD","STRATEGIC_BUY_GATES","GLOBAL_EQUITY_PACE","ROTATION_AND_REGIME_CAPACITY","SHORT_TERM_AND_US_TACTICAL");
    private static final JsonNodeFactory F=JsonNodeFactory.instance;
    private static final BigDecimal ZERO=BigDecimal.ZERO,ONE=BigDecimal.ONE,HUNDRED=new BigDecimal("100"),THOUSAND=new BigDecimal("1000");
    private static final MathContext MC=MathContext.DECIMAL128;
    private SrppReportModuleCalculator(){}
    /** Original formal target mapping, preserving exact authored decimal values as canonical strings. */
    public static ObjectNode formalTargets(JsonNode model){ObjectNode out=F.objectNode();model.path("detailed_target_allocation_2027").fields().forEachRemaining(e->{if(!e.getValue().isNumber())throw new IllegalArgumentException("FORMAL_TARGET_NOT_NUMERIC");BigDecimal weight=e.getValue().decimalValue();if(weight.signum()<0||weight.compareTo(ONE)>0)throw new IllegalArgumentException("FORMAL_TARGET_INVALID");out.put(e.getKey(),dec(weight));});if(out.isEmpty())throw new IllegalArgumentException("FORMAL_TARGET_MISSING");return out;}
    public static ObjectNode registryDocument(JsonNode model){ObjectNode out=F.objectNode();out.put("schema",SrppReserveAllocation.enabled(model)?SrppReserveAllocation.SCHEMA:SrppPolicyDocument.SCHEMA);if(SrppReserveAllocation.enabled(model)){out.put("targetSemantics",SrppReserveAllocation.SEMANTICS);out.set("reserveAllocation",SrppReserveAllocation.documentConfig(model));}ObjectNode targets=out.putObject("targets");formalTargets(model).fields().forEachRemaining(e->{String code=e.getKey();String key=code.equals("TWD_term_deposits")?"CASH:TWD:TERM":code.equals("demand_deposits_and_cash")?"CASH:TWD:DEMAND":"STOCK:"+market(code)+":"+code;targets.set(key,e.getValue());});SrppPolicyDocument.parse(SrppJcs.canonicalize(out));return out;}
    public static String targetAllocationSha256(JsonNode model){return SrppJcs.hash(formalTargets(model));}
    public static ArrayNode calculateShared(DecisionInputCapturePort.Frozen frozen,Policy policy,JsonNode model,SupportedPolicy registered,JsonNode extra){
        ArrayNode out=calculateSharedBeforeCapacity(frozen,policy,model,registered,extra);sharedFunds(out,selfManagedCapacity(frozen,policy,model,out));namedCashRotationFinalGates(out,model,frozen.facts().date());return out;
    }
    /** Task 626.11: the same eleven shared modules before the fixed-order shared-funds pass and the named-cash final gates. */
    public static ArrayNode calculateSharedBeforeCapacity(DecisionInputCapturePort.Frozen frozen,Policy policy,JsonNode model,SupportedPolicy registered,JsonNode extra){
        if(!policy.bundleHash().equals(registered.bundleHash()))throw new IllegalArgumentException("POLICY_IDENTITY_MISMATCH");
        JsonNode assets=frozen.input().path("sources").path("assets");ArrayNode out=F.arrayNode();
        out.add(assets(frozen,assets,policy));out.add(allocation(frozen,assets,policy,model,extra));out.add(funding(frozen,assets,policy,extra,SrppD239.enabled(model)));out.add(SrppReportIncomePayrollCalculator.calculateIncome(frozen,policy,model,extra));out.add(SrppReportIncomePayrollCalculator.calculatePayroll(frozen,model,extra));
        JsonNode projected=SrppReportMediumDipCalculator.projectedModel(frozen,model);out.add(bond(frozen,policy,model,extra));out.add(topup(frozen,policy,model,extra));out.add(strategic(frozen,policy,model,extra,out.get(2),out));out.add(pace(frozen,policy,model,extra));out.add(regime(frozen,policy,projected,extra));out.add(SrppReportShortUsCalculator.calculate(frozen,projected,extra));appendZeroTargetExits(frozen,policy,model,out);return out;
    }
    /** All ordinary SELL modules must exist before assigning the single D236 portfolio budget. */
    static void appendZeroTargetExits(DecisionInputCapturePort.Frozen frame,Policy policy,JsonNode model,ArrayNode modules){
        if(!SrppZeroTargetHighZoneExitCalculator.current(model))return;
        ObjectNode target=null;ArrayNode other=F.arrayNode();
        for(JsonNode module:modules){if("STRATEGIC_BUY_GATES".equals(module.path("moduleId").asText()))target=(ObjectNode)module;for(JsonNode leg:module.path("data").path("legs"))other.add(leg);}
        if(target==null)throw new IllegalArgumentException("D236_STRATEGIC_MODULE_MISSING");
        ObjectNode exits=SrppZeroTargetHighZoneExitCalculator.calculate(SrppZeroTargetExitContext.taiwan(frame,model,policy.bundleHash()),other);
        ArrayNode legs=(ArrayNode)target.path("data").path("legs");SortedSet<String> refs=new TreeSet<>(),missing=new TreeSet<>();for(JsonNode ref:target.path("inputRefs"))refs.add(ref.asText());for(JsonNode reason:target.path("missing"))missing.add(reason.asText());
        for(JsonNode leg:exits.path("legs")){legs.add(leg);for(JsonNode receipt:leg.path("receipts"))for(JsonNode ref:receipt.path("inputRefs"))refs.add(ref.asText());}
        for(JsonNode reason:exits.path("missing"))missing.add(reason.asText());ArrayNode refOut=target.putArray("inputRefs"),missingOut=target.putArray("missing"),reasonOut=target.putArray("reasonCodes");refs.forEach(refOut::add);missing.forEach(missingOut::add);missing.forEach(reasonOut::add);if(!missing.isEmpty())target.put("status","PARTIAL");
    }
    /**
     * Task 626.9 isolated re-run of one original calculator over a refresh frame (only quote/book/nav replaced).
     * BOND_D130_D195 is the full bond module; GLOBAL_EQUITY_PACE returns only the 009826 D-143 build leg. Pure, no IO.
     */
    public static ObjectNode recalculateModuleForRefresh(String moduleId,DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,JsonNode extra){
        switch(moduleId){
            case "BOND_D130_D195":return bond(f,p,model,extra);
            case "GLOBAL_EQUITY_PACE":{ObjectNode module=pace(f,p,model,extra);ArrayNode kept=F.arrayNode();for(JsonNode leg:module.path("data").path("legs"))if("009826".equals(leg.path("symbol").asText())&&SATELLITE_009826_STRATEGY.equals(leg.path("strategy").asText()))kept.add(leg);((ObjectNode)module.path("data")).set("legs",kept);return module;}
            default:throw new IllegalArgumentException("REFRESH_MODULE_UNSUPPORTED");
        }
    }
    public static ArrayNode compose(ArrayNode shared,ObjectNode core){Map<String,JsonNode>byId=new HashMap<>();shared.forEach(n->{if(byId.put(n.path("moduleId").asText(),n)!=null)throw new IllegalArgumentException("DUPLICATE_MODULE");});byId.put("CORE_SELL_GUARD",core);if(byId.size()!=12)throw new IllegalArgumentException("MODULE_COVERAGE_INVALID");ArrayNode out=F.arrayNode();for(String id:MODULE_IDS){JsonNode n=byId.get(id);if(n==null||!id.equals(n.path("moduleId").asText()))throw new IllegalArgumentException("MODULE_IDENTITY_INVALID");out.add(n.deepCopy());}return out;}
    public static JsonNode normalize(JsonNode n){if(n==null||n.isNull())return NullNode.instance;if(n.isFloatingPointNumber()||n.isBigDecimal())return TextNode.valueOf(dec(n.decimalValue()));if(n.isObject()){ObjectNode out=F.objectNode();n.fields().forEachRemaining(e->out.set(e.getKey(),normalize(e.getValue())));return out;}if(n.isArray()){ArrayNode out=F.arrayNode();n.forEach(v->out.add(normalize(v)));return out;}return n.deepCopy();}
    private static ObjectNode assets(DecisionInputCapturePort.Frozen frame,JsonNode a,Policy policy){M m=new M("ASSET_RECONCILIATION","STATIC_AND_CAPTURED_LIVE_RECONCILIATION",List.of("assets"));JsonNode s=a.path("snapshot"),l=a.path("liveAssets");if(!s.path("id").equals(l.path("snapshotId"))||!s.path("snapshotDate").asText().equals(l.path("snapshotDate").asText()))throw new IllegalArgumentException("ASSET_IDENTITY_MISMATCH");
        BigDecimal dep=sum(s.path("deposits"),"amount"),fund=sum(s.path("funds"),"currentValue"),stock=sum(s.path("stocks"),"currentValue"),live=sum(l.path("stocks"),"liveValue");
        for(Object[] check:List.of(new Object[]{"snapshotDeposit",dep,s.path("totalDeposit")},new Object[]{"liveDeposit",dep,l.path("totalDeposit")},new Object[]{"snapshotFund",fund,s.path("totalFundValue")},new Object[]{"liveFund",fund,l.path("totalFundValue")},new Object[]{"snapshotStock",stock,s.path("totalStockValue")},new Object[]{"liveStock",live,l.path("liveStockValue")},new Object[]{"snapshotTotal",dep.add(fund).add(stock),s.path("totalAssets")},new Object[]{"liveTotal",dep.add(fund).add(live),l.path("liveTotalAssets")})){BigDecimal expected=(BigDecimal)check[1],reported=num((JsonNode)check[2]);if(reported==null||reported.subtract(expected).abs().compareTo(new BigDecimal("0.01"))>0)throw new IllegalArgumentException("ASSET_RECONCILIATION_FAILED");m.fact((String)check[0],null,expected,"TWD");}
        Set<String>holdingIds=new HashSet<>();Map<String,JsonNode>liveById=new HashMap<>();for(JsonNode h:l.path("stocks")){String id=h.path("holdingId").asText();if(liveById.put(id,h)!=null)throw new IllegalArgumentException("DUPLICATE_HOLDING");}
        for(JsonNode h:s.path("stocks")){String id=h.path("id").asText();JsonNode v=liveById.get(id);if(!holdingIds.add(id)||v==null||!h.path("stockCode").equals(v.path("stockCode"))||!h.path("market").equals(v.path("market"))||!equal(num(h.get("shares")),num(v.get("shares"))))throw new IllegalArgumentException("ASSET_HOLDING_IDENTITY_MISMATCH");m.fact("holdingShares",id,num(h.get("shares")),"SHARES");m.fact("holdingStaticValue",id,num(h.get("currentValue")),"TWD");m.fact("holdingLiveValue",id,num(v.get("liveValue")),"TWD");}if(holdingIds.size()!=liveById.size())throw new IllegalArgumentException("ASSET_HOLDING_IDENTITY_MISMATCH");
        for(JsonNode d:s.path("deposits")){String id=d.path("id").asText();m.fact("depositAmount",id,num(d.get("amount")),"TWD");m.fact("depositOriginalAmount",id,original(d),d.path("currency").asText().replace("TRANSIT_",""));m.fact("depositInterest",id,transit(d)?ZERO:num(d.get("estimatedAnnualInterest")),"TWD");}Map<String,BigDecimal> bankBalance=new TreeMap<>(),bankTwd=new TreeMap<>(),bankPay=new TreeMap<>(),bankReceive=new TreeMap<>();Map<String,String> bankCurrency=new TreeMap<>();Set<String>unknownBanks=new HashSet<>();for(JsonNode d:s.path("deposits")){String currency=d.path("currency").asText().replace("TRANSIT_",""),key=d.path("bankId").asText()+":"+currency;bankCurrency.put(key,currency);BigDecimal amount=original(d);if(amount==null){m.missing("BANK_CURRENCY_ORIGINAL_AMOUNT:"+key);unknownBanks.add(key);continue;}if(transit(d)){if(amount.signum()<0)bankPay.merge(key,amount.abs(),BigDecimal::add);else bankReceive.merge(key,amount,BigDecimal::add);}else{bankBalance.merge(key,amount,BigDecimal::add);bankTwd.merge(key,required(d.get("amount")),BigDecimal::add);}}for(var e:bankCurrency.entrySet()){String key=e.getKey(),currency=e.getValue();m.fact("bankCurrencyBalanceOriginal",key,unknownBanks.contains(key)?null:bankBalance.getOrDefault(key,ZERO),currency);m.fact("bankCurrencyBalanceTwd",key,bankTwd.getOrDefault(key,ZERO),"TWD");m.fact("bankCurrencyPayableOriginal",key,unknownBanks.contains(key)?null:bankPay.getOrDefault(key,ZERO),currency);m.fact("bankCurrencyReceivableOriginal",key,unknownBanks.contains(key)?null:bankReceive.getOrDefault(key,ZERO),currency);}for(JsonNode f:s.path("funds")){m.fact("fundValue",f.path("id").asText(),num(f.get("currentValue")),"TWD");m.fact("fundIncome",f.path("id").asText(),num(f.get("estimatedDividend")),"TWD");}valuationBasis(m,frame,a,policy);m.receipt("L0_ABSOLUTE_RECONCILIATION","PASS","EIGHT_TOTALS_AND_EXACT_HOLDING_IDENTITY",List.of("assets"));return m.done();}
    /** A dated end-of-session snapshot can value an existing holding, never a trade quote. */
    static boolean holdingValuationQuote(JsonNode row, JsonNode assets, Instant at) {
        String status = row.path("quoteStatus").asText();
        if (!"CLOSE_FALLBACK".equals(status)) return "LIVE".equals(status) || "VERIFIED_CLOSE".equals(status);
        JsonNode market = assets.path("marketStatus");
        String target = row.path("targetTradingDate").asText();
        if (!"美股".equals(row.path("market").asText()) || row.path("stockCode").asText("").isBlank()
                || !"NASDAQ_REDIS_CLOSE".equals(row.path("source").asText())
                || !BooleanNode.TRUE.equals(row.path("closed"))
                || !BooleanNode.FALSE.equals(market.path("usMarketOpen"))
                || !BooleanNode.FALSE.equals(assets.path("liveAssets").path("usMarketOpen"))
                || !target.equals(row.path("tradingDate").asText())
                || !target.equals(market.path("usTradingDate").asText())) return false;
        try {
            LocalDate day = LocalDate.parse(target);
            return !at.isBefore(day.atTime(18, 0).atZone(UsSessionTimes.NY).toInstant())
                    && UsSessionTimes.scheduledClose(day).equals(Instant.parse(row.path("updatedAt").asText()));
        } catch (DateTimeException invalid) {
            return false;
        }
    }

    private static void valuationBasis(M m,DecisionInputCapturePort.Frozen f,JsonNode assets,Policy policy){boolean complete=assets.path("targetPriceComplete").asBoolean();if(!complete)m.missing("CURRENT_TARGET_SESSION_PRICE_COVERAGE_UNAVAILABLE");for(JsonNode row:assets.path("liveAssets").path("stocks")){String id=row.path("market").asText()+":"+row.path("stockCode").asText()+":"+row.path("holdingId").asText();try{if(!"TARGET_SESSION_PRICE".equals(row.path("valuationSource").asText())||row.path("targetTradingDate").asText().isBlank()||!row.path("targetTradingDate").asText().equals(row.path("tradingDate").asText())||!positive(num(row.get("currentPrice")))||row.path("source").asText().isBlank()||!holdingValuationQuote(row,assets,f.facts().capturedAt())||instant(row.path("updatedAt")).isAfter(f.facts().capturedAt()))throw new Gap("EXACT_HOLDING_TARGET_SESSION_VALUATION_UNAVAILABLE");if("台股".equals(row.path("market").asText())&&!f.facts().date().toString().equals(row.path("targetTradingDate").asText()))throw new Gap("HOLDING_TARGET_SESSION_DATE_MISMATCH");if(LocalDate.parse(row.path("targetTradingDate").asText()).isAfter(f.facts().date()))throw new Gap("HOLDING_VALUATION_FROM_FUTURE");if("LIVE".equals(row.path("quoteStatus").asText())&&Duration.between(instant(row.path("updatedAt")),f.facts().capturedAt()).compareTo(Duration.ofMinutes(policy.acquisitionMinutes()))>0)throw new Gap("HOLDING_LIVE_VALUATION_STALE");}catch(IllegalArgumentException absent){complete=false;m.missing(absent.getMessage()+":"+id);}}m.receipt("CURRENT_VALUATION_BASIS",complete?"PASS":"UNAVAILABLE",complete?"EXACT_ALL_HOLDING_TARGET_SESSION_PRICE_PROVENANCE":"FROZEN_VALUES_RECONCILED_CURRENT_LIVE_PRICE_BASIS_INCOMPLETE",List.of("assets"));}
    private static ObjectNode allocation(DecisionInputCapturePort.Frozen f,JsonNode a,Policy p,JsonNode model,JsonNode extra){M m=new M("ALLOCATION_GAP","FORMAL_TARGET_AND_LIVE_VALUE",List.of("assets","policy","classifications","subaccounts"));BigDecimal total=f.facts().totalAssets();Map<String,BigDecimal>values=new TreeMap<>();for(JsonNode h:a.path("liveAssets").path("stocks"))values.merge(h.path("market").asText()+":"+h.path("stockCode").asText(),required(h.get("liveValue")),BigDecimal::add);BigDecimal term=ZERO,demand=ZERO;for(JsonNode d:a.path("snapshot").path("deposits"))if("TWD".equals(d.path("currency").asText())){if(term(d))term=term.add(required(d.get("amount")));else demand=demand.add(required(d.get("amount")));}values.put("TWD_term_deposits",term);values.put("demand_deposits_and_cash",demand);for(JsonNode h:a.path("liveAssets").path("stocks")){String code=h.path("stockCode").asText(),actualMarket=h.path("market").asText();if(!model.path("detailed_target_allocation_2027").has(code)||!market(code).equals(actualMarket))m.missing("UNMAPPED_FORMAL_TARGET:"+actualMarket+":"+code);}
        SrppReserveAllocation.Projection projection=SrppReserveAllocation.enabled(model)?SrppReportMediumDipCalculator.targets(f,model).projection():null;
        Map<String,BigDecimal> targets=new TreeMap<>();if(projection==null)formalTargets(model).fields().forEachRemaining(e->targets.put(e.getKey(),required(e.getValue())));else targets.putAll(projection.weights());
        if(projection!=null){m.fact("protectedReserveTarget",null,projection.reserve(),"TWD");m.fact("referenceCashDelta",null,projection.delta(),"TWD");m.fact("equityTarget",null,projection.equityTarget(),"RATIO");if(!"TARGETS_READY".equals(projection.status()))m.missing("D222_MARKET_ALLOCATION_REQUIRED");}
        for(var e:targets.entrySet()){String code=e.getKey();BigDecimal target=e.getValue(),current=values.getOrDefault(code.equals("TWD_term_deposits")||code.equals("demand_deposits_and_cash")?code:market(code)+":"+code,ZERO);
            if("00865B".equals(code)){if(!verified(f.facts().subaccounts())||f.facts().emergencyValue()==null)current=null;else current=current.subtract(f.facts().emergencyValue());}
            if(SrppReserveAllocation.EMERGENCY.equals(code))current=verified(f.facts().subaccounts())?f.facts().emergencyValue():null;
            if(current!=null&&current.signum()<0)throw new Gap("D222_EMERGENCY_SUBACCOUNT_DOES_NOT_RECONCILE");
            m.fact("targetWeight",code,target,"RATIO");m.fact("currentValue",code,current,"TWD");m.fact("currentWeight",code,current==null?null:div(current,total),"RATIO");BigDecimal targetValue=target==null?null:target.multiply(total);m.fact("targetValue",code,targetValue,"TWD");m.fact("gapValue",code,current==null||targetValue==null?null:targetValue.subtract(current),"TWD");m.fact("normalizedGap",code,current==null||targetValue==null||targetValue.signum()==0?null:div(targetValue.subtract(current),targetValue),"RATIO");}

        BigDecimal protectedCash=p.totalFloor().multiply(DailyDecisionCalculator.inflation(p,f.facts().date())),w=div(protectedCash,total);JsonNode dynamic=model.path("execution_policy").path("dynamic_allocation_policy_d141"),band=dynamic.path("bond_allocation_band_d143");m.fact("protectedCashWeight",null,w,"RATIO");m.fact("bondTarget",null,required(band.get("strategic_target")).min(ONE.subtract(w).subtract((projection==null?required(dynamic.get("normal_equity_target")):projection.equityTarget()))).max(ZERO),"RATIO");m.fact("bondFloor",null,required(band.get("normal_rebalance_floor")).min(ONE.subtract(w).subtract(required(dynamic.get("normal_equity_cap")))).max(ZERO),"RATIO");m.fact("bondCap",null,required(band.get("normal_rebalance_cap")).min(ONE.subtract(w).subtract(required(dynamic.get("normal_equity_floor")))).max(ZERO),"RATIO");BigDecimal target=p.emergencyTarget().multiply(DailyDecisionCalculator.inflation(p,f.facts().date()));m.fact("emergencyTarget","國泰:00865B",target,"TWD");m.fact("emergencyGap","國泰:00865B",f.facts().emergencyValue()==null?null:target.subtract(f.facts().emergencyValue()).max(ZERO),"TWD");for(JsonNode h:a.path("liveAssets").path("stocks")){String key=h.path("stockCode").asText()+":"+h.path("market").asText();if(!f.input().path("sources").path("classifications").path("resolvedStockClasses").has(key))m.missing("CLASSIFICATION:"+key);}if(!a.path("snapshot").path("funds").isEmpty())m.missing("FORMAL_FUND_TARGET_MAPPING");valuationBasis(m,f,a,p);if(projection!=null)reserveSelectionFacts(m,f,p,model,extra,projection);m.receipt("FORMAL_TARGETS",projection!=null&&!"TARGETS_READY".equals(projection.status())?"UNAVAILABLE":"PASS",projection==null?"AUTHORED_CURRENT_POLICY_EXACT_TARGET_DECIMALS":projection.status().equals("TARGETS_READY")?"D222_SOURCE_VERIFIED_MARKET_TARGETS_TRANSACTION_GATES_SEPARATE":"D222_REAL_RESERVES_DYNAMIC_TARGETS_BASELINE_NOT_EXECUTABLE",projection!=null&&projection.status().equals("TARGETS_READY")?SrppReportMediumDipCalculator.TARGET_REFS:List.of("policy","assets"));return m.done();}
    /** Range facts are computable from frozen market originals; gate receipts remain separately required. */
    private static void reserveSelectionFacts(M m,DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,JsonNode extra,SrppReserveAllocation.Projection projection){
        var selected=SrppReportMediumDipCalculator.targets(f,model);m.refs.addAll(SrppReportMediumDipCalculator.TARGET_REFS);
        for(String code:List.of("VOO","0050","00881")){BigDecimal[] range=selected.ranges().get(code);m.fact("reserveSelectionLow52",code,range==null?null:range[0],code.equals("VOO")?"USD":"TWD");m.fact("reserveSelectionHigh52",code,range==null?null:range[1],code.equals("VOO")?"USD":"TWD");m.fact("reserveSelectionPosition52",code,range==null?null:range[2],"RATIO");}
        if(selected.selected()!=null)m.fact("marketAdjustmentReviewAmount",selected.selected(),selected.adjustment(),"TWD");
        m.fact("marketAdjustmentUnallocated",null,selected.ready()?ZERO:selected.projection().delta().abs(),"TWD");
        if(!selected.ready())m.missing(selected.reason());
        m.receipt("D222_MARKET_SELECTOR",selected.ready()?"PASS":"UNAVAILABLE",selected.reason(),SrppReportMediumDipCalculator.TARGET_REFS);
        m.missing("D222_LIVING_SUBLEDGER_UNAVAILABLE");m.receipt("D222_LIVING_RESERVE_REBALANCE","UNAVAILABLE","D222_LIVING_SUBLEDGER_UNAVAILABLE",List.of("assets","policy"));
    }
    private static ObjectNode funding(DecisionInputCapturePort.Frozen f,JsonNode a,Policy p,JsonNode extra,boolean d239){
        // D-239: unfilled broker orders are never queried or deducted; capacity uses formal report reservations only.
        List<String> poolRefs=d239?List.of("assets","report-reservations","policy"):List.of("assets","report-reservations","topup-state","policy");
        M m=new M("FUNDING_CAPACITY","CURRENCY_POOL_ALL_STRATEGY_RESERVATIONS_PENDING_AND_PROTECTED_CAPACITY",poolRefs);Map<String,BigDecimal>settled=new TreeMap<>(),pay=new TreeMap<>(),recv=new TreeMap<>(),reserved=new TreeMap<>(),fees=new TreeMap<>();Set<String>unknownCurrencies=new HashSet<>();for(JsonNode d:a.path("snapshot").path("deposits")){String c=d.path("currency").asText().replace("TRANSIT_","");BigDecimal v=original(d);if(v==null){unknownCurrencies.add(c);m.missing("DEPOSIT_ORIGINAL_AMOUNT:"+d.path("id").asText());continue;}if(transit(d)){if(v.signum()<0)pay.merge(c,v.abs(),BigDecimal::add);else recv.merge(c,v,BigDecimal::add);}else settled.merge(c,v,BigDecimal::add);}JsonNode source=f.input().path("sources").path("report-reservations"),pending=extra.has("topup-state")?extra.path("topup-state"):f.input().path("sources").path("topup-state");boolean valid=ownerSource(source,f,p.bundleHash())&&"COMPLETE".equals(source.path("coverage").asText())&&source.path("rows").isArray();Set<String>reservationIds=new HashSet<>(),linkedOrders=new HashSet<>();
        if(valid)try{for(JsonNode row:source.path("rows")){if(!"BUY".equals(row.path("action").asText())||!"ACTIVE".equals(row.path("status").asText()))continue;String id=row.path("reservationId").asText(),currency=row.path("currency").asText();if(id.isBlank()||!reservationIds.add(id)||!Set.of("TWD","USD").contains(currency))throw new Gap("EXACT_RESERVATION_ID_OR_CURRENCY_UNVERIFIED");BigDecimal amount=required(row.get("amount")),fee=required(row.get("fees"));if(amount.signum()<0||fee.signum()<0)throw new Gap("RESERVATION_AMOUNT_UNVERIFIED");reserved.merge(currency,amount.add(fee),BigDecimal::add);fees.merge(currency,fee,BigDecimal::add);if(row.hasNonNull("linkedOrderId"))linkedOrders.add(row.path("linkedOrderId").asText());}}catch(IllegalArgumentException bad){valid=false;m.missing(bad.getMessage());}
        boolean allPending=d239||ownerSource(pending,f,p.bundleHash())&&pending.path("pending").path("verified").asBoolean()&&"COMPLETE".equals(pending.path("pending").path("coverage").asText())&&pending.path("pending").path("orders").isArray();if(allPending&&!d239)try{Set<String>ids=new HashSet<>();for(JsonNode row:pending.path("pending").path("orders")){String id=row.path("orderId").asText();if(id.isBlank()||!ids.add(id))throw new Gap("EXACT_PENDING_ORDER_IDS_UNVERIFIED");if(!"BUY".equals(row.path("side").asText())||linkedOrders.contains(id))continue;String currency=row.path("currency").asText("台股".equals(row.path("market").asText())?"TWD":"USD");if(!Set.of("TWD","USD").contains(currency))throw new Gap("PENDING_CURRENCY_UNVERIFIED");BigDecimal amount=required(row.get("remainingShares")).multiply(required(row.get("limitPrice"))),fee=required(row.get("remainingFees"));if(amount.signum()<0||fee.signum()<0)throw new Gap("PENDING_AMOUNT_UNVERIFIED");reserved.merge(currency,amount.add(fee),BigDecimal::add);fees.merge(currency,fee,BigDecimal::add);}}catch(IllegalArgumentException bad){allPending=false;m.missing(bad.getMessage());}
        if(!valid)m.missing("ALL_STRATEGY_REPORT_RESERVATIONS_UNAVAILABLE");if(!allPending)m.missing("OFFICIAL_ALL_CURRENCY_PENDING_ORDERS_UNAVAILABLE");BigDecimal factor=DailyDecisionCalculator.inflation(p,f.facts().date());Set<String>currencies=new TreeSet<>(settled.keySet());currencies.addAll(pay.keySet());currencies.addAll(recv.keySet());currencies.addAll(reserved.keySet());for(String c:currencies){m.fact("settledBalance",c,unknownCurrencies.contains(c)?null:settled.getOrDefault(c,ZERO),c);m.fact("payable",c,unknownCurrencies.contains(c)?null:pay.getOrDefault(c,ZERO),c);m.fact("excludedReceivable",c,unknownCurrencies.contains(c)?null:recv.getOrDefault(c,ZERO),c);m.fact("reservedFunds",c,valid&&allPending?reserved.getOrDefault(c,ZERO):null,c);m.fact("reservedFees",c,valid&&allPending?fees.getOrDefault(c,ZERO):null,c);BigDecimal floor="TWD".equals(c)?p.totalFloor().multiply(factor):ZERO,room=settled.getOrDefault(c,ZERO).subtract(pay.getOrDefault(c,ZERO)).subtract(reserved.getOrDefault(c,ZERO)).subtract(floor).max(ZERO);if("TWD".equals(c)&&f.facts().termDeposits().compareTo(p.termFloor().multiply(factor))<0)room=ZERO;m.fact("deployableCapacity",c,valid&&allPending&&!unknownCurrencies.contains(c)?room:null,c);}m.fact("inflationFactor",null,factor,"RATIO");m.fact("termBalance",null,f.facts().termDeposits(),"TWD");m.fact("termFloor",null,p.termFloor().multiply(factor),"TWD");m.fact("totalFloor",null,p.totalFloor().multiply(factor),"TWD");m.receipt("CURRENCY_POOL",valid&&allPending?"PASS":"UNAVAILABLE",d239?(valid?"D239_ALL_PRIOR_BUY_RESERVATIONS_NO_PENDING_ORDERS_EXCLUDE_RECEIVABLES":"D239_REPORT_RESERVATION_SOURCE_UNKNOWN"):valid&&allPending?"ALL_PRIOR_UNLINKED_BUY_RESERVATIONS_PLUS_EXACT_PENDING_IDS_NO_DOUBLE_COUNT_EXCLUDE_RECEIVABLES":"RESERVATION_OR_OFFICIAL_PENDING_SOURCE_UNKNOWN",poolRefs);
        // D-152 pooled post-buy headroom: assets + policy only, never reduced by reservations or pending orders.
        for(String c:List.of("TWD","USD")){SrppPooledFunding.Result r=SrppPooledFunding.evaluate(a,f.facts().date(),c,p.termFloor(),p.totalFloor(),factor);m.fact("pooledPostBuyHeadroom",c,r.headroom(),c,r.reason());m.receipt("D152_POOLED:"+c,r.status(),r.reason(),List.of("assets","policy"));ArrayNode values=(ArrayNode)m.receipts.get(m.receipts.size()-1).path("values");String[] names={"pooledSettledBalance","pooledKnownPayables","pooledTermBalance","termFloor","totalFloor","pooledPostBuyHeadroom"};BigDecimal[] amounts={r.settled(),r.knownPayables(),r.term(),r.termFloor(),r.totalFloor(),r.headroom()};for(int i=0;i<names.length;i++)values.add(fact(names[i],c,amounts[i],c,r.reason()));}
        return m.done();}
    /** Original pre_retirement_cashflow row arithmetic; dated schedule and insurance basis remain distinct. */
    public static ObjectNode payrollAmounts(JsonNode row){BigDecimal gross=required(row.get("gross_pay")),tax=required(row.get("income_tax_withholding")),pension=required(row.get("voluntary_labor_pension"));BigDecimal deductions=required(row.get("labor_and_employment_insurance")).add(required(row.get("health_insurance"))).add(pension).add(tax).add(required(row.get("supplemental_nhi_high_bonus")));BigDecimal net=gross.subtract(deductions),investable=net.subtract(required(row.get("planned_living_and_capex_cost"))).add(required(row.get("tax_included_in_living_budget")));ObjectNode out=F.objectNode();out.put("grossSalary",dec(gross));out.put("withholding",dec(tax));out.put("voluntaryPension",dec(pension));out.put("takeHome",dec(net));out.put("investableContribution",dec(investable));return out;}

    private static ObjectNode bond(DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,JsonNode extra){M m=new M("BOND_D130_D195","TASK488_FULL_FOUR_LEG_CALCULATOR",List.of("assets","policy","ledger","reservations","subaccounts","report-reservations"));Result r=DailyDecisionCalculator.calculate(p,reportBondInput(f,p),d238(model),SrppD239.enabled(model));r.ranking().forEach(m.ranking::add);for(Candidate c:r.candidates()){ObjectNode leg=leg(c.symbol(),"台股",c.strategy(),c.status(),c.action(),c.lots());leg.put("broker",c.strategy().equals("EMERGENCY_CATHAY")?"國泰證券":"富邦證券");leg.put("subaccount",c.strategy());amount(leg,"limitPrice",c.limitPrice());amount(leg,"amount",c.amountTwd());amount(leg,"fees",c.amountTwd()==null?null:DailyDecisionCalculator.fee(p,c.amountTwd()));c.blockingReasons().forEach(((ArrayNode)leg.path("blockingReasons"))::add);for(Receipt receipt:c.receipts()){ObjectNode n=receipt(receipt.ruleId(),receipt.status().equals("NOT_APPLICABLE")?"NOT_EVALUATED":receipt.status(),receipt.reason(),receipt.inputRefs());if(receipt.values().containsKey("scope"))n.put("scope",receipt.values().get("scope"));receipt.values().forEach((k,v)->{BigDecimal numeric=num(TextNode.valueOf(v));if(numeric!=null)((ArrayNode)n.path("values")).add(fact(k,null,numeric,k.equals("lots")?"LOTS":k.equals("drawdownPercent")?"PERCENT":k.equals("referenceHigh")?"TWD":"RATIO"));});((ArrayNode)leg.path("receipts")).add(n);if("UNAVAILABLE".equals(receipt.status())&&!Set.of("TRADABILITY","BEAR_WINDOW").contains(receipt.ruleId()))m.missing(receipt.reason());}Symbol own=f.facts().symbols().get(c.symbol());SrppReportD215FxPreference.gate(m,leg,f,model,extra,own==null||own.quote()==null?null:own.quote().price());m.legs.add(leg);}return m.done();}
    private static Input reportBondInput(DecisionInputCapturePort.Frozen f,Policy p){Input old=f.facts();Budget b=old.budget();JsonNode source=f.input().path("sources").path("report-reservations");boolean valid=ownerSource(source,f,p.bundleHash())&&"COMPLETE".equals(source.path("coverage").asText())&&source.path("rows").isArray();BigDecimal funds=ZERO,fees=ZERO,bonds=ZERO,emergency=ZERO;Map<String,BigDecimal>strategic=new TreeMap<>();Set<String>ids=new HashSet<>();if(valid)try{for(JsonNode row:source.path("rows")){if(!"ACTIVE".equals(row.path("status").asText())||!"BUY".equals(row.path("action").asText()))continue;String id=row.path("reservationId").asText(),currency=row.path("currency").asText();if(id.isBlank()||!ids.add(id))throw new Gap("EXACT_RESERVATION_ID_UNVERIFIED");BigDecimal principal=required(row.get("amount")),fee=required(row.get("fees")),factor="TWD".equals(currency)?ONE:"USD".equals(currency)?required(old.fx()):null;if(principal.signum()<0||fee.signum()<0||factor==null||factor.signum()<=0)throw new Gap("RESERVATION_AMOUNT_OR_FX_UNVERIFIED");fees=fees.add(fee.multiply(factor));if("TWD".equals(currency))funds=funds.add(principal).add(fee);String strategy=row.path("strategy").asText(),code=row.path("symbol").asText();if("BOND".equals(reservationClass(row,f)))bonds=bonds.add(principal.multiply(factor));if("STRATEGIC_FUBON".equals(strategy)&&p.symbols().contains(code)&&"台股".equals(row.path("market").asText()))strategic.merge(code,principal,BigDecimal::add);if("EMERGENCY_CATHAY".equals(strategy)&&"00865B".equals(code)&&"台股".equals(row.path("market").asText()))emergency=emergency.add(principal);}}catch(IllegalArgumentException bad){valid=false;}Budget report=new Budget(b.strategyToday(),b.strategyWeek(),b.emergencyToday(),b.verified()&&valid,funds,strategic,emergency,bonds,fees);return new Input(old.date(),old.slot(),old.capturedAt(),old.sessions(),old.totalAssets(),old.totalDeposits(),old.termDeposits(),old.bondValue(),old.fx(),old.fxEvidence(),old.bearWindow(),old.symbols(),report,old.subaccounts(),old.emergencyValue());}
    /** Current report candidates consume the same settled currency pool in the fixed module order. */
    static void sharedFunds(ArrayNode modules){sharedFunds(modules,null);}
    static void sharedFunds(ArrayNode modules,SelfManagedCapacity selfManaged){
        BigDecimal selfRoom=selfManaged==null?null:selfManaged.room();
        Map<String,BigDecimal> room=new TreeMap<>();Set<String> mediumSymbols=new HashSet<>();JsonNode funding=modules.get(2);
        for(JsonNode fact:funding.path("data").path("facts"))if("deployableCapacity".equals(fact.path("name").asText())&&"EXACT".equals(fact.path("quality").asText())&&!fact.path("value").isNull())room.put(fact.path("subject").asText(),required(fact.get("value")));
        for(JsonNode raw:modules){ObjectNode module=(ObjectNode)raw;for(JsonNode item:module.path("data").path("legs")){
            ObjectNode leg=(ObjectNode)item;if(!"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText())||!"BUY".equals(leg.path("action").asText()))continue;
            String currency=leg.path("currency").asText(),symbol=leg.path("market").asText()+":"+leg.path("symbol").asText();BigDecimal cost=required(leg.get("amount")).add(required(leg.get("fees")));
            // D-234 VT is Cathay TWD sub-brokerage: it consumes the TWD pool at the frozen spot conversion, never USD deposits.
            if(SATELLITE_VT_STRATEGY.equals(leg.path("strategy").asText())){currency="TWD";cost=null;for(JsonNode r:leg.path("receipts"))if("FX_CONVERSION".equals(r.path("ruleId").asText())){BigDecimal twd=null,fee=null;for(JsonNode v:r.path("values")){if("twdAmount".equals(v.path("name").asText()))twd=required(v.get("value"));if("twdFee".equals(v.path("name").asText()))fee=required(v.get("value"));}cost=required(twd).add(required(fee));}cost=required(cost);}
            boolean exempt=selfManaged!=null&&selfManagedLeg(module.path("moduleId").asText(),leg),noPending=selfManaged!=null&&selfManaged.d239();
            BigDecimal available=exempt?selfRoom:room.get(currency);
            boolean duplicate=mediumSymbols.contains(symbol),pass=!duplicate&&available!=null&&cost.compareTo(available)<=0;
            String reason=duplicate?"D215_CURRENT_REPORT_CROSS_PATH_DUPLICATE_BUY":pass?"FIXED_MODULE_ORDER_SAME_CAPTURE_PRIOR_AND_CURRENT_BUY_FUNDS_RESERVED":available==null?(noPending?D239_SHARED_SOURCE_UNAVAILABLE:"OFFICIAL_SHARED_PENDING_OR_RESERVATION_SOURCE_UNAVAILABLE"):"CURRENT_REPORT_SHARED_FUNDS_EXHAUSTED";
            if(exempt)reason=pass?"D238_POOLED_HEADROOM_LESS_REPORT_RESERVATIONS_AND_PRIOR_BUYS":available==null?selfManaged.reason():reason;
            List<String> sharedRefs=exempt||noPending?List.of("assets","report-reservations","policy"):List.of("assets","report-reservations","topup-state","policy");
            Set<String> refs=new TreeSet<>();module.path("inputRefs").forEach(v->refs.add(v.asText()));refs.addAll(sharedRefs);ArrayNode updatedRefs=module.putArray("inputRefs");refs.forEach(updatedRefs::add);
            ((ArrayNode)leg.path("receipts")).add(receipt("SHARED_CURRENCY_CAPACITY",pass?"PASS":available==null&&!duplicate?(exempt?selfManaged.status():"UNAVAILABLE"):"BLOCK",reason,sharedRefs));
            if(pass){if(room.containsKey(currency))room.put(currency,room.get(currency).subtract(cost));if("TWD".equals(currency)&&selfRoom!=null)selfRoom=selfRoom.subtract(cost);if(Set.of(SrppReportMediumDipCalculator.STRATEGY,SrppReportMediumDipCalculator.PLAN_STRATEGY).contains(leg.path("strategy").asText()))mediumSymbols.add(symbol);continue;}
            leg.put("status","BLOCKED");if(!leg.path("lots").isNull())leg.put("lots",0);if(!leg.path("units").isNull())leg.put("units","0");for(String key:List.of("limitPrice","amount","fees","netProfitSpace","rankingReason"))leg.putNull(key);((ArrayNode)leg.path("blockingReasons")).add(reason);
            if(available==null){((ArrayNode)module.path("missing")).add(reason);((ArrayNode)module.path("reasonCodes")).add(reason);module.put("status",module.path("data").path("facts").isEmpty()?"UNAVAILABLE":"PARTIAL");}
        }}
    }


    static boolean d238(JsonNode model){JsonNode c=model.path("execution_policy").path("self_managed_funding_d238");return c.path("enabled").isBoolean()&&c.path("enabled").booleanValue()&&c.path("d218_stage_budget_required").isBoolean()&&!c.path("d218_stage_budget_required").booleanValue();}
    static boolean selfManagedLeg(String module,JsonNode leg){return "DIVIDEND_TOPUP".equals(module)&&"DIVIDEND_TOPUP".equals(leg.path("strategy").asText())&&Set.of("0056","00713","00878","00919").contains(leg.path("symbol").asText())||"BOND_D130_D195".equals(module)&&"00865B".equals(leg.path("symbol").asText())&&Set.of("STRATEGIC_FUBON","EMERGENCY_CATHAY").contains(leg.path("strategy").asText());}
    static final String D239_SHARED_SOURCE_UNAVAILABLE="D239_SHARED_RESERVATION_OR_DEPOSIT_SOURCE_UNAVAILABLE";
    record SelfManagedCapacity(BigDecimal room,String status,String reason,boolean d239){SelfManagedCapacity(BigDecimal room,String status,String reason){this(room,status,reason,false);}SelfManagedCapacity withD239(boolean on){return new SelfManagedCapacity(room,status,reason,on);}}
    static SelfManagedCapacity selfManagedCapacity(DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,ArrayNode modules){
        SelfManagedCapacity c=d238SelfManagedCapacity(f,p,model,modules);return c==null?null:c.withD239(SrppD239.enabled(model));
    }
    private static SelfManagedCapacity d238SelfManagedCapacity(DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,ArrayNode modules){
        if(!d238(model))return null;
        try{
            for(String id:List.of("assets","policy","report-reservations"))if(!"VERIFIED".equals(f.sourceVector().path(id).path("validation").asText()))throw new Gap("D238_REPORT_RESERVATIONS_UNAVAILABLE");
            JsonNode r=f.input().path("sources").path("report-reservations");
            if(!ownerSource(r,f,p.bundleHash())||!"COMPLETE".equals(r.path("coverage").asText())||!"COMPLETE".equals(f.sourceVector().path("report-reservations").path("coverage").asText())||!r.path("rows").isArray())throw new Gap("D238_REPORT_RESERVATIONS_UNAVAILABLE");
            BigDecimal reserved=ZERO;Set<String> ids=new HashSet<>();
            for(JsonNode row:r.path("rows")){
                String id=row.path("reservationId").asText();BigDecimal amount=required(row.get("amount")),fees=required(row.get("fees"));
                if(id.isBlank()||!ids.add(id)||amount.signum()<0||fees.signum()<0)throw new Gap("D238_REPORT_RESERVATIONS_UNAVAILABLE");
                if("ACTIVE".equals(row.path("status").asText())&&"BUY".equals(row.path("action").asText())&&"TWD".equals(row.path("currency").asText()))reserved=reserved.add(amount).add(fees);
            }
            for(JsonNode receipt:modules.get(2).path("receipts"))if("D152_POOLED:TWD".equals(receipt.path("ruleId").asText())){
                if(!"PASS".equals(receipt.path("status").asText()))return new SelfManagedCapacity(null,receipt.path("status").asText(),receipt.path("reason").asText());
                for(JsonNode v:receipt.path("values"))if("pooledPostBuyHeadroom".equals(v.path("name").asText())&&"EXACT".equals(v.path("quality").asText()))return new SelfManagedCapacity(required(v.get("value")).subtract(reserved).max(ZERO),"PASS","D238_POOLED_HEADROOM_LESS_REPORT_RESERVATIONS_AND_PRIOR_BUYS");
            }
        }catch(IllegalArgumentException invalid){return new SelfManagedCapacity(null,"UNAVAILABLE","D238_REPORT_RESERVATIONS_UNAVAILABLE");}
        return new SelfManagedCapacity(null,"UNAVAILABLE","D238_POOLED_FUNDING_UNAVAILABLE");
    }

    /** Same decimal thresholds and cash-adjusted completed-window basis as execution_policy.daily_topup_tier. */
    public static ObjectNode topupTier(JsonNode body,LocalDate date,JsonNode policy){ObjectNode out=F.objectNode();BigDecimal price=num(body.path("quote").get("price")),premium=num(body.path("nav").get("premiumDiscountPct"));if(premium==null)premium=num(body.path("quote").get("premiumDiscountPct"));if(price==null||price.signum()<=0||premium==null)throw new Gap("PREMIUM_OR_PRICE_UNVERIFIED");BigDecimal high=adjustedWindow(body,date,policy.path("lookback_completed_sessions").asInt(),strings(policy.path("non_distributing_symbols")),"closePrice").stream().map(Row::value).max(BigDecimal::compareTo).orElseThrow(()->new Gap("COMPLETED_CLOSES_UNVERIFIED"));BigDecimal draw=div(price,high).subtract(ONE);int lots=0;String reason;
        if(premium.abs().compareTo(required(policy.get("premium_pause_abs_pct")))>0)reason="D124_ABS_PREMIUM_OVER_LIMIT";else if(premium.compareTo(required(policy.get("bonus_max_premium_discount_pct")))>0)reason="PREMIUM_ABOVE_BONUS_LIMIT";else if(draw.compareTo(required(policy.get("tier3_drawdown_from_adjusted_high")).negate())<=0){lots=3;reason="DRAWDOWN_TIER_3";}else if(draw.compareTo(required(policy.get("tier2_drawdown_from_adjusted_high")).negate())<=0){lots=2;reason="DRAWDOWN_TIER_2";}else reason="PRICE_NOT_SUITABLE";out.put("referenceHigh",dec(high));out.put("drawdownPct",dec(draw.multiply(HUNDRED).setScale(4,RoundingMode.HALF_EVEN)));out.put("tierLots",Math.min(lots,policy.path("max_lots_per_day").asInt()));out.put("reason",reason);return out;}
    private record TopupOption(String code,BigDecimal normalized,ObjectNode leg,JsonNode sizing){}
    private static ObjectNode topup(DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,JsonNode extra){
        boolean self=d238(model);
        M m=new M("DIVIDEND_TOPUP",model.path("execution_policy").has("high_dividend_stabilization_d218")?"D198_D218_FULL_QUOTA_TARGET_GROUP_FUNDING_DEPTH_AND_D189":"D198_FULL_QUOTA_TARGET_GROUP_FUNDING_DEPTH_AND_D189",List.of("assets","policy","ledger","report-reservations","topup-state","classifications"));JsonNode policy=model.path("execution_policy").path("daily_topup_tier_policy"),high=model.path("execution_policy").path("high_dividend_execution_policy"),cfg=high.path("daily_topup_d170"),state=extra.path("topup-state");List<String>codes=stringsOrdered(cfg.path("symbols"));List<TopupOption>options=new ArrayList<>();boolean sourceVerified=ownerSource(state,f,p.bundleHash());
        boolean aggregateEquityHardCapEnabled = SrppReportStateCalculator.aggregateEquityHardCapEnabled(
                model.path("execution_policy").path("dynamic_allocation_policy_d141"));
        if(self)m.refs.remove("topup-state");
        if(!sourceVerified&&!self)m.missing("OFFICIAL_TOPUP_PENDING_STOP_DCA_TRADABILITY_REGIME_STATE_UNAVAILABLE");int today=0,week=0;boolean ledgerVerified="VERIFIED".equals(f.sourceVector().path("ledger").path("validation").asText());for(JsonNode row:f.input().path("sources").path("ledger"))if(codes.contains(row.path("symbol").asText())&&"台股".equals(row.path("market").asText())&&"買".equals(row.path("direction").asText())){try{BigDecimal shares=required(row.get("shares"));if(shares.signum()<0)throw new Gap("NEGATIVE_FILL");int lots=shares.divide(THOUSAND,0,RoundingMode.CEILING).intValueExact();week+=lots;if(f.facts().date().toString().equals(row.path("date").asText()))today+=lots;}catch(IllegalArgumentException|ArithmeticException invalid){ledgerVerified=false;}}
        int reservedToday=0,reservedWeek=0;BigDecimal reservedFunds=ZERO,reservedFees=ZERO,reservedGroup=ZERO,reservedEquity=ZERO;Map<String,BigDecimal>reservedSymbols=new TreeMap<>();JsonNode reservations=f.input().path("sources").path("report-reservations");boolean reservationVerified=ownerSource(reservations,f,p.bundleHash())&&reservations.path("rows").isArray();if(reservationVerified){Set<String>ids=new HashSet<>();for(JsonNode row:reservations.path("rows")){if(!"ACTIVE".equals(row.path("status").asText())||!"BUY".equals(row.path("action").asText()))continue;try{String id=row.path("reservationId").asText();if(id.isBlank()||!ids.add(id))throw new Gap("EXACT_RESERVATION_ID_UNVERIFIED");BigDecimal principal=required(row.get("amount")),fees=required(row.get("fees"));if(principal.signum()<0||fees.signum()<0)throw new Gap("RESERVATION_AMOUNT_UNVERIFIED");String currency=row.path("currency").asText();BigDecimal factor="TWD".equals(currency)?ONE:"USD".equals(currency)?required(f.facts().fx()):null;if(factor==null||factor.signum()<=0)throw new Gap("RESERVATION_CURRENCY_UNVERIFIED");reservedFees=reservedFees.add(fees.multiply(factor));if("TWD".equals(currency))reservedFunds=reservedFunds.add(principal).add(fees);if("台股".equals(row.path("market").asText())&&codes.contains(row.path("symbol").asText())){String code=row.path("symbol").asText();reservedSymbols.merge(code,principal,BigDecimal::add);reservedGroup=reservedGroup.add(principal);int lots=row.path("lots").asInt(-1);if(lots<0)throw new Gap("RESERVATION_QUANTITY_UNVERIFIED");LocalDate rowDate=LocalDate.parse(row.path("tradingDate").asText());if(rowDate.isAfter(f.facts().date()))throw new Gap("RESERVATION_DATE_FROM_FUTURE");if(!rowDate.isBefore(f.facts().date().with(java.time.DayOfWeek.MONDAY)))reservedWeek+=lots;if(f.facts().date().equals(rowDate))reservedToday+=lots;}if(aggregateEquityHardCapEnabled&&reservationClass(row,f).equals("STOCK"))reservedEquity=reservedEquity.add(principal.multiply(factor));}catch(IllegalArgumentException invalid){reservationVerified=false;}}}
        if(!ledgerVerified)m.missing("DIVIDEND_FILL_LEDGER_UNVERIFIED");if(!reservationVerified)m.missing("ALL_STRATEGY_REPORT_RESERVATIONS_UNAVAILABLE");int pendingToday=0,pendingWeek=0;BigDecimal pendingFunds=ZERO,pendingFees=ZERO,pendingGroup=ZERO,pendingEquity=ZERO;Map<String,BigDecimal>pendingSymbols=new TreeMap<>();JsonNode pending=state.path("pending");boolean pendingVerified=sourceVerified&&pending.path("verified").asBoolean()&&"COMPLETE".equals(pending.path("coverage").asText())&&pending.path("orders").isArray();if(pendingVerified&&!self){Set<String>ids=new HashSet<>();for(JsonNode row:pending.path("orders")){try{if(!ids.add(row.path("orderId").asText())||row.path("orderId").asText().isBlank()||!"台股".equals(row.path("market").asText())||!"BUY".equals(row.path("side").asText()))throw new Gap("EXACT_PENDING_ORDER_IDENTITY_UNVERIFIED");String code=row.path("symbol").asText();BigDecimal remaining=required(row.get("remainingShares")),price=required(row.get("limitPrice")),fees=required(row.get("remainingFees"));if(remaining.signum()<0||price.signum()<=0||fees.signum()<0)throw new Gap("PENDING_ORDER_AMOUNT_UNVERIFIED");boolean alreadyReserved=false;for(JsonNode reservation:reservations.path("rows"))if("ACTIVE".equals(reservation.path("status").asText())&&row.path("orderId").asText().equals(reservation.path("linkedOrderId").asText()))alreadyReserved=true;if(alreadyReserved)continue;BigDecimal value=remaining.multiply(price);pendingFunds=pendingFunds.add(value).add(fees);pendingFees=pendingFees.add(fees);if(codes.contains(code)){pendingSymbols.merge(code,value,BigDecimal::add);pendingGroup=pendingGroup.add(value);int lots=remaining.divide(THOUSAND,0,RoundingMode.CEILING).intValueExact();pendingWeek+=lots;if(f.facts().date().toString().equals(row.path("tradingDate").asText()))pendingToday+=lots;}if(aggregateEquityHardCapEnabled&&reservationClass(row,f).equals("STOCK"))pendingEquity=pendingEquity.add(value);}catch(IllegalArgumentException|ArithmeticException invalid){pendingVerified=false;}}}
        if(self)pendingVerified=true;
        if(!pendingVerified)m.missing("OFFICIAL_PENDING_ORDERS_UNAVAILABLE");int remainingDay=Math.max(0,cfg.path("max_lots_per_day").asInt()-today-reservedToday-pendingToday),remainingWeek=Math.max(0,cfg.path("weekly_total_lot_cap").asInt()-week-reservedWeek-pendingWeek);m.fact("remainingDailyLots",null,ledgerVerified&&reservationVerified&&pendingVerified?BigDecimal.valueOf(remainingDay):null,"LOTS");m.fact("remainingWeeklyLots",null,ledgerVerified&&reservationVerified&&pendingVerified?BigDecimal.valueOf(remainingWeek):null,"LOTS");
        BigDecimal group=ZERO;for(String code:codes)group=group.add(holdingValue(f,code,"台股"));BigDecimal equity=ZERO;try{if(aggregateEquityHardCapEnabled)equity=classifiedValue(f,"STOCK");}catch(Gap unavailable){equity=null;m.missing(unavailable.getMessage());}BigDecimal settled=ZERO,payable=ZERO;for(JsonNode d:f.input().path("sources").path("assets").path("snapshot").path("deposits")){if("TWD".equals(d.path("currency").asText()))settled=settled.add(required(d.get("amount")));else if("TRANSIT_TWD".equals(d.path("currency").asText())&&required(d.get("amount")).signum()<0)payable=payable.add(required(d.get("amount")).abs());}
        for(String code:codes){String ref="market:台股:"+code;m.refs.add(ref);ObjectNode leg=leg(code,"台股","DIVIDEND_TOPUP","BLOCKED","NONE",0);BigDecimal target=required(model.path("detailed_target_allocation_2027").get(code)).multiply(f.facts().totalAssets()),current=holdingValue(f,code,"台股"),gap=target.subtract(current).max(ZERO),normalized=target.signum()>0?div(gap,target):ZERO;m.fact("targetGap",code,gap,"TWD");m.fact("normalizedGap",code,normalized,"RATIO");JsonNode d218=null;JsonNode stabilizationConfig=model.path("execution_policy").path("high_dividend_stabilization_d218");if(strings(stabilizationConfig.path("symbols")).contains(code))d218=stabilization(m,leg,extra.path(ref),state,sourceVerified,f,p,stabilizationConfig,code,self);try{JsonNode body=symbol(extra,"台股",code);String fresh=quoteFreshness(body,f,model,true);verifyExactRadar(body,f);ObjectNode tier=topupTier(body,f.facts().date(),policy);for(String name:List.of("referenceHigh","drawdownPct","tierLots"))m.fact(name,code,num(tier.get(name)),name.equals("tierLots")?"LOTS":name.equals("drawdownPct")?"PERCENT":"TWD");JsonNode gate=strategicGate(body,f.facts().date(),model.path("execution_policy").path("strategic_buy_high_gate_d188"));if(!gate.path("eligible").asBoolean())throw new Gap(gate.path("reason").asText());JsonNode stock=body.path("radar").path("stock");if(!Set.of("HOLD","BUY_CANDIDATE","ADD_CANDIDATE").contains(stock.path("action").asText())||!Set.of("HOLD","BUY_CANDIDATE","ADD_CANDIDATE").contains(stock.path("candidateAction").asText()))throw new Gap(d218!=null&&(stock.path("action").asText().equals("WAIT")||stock.path("candidateAction").asText().equals("WAIT"))?"RADAR_WAIT_CAUSE_NOT_VERIFIABLE":"RADAR_DIRECTION_BLOCK");if(d218!=null&&!"AVAILABLE".equals(d218.path("status").asText()))throw new Gap(d218.path("reason").asText());if(!self&&!sourceVerified||!ledgerVerified||!reservationVerified||!pendingVerified||equity==null)throw new Gap("TOPUP_CAPACITY_SOURCES_UNAVAILABLE");requireCurrentValuation(f,p);BigDecimal dca=ZERO;boolean bestOnly=false;
                if(self){
                    if(current.compareTo(target)>=0)throw new Gap("TOPUP_TARGET_REACHED");
                    JsonNode regime=extra.path("regime");
                    if(verifiedRegime(regime,f,p)){
                        String mode=regimeMode(regime);if("DEFENSIVE".equals(mode))throw new Gap("DEFENSIVE_MODE_BLOCK");if("BEAR".equals(mode))throw new Gap("BEAR_SEQUENCE_REPLACES_TOPUP");
                    }
                    JsonNode tradability=f.input().path("sources").path("tradability:"+code);
                    if("VERIFIED".equals(f.sourceVector().path("tradability:"+code).path("validation").asText())){
                        if(!"PASS".equals(tradability.path("status").asText()))throw new Gap("TOPUP_TRADABILITY_UNAVAILABLE_OR_BLOCK");
                    }else bestOnly=true;
                }else{JsonNode account=state.path("executionAccount");if(!account.path("verified").asBoolean()||account.path("ownerUserId").asLong(-1)!=f.input().path("ownerUserId").asLong(-2)||!"國泰證券".equals(account.path("broker").asText())||!"HIGH_DIVIDEND_TOPUP".equals(account.path("subaccount").asText()))throw new Gap("TOPUP_EXECUTION_ACCOUNT_UNAVAILABLE");if(!state.path("stopState").path("verified").asBoolean()||!state.path("stopState").path("symbols").path(code).isBoolean())throw new Gap("TOPUP_STOP_HISTORY_UNAVAILABLE");if(state.path("stopState").path("symbols").path(code).asBoolean())throw new Gap("INDIVIDUAL_TOPUP_STOPPED_RESTART_REQUIRES_ACCEPTED_DECISION");String mode=regimeMode(state);if(!Set.of("NORMAL","DEFENSIVE","BEAR").contains(mode))throw new Gap("EXACT_REGIME_UNAVAILABLE");if(!"NORMAL".equals(mode))throw new Gap(mode.equals("DEFENSIVE")?"DEFENSIVE_MODE_BLOCK":"BEAR_SEQUENCE_REPLACES_TOPUP");if(!state.path("tradability").path(code).path("verified").asBoolean()||!"PASS".equals(state.path("tradability").path(code).path("status").asText()))throw new Gap("TOPUP_TRADABILITY_UNAVAILABLE_OR_BLOCK");JsonNode scheduled=state.path("scheduledUnfilled");if(!scheduled.path("verified").asBoolean()||!scheduled.path("items").isArray())throw new Gap("SCHEDULED_UNFILLED_DCA_UNAVAILABLE");for(JsonNode row:scheduled.path("items"))if(code.equals(row.path("symbol").asText())){ObjectNode proof=scheduledDcaExemption(model,((ObjectNode)state.deepCopy()).put("coverage","COMPLETE").put("tradingDate",row.path("scheduledDate").asText()).set("items",F.arrayNode().add(row)),f.input().path("ownerUserId").asLong(),LocalDate.parse(row.path("scheduledDate").asText()),code);BigDecimal nominal=required(row.get("amountTwd"));if(!YearMonth.from(LocalDate.parse(row.path("scheduledDate").asText())).equals(YearMonth.from(f.facts().date())))throw new Gap("SCHEDULED_DCA_CURRENT_MONTH_UNVERIFIED");if(!proof.path("exempt").asBoolean()||nominal.signum()<0||nominal.compareTo(required(row.get("amount")))>0)throw new Gap("SCHEDULED_DCA_IDENTITY_UNVERIFIED");dca=dca.add(nominal);}}
                verifyTopupBook(body,f,p.acquisitionMinutes());ObjectNode input=F.objectNode();input.put("tierLots",tier.path("tierLots").asInt());input.put("remainingDailyLots",remainingDay);input.put("remainingWeeklyLots",remainingWeek);amount(input,"total",f.facts().totalAssets());amount(input,"current",current);amount(input,"group",group);amount(input,"equity",equity);input.set("targetWeight",model.path("detailed_target_allocation_2027").get(code));input.set("groupCap",high.path("aggregate_hard_cap"));input.set("equityCap",model.path("execution_policy").path("dynamic_allocation_policy_d141").path("normal_equity_cap"));amount(input,"settledTwd",settled);amount(input,"payableTwd",payable);amount(input,"reservedFunds",reservedFunds.add(pendingFunds));amount(input,"reservedFees",reservedFees.add(pendingFees));amount(input,"reservedSymbolValue",reservedSymbols.getOrDefault(code,ZERO).add(pendingSymbols.getOrDefault(code,ZERO)));amount(input,"reservedGroupValue",reservedGroup.add(pendingGroup));amount(input,"reservedEquityValue",reservedEquity.add(pendingEquity));amount(input,"unfilledDca",dca);amount(input,"termTwd",f.facts().termDeposits());amount(input,"termFloor",p.termFloor().multiply(DailyDecisionCalculator.inflation(p,f.facts().date())));amount(input,"totalFloor",p.totalFloor().multiply(DailyDecisionCalculator.inflation(p,f.facts().date())));amount(input,"feeRate",p.feeRate());input.set("levels",body.path("book").path("levels"));if(bestOnly)input.put("bestLevelOnly",true);if(d218!=null&&!self)input.set("maximumDebitTwd",d218.path("budget_ceiling_twd"));ObjectNode sizing=SrppReportTopupSizing.calculate(input,aggregateEquityHardCapEnabled);m.receipt("D198_FULL:"+code,sizing.path("lots").asInt()>0?"PASS":"BLOCK",sizing.path("reason").asText(),(self?List.of(ref,"policy","report-reservations","assets","ledger"):List.of(ref,"policy","report-reservations","topup-state","assets","ledger")));if(sizing.path("lots").asInt()>0)options.add(new TopupOption(code,normalized,leg,sizing));else ((ArrayNode)leg.path("blockingReasons")).add(sizing.path("reason").asText());m.receipt("D175:"+code,"PASS",fresh,List.of(ref));}catch(IllegalArgumentException failure){String reason=failure.getMessage();((ArrayNode)leg.path("blockingReasons")).add(reason);if(reason.contains("UNAVAILABLE")||reason.contains("UNVERIFIED")||reason.contains("STALE"))m.missing(reason+":"+code);m.receipt("TOPUP_GATES:"+code,reason.contains("UNAVAILABLE")||reason.contains("UNVERIFIED")?"UNAVAILABLE":"BLOCK",reason,(self?List.of(ref,"policy"):List.of(ref,"policy","topup-state")));}m.legs.add(leg);}
        options.sort(Comparator.comparing(TopupOption::normalized).reversed().thenComparing(TopupOption::code));for(int index=0;index<options.size();index++){TopupOption option=options.get(index);m.ranking.add(option.code());ObjectNode leg=option.leg();if(index==0){leg.put("status","ACTIONABLE_FOR_REPORT");leg.put("action","BUY");leg.put("broker","國泰證券");leg.put("subaccount","HIGH_DIVIDEND_TOPUP");leg.put("lots",option.sizing().path("lots").asInt());for(String key:List.of("limitPrice","amount","fees"))leg.set(key,option.sizing().path(key));leg.put("rankingReason","LARGEST_NORMALIZED_REMAINING_TARGET_GAP");for(String rule:TOPUP_REQUIRED_RECEIPTS){
                    String status="PASS",reason="QUALIFIED_D198_FULL_CAPTURED_HARD_GATES";
                    if(self){reason=switch(rule){case "EXECUTION_ACCOUNT"->"D238_POLICY_ACCOUNT";case "STOP"->"D238_CURRENT_WEIGHT_BELOW_TARGET";case "REGIME"->"D238_NO_VERIFIED_DEFENSIVE_OR_BEAR";case "PENDING"->"D238_SELF_MANAGED_PENDING";case "SCHEDULED_DCA"->"D238_SELF_MANAGED_DCA";default->reason;};
                        if("TRADABILITY".equals(rule)&&!"VERIFIED".equals(f.sourceVector().path("tradability:"+option.code()).path("validation").asText())){status="UNAVAILABLE";reason="D144_OFFICIAL_SOURCE_UNAVAILABLE_BEST_LEVEL_LIMIT_ONLY";}
                    }
                    ((ArrayNode)leg.path("receipts")).add(receipt(rule,status,reason,self?List.of("market:台股:"+option.code(),"assets","policy","ledger","report-reservations","classifications"):List.of("market:台股:"+option.code(),"assets","policy","ledger","topup-state","report-reservations","classifications")));
                }}else{leg.put("status","NOT_EVALUATED");((ArrayNode)leg.path("blockingReasons")).add("NOT_SELECTED_NORMALIZED_TARGET_GAP");}}
        return m.done();
    }
    /** D218 facts precede D198/D189/account gates, so unrelated gaps cannot erase market evidence. */
    private static JsonNode stabilization(M m,ObjectNode leg,JsonNode body,JsonNode state,boolean sourceVerified,DecisionInputCapturePort.Frozen f,Policy p,JsonNode config,String code,boolean self){
        String ref="market:台股:"+code;ObjectNode observation=null,result=null;
        try{
            JsonNode captured=f.input().path("sources").path(ref),vector=f.sourceVector().path(ref);
            if(!body.equals(captured)||!SrppJcs.hash(body).equals(vector.path("sha256").asText()))throw new Gap("D218_MARKET_SOURCE_UNVERIFIED");
            observation=SrppDividendStabilization.observe(stabilizationFact(body,f.facts().date(),null),config);
            if("UNVERIFIED".equals(observation.path("status").asText()))throw new Gap(observation.path("reason").asText());
            m.fact("d218ObservedNoNewLowSessions",code,num(observation.get("completed_no_new_low_sessions")),"COUNT");
            m.receipt("D218_OBSERVATION:"+code,"PASS","D198_TWENTY_COMPLETED_SESSION_MARKET_OBSERVATION_ONLY",List.of(ref,"policy"));
        }catch(IllegalArgumentException invalid){m.fact("d218ObservedNoNewLowSessions",code,null,"COUNT");m.receipt("D218_OBSERVATION:"+code,"UNAVAILABLE",invalid.getMessage(),List.of(ref,"policy"));}
        if(self){
            boolean known=observation!=null&&!"UNVERIFIED".equals(observation.path("status").asText());
            String reason=known?"WAIT_TWO_COMPLETED_SESSIONS":"D218_MARKET_SOURCE_UNVERIFIED";boolean stable=false;BigDecimal anchor=known?num(observation.get("anchor_low")):null;
            if(known)try{BigDecimal low=required(body.path("quote").get("lowPrice")),price=required(body.path("quote").get("price"));if(low.signum()<=0||low.compareTo(price)>0)throw new Gap("D218_CURRENT_LOW_UNVERIFIED");stable=observation.path("completed_no_new_low_sessions").asInt()>=2&&low.compareTo(required(anchor))>=0;if(stable)reason="D238_TWO_COMPLETED_SESSIONS_STABILIZED";}catch(IllegalArgumentException invalid){known=false;reason=invalid.getMessage();}
            m.fact("d218Stabilized",code,known?(stable?ONE:ZERO):null,"BOOLEAN");m.fact("d218AnchorLow",code,known?anchor:null,"TWD");
            String status=known?(stable?"PASS":"BLOCK"):"UNAVAILABLE";
            ObjectNode gate=receipt("D218:"+code,status,reason,List.of(ref,"policy"));((ArrayNode)gate.path("values")).add(fact("d218Stabilized",code,known?(stable?ONE:ZERO):null,"BOOLEAN"));m.receipts.add(gate);
            if(!known)m.missing(reason+":"+code);
            if(stable){ObjectNode pass=receipt("D218_STABILIZATION","PASS",reason,List.of(ref,"assets","policy","ledger","report-reservations","classifications"));((ArrayNode)pass.path("values")).add(fact("d218Stabilized",code,ONE,"BOOLEAN"));((ArrayNode)leg.path("receipts")).add(pass);}
            return F.objectNode().put("status",stable?"AVAILABLE":known?"WAIT":"UNVERIFIED").put("reason",reason);
        }
        try{
            if(!sourceVerified||!"COMPLETE".equals(state.path("coverage").asText())||!"VERIFIED".equals(f.sourceVector().path("topup-state").path("validation").asText())||!state.equals(f.input().path("sources").path("topup-state"))||!SrppJcs.hash(state).equals(f.sourceVector().path("topup-state").path("sha256").asText()))throw new Gap("STABILIZATION_STATE_UNAVAILABLE");
            JsonNode wave=state.path("stabilization").path(code);if(!wave.isObject())throw new Gap("STABILIZATION_STATE_UNAVAILABLE");
            // Market identity/provenance is independent of the ownership checks above.
            if(!body.equals(f.input().path("sources").path(ref))||!SrppJcs.hash(body).equals(f.sourceVector().path(ref).path("sha256").asText()))throw new Gap("D218_MARKET_SOURCE_UNVERIFIED");
            result=SrppDividendStabilization.evaluate(stabilizationFact(body,f.facts().date(),wave.path("anchor_date").asText()),wave,config);
        }catch(IllegalArgumentException invalid){result=F.objectNode().put("status","UNVERIFIED").put("reason",invalid.getMessage()).put("budget_ceiling_twd","0");}
        boolean known=!"UNVERIFIED".equals(result.path("status").asText());
        m.fact("d218Stabilized",code,known?(result.path("stabilized").asBoolean()?ONE:ZERO):null,"BOOLEAN");
        for(String[] field:new String[][]{{"d218AnchorLow","anchor_low","TWD"},{"d218UsedBudget","used_twd","TWD"},{"d218CumulativeFraction","cumulative_fraction","RATIO"},{"d218BudgetCeiling","budget_ceiling_twd","TWD"}})m.fact(field[0],code,known?num(result.get(field[1])):null,field[2]);
        String status=known?("AVAILABLE".equals(result.path("status").asText())?"PASS":"BLOCK"):"UNAVAILABLE";
        ObjectNode gate=receipt("D218:"+code,status,result.path("reason").asText(),(self?List.of(ref,"policy"):List.of(ref,"policy","topup-state")));
        ((ArrayNode)gate.path("values")).add(fact("d218BudgetCeiling",code,known?num(result.get("budget_ceiling_twd")):null,"TWD"));m.receipts.add(gate);
        if(!known)m.missing(result.path("reason").asText()+":"+code);
        if("PASS".equals(status)){
            ObjectNode receipt=receipt("D218_STABILIZATION","PASS",result.path("stage").asText()+"_FIXED_WAVE_CUMULATIVE_AND_INCREMENTAL_BUDGET",List.of(ref,"policy","topup-state","assets","ledger","report-reservations","classifications"));
            ((ArrayNode)receipt.path("values")).add(fact("d218BudgetCeiling",code,num(result.get("budget_ceiling_twd")),"TWD"));((ArrayNode)leg.path("receipts")).add(receipt);
        }
        return result;
    }
    /** Adapts canonical saved rows; calendar sessions, not candle availability, define coverage. */
    static ObjectNode stabilizationFact(JsonNode body,LocalDate date,String anchor){
        if(!"台股".equals(body.path("market").asText())||!body.path("calendarVerified").asBoolean())throw new Gap("D218_COMPLETED_CALENDAR_UNVERIFIED");
        List<String> all=stringsOrdered(body.path("completedSessions"));if(all.size()<20)throw new Gap("D218_OBSERVATION_CALENDAR_UNVERIFIED");
        String prior=null;for(String d:all){LocalDate parsed=LocalDate.parse(d);if(!parsed.isBefore(date)||prior!=null&&d.compareTo(prior)<=0)throw new Gap("D218_COMPLETED_CALENDAR_UNVERIFIED");prior=d;}
        List<String> wanted;if(anchor==null)wanted=all.subList(all.size()-20,all.size());else{int index=all.indexOf(anchor);if(index<0)throw new Gap("D218_COMPLETED_CALENDAR_UNVERIFIED");wanted=all.subList(index,all.size());}
        ObjectNode out=F.objectNode();out.put("stock_code",body.path("symbol").asText()).put("market","台股").put("trading_date",date.toString()).put("completed_session",all.getLast());ArrayNode dates=out.putArray("completed_sessions"),prices=out.putArray("rows");
        Map<String,JsonNode> daily=rows(body.path("daily"),"tradingDate");for(String d:wanted){JsonNode row=daily.get(d);if(row==null||!row.path("trusted").asBoolean())throw new Gap("D218_COMPLETED_ROWS_UNVERIFIED");dates.add(d);ObjectNode target=prices.addObject();target.put("date",d);amount(target,"low",required(row.get("lowPrice")));amount(target,"close",required(row.get("closePrice")));}
        ArrayNode cash=out.putArray("cash_events");for(var event:events(body,date,Set.of()).entrySet())if(event.getKey().toString().compareTo(wanted.getFirst())>0)cash.addObject().put("date",event.getKey().toString()).put("amount",dec(event.getValue()));
        out.set("current_price",body.path("quote").path("price"));out.set("current_low",body.path("quote").path("lowPrice"));JsonNode radar=body.path("radar").path("stock");ObjectNode r=out.putObject("radar");r.set("monthly_confirmation",radar.path("monthlyConfirmation"));r.set("k",radar.path("kValue"));r.set("d",radar.path("dValue"));return out;
    }
    public static final List<String> TOPUP_REQUIRED_RECEIPTS=List.of("QUOTE","RADAR","STRATEGIC_PRICE","TIER","STOP","REGIME","TRADABILITY","QUOTAS","PENDING","RESERVATIONS","SCHEDULED_DCA","FUNDING","DEPTH","ALLOCATION","CLASSIFICATION","EXECUTION_ACCOUNT");
    static void requireCurrentValuation(DecisionInputCapturePort.Frozen f,Policy p){M check=new M("VALUATION","CURRENT",List.of("assets"));valuationBasis(check,f,f.input().path("sources").path("assets"),p);if(!check.missing.isEmpty())throw new Gap("CURRENT_HOLDING_VALUATION_UNAVAILABLE");}
    private static String reservationClass(JsonNode row,DecisionInputCapturePort.Frozen f){String cls=f.input().path("sources").path("classifications").path("resolvedStockClasses").path(row.path("symbol").asText()+":"+row.path("market").asText()).asText();if(Set.of("STOCK","BOND","CASH").contains(cls))return cls;String strategy=row.path("strategy").asText();if(Set.of("STRATEGIC_FUBON","EMERGENCY_CATHAY","BOND_SHORT_TERM_D185").contains(strategy)||"BOND_D130_D195".equals(row.path("moduleId").asText()))return "BOND";if(Set.of("DIVIDEND_TOPUP","SHORT_TERM_D173","US_TACTICAL").contains(strategy))return "STOCK";if(row.path("classificationVerified").asBoolean()&&Set.of("STOCK","BOND","CASH").contains(row.path("assetClass").asText()))return row.path("assetClass").asText();throw new Gap("RESERVATION_EXACT_CLASSIFICATION_UNAVAILABLE");}
    static boolean ownerSource(JsonNode n,DecisionInputCapturePort.Frozen f,String bundle){return (n.path("verified").asBoolean()||"VERIFIED".equals(n.path("status").asText()))&&n.path("ownerUserId").asLong(-1)==f.input().path("ownerUserId").asLong(-2)&&f.facts().date().toString().equals(n.path("tradingDate").asText())&&bundle.equals(n.path("policyBundleSha256").asText());}
    static BigDecimal classifiedValue(DecisionInputCapturePort.Frozen f,String wanted){BigDecimal total=ZERO;JsonNode sources=f.input().path("sources"),classes=sources.path("classifications").path("resolvedStockClasses"),funds=sources.path("classifications").path("resolvedFundClasses");for(JsonNode row:sources.path("assets").path("liveAssets").path("stocks")){String cls=classes.path(row.path("stockCode").asText()+":"+row.path("market").asText()).asText();if(!Set.of("STOCK","BOND","CASH").contains(cls))throw new Gap("EXACT_STOCK_CLASSIFICATION_UNAVAILABLE");if(wanted.equals(cls))total=total.add(required(row.get("liveValue")));}for(JsonNode row:sources.path("assets").path("snapshot").path("funds")){String cls=funds.path(row.path("fundName").asText()).asText();if(!Set.of("STOCK","BOND","CASH").contains(cls))throw new Gap("FORMAL_FUND_OVERRIDE_CLASSIFICATION_UNAVAILABLE");if(wanted.equals(cls))total=total.add(required(row.get("currentValue")));}return total;}
    /** D222's floor protects exchange-listed bond ETF holdings, never ordinary bond funds. */
    private static BigDecimal nonEmergencyBondEtfs(DecisionInputCapturePort.Frozen f){
        JsonNode sources=f.input().path("sources"),classes=sources.path("classifications").path("resolvedStockClasses");BigDecimal bonds=ZERO;
        for(JsonNode row:sources.path("assets").path("liveAssets").path("stocks")){String cls=classes.path(row.path("stockCode").asText()+":"+row.path("market").asText()).asText();if(!Set.of("STOCK","BOND","CASH").contains(cls))throw new Gap("EXACT_STOCK_CLASSIFICATION_UNAVAILABLE");BigDecimal value=required(row.get("liveValue"));if(value.signum()<0)throw new Gap("D222_BOND_ETF_VALUE_UNVERIFIED");if(cls.equals("BOND"))bonds=bonds.add(value);}
        if(!verified(f.facts().subaccounts())||f.facts().emergencyValue()==null||f.facts().emergencyValue().signum()<0||f.facts().emergencyValue().compareTo(bonds)>0)throw new Gap("D222_NON_EMERGENCY_BOND_SUBACCOUNT_UNVERIFIED");return bonds.subtract(f.facts().emergencyValue());
    }
    static void verifyTopupBook(JsonNode body,DecisionInputCapturePort.Frozen f,int maxMinutes){JsonNode b=body.path("book");if(!b.path("available").asBoolean()||!body.path("symbol").asText().equals(b.path("stockCode").asText())||!"台股".equals(b.path("market").asText())||!"OPEN".equals(b.path("marketStatus").asText())||!Set.of("FUBON_BOOKS","YAHOO_TW").contains(b.path("source").asText()))throw new Gap("OPPOSITE_BEST_FIVE_UNVERIFIED");for(String field:List.of("sourceTime","fetchedAt")){Instant at=instant(b.path(field));if(at.isAfter(f.facts().capturedAt())||!f.facts().date().equals(at.atZone(ZoneId.of("Asia/Taipei")).toLocalDate())||Duration.between(at,f.facts().capturedAt()).compareTo(Duration.ofMinutes(maxMinutes))>0)throw new Gap("OPPOSITE_BEST_FIVE_STALE");}}
    /** D189 high-zone and SGOV ex-date-close gates, using exact source timestamps/calendar. */
    public static ObjectNode strategicGate(JsonNode body,LocalDate date,JsonNode policy){String code=body.path("symbol").asText(),market=body.path("market").asText();JsonNode q=body.path("quote");if(!q.path("stockCode").asText().equals(code)||!q.path("market").asText().equals(market)||!q.path("tradingDate").asText().equals(date.toString())||!Set.of("LIVE","VERIFIED_CLOSE").contains(q.path("quoteStatus").asText())||!positive(num(q.get("price"))))throw new Gap("QUOTE_UNVERIFIED");if(!body.path("calendarVerified").asBoolean())throw new Gap("TRADING_CALENDAR_UNVERIFIED");BigDecimal price=required(q.get("price"));ObjectNode out=F.objectNode();String reason="STRATEGIC_PRICE_GATE_PASSED";
        if(strings(policy.path("ex_dividend_symbols")).contains(code)){Map<LocalDate,BigDecimal>events=events(body,date,Set.of());Map<String,JsonNode>byDate=rows(body.path("daily"),"tradingDate");List<BigDecimal>closes=new ArrayList<>();for(LocalDate day:events.keySet())if(!day.isBefore(date.minusDays(policy.path("ex_date_lookback_days").asInt()))&&day.isBefore(date)){JsonNode row=byDate.get(day.toString());if(row==null||!row.path("trusted").asBoolean()||!positive(num(row.get("closePrice"))))throw new Gap("EX_DIVIDEND_HISTORY_INSUFFICIENT");closes.add(required(row.get("closePrice")));}if(closes.size()<policy.path("minimum_ex_dates").asInt())throw new Gap("EX_DIVIDEND_HISTORY_INSUFFICIENT");BigDecimal avg=closes.stream().reduce(ZERO,BigDecimal::add).divide(BigDecimal.valueOf(closes.size()),MC);out.put("averageExDividendClose",dec(avg.setScale(4,RoundingMode.HALF_EVEN)));if(price.compareTo(avg)>=0)reason="ABOVE_AVERAGE_EX_DIVIDEND_PRICE";
        }else{Set<String>non=strings(policy.path("non_distributing_symbols"));List<Row>highs=adjustedAvailable(body,date,policy.path("position_sessions").asInt(),non,"highPrice"),lows=adjustedAvailable(body,date,policy.path("position_sessions").asInt(),non,"lowPrice");if(highs.size()<policy.path("minimum_sessions").asInt()||lows.size()<policy.path("minimum_sessions").asInt())throw new Gap("PRICE_HISTORY_INSUFFICIENT");BigDecimal high=highs.stream().map(Row::value).max(BigDecimal::compareTo).orElseThrow(),low=lows.stream().map(Row::value).min(BigDecimal::compareTo).orElseThrow();if(high.compareTo(low)<=0)throw new Gap("PRICE_HISTORY_INSUFFICIENT");BigDecimal pos=div(price.subtract(low),high.subtract(low)).max(ZERO).min(ONE);JsonNode ind=lastIndicators(body);int hits=overheat(ind,policy);out.put("position52w",dec(pos.setScale(4,RoundingMode.HALF_EVEN)));out.put("high52w",dec(high));out.put("low52w",dec(low));out.put("overheatHits",hits);if(strings(policy.path("overheat_required_symbols")).contains(code)){if(pos.compareTo(required(policy.get("block_position")))>=0&&hits>0)reason="HIGH_ZONE_OVERHEAT_SIGNAL";}else if(pos.compareTo(required(policy.get("block_position")))>=0)reason="HIGH_POINT_52W_POSITION";else if(pos.compareTo(required(policy.get("caution_position")))>=0&&hits>0)reason="HIGH_ZONE_OVERHEAT_SIGNAL";}
        out.put("eligible",reason.equals("STRATEGIC_PRICE_GATE_PASSED"));out.put("reason",reason);return out;}
    /** D223 never upgrades the existing price gate and never treats a missing plan ledger as empty. */
    public static ObjectNode strategicGate(JsonNode body,LocalDate date,JsonNode policy,JsonNode model){
        ObjectNode original=strategicGate(body,date,policy);
        ObjectNode observation=SrppNamedCashRotation.buyObservation(model,body.path("symbol").asText(),body.path("market").asText(),date,num(body.path("quote").get("price")),body.path("radar"));
        if(observation.path("applies").asBoolean()&&original.path("eligible").asBoolean()){
            if((observation.has("radarTriggered")?observation.path("radarTriggered"):observation.path("priceTriggered")).isBoolean()&&!(observation.has("radarTriggered")?observation.path("radarTriggered"):observation.path("priceTriggered")).asBoolean())original.put("eligible",false);
            else original.putNull("eligible");
            original.put("reason",observation.path("reason").asText());
        }
        return original;
    }
    /** Emit plan status even when other source gates prevent a numerical recommendation. */
    private static void namedCashRotationObservation(M m,DecisionInputCapturePort.Frozen f,JsonNode model,JsonNode extra,String code,String market){
        if(!SrppNamedCashRotation.active(model,f.facts().date())||!"00881".equals(code)||!"台股".equals(market))return;
        BigDecimal price=null;JsonNode exactRadar=NullNode.instance;
        try{JsonNode body=symbol(extra,market,code);quoteFreshness(body,f,model,false);verifyExactRadar(body,f);price=required(body.path("quote").get("price"));exactRadar=body.path("radar");}
        catch(IllegalArgumentException missing){m.missing("D223_PRICE_UNVERIFIED:"+code);}
        ObjectNode observation=SrppNamedCashRotation.buyObservation(model,code,market,f.facts().date(),price,exactRadar);
        m.missing(SrppNamedCashRotation.LEDGER_UNAVAILABLE+":"+code);
        m.receipt("D223:"+code,"UNAVAILABLE",SrppNamedCashRotation.observationReason(observation),List.of("policy","market:"+market+":"+code));
    }
    /** Defense in depth for every ordinary BUY leg; only the existing independently attributed short track is separate. */
    static void namedCashRotationFinalGates(ArrayNode modules,JsonNode model,LocalDate date){
        if(!SrppNamedCashRotation.active(model,date))return;
        String independentShort=model.path("execution_policy").path("short_term_opportunity_d171").path("ledger").path("strategy").asText();
        for(JsonNode raw:modules){ObjectNode module=(ObjectNode)raw;
            for(JsonNode item:module.path("data").path("legs")){ObjectNode leg=(ObjectNode)item;
                if(!"00881".equals(leg.path("symbol").asText())||!"台股".equals(leg.path("market").asText())||!"BUY".equals(leg.path("action").asText()))continue;
                if("SHORT_TERM_AND_US_TACTICAL".equals(module.path("moduleId").asText())&&"SHORT_TERM_D173".equals(independentShort)&&independentShort.equals(leg.path("strategy").asText()))continue;
                if(SrppReportMediumDipCalculator.independent(module,leg)||("STRATEGIC_BUY_GATES".equals(module.path("moduleId").asText())&&Set.of(SrppReportMediumDipCalculator.STRATEGY,SrppReportMediumDipCalculator.PLAN_STRATEGY).contains(leg.path("strategy").asText())&&!"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText())))continue;
                String reason=SrppNamedCashRotation.LEDGER_UNAVAILABLE;
                BigDecimal limit=num(leg.get("limitPrice"));if(!SrppNamedCashRotation.radarEntry(model)&&limit!=null&&limit.compareTo(new BigDecimal("38"))>=0)reason="D223_BUY_LIMIT_NOT_STRICTLY_BELOW_38";
                ((ArrayNode)leg.path("receipts")).add(receipt("D223:00881",reason.equals(SrppNamedCashRotation.LEDGER_UNAVAILABLE)?"UNAVAILABLE":"BLOCK",reason,List.of("policy","assets")));
                // Existing rejection reasons stay present; revocation cannot create an executable recommendation.
                if("ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText())){
                    if(reason.equals(SrppNamedCashRotation.LEDGER_UNAVAILABLE)){
                        leg.put("status","NOT_EVALUATED").put("action","NONE").putNull("lots").putNull("units");
                    }else{
                        leg.put("status","BLOCKED");if(!leg.path("lots").isNull())leg.put("lots",0);if(!leg.path("units").isNull())leg.put("units","0");
                    }
                    for(String key:List.of("limitPrice","amount","fees","netProfitSpace","rankingReason"))leg.putNull(key);
                }
                ((ArrayNode)leg.path("blockingReasons")).add(reason);
                for(String key:List.of("missing","reasonCodes"))if(java.util.stream.StreamSupport.stream(module.path(key).spliterator(),false).noneMatch(v->v.asText().equals(SrppNamedCashRotation.LEDGER_UNAVAILABLE+":00881")))((ArrayNode)module.path(key)).add(SrppNamedCashRotation.LEDGER_UNAVAILABLE+":00881");
                module.put("status","PARTIAL");
            }
        }
    }
    public static ObjectNode scheduledDcaExemption(JsonNode model,JsonNode source,long owner,LocalDate date,String code){ObjectNode out=F.objectNode();out.put("verified",false);out.put("exempt",false);out.put("reason","EXACT_SCHEDULED_DCA_IDENTITY_UNAVAILABLE");if(!source.path("verified").asBoolean()||source.path("ownerUserId").asLong(-1)!=owner||!date.toString().equals(source.path("tradingDate").asText())||!"COMPLETE".equals(source.path("coverage").asText())||!source.path("items").isArray())return out;out.put("verified",true);out.put("reason","NO_EXACT_SCHEDULED_LEG_TODAY");JsonNode usd=model.path("execution_policy_overrides").path("global_equity_usd_dca_d182").path("scheduled_instructions"),high=model.path("execution_policy").path("high_dividend_execution_policy").path("scheduled_contributions_twd");for(JsonNode leg:source.path("items")){if(!code.equals(leg.path("symbol").asText()))continue;if(!leg.path("instructionVerified").asBoolean()||leg.path("instructionId").asText().isBlank()||!date.toString().equals(leg.path("scheduledDate").asText()))throw new Gap("EXACT_SCHEDULED_DCA_LEG_UNVERIFIED");BigDecimal amount=required(leg.get("amount"));boolean match=false;for(JsonNode plan:usd)if(code.equals(plan.path("code").asText())&&"美股".equals(leg.path("market").asText())&&date.getDayOfMonth()==plan.path("day").asInt()&&"USD".equals(leg.path("currency").asText())&&amount.compareTo(required(plan.get("investment_amount_usd")))==0&&"D-182".equals(leg.path("planDecision").asText()))match=true;for(var e:high.properties()){String[]key=e.getKey().split("_day_");if(key.length==2&&key[0].equals(code)&&"台股".equals(leg.path("market").asText())&&date.getDayOfMonth()==Integer.parseInt(key[1])&&"TWD".equals(leg.path("currency").asText())&&amount.compareTo(required(e.getValue()))==0&&"D-143".equals(leg.path("planDecision").asText()))match=true;}if(match){out.put("exempt",true);out.put("instructionId",leg.path("instructionId").asText());out.put("reason","EXACT_FIXED_BROKER_SCHEDULED_LEG_ONLY");return out;}out.put("reason","LEG_OUTSIDE_FORMAL_SCHEDULED_PLAN");}return out;}
    private static ObjectNode strategic(DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,JsonNode extra,JsonNode funding,ArrayNode priorModules){M m=new M("STRATEGIC_BUY_GATES","D188_D189_PRICE_GATES_AND_EXACT_FIXED_DCA_IDENTITY",List.of("policy","dca-identity"));JsonNode policy=model.path("execution_policy").path("strategic_buy_high_gate_d188"),dca=extra.path("dca-identity");Set<String>codes=new TreeSet<>(strings(policy.path("price_position_symbols")));codes.addAll(strings(policy.path("ex_dividend_symbols")));if(SrppNamedCashRotation.active(model,f.facts().date()))codes.add("00881");for(String code:codes){String market=market(code),ref="market:"+market+":"+code;m.refs.add(ref);namedCashRotationObservation(m,f,model,extra,code,market);try{if(!ownerSource(dca,f,p.bundleHash()))throw new Gap("EXACT_SCHEDULED_DCA_IDENTITY_UNAVAILABLE");ObjectNode proof=scheduledDcaExemption(model,dca,f.input().path("ownerUserId").asLong(),f.facts().date(),code);m.fact("dcaExempt",code,proof.path("verified").asBoolean()?(proof.path("exempt").asBoolean()?ONE:ZERO):null,"BOOLEAN");m.receipt("FIXED_DCA:"+code,proof.path("verified").asBoolean()?"PASS":"UNAVAILABLE",proof.path("reason").asText(),List.of("dca-identity","policy"));}catch(Gap missing){m.fact("dcaExempt",code,null,"BOOLEAN");m.missing(missing.getMessage()+":"+code);}try{JsonNode body=symbol(extra,market,code);quoteFreshness(body,f,model,false);ObjectNode gate=strategicGate(body,f.facts().date(),policy,model);for(String name:List.of("position52w","high52w","low52w","overheatHits","averageExDividendClose"))if(gate.has(name))m.fact(name,code,num(gate.get(name)),name.equals("position52w")?"RATIO":name.equals("overheatHits")?"COUNT":market.equals("台股")?"TWD":"USD");m.fact("eligible",code,gate.path("eligible").isNull()?null:gate.path("eligible").asBoolean()?ONE:ZERO,"BOOLEAN");m.receipt("D189:"+code,gate.path("eligible").isNull()?"UNAVAILABLE":gate.path("eligible").asBoolean()?"PASS":"BLOCK",gate.path("reason").asText(),List.of(ref,"policy"));}catch(Gap gap){m.fact("eligible",code,null,"BOOLEAN");m.missing(gap.getMessage()+":"+code);}}SrppReportMediumDipCalculator.append(m,f,p,model,funding,priorModules);SrppReportMediumDipCalculator.appendNamedCashPlan(m,f,p,model,funding,priorModules);SrppNamedRadarSellCalculator.append(m,f,p,model);return m.done();}
    public static ObjectNode paceCapacity(JsonNode config,JsonNode state,String code,BigDecimal fx,BigDecimal price){if(!state.path("verified").asBoolean()||!Set.of("VOO","009826").contains(code))throw new Gap("GLOBAL_PACE_STATE_UNVERIFIED");JsonNode cfg=config.path(code),s=state.path(code);BigDecimal spent=required(s.get("spent")),prior=required(s.get("previousShortfall"));boolean halved=state.path("halved").asBoolean()||fx.compareTo(required(config.get("fx_halving_threshold")))>0;BigDecimal multiplier=halved?new BigDecimal("0.5"):ONE,cap=required(cfg.get("monthly_cap_twd")).multiply(multiplier),baseline=required(cfg.get("monthly_baseline_twd")).multiply(multiplier),room=cap.subtract(spent).max(ZERO);ObjectNode out=F.objectNode();out.put("monthlyBaseline",dec(baseline));out.put("monthlyCap",dec(cap));out.put("spent",dec(spent));out.put("remaining",dec(room));out.put("previousShortfall",dec(prior));
        if(code.equals("VOO")){int week=s.path("weekBatches").asInt(-1),month=s.path("monthBatches").asInt(-1);if(week<0||month<0)throw new Gap("GLOBAL_PACE_STATE_UNVERIFIED");BigDecimal last=num(s.get("lastFillPrice"));boolean second=prior.compareTo(new BigDecimal("0.01"))>0||last!=null&&price.compareTo(last.multiply(ONE.subtract(required(config.get("second_batch_price_drop")))))<=0;boolean allowed=(week<cfg.path("baseline_batches_per_week").asInt()||week<cfg.path("max_batches_per_week").asInt()&&second)&&month<cfg.path("max_batches_per_month").asInt();out.put("discretionaryBudget",dec(allowed?room.min(required(cfg.get("batch_twd"))):ZERO));}else {int day=s.path("dayLots").asInt(-1),week=s.path("weekLots").asInt(-1);if(day<0||week<0)throw new Gap("GLOBAL_PACE_STATE_UNVERIFIED");out.put("remainingDayLots",Math.max(0,cfg.path("max_lots_per_day").asInt()-day));out.put("remainingWeekLots",Math.max(0,cfg.path("max_lots_per_week").asInt()-week));}return out;}
    static ObjectNode pace(DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,JsonNode extra){
        M m=new M("GLOBAL_EQUITY_PACE","D143_CONFIRMED_FILL_MONTH_WEEK_DAY_AND_FIXED_DCA_DEBITS",List.of("policy","global-pace","fx"));JsonNode cfg=model.path("execution_policy_overrides").path("global_equity_build_cadence_d141"),source=extra.path("global-pace");
        boolean satellite=SrppSatelliteBuildPolicy.enabled(model);List<String> paceCodes=satellite?List.of("VOO"):List.of("VOO","009826");
        try{if(!ownerSource(source,f,p.bundleHash())||!"COMPLETE".equals(source.path("coverage").asText()))throw new Gap("OWNER_BOUND_GLOBAL_PACE_STATE_AND_FILLS_UNAVAILABLE");ObjectNode state=SrppReportStateCalculator.paceAdvance(cfg,source.path("stateBefore"),f.facts().date(),required(f.facts().fx()),source.path("confirmedFills"));for(String code:paceCodes){String ref="market:"+market(code)+":"+code;m.refs.add(ref);BigDecimal price=required(symbol(extra,market(code),code).path("quote").get("price"));ObjectNode result=paceCapacity(cfg,state,code,required(f.facts().fx()),price);result.fields().forEachRemaining(e->m.fact(e.getKey(),code,num(e.getValue()),e.getKey().contains("Lots")?"LOTS":"TWD"));m.fact("consecutiveShortfalls",code,num(state.path(code).get("consecutiveShortfalls")),"COUNT");}m.receipt("CONFIRMED_FILL_PACE_STATE_EVOLUTION","PASS","MONTH_RESET_STICKY_FX_HALVING_EXACT_FILL_IDS_AND_SCHEDULED_DEBIT_EXCEPTION",List.of("global-pace","policy","fx"));}
        catch(IllegalArgumentException absent){for(String code:paceCodes){m.fact("monthlyBaseline",code,num(cfg.path(code).get("monthly_baseline_twd")),"TWD");m.fact("monthlyCap",code,num(cfg.path(code).get("monthly_cap_twd")),"TWD");}m.missing(absent.getMessage());m.receipt("CONFIRMED_FILL_PACE_STATE_EVOLUTION","UNAVAILABLE",absent.getMessage(),List.of("global-pace","policy","fx"));}
        if(satellite)satelliteBuild(m,f,p,model,extra);return m.done();}
    public static final String SATELLITE_009826_STRATEGY="SATELLITE_BUILD_D143",SATELLITE_VT_STRATEGY="SATELLITE_BUILD_D234",AFTER_CLOSE_NON_EXECUTABLE="AFTER_CLOSE_INITIALIZATION_NON_EXECUTABLE";
    /** D-234 VT: one fixed US$3 per order (Task 626 re-sizing reuses this constant, never a proportional fee). */
    static final BigDecimal VT_FEE_USD=new BigDecimal("3");
    /** Task 623 009826 lot fee: amount x feeRate rounded up to the cent. */
    static BigDecimal satelliteLotFee(Policy p,BigDecimal amount){return amount.multiply(p.feeRate()).setScale(2,RoundingMode.CEILING);}
    /** Task 623: D-143 009826 lots and D-234 VT whole shares from owner-bound confirmed fills; ceilings only, never orders. */
    private static void satelliteBuild(M m,DecisionInputCapturePort.Frozen f,Policy p,JsonNode model,JsonNode extra){
        var config=SrppSatelliteBuildPolicy.parse(SrppSatelliteBuildPolicy.cadence(model));
        boolean afterClose="AFTER_CLOSE_INITIALIZATION".equals(f.input().path("sources").path("publication-context").path("mode").asText());
        m.ranking.add("009826");m.ranking.add("VT");
        if(config.isEmpty()){
            m.missing(SrppSatelliteBuildPolicy.INVALID);
            for(String code:List.of("009826","VT")){
                List<String> refs=satelliteRefs(f,code);ObjectNode receipt=receipt("SATELLITE_BUILD:"+code,"UNAVAILABLE",SrppSatelliteBuildPolicy.INVALID,refs);m.receipts.add(receipt);m.refs.addAll(refs);
                ObjectNode leg=satelliteLeg(code);ObjectNode own=receipt.deepCopy();own.put("ruleId","SATELLITE_BUILD");if(afterClose){own.put("status","BLOCK");own.put("reason",AFTER_CLOSE_NON_EXECUTABLE);}((ArrayNode)leg.path("receipts")).add(own);
                if(afterClose)((ArrayNode)leg.path("blockingReasons")).add(AFTER_CLOSE_NON_EXECUTABLE);((ArrayNode)leg.path("blockingReasons")).add(SrppSatelliteBuildPolicy.INVALID);if(code.equals("VT"))SrppReportD215FxPreference.gate(m,leg,f,model,extra,null);m.legs.add(leg);
            }
            return;
        }
        var in=SrppSatelliteBuildCalculator.toPythonShape(f);
        ObjectNode lot=SrppSatelliteBuildCalculator.calculate009826(in,config.get().policy009826()),vt=SrppSatelliteBuildCalculator.calculateVt(in,config.get().policyVt());
        satelliteResult(m,f,p,"009826",lot,lot.path("lots").asLong(),afterClose,model,extra);
        satelliteResult(m,f,p,"VT",vt,vt.path("shares").asLong(),afterClose,model,extra);
    }
    /** Required refs plus mids/fx only when their frozen receipts are VERIFIED (unverified values are never used). */
    private static List<String> satelliteRefs(DecisionInputCapturePort.Frozen f,String code){
        List<String> refs=new ArrayList<>(code.equals("VT")?List.of("policy","assets","fx","satellite-build-fills","market:美股:VT"):List.of("policy","assets","satellite-build-fills","market:台股:009826"));
        if("VERIFIED".equals(f.sourceVector().path("usd-twd-month-mids").path("validation").asText()))refs.add("usd-twd-month-mids");
        if(code.equals("009826")&&"VERIFIED".equals(f.sourceVector().path("fx").path("validation").asText()))refs.add("fx");
        return refs;
    }
    private static ObjectNode satelliteLeg(String code){
        boolean vt=code.equals("VT");ObjectNode leg=leg(code,vt?"美股":"台股",vt?SATELLITE_VT_STRATEGY:SATELLITE_009826_STRATEGY,"BLOCKED","BUY",vt?null:0);
        leg.put("broker",vt?"國泰證券":"富邦證券");leg.put("subaccount",vt?"CORE_D234":"CORE_D143");return leg;
    }
    private static void satelliteResult(M m,DecisionInputCapturePort.Frozen f,Policy p,String code,ObjectNode result,long quantity,boolean afterClose,JsonNode model,JsonNode extra){
        boolean vt=code.equals("VT");String unit=vt?"SHARES":"LOTS";JsonNode e=result.path("evidence");
        List<String> reasons=stringsOrdered(result.path("reasons"));boolean paceOk=!reasons.contains("PACE_STATE_UNVERIFIED");
        BigDecimal cap=num(e.get("monthly_cap_twd_effective")),spent=paceOk?num(e.get("month_amount_twd")):null;
        BigDecimal day=paceOk?num(e.get(vt?"day_shares":"day_lots")):null,week=paceOk?num(e.get(vt?"week_shares":"week_lots")):null;
        m.fact("monthlyBaseline",code,num(e.get("monthly_baseline_twd_effective")),"TWD");m.fact("monthlyCap",code,cap,"TWD");
        m.fact("spent",code,spent,"TWD");m.fact("remaining",code,spent==null?null:cap.subtract(spent).max(ZERO),"TWD");
        m.fact(vt?"remainingDayShares":"remainingDayLots",code,day==null?null:num(e.get(vt?"max_shares_per_day":"max_lots_per_day")).subtract(day).max(ZERO),unit);
        m.fact(vt?"remainingWeekShares":"remainingWeekLots",code,week==null?null:num(e.get(vt?"max_shares_per_week":"max_lots_per_week")).subtract(week).max(ZERO),unit);
        if(vt)m.fact("minOrderShares",code,num(e.get("min_shares_per_order")),"SHARES");
        m.fact(vt?"ceilingShares":"ceilingLots",code,BigDecimal.valueOf(quantity),unit);
        List<String> refs=satelliteRefs(f,code),notVerified=new ArrayList<>();
        if(quantity>0)for(String ref:new TreeSet<>(refs))if(!"VERIFIED".equals(f.sourceVector().path(ref).path("validation").asText()))notVerified.add("SOURCE_NOT_VERIFIED:"+ref);
        boolean unverified=reasons.stream().anyMatch(r->r.endsWith("_UNVERIFIED")),pass=quantity>0&&notVerified.isEmpty();
        String status=pass?"PASS":quantity>0||unverified?"UNAVAILABLE":"BLOCK";
        ObjectNode receipt=receipt("SATELLITE_BUILD:"+code,status,quantity>0&&!pass?String.join(",",notVerified):String.join(",",reasons),refs);
        ArrayNode values=(ArrayNode)receipt.path("values");BigDecimal reference=num(e.get(vt?"reference_price_usd":"reference_price"));
        values.add(fact("referencePrice",code,reference,vt?"USD":"TWD"));
        if(vt)values.add(fact("spotSellingRate",code,num(e.get("spot_selling_rate")),"TWD"));
        values.add(fact("fxMonthMaxMid",code,num(e.get("fx_month_max_mid")),"TWD"));
        values.add(fact("fxHalved",code,e.path("fx_halved").asBoolean()?ONE:ZERO,"BOOLEAN"));
        values.add(fact("fxStatusVerified",code,"VERIFIED".equals(e.path("fx_status").asText())?ONE:ZERO,"BOOLEAN"));
        values.add(fact("postBuyWeight",code,num(e.get("post_buy_weight")),"RATIO"));
        values.add(fact("dayUsed",code,day,unit));values.add(fact("weekUsed",code,week,unit));
        m.receipts.add(receipt);m.refs.addAll(refs);
        for(String reason:reasons)if(reason.endsWith("_UNVERIFIED"))m.missing(reason+":"+code);
        for(String reason:notVerified)m.missing(reason+":"+code);
        ObjectNode leg=satelliteLeg(code),own=receipt.deepCopy();own.put("ruleId","SATELLITE_BUILD");ArrayNode blocking=(ArrayNode)leg.path("blockingReasons"),legReceipts=(ArrayNode)leg.path("receipts");
        if(afterClose){
            // Taiwan-time gates are absent from both formulas; an after-close initialization package is never executable.
            own.put("status","BLOCK");own.put("reason",AFTER_CLOSE_NON_EXECUTABLE);legReceipts.add(own);blocking.add(AFTER_CLOSE_NON_EXECUTABLE);if(quantity==0)reasons.forEach(blocking::add);
        }else if(pass){
            leg.put("status","ACTIONABLE_FOR_REPORT");leg.put("rankingReason","SATELLITE_BUILD_CONFIRMED_FILL_PACE_CEILING");legReceipts.add(own);amount(leg,"limitPrice",reference);
            if(vt){
                BigDecimal units=BigDecimal.valueOf(quantity),spot=num(e.get("spot_selling_rate")),usd=units.multiply(reference);
                leg.put("units",String.valueOf(quantity));amount(leg,"amount",usd);amount(leg,"fees",VT_FEE_USD);
                ObjectNode conversion=receipt("FX_CONVERSION","PASS","SAME_ROUND_VERIFIED_BANK_SPOT_SELLING_RATE_TWD_DEBIT",List.of("fx","policy"));ArrayNode fx=(ArrayNode)conversion.path("values");
                fx.add(fact("spotSellingRate",code,spot,"TWD"));fx.add(fact("twdAmount",code,usd.multiply(spot),"TWD"));fx.add(fact("twdFee",code,VT_FEE_USD.multiply(spot),"TWD"));legReceipts.add(conversion);
            }else{
                BigDecimal twd=BigDecimal.valueOf(quantity).multiply(THOUSAND).multiply(reference);leg.put("lots",quantity);amount(leg,"amount",twd);amount(leg,"fees",satelliteLotFee(p,twd));
            }
        }else{
            legReceipts.add(own);(quantity>0?notVerified:reasons).forEach(blocking::add);
        }
        // Task 625: D-215 FX preference on the VT build leg only (009826 is a TWD equity ETF, outside purchase_scope).
        if(vt)SrppReportD215FxPreference.gate(m,leg,f,model,extra,reference);
        m.legs.add(leg);
    }
    /** D152/156 capacity arithmetic with formally verified live regime input, no monthly proxy. */
    public static ObjectNode regimeCapacity(JsonNode live,JsonNode dynamic,JsonNode funding,BigDecimal total,BigDecimal cash,BigDecimal bonds,BigDecimal equity,BigDecimal inflation){if(!live.path("verified").asBoolean())throw new Gap("LIVE_REGIME_UNVERIFIED");String mode=regimeMode(live);if(!Set.of("BULL","BEAR","NEUTRAL").contains(mode))throw new Gap("LIVE_REGIME_UNVERIFIED");ObjectNode out=F.objectNode();BigDecimal termFloor=required(funding.get("twd_term_deposit_floor_twd")).multiply(inflation),livingFloor=required(funding.get("twd_living_reserve_floor_twd")).multiply(inflation),livingCeiling=required(funding.get("twd_living_reserve_ceiling_twd")).multiply(inflation),living=cash.subtract(termFloor).max(ZERO);out.put("livingRefill",dec(livingCeiling.subtract(living).max(ZERO)));out.put("deployableLiving",dec(mode.equals("BEAR")?living.subtract(livingFloor).max(ZERO).min(required(funding.get("bear_max_living_reserve_deployment_twd")).multiply(inflation)):ZERO));BigDecimal equityFloor=required(dynamic.get("normal_equity_floor")),bondFloor=required(dynamic.get("total_bond_floor"));out.put("equityFloor",dec(total.multiply(equityFloor)));out.put("bondFloor",dec(total.multiply(bondFloor)));out.put("rotationCapacity",dec(equity.subtract(total.multiply(live.path("preRetirementRotation").asBoolean()?required(dynamic.get("pre_retirement_rotation_equity_floor")):equityFloor)).max(ZERO)));out.put("bearBondCapacity",dec(mode.equals("BEAR")?bonds.multiply(required(dynamic.get("bear_bond_sale_max_share"))).min(bonds.subtract(total.multiply(bondFloor)).max(ZERO)):ZERO));
        if(mode.equals("BULL")&&!live.path("fullStateEvolution").asBoolean()){BigDecimal anchor=required(live.get("anchor")),high=required(live.get("highWater")),price=required(live.get("price"));if(anchor.signum()<=0||high.signum()<=0||price.signum()<=0||high.compareTo(price)<0)throw new Gap("BULL_STATE_UNVERIFIED");BigDecimal gain=div(high,anchor).subtract(ONE),pullback=ONE.subtract(div(price,high));out.put("gainAboveAnchor",dec(gain));out.put("pullback",dec(pullback));int next=live.path("nextBatch").asInt(-1);JsonNode rung=dynamic.path("bull_ladder_d156").path(next);if(next<0||rung.isMissingNode())throw new Gap("BULL_STATE_UNVERIFIED");BigDecimal budget=required(live.get("lockedBudget"));boolean eligible=gain.compareTo(required(rung.get("gain_above_anchor")))>=0&&pullback.compareTo(required(rung.get("pullback_from_high_watermark")))>=0&&live.path("cooldownVerified").asBoolean();out.put("ladderAmount",dec(eligible?budget.multiply(required(rung.get("share_of_window_budget"))).min(required(out.get("rotationCapacity"))).min(dynamic.has("daily_core_retention_d216")?SrppReportStateCalculator.bullSaleCapacity(dynamic,total,equity):required(out.get("rotationCapacity"))):ZERO));}return out;}
    /** An aggregate deposit value cannot certify the remaining D-224 reserve allowances. */
    private static boolean usesD224BearReserves(JsonNode execution, boolean reserveAllocationEnabled) {
        JsonNode reserve = execution.path("reserve_allocation_d222");
        if (!reserve.has("bear_emergency_etf_cap_twd") && !reserve.has("bear_living_term_2026_real")) {
            return false;
        }
        if (!reserveAllocationEnabled
                || required(reserve.get("bear_emergency_etf_cap_twd")).compareTo(new BigDecimal("400000")) != 0
                || required(reserve.get("bear_living_term_2026_real")).compareTo(new BigDecimal("750000")) != 0
                || required(execution.path("dynamic_allocation_policy_d141").get("total_bond_floor"))
                        .compareTo(new BigDecimal("0.05")) != 0) {
            throw new Gap("D224_BEAR_RESERVE_POLICY_INVALID");
        }
        return true;
    }

    private static boolean verifiedRegime(JsonNode source, DecisionInputCapturePort.Frozen f, Policy p) {
        JsonNode ref = f.sourceVector().path("regime");
        return ownerSource(source, f, p.bundleHash()) && "COMPLETE".equals(source.path("coverage").asText())
                && "VERIFIED".equals(ref.path("validation").asText()) && "COMPLETE".equals(ref.path("coverage").asText())
                && SrppJcs.hash(source).equals(ref.path("sha256").asText());
    }

    private static String regimeMode(JsonNode source) {
        String mode = source.path("mode").asText();
        return "REBALANCE_BEAR_WINDOW".equals(mode) ? "BEAR" : mode;
    }

    enum RotationPhase { PRE_RETIREMENT, TRANSITION, ORDINARY }

    /** D-141 and D-236 use the same cutoffs from the frozen policy, including for historical replays. */
    static RotationPhase rotationPhase(LocalDate date, JsonNode model) {
        JsonNode policy = model.at("/execution_policy_overrides/rotation_equity_floor_d141");
        String retirement = model.path("retirement_start_date").textValue();
        LocalDate retired, end;
        if (!policy.has("pre_retirement_end") && !policy.has("active_end") && "2027-06-30".equals(retirement)) {
            retired = LocalDate.of(2027, 6, 30);
            end = LocalDate.of(2028, 6, 30);
        } else {
            try {
                retired = LocalDate.parse(policy.path("pre_retirement_end").asText());
                end = LocalDate.parse(policy.path("active_end").asText());
            } catch (DateTimeException invalid) {
                throw new Gap("EQUITY_FLOOR_POLICY_INVALID");
            }
            if (!retired.isBefore(end) || !retired.toString().equals(retirement)
                    || !end.toString().equals(model.at("/execution_policy/retirement_transition_policy/conditional_extension_end").textValue()))
                throw new Gap("EQUITY_FLOOR_POLICY_INVALID");
        }
        if (!date.isAfter(retired)) return RotationPhase.PRE_RETIREMENT;
        return date.isAfter(end) ? RotationPhase.ORDINARY : RotationPhase.TRANSITION;
    }

    static boolean preRetirementFloor(LocalDate date, JsonNode model, JsonNode source) {
        RotationPhase phase = rotationPhase(date, model);
        if (phase != RotationPhase.TRANSITION) return phase == RotationPhase.PRE_RETIREMENT;
        if (!source.path("rotationCompleted").isBoolean())
            throw new Gap("RECONCILED_ROTATION_COMPLETION_STATE_UNAVAILABLE");
        return !source.path("rotationCompleted").asBoolean();
    }

    static ObjectNode regime(DecisionInputCapturePort.Frozen f, Policy p, JsonNode model, JsonNode extra) {
        M m = new M("ROTATION_AND_REGIME_CAPACITY","D152_SETTLED_RESERVE_AGE_AND_D156_BULL_BEAR_ACTUAL_SESSION_LADDERS",
                List.of("policy","assets","regime","classifications","calendar"));
        JsonNode source = extra.path("regime"), e = model.path("execution_policy");
        JsonNode rotation = model.path("execution_policy_overrides").path("rotation_equity_floor_d141");
        JsonNode dynamic = e.path("dynamic_allocation_policy_d141");
        BigDecimal total = required(f.facts().totalAssets());
        BigDecimal floor = total.multiply(required(dynamic.get("total_bond_floor")));
        boolean d222 = SrppReserveAllocation.enabled(model);
        boolean d224 = usesD224BearReserves(e, d222);
        // The published policy floors are independent of a verified live window or its owner's ledger.
        for (String id : List.of("assets", "policy")) {
            if (!"VERIFIED".equals(f.sourceVector().path(id).path("validation").asText())) {
                m.missing("OWNER_BOUND_LIVE_REGIME_AND_STATE_UNAVAILABLE");
                return m.done();
            }
        }
        m.fact("bondFloor",null,floor,"TWD");
        m.fact("equityFloor",null,total.multiply(required(dynamic.get("normal_equity_floor"))),"TWD");
        String mode = regimeMode(source);
        if (!verifiedRegime(source,f,p) || !Set.of("BULL","NEUTRAL","BEAR").contains(mode)) {
            String reason = "OWNER_BOUND_LIVE_REGIME_AND_STATE_UNAVAILABLE";
            m.missing(reason);
            m.receipt("ACTUAL_REGIME_STATE_EVOLUTION","UNAVAILABLE",reason,List.of("regime","policy","calendar"));
            return m.done();
        }
        boolean bear = mode.equals("BEAR");
        BigDecimal equity = null, bonds = null;
        ObjectNode result = F.objectNode();
        if (bear) {
            m.fact("rotationCapacity",null,ZERO,"TWD");
            m.receipt("ROTATION_RESERVE_PRIORITY_AMOUNT","BLOCK","BEAR_ROTATION_PAUSED",List.of("regime","policy"));
            try {
                bonds = d222 ? nonEmergencyBondEtfs(f) : classifiedValue(f,"BOND");
                BigDecimal limit = bonds.multiply(required(dynamic.get("bear_bond_sale_max_share")))
                        .min(bonds.subtract(floor).max(ZERO));
                result.put("bearBondCapacity",dec(limit));
                m.fact("bearBondCapacity",null,limit,"TWD");
            } catch (Gap unavailable) {
                m.fact("bearBondCapacity",null,null,"TWD",unavailable.getMessage());
            }
        } else {
            m.fact("bearBondCapacity",null,ZERO,"TWD");
            try {
                boolean early = preRetirementFloor(f.facts().date(),model,source);
                BigDecimal ratio = required(early ? rotation.get("pre_retirement_rotation_equity_floor")
                        : dynamic.get("normal_equity_floor"));
                equity = classifiedValue(f,"STOCK");
                BigDecimal room = equity.subtract(total.multiply(ratio)).max(ZERO);
                result.put("rotationCapacity",dec(room));
                m.fact("rotationCapacity",null,room,"TWD");
            } catch (Gap unavailable) {
                m.fact("rotationCapacity",null,null,"TWD",unavailable.getMessage());
            }
        }
        if (bear && d224) {
            String reason = "D224_BEAR_RESERVE_USAGE_AND_COMMITMENTS_UNAVAILABLE";
            m.fact("deployableLiving",null,null,"TWD",reason);
            m.fact("livingRefill",null,null,"TWD",reason);
            m.fact("ladderAmount",mode,null,"TWD",reason);
            m.missing(reason);
            m.receipt("ACTUAL_SESSION_FULL_LADDER","UNAVAILABLE",reason,List.of("regime","policy"));
        } else {
            try {
                BigDecimal factor = DailyDecisionCalculator.inflation(p, f.facts().date());
                JsonNode funding = e.path("stock_purchase_funding_policy_d150");
                BigDecimal cash = required(f.facts().totalDeposits());
                BigDecimal living = cash.subtract(required(funding.get("twd_term_deposit_floor_twd")).multiply(factor)).max(ZERO);
                m.fact("livingRefill",null,required(funding.get("twd_living_reserve_ceiling_twd"))
                        .multiply(factor).subtract(living).max(ZERO),"TWD");
                BigDecimal available = ZERO;
                if (bear && d222) {
                    available = required(f.facts().termDeposits()).subtract(p.termFloor().multiply(factor)).max(ZERO)
                            .min(cash.subtract(p.totalFloor().multiply(factor)).max(ZERO))
                            .min(required(e.path("reserve_allocation_d222").get("living_term_deposit_twd_2026_real")).multiply(factor));
                } else if (bear) {
                    available = living.subtract(required(funding.get("twd_living_reserve_floor_twd")).multiply(factor)).max(ZERO)
                            .min(required(funding.get("bear_max_living_reserve_deployment_twd")).multiply(factor));
                }
                m.fact("deployableLiving",null,available,"TWD");
                if (Set.of("BULL","BEAR").contains(mode)) {
                    JsonNode event = source.path("ladderEvent");
                    if (d222 && bear && (bonds == null || required(event.get("totalBonds")).compareTo(bonds) != 0
                            || required(event.get("eligibleBonds")).compareTo(bonds) > 0
                            || required(event.get("availableCash")).compareTo(available) > 0))
                        throw new Gap("D222_BEAR_EVENT_FUNDING_NOT_RECONCILED");
                    if (!source.path("actualSessionCalendarVerified").asBoolean())
                        throw new Gap("ACTUAL_SESSION_LADDER_CALENDAR_UNAVAILABLE");
                    ObjectNode proposal = SrppReportStateCalculator.ladderAdvance(dynamic,mode,source.path("ladderStateBefore"),
                            event,model.path("simulation_contract").path("transition_cooldown_sessions").asInt());
                    BigDecimal amount = required(proposal.get("ladderAmount"));
                    if (!bear) {
                        amount = amount.min(required(result.get("rotationCapacity")));
                        if (dynamic.has("daily_core_retention_d216"))
                            amount = amount.min(SrppReportStateCalculator.bullSaleCapacity(dynamic,total,equity));
                    } else amount = amount.min(available.add(required(result.get("bearBondCapacity"))));
                    if (!proposal.path("growingFill").asBoolean()) amount = ZERO;
                    m.fact("ladderAmount",mode,amount,"TWD");
                    m.fact("nextBatch",mode,num(proposal.get("nextBatch")),"COUNT");
                    for (String key : List.of("gainAboveAnchor","pullback"))
                        if (proposal.has(key)) m.fact(key,null,num(proposal.get(key)),"RATIO");
                    if (bear) m.fact("drawdown",null,num(event.get("drawdown")),"RATIO");
                    m.receipt("ACTUAL_SESSION_FULL_LADDER","PASS",
                            "LOCKED_BUDGET_CONFIRMED_FILL_SEQUENCE_COOLDOWN_AND_GROWING_CAPACITY",List.of("regime","policy","calendar"));
                }
            } catch (IllegalArgumentException unavailable) {
                m.missing(unavailable.getMessage());
                m.receipt("ACTUAL_SESSION_FULL_LADDER","UNAVAILABLE",unavailable.getMessage(),List.of("regime","policy","calendar"));
            }
        }
        try {
            if(!source.path("reserveCalendarVerified").asBoolean())throw new Gap("ROTATION_RESERVE_SESSION_CALENDAR_UNAVAILABLE");ObjectNode reserve=SrppReportStateCalculator.reserveAdvance(source.path("reserveStateBefore"),source.path("completedReserveSessions"),source.path("confirmedReserveFills"),f.facts().date(),rotation);for(String key:List.of("settledReserve","overdueReserve"))m.fact(key,null,num(reserve.get(key)),"TWD");m.receipt("SETTLED_RESERVE_FIFO_AND_AGE","PASS","COMPLETED_TW_SESSIONS_AFTER_SETTLEMENT_BEAR_PAUSE_AND_CONFIRMED_VOO_FILLS",List.of("regime","policy","calendar"));if (!bear) {
            JsonNode deploy=source.path("reserveFunding");if(!deploy.path("verified").asBoolean()||!deploy.path("buyGatesVerified").asBoolean()||!deploy.path("buyGatesPass").isBoolean()||!deploy.path("bearPaused").isBoolean())throw new Gap("ROTATION_RESERVE_CURRENT_FUNDING_AND_BUY_GATES_UNAVAILABLE");if(d222&&model.path("detailed_target_allocation_2027").path("VOO").isNull())throw new Gap("D222_MARKET_ALLOCATION_REQUIRED");
            BigDecimal overdue = required(reserve.get("overdueReserve"));
            BigDecimal physical = required(deploy.get("physicalCash"));
            BigDecimal individualRoom = required(deploy.get("individualRoom"));
            BigDecimal groupRoom = required(deploy.get("groupRoom"));
            BigDecimal monthlyRoom = required(deploy.get("monthlyRoom"));
            BigDecimal priceLevel = required(deploy.get("priceLevel"));
            boolean bearPaused = deploy.path("bearPaused").asBoolean();
            boolean buyGatesPass = deploy.path("buyGatesPass").asBoolean();
            BigDecimal forced = SrppReportStateCalculator.aggregateEquityHardCapEnabled(dynamic)
                    ? SrppReportStateCalculator.reserveDeployment(overdue, physical, individualRoom, groupRoom,
                            required(deploy.get("equityRoom")), monthlyRoom, priceLevel, p.feeRate(), bearPaused, buyGatesPass)
                    : SrppReportStateCalculator.reserveDeployment(overdue, physical, individualRoom, groupRoom,
                            monthlyRoom, priceLevel, p.feeRate(), bearPaused, buyGatesPass);
            m.fact("forcedDeploymentCapacity", "VOO",forced,"TWD");m.receipt("ROTATION_RESERVE_PRIORITY_AMOUNT","PASS","OLDEST_SETTLED_OVERDUE_FUNDS_KEEP_ALL_BUY_GATES_AND_MONTHLY_AMOUNT_CAP_NO_FABRICATED_FILL",List.of("regime","policy"));
            }
        } catch (IllegalArgumentException unavailable) {
            m.missing(unavailable.getMessage());
            m.receipt("ACTUAL_REGIME_STATE_EVOLUTION","UNAVAILABLE",unavailable.getMessage(),List.of("regime","policy","calendar"));
        }
        if (source.path("birthDateVerified").asBoolean()) {
            LocalDate birth = LocalDate.parse(source.path("birthDate").asText());
            if (birth.isAfter(f.facts().date())) m.missing("OWNER_BIRTH_DATE_INVALID");
            else m.fact("age",null,BigDecimal.valueOf(Period.between(birth,f.facts().date()).getYears()),"YEARS");
        } else {
            m.fact("age",null,null,"YEARS");
            m.missing("OWNER_VERIFIED_BIRTH_DATE");
        }
        return m.done();
    }
    /** Short-sleeve full round-trip costs; support/pressure are observed facts, never forecasts. */
    public static ObjectNode shortScenario(BigDecimal price,BigDecimal support,BigDecimal pressure,BigDecimal shares,JsonNode costs){if(price.signum()<=0||support.signum()<=0||pressure.compareTo(support)<0||shares.signum()<=0)throw new Gap("SHORT_REFERENCE_UNVERIFIED");BigDecimal slip=required(costs.get("slippage_each_side")),fee=required(costs.get("brokerage_each_side")),tax=required(costs.get("sell_tax")),minimum=required(costs.get("minimum_fee_twd"));BigDecimal buy=price.multiply(shares).multiply(ONE.add(slip));buy=buy.add(buy.multiply(fee).max(minimum));BigDecimal upside=proceeds(pressure,shares,slip,fee,tax,minimum).subtract(buy),downside=buy.subtract(proceeds(support,shares,slip,fee,tax,minimum));ObjectNode out=F.objectNode();out.put("support",dec(support));out.put("pressure",dec(pressure));out.put("reboundPct",dec(div(price,support).subtract(ONE).multiply(HUNDRED).setScale(4,RoundingMode.HALF_EVEN)));out.put("netUpsidePct",dec(div(upside,buy).multiply(HUNDRED).setScale(4,RoundingMode.HALF_EVEN)));out.put("netDownsidePct",dec(div(downside,buy).multiply(HUNDRED).setScale(4,RoundingMode.HALF_EVEN)));amount(out,"rewardRisk",upside.signum()>0&&downside.signum()>0?div(upside,downside).setScale(4,RoundingMode.HALF_EVEN):null);return out;}
    private static BigDecimal proceeds(BigDecimal price,BigDecimal shares,BigDecimal slip,BigDecimal fee,BigDecimal tax,BigDecimal minimum){BigDecimal gross=price.multiply(shares).multiply(ONE.subtract(slip));return gross.subtract(gross.multiply(fee).max(minimum)).subtract(gross.multiply(tax));}
    /** D186 numerical price/cost/position limits, same scalar arithmetic as SRPP US order check. */
    public static ObjectNode usTacticalCheck(JsonNode item,LocalDate date,BigDecimal total,JsonNode policy){JsonNode q=item.path("quote"),cost=item.path("costs");if(!"LIVE".equals(q.path("quoteStatus").asText())||!date.toString().equals(q.path("tradingDate").asText())||!"美股".equals(q.path("market").asText()))throw new Gap("NO_FRESH_LIVE_QUOTE");BigDecimal bid=num(q.has("bid")?q.get("bid"):q.get("buyPrice")),ask=num(q.has("ask")?q.get("ask"):q.get("sellPrice")),last=num(q.has("last")?q.get("last"):q.get("price")),reference=positive(bid)&&positive(ask)&&bid.compareTo(ask)<=0?bid.add(ask).divide(new BigDecimal("2")):last;if(!positive(reference))throw new Gap("NO_FRESH_LIVE_QUOTE");BigDecimal tick=reference.compareTo(ONE)>=0?new BigDecimal("0.01"):new BigDecimal("0.0001"),limit=reference.setScale(tick.scale(),RoundingMode.HALF_UP),proposed=num(item.get("proposed_limit_price"));if(proposed!=null){if(proposed.remainder(tick).signum()!=0)throw new Gap("LIMIT_PRICE_OFF_TICK");if(proposed.compareTo(reference.multiply(ONE.subtract(required(policy.get("max_below_reference_pct")).divide(HUNDRED))))<0)throw new Gap("LIMIT_PRICE_BELOW_LIVE_QUOTE");if(proposed.compareTo(reference.multiply(ONE.add(required(policy.get("max_above_reference_pct")).divide(HUNDRED))))>0)throw new Gap("LIMIT_PRICE_ABOVE_LIVE_QUOTE");limit=proposed;}
        BigDecimal target=required(item.get("target_price"));if(item.path("target_price_basis").asText().isBlank())throw new Gap("TARGET_PRICE_UNVERIFIED");BigDecimal side=required(cost.get("commission_each_side_pct")).add(required(cost.get("spread_each_side_pct"))).add(required(cost.get("fx_spread_each_side_pct"))).divide(HUNDRED),entry=limit.multiply(ONE.add(side)),exit=target.multiply(ONE.subtract(side)),gain=exit.subtract(entry);if(gain.signum()>0)gain=gain.multiply(ONE.subtract(required(cost.get("tax_on_gain_pct")).divide(HUNDRED)));BigDecimal pct=div(gain,entry).multiply(HUNDRED),company=required(item.get("existing_company_cost_twd")),sleeve=required(item.get("open_tactical_total_twd")),max=total.multiply(required(policy.get("batch_cap"))).min(total.multiply(required(policy.get("company_cap"))).subtract(company)).min(total.multiply(required(policy.get("tactical_total_cap"))).subtract(sleeve)).max(ZERO);ObjectNode out=F.objectNode();out.put("referencePrice",dec(reference));out.put("limitPrice",dec(limit));out.put("netProfitSpacePct",dec(pct.setScale(4,RoundingMode.HALF_EVEN)));out.put("maximumNotional",dec(max.setScale(2,RoundingMode.HALF_EVEN)));out.put("priceProfitCapacityPass",pct.compareTo(required(policy.get("minimum_profit_pct")))>=0);return out;}
    /** D171/D185 entry gates evaluated separately from unverified sleeve occupancy and exits. */
    public static List<String> shortEntryReasons(JsonNode body,JsonNode scenario,JsonNode policy){JsonNode stock=body.path("radar").path("stock"),ind=stock.path("extendedIndicators");BigDecimal price=required(body.path("quote").get("price")),ma20=required(stock.get("monthlyMa")),ma5=required(stock.get("weeklyMa")),k=domain(stock.get("kValue"),ZERO,HUNDRED),d=domain(stock.get("dValue"),ZERO,HUNDRED),position=domain(stock.get("week52Position"),ZERO,ONE);if(ma20.signum()<=0||ma5.signum()<=0)throw new Gap("RADAR_INDICATORS_UNVERIFIED");List<String> reasons=new ArrayList<>();if(price.compareTo(ma20)<0||price.compareTo(ma5)<0||k.compareTo(d)<=0||!"ABOVE".equals(stock.path("monthlyConfirmation").asText())||belowShortReboundThreshold(price,scenario,policy))reasons.add("REBOUND_NOT_CONFIRMED");if(price.compareTo(required(scenario.get("support")))<=0||price.compareTo(required(scenario.get("pressure")))>=0)reasons.add("NO_SUPPORT_PRESSURE_INTERVAL");BigDecimal rr=num(scenario.get("rewardRisk"));if(rr==null||rr.compareTo(required(policy.get("minimum_net_reward_risk")))<0)reasons.add("NET_REWARD_RISK_INSUFFICIENT");BigDecimal minimum=num(policy.path("symbol_overrides").path(body.path("symbol").asText()).get("minimum_net_upside_pct"));if(minimum!=null&&required(scenario.get("netUpsidePct")).compareTo(minimum)<0)reasons.add("NET_UPSIDE_BELOW_SYMBOL_TARGET");if(position.compareTo(new BigDecimal("0.95"))>=0&&overheatRadar(stock,ind)>0)reasons.add("BUY_SIDE_OVERHEATED");for(String name:List.of("action","candidateAction","shortAction","shortCandidateAction","swingAction","swingCandidateAction")){if(!stock.hasNonNull(name))throw new Gap("RADAR_DIRECTIONS_UNVERIFIED");if(!Set.of("HOLD","BUY_CANDIDATE","ADD_CANDIDATE").contains(stock.path(name).asText()))reasons.add("RADAR_WAIT_OR_CONFLICT");}if(!stock.path("actionGateReasons").isArray()||!stock.path("actionGateReasons").isEmpty())reasons.add("RADAR_WAIT_OR_CONFLICT");return reasons.stream().distinct().toList();}
    /** Price scope plus D222 target availability, matching original short-entry evaluation. */
    public static List<String> shortEntryReasons(JsonNode body,JsonNode scenario,JsonNode policy,JsonNode model){List<String> reasons=new ArrayList<>(shortEntryReasons(body,scenario,policy));if(SrppReserveAllocation.enabled(model)&&Set.of("0050","00881").contains(body.path("symbol").asText()))reasons.add("D222_MARKET_SELECTION_REQUIRED");return reasons.stream().distinct().toList();}
    /** D210 equity entry uses exact decimal products; displayed reboundPct remains rounded. */
    private static boolean belowShortReboundThreshold(BigDecimal price,JsonNode scenario,JsonNode policy){
        BigDecimal minimum=required(policy.get("minimum_rebound_pct"));
        if("SHORT_TERM_D173".equals(policy.path("ledger").path("strategy").asText())){
            BigDecimal support=required(scenario.get("support"));
            if(support.signum()<=0)throw new Gap("SHORT_REFERENCE_UNVERIFIED");
            return price.multiply(HUNDRED).compareTo(support.multiply(HUNDRED.add(minimum)))<0;
        }
        return required(scenario.get("reboundPct")).compareTo(minimum)<0;
    }
    /** Consumer state is authoritative input; no fresh empty watch is silently created. */
    public static ObjectNode calculateCore(DecisionInputCapturePort.Frozen f, JsonNode model, JsonNode state,
                                           String consumer) {
        M m = new M("CORE_SELL_GUARD", "D174_CONSUMER_ISOLATED_HIGH_WATER_AND_KD", List.of("core-state", "assets", "policy"));
        if (!Set.of("Codex", "Claude").contains(consumer)) throw new IllegalArgumentException("CONSUMER_INVALID");
        ObjectNode frozenInput = f.input();
        JsonNode owner = frozenInput.path("ownerUserId");
        if (state == null || !state.isObject() || !consumer.equals(state.path("consumer").textValue())
                || !owner.isIntegralNumber() || !owner.canConvertToLong() || owner.longValue() <= 0
                || !state.path("ownerUserId").isIntegralNumber() || !state.path("ownerUserId").canConvertToLong()
                || state.path("ownerUserId").longValue() != owner.longValue()
                || !f.facts().date().toString().equals(state.path("tradingDate").textValue())
                || !f.facts().slot().equals(state.path("reportSlot").textValue())) {
            m.missing("CONSUMER_CORE_STATE_UNAVAILABLE");
            return m.done();
        }
        if (!"VERIFIED".equals(state.path("status").textValue())) {
            m.missing("CONSUMER_CORE_STATE_UNAVAILABLE");
            if ("UNAVAILABLE".equals(state.path("status").textValue()) && state.path("missingSymbols").isArray())
                for (JsonNode gap : state.path("missingSymbols"))
                    if (gap.isTextual() && gap.textValue().matches("[0-9A-Z]{2,10}"))
                        m.missing("CORE_WATCH_OBSERVATION_UNAVAILABLE:" + gap.textValue());
            return m.done();
        }
        JsonNode before = state.path("stateBefore");
        Set<String> uncovered = new HashSet<>();
        for (JsonNode gap : before.path("missingSymbols")) {
            String code = gap.asText();
            if (!gap.isTextual() || !code.matches("[0-9A-Z]{2,10}")) {
                m.missing("CONSUMER_CORE_ITEMS_UNVERIFIED");
                return m.done();
            }
            uncovered.add(code);
            m.missing("CORE_WATCH_OBSERVATION_UNAVAILABLE:" + code);
        }
        JsonNode items = before.path("items");
        if (!items.isArray()) {
            m.missing("CONSUMER_CORE_ITEMS_UNVERIFIED");
            return m.done();
        }
        if (items.isEmpty()) {
            m.missing("CONSUMER_CORE_WATCH_STATE_UNAVAILABLE");
            return m.done();
        }
        Set<String> codes = new HashSet<>();
        for (JsonNode item : items) {
            String code = item.path("stock_code").asText();
            if (!item.path("stock_code").isTextual() || !code.matches("[0-9A-Z]{2,10}") || !codes.add(code)) {
                m.missing("CONSUMER_CORE_ITEMS_UNVERIFIED");
                return m.done();
            }
        }
        JsonNode extras = frozenInput.path("sources"), assets = extras.path("assets");
        JsonNode vector = f.sourceVector();
        boolean projected = state.hasNonNull("projectionSha256");
        for (JsonNode item : items) {
            String code = item.path("stock_code").asText();
            String ref = "market:台股:" + code;
            if (uncovered.contains(code)) continue;
            try {
                if (!"台股".equals(item.path("market").asText()) || holdingValue(assets, code, "台股").signum() <= 0
                        || projected && (!"VERIFIED".equals(vector.path("assets").path("validation").textValue())
                        || assets.at("/snapshot/id").asLong(-1)!=f.assetSnapshotId()
                        || assets.at("/liveAssets/snapshotId").asLong(-1)!=f.assetSnapshotId()
                        || !java.util.stream.StreamSupport.stream(assets.at("/snapshot/stocks").spliterator(),false).anyMatch(
                                row -> code.equals(row.path("stockCode").textValue()) && "台股".equals(row.path("market").textValue())
                                        && positive(num(row.get("shares"))))))
                    throw new Gap("CORE_EXACT_OWNER_HOLDING_UNVERIFIED");
                if (SrppReserveAllocation.enabled(model) && Set.of("0050", "00881").contains(code)
                        && SrppReserveAllocation.project(model, f.facts().totalAssets(), f.facts().date()).weights().get(code) == null)
                    throw new Gap("D222_MARKET_SELECTION_REQUIRED");
                if (!extras.has(ref) || !vector.has(ref)) throw new Gap("CORE_MARKET_SOURCE_UNAVAILABLE");
                m.refs.add(ref);
                if (!"VERIFIED".equals(vector.path(ref).path("validation").textValue()))
                    throw new Gap("CORE_MARKET_SOURCE_UNAVAILABLE");
                JsonNode body = symbol(extras, "台股", code);
                quoteFreshness(body, f, model, true);
                verifyExactRadar(body, f);
                ObjectNode result = coreTiming(body, item.path("state"), f.facts().date(),
                        model.path("execution_policy").path("core_sell_guard_d174"));
                result = SrppNamedCashRotation.coreOverlay(model, code, "台股", f.facts().date(),
                        num(body.path("quote").get("price")), num(body.path("book").path("levels").path(0).get("bidPrice")), result);
                if (result.has("d223Reason")) {
                    String reason = result.path("d223Reason").asText();
                    m.receipt("D223:" + code, "D223_SELL_PRICE_CONDITION_PASSED_ORIGINAL_GATES_STILL_REQUIRED".equals(reason)
                            ? "PASS" : "BLOCK", reason, List.of("policy", ref));
                }
                for (String name : List.of("highWater", "pullbackPct", "overheatHits", "trendReversal", "timingPass")) {
                    JsonNode value = result.path(name);
                    m.fact(name, code, value.isBoolean() ? (value.asBoolean() ? ONE : ZERO) : num(value),
                            name.equals("highWater") ? "TWD" : name.equals("pullbackPct") ? "PERCENT" :
                                    name.equals("overheatHits") ? "COUNT" : "BOOLEAN");
                }
                m.receipt("D174:" + code, result.path("timingPass").asBoolean() ? "PASS" : "BLOCK",
                        result.path("reason").asText(), List.of("core-state", ref, "policy"));
            } catch (Gap gap) {
                m.missing(gap.getMessage() + ":" + code);
            }
        }
        return m.done();
    }

    private static final String CORE_CALENDAR_UNVERIFIED = "COMPLETED_KD_OR_OHLC_UNVERIFIED";

    private static LocalDate coreDate(JsonNode day, String reason) {
        if (!day.isTextual() || day.textValue().length() != 10) throw new Gap(reason);
        try {
            return LocalDate.parse(day.textValue());
        } catch (DateTimeException malformed) {
            throw new Gap(reason);
        }
    }

    /** The producer captures one continuous calendar prefix back from the day before the report. */
    private static List<String> coreSessions(JsonNode body, LocalDate date, LocalDate basis, int count) {
        if (!body.path("calendarVerified").isBoolean() || !body.path("calendarVerified").booleanValue()
                || !body.path("lookbackComplete").isBoolean()
                || !body.path("completedSessions").isArray() || count < 3
                || body.path("completedSessions").size() < count) throw new Gap(CORE_CALENDAR_UNVERIFIED);
        LocalDate start = coreDate(body.path("calendarCoverageStart"), CORE_CALENDAR_UNVERIFIED);
        LocalDate end = coreDate(body.path("calendarCoverageEnd"), CORE_CALENDAR_UNVERIFIED);
        if (!end.equals(date.minusDays(1)) || start.isAfter(end) || start.isAfter(basis))
            throw new Gap(CORE_CALENDAR_UNVERIFIED);
        JsonNode unknown = body.path("calendarUnknownDate");
        if (body.path("lookbackComplete").booleanValue()) {
            if (!unknown.isNull()) throw new Gap(CORE_CALENDAR_UNVERIFIED);
        } else if (!coreDate(unknown, CORE_CALENDAR_UNVERIFIED).equals(start.minusDays(1))) {
            throw new Gap(CORE_CALENDAR_UNVERIFIED);
        }
        List<String> sessions = new ArrayList<>();
        LocalDate previous = null;
        for (JsonNode session : body.path("completedSessions")) {
            LocalDate day = coreDate(session, CORE_CALENDAR_UNVERIFIED);
            if (day.isBefore(start) || day.isAfter(end) || (previous != null && !day.isAfter(previous)))
                throw new Gap(CORE_CALENDAR_UNVERIFIED);
            sessions.add(day.toString());
            previous = day;
        }
        return sessions;
    }

    public static ObjectNode coreTiming(JsonNode body,JsonNode state,LocalDate date,JsonNode policy){if(state==null||!state.isObject()||!compatibleCoreWatchFingerprint(policy,state.path("policy_sha256").asText())||!state.path("stock_code").asText().equals(body.path("symbol").asText())||!"台股".equals(state.path("market").asText())||state.path("evidence_sha256").asText().isBlank())throw new Gap("WATCH_STATE_UNVERIFIED");String compatibility=SrppRadarPolicy.decisionFailure(body.path("radar"));if(compatibility!=null)throw new Gap(compatibility);JsonNode q=body.path("quote"),radar=body.path("radar").path("stock"),ind=radar.path("extendedIndicators");if(!"台股".equals(body.path("market").asText())||!"台股".equals(q.path("market").asText())||!"台股".equals(radar.path("market").asText()))throw new Gap("EXACT_SELECTOR_MISMATCH");if(!"LIVE".equals(q.path("quoteStatus").asText())||!date.toString().equals(q.path("tradingDate").asText())||!radar.path("dataComplete").asBoolean())throw new Gap("EXACT_RADAR_UNVERIFIED");BigDecimal currentHigh=required(q.get("highPrice")),bid=num(body.path("book").path("levels").path(0).get("bidPrice"));if(!positive(bid))throw new Gap("SELL_BID_UNVERIFIED");LocalDate basis=coreDate(state.path("basis_date"),"WATCH_STATE_UNVERIFIED"),highDate=coreDate(state.path("high_date"),"WATCH_STATE_UNVERIFIED"),armed=coreDate(state.path("armed_date"),"WATCH_STATE_UNVERIFIED");if(armed.isAfter(highDate)||highDate.isAfter(basis)||basis.isAfter(date))throw new Gap("WATCH_STATE_UNVERIFIED");int lookbackCount=policy.path("kd_corporate_action_lookback").asInt();List<String>sessions=coreSessions(body,date,basis,lookbackCount);Set<String>non=strings(policy.path("non_distributing_symbols"));Map<LocalDate,BigDecimal>events;
        try{events=events(body,date,non);}catch(DateTimeException malformed){throw new Gap("DIVIDEND_HISTORY_UNVERIFIED");}BigDecimal high=required(state.get("high_water")).subtract(cashAfter(events,basis));Map<String,JsonNode>daily=rows(body.path("daily"),"tradingDate");for(String day:sessions){LocalDate d=LocalDate.parse(day);if(d.isBefore(basis))continue;JsonNode row=daily.get(day);if(row==null||!row.path("trusted").asBoolean())throw new Gap("COMPLETED_KD_OR_OHLC_UNVERIFIED");BigDecimal candidate=required(row.get("highPrice")).subtract(cashAfter(events,d));if(candidate.compareTo(high)>0){high=candidate;highDate=d;}}if(currentHigh.compareTo(high)>0){high=currentHigh;highDate=date;}if(high.signum()<=0)throw new Gap("WATCH_PRICE_BASIS_UNVERIFIED");List<String>confirmation=sessions.subList(sessions.size()-3,sessions.size());Map<String,JsonNode>byInd=rows(body.path("indicators"),"tradingDate");BigDecimal[]ks=new BigDecimal[3],ds=new BigDecimal[3];for(int i=0;i<3;i++){JsonNode row=byInd.get(confirmation.get(i));if(row==null)throw new Gap("COMPLETED_KD_OR_OHLC_UNVERIFIED");ks[i]=domain(row.get("k"),ZERO,HUNDRED);ds[i]=domain(row.get("d"),ZERO,HUNDRED);}LocalDate lookback=LocalDate.parse(sessions.get(sessions.size()-lookbackCount));if(events.entrySet().stream().anyMatch(v->v.getKey().isAfter(lookback)&&v.getValue().signum()>0))throw new Gap("KD_CORPORATE_ACTION_BASIS_UNVERIFIED");boolean after=LocalDate.parse(confirmation.get(1)).isAfter(highDate),weak=ks[0].compareTo(ks[1])>0&&ks[1].compareTo(ks[2])>0&&ks[2].compareTo(ds[2])<0&&ds[2].compareTo(ds[1])<0&&domain(radar.get("kValue"),ZERO,HUNDRED).compareTo(domain(radar.get("dValue"),ZERO,HUNDRED))<0;BigDecimal pullback=div(high.subtract(bid),high);boolean compatible=strings(policy.path("compatible_sell_actions")).contains(radar.path("action").asText())&&strings(policy.path("compatible_sell_actions")).contains(radar.path("candidateAction").asText());String lowPointReason=lowPointSellReason(body,policy,ks[2],ds[2]);String highZoneReason=lowPointReason==null?highZoneSellReason(body,policy,ds[2]):null;String ordinaryReason;try{ordinaryReason=OrdinaryEquitySellGate.reason(body.path("symbol").asText(),"台股",policy,ks[2],ds[2],radar);}catch(IllegalArgumentException invalid){throw new Gap(invalid.getMessage());}String reason=ordinaryReason!=null?ordinaryReason:lowPointReason!=null?lowPointReason:highZoneReason!=null?highZoneReason:!compatible?"RADAR_SELL_CONFLICT":!after||!weak?"WAIT_CONFIRMED_TREND_REVERSAL":pullback.compareTo(required(policy.get("pullback_fraction")))<0?"HIGH_WATER_PULLBACK_NOT_MET":"CONFIRMED_REVERSAL_AND_PULLBACK";ObjectNode out=F.objectNode();out.put("highWater",dec(high));out.put("pullbackPct",dec(pullback.multiply(HUNDRED)));out.put("overheatHits",overheatRadar(radar,ind,policy));out.put("trendReversal",after&&weak);out.put("timingPass",reason.equals("CONFIRMED_REVERSAL_AND_PULLBACK"));out.put("reason",reason);return out;}
    /** D208 changes execution eligibility, never the retained observation identity. */
    static String stableCoreWatchFingerprint(JsonNode policy) {
        if (!policy.isObject()) return null;
        ObjectNode stable = F.objectNode();
        for (String key : List.of("decision", "scope", "arming", "non_distributing_symbols")) {
            if (!policy.hasNonNull(key)) return null;
            stable.set(key, policy.get(key));
        }
        return SrppJcs.sha256Hex(numericJson(stable));
    }
    private static boolean compatibleCoreWatchFingerprint(JsonNode policy, String actual) {
        String stable = stableCoreWatchFingerprint(policy);
        if (stable == null) return false;
        ObjectNode priorD210Policy = policy.deepCopy();
        priorD210Policy.remove("ordinary_equity_high_sell_d211");
        ObjectNode priorD208Policy = priorD210Policy.deepCopy();
        priorD208Policy.remove("high_zone_reversal_d209");
        ObjectNode preD208Policy = priorD208Policy.deepCopy();
        preD208Policy.remove("low_point_sell_protection_d208");
        return actual.equals(stable)
            || actual.equals(SrppJcs.sha256Hex(numericJson(policy)))
            || actual.equals(SrppJcs.sha256Hex(numericJson(priorD210Policy)))
            || actual.equals(SrppJcs.sha256Hex(numericJson(priorD208Policy)))
            || actual.equals(SrppJcs.sha256Hex(numericJson(preD208Policy)));
    }

    /** Same D208 veto as the original Python calculator; no order, state write or emergency bypass. */
    private static String lowPointSellReason(JsonNode body, JsonNode policy, BigDecimal completedK,
                                             BigDecimal completedD) {
        if (!"00919".equals(body.path("symbol").asText())) return null;
        JsonNode cfg = policy.path("low_point_sell_protection_d208"), stock = body.path("radar").path("stock");
        try {
            if (!cfg.isObject() || !cfg.path("enabled").isBoolean() || !cfg.path("enabled").asBoolean()
                    || !"D-208".equals(cfg.path("decision").asText()) || !"台股".equals(cfg.path("market").asText())
                    || !cfg.path("symbols").isArray() || cfg.path("symbols").size() != 1
                    || !"00919".equals(cfg.path("symbols").get(0).asText())
                    || !"台股".equals(body.path("market").asText()))
                throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
            BigDecimal threshold = domain(cfg.get("minimum_kd_exclusive"), ZERO, HUNDRED);
            if (threshold.compareTo(new BigDecimal("50")) != 0) throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
            BigDecimal liveK = domain(stock.get("kValue"), ZERO, HUNDRED), liveD = domain(stock.get("dValue"), ZERO, HUNDRED);
            JsonNode fields = stock.path("extendedIndicators");
            BigDecimal rsi = domain(fields.get("rsi5"), ZERO, HUNDRED), wr = domain(fields.get("wr9"), ZERO, HUNDRED);
            BigDecimal bias = required(fields.get("bias10")), position = domain(stock.get("week52Position"), ZERO, ONE);
            BigDecimal lowRsi = domain(cfg.get("rsi5_at_or_below"), ZERO, HUNDRED);
            BigDecimal highWr = domain(cfg.get("wr9_at_or_above"), ZERO, HUNDRED);
            BigDecimal lowBias = required(cfg.get("bias10_at_or_below"));
            BigDecimal lowPosition = domain(cfg.get("week52_position_at_or_below"), ZERO, ONE);
            boolean blocked = completedK.compareTo(threshold) <= 0 || completedD.compareTo(threshold) <= 0
                || liveK.compareTo(threshold) <= 0 || liveD.compareTo(threshold) <= 0
                || rsi.compareTo(lowRsi) <= 0 || wr.compareTo(highWr) >= 0
                || bias.compareTo(lowBias) <= 0 || position.compareTo(lowPosition) <= 0;
            JsonNode stateValues = cfg.path("blocked_radar_states");
            if (!stateValues.isArray()) throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
            Set<String> states = new HashSet<>();
            for (JsonNode value : stateValues) {
                if (!value.isTextual()) throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
                states.add(value.asText());
            }
            for (String key : List.of("action", "candidateAction", "timingState", "counterTrendState")) {
                // Python set membership rejects dict/list rather than coercing
                // them to an empty string. Missing/null and scalar semantics stay unchanged.
                if (stock.path(key).isContainerNode()) throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
                blocked |= states.contains(stock.path(key).asText());
            }
            List<String> text = new ArrayList<>();
            for (String key : List.of("timingLabel", "counterTrendLabel"))
                if (stock.path(key).isTextual()) text.add(stock.path(key).asText());
            if (stock.has("reasons")) {
                if (!stock.path("reasons").isArray()) throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
                for (JsonNode value : stock.path("reasons")) {
                    if (!value.isTextual()) throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
                    text.add(value.asText());
                }
            }
            blocked |= text.stream().anyMatch(value -> value.contains("低檔") || value.contains("超賣") || value.contains("反彈觀察"));
            return blocked ? "D208_LOW_POINT_SELL_BLOCKED" : null;
        } catch (Gap invalid) {
            throw new Gap("D208_LOW_POINT_EVIDENCE_UNVERIFIED");
        }
    }

    /** D209 is a necessary high-zone condition; K need not remain above 80. */
    private static String highZoneSellReason(JsonNode body, JsonNode policy, BigDecimal completedD) {
        if (!"00919".equals(body.path("symbol").asText())) return null;
        JsonNode cfg = policy.path("high_zone_reversal_d209");
        try {
            if (!cfg.isObject() || !"D-209".equals(cfg.path("decision").asText())
                    || !cfg.path("enabled").isBoolean() || !cfg.path("enabled").asBoolean()
                    || !"台股".equals(cfg.path("market").asText()) || !"台股".equals(body.path("market").asText())
                    || !cfg.path("symbols").isArray() || cfg.path("symbols").size() != 1
                    || !"00919".equals(cfg.path("symbols").get(0).asText())
                    || !cfg.path("k_may_be_below_80").isBoolean() || !cfg.path("k_may_be_below_80").asBoolean()
                    || !cfg.path("requires_existing_d174_confirmation").isBoolean()
                    || !cfg.path("requires_existing_d174_confirmation").asBoolean())
                throw new Gap("D209_HIGH_ZONE_EVIDENCE_UNVERIFIED");
            BigDecimal threshold = domain(cfg.get("minimum_d_inclusive"), ZERO, HUNDRED);
            if (threshold.compareTo(new BigDecimal("80")) != 0) throw new Gap("D209_HIGH_ZONE_EVIDENCE_UNVERIFIED");
            BigDecimal liveD = domain(body.path("radar").path("stock").get("dValue"), ZERO, HUNDRED);
            return completedD.compareTo(threshold) < 0 || liveD.compareTo(threshold) < 0
                ? "D209_HIGH_ZONE_SELL_BLOCKED" : null;
        } catch (Gap invalid) {
            throw new Gap("D209_HIGH_ZONE_EVIDENCE_UNVERIFIED");
        }
    }

    /** D175 same-row identity and source age; volume is converted exactly, never floored. */
    public static String quoteFreshness(JsonNode body,DecisionInputCapturePort.Frozen f,JsonNode model,boolean finalStage){
        JsonNode q=body.path("quote"),p=model.path("execution_policy").path("bond_trade_price_policy").path("quote_freshness_policy");
        if(!body.path("symbol").asText().equals(q.path("stockCode").asText())||!body.path("market").asText().equals(q.path("market").asText())
                ||!f.facts().date().toString().equals(q.path("tradingDate").asText())||!"LIVE".equals(q.path("quoteStatus").asText())
                ||!q.path("closed").isBoolean()||q.path("closed").asBoolean()||!q.path("source").isTextual()
                ||q.path("source").asText().isBlank()||!positive(num(q.get("price"))))throw new Gap("LIVE_QUOTE_IDENTITY_UNVERIFIED");
        Instant updated=instant(q.path("updatedAt")),asOf=f.facts().capturedAt();
        ZoneId taipei=ZoneId.of("Asia/Taipei");
        if(updated.isAfter(asOf)||!updated.atZone(taipei).toLocalDate().equals(f.facts().date())
                ||!asOf.atZone(taipei).toLocalDate().equals(f.facts().date()))throw new Gap("LIVE_QUOTE_TIMESTAMP_UNVERIFIED");
        if(lowVolumeTrade(body,f.facts().slot(),p))return "EARLY_TRADED_PRICE_NO_AGE_LIMIT";
        int minutes=p.path(finalStage?"default_final_limit_max_minutes":"default_acquisition_max_minutes").asInt();
        if(minutes<=0||Duration.between(updated,asOf).compareTo(Duration.ofMinutes(minutes))>0)throw new Gap("LIVE_QUOTE_STALE");
        return "LIVE_QUOTE_FRESH";
    }
    static boolean lowVolumeTrade(JsonNode body,String slot,JsonNode policy){
        if(!"台股".equals(body.path("market").asText()))return false;
        JsonNode q=body.path("quote");
        BigDecimal lots=num(q.get("volume"));
        if(lots==null)return false;
        if("SHARES".equals(body.path("volumeUnit").asText()))lots=lots.divide(THOUSAND);
        else if(!"LOTS".equals(body.path("volumeUnit").asText()))return false;
        return DailyDecisionCalculator.lowVolumeTrade(slot,lots,num(policy.get("early_volume_below_lots")),num(q.get("price")),num(q.get("previousClose")));
    }
    private static Instant instant(JsonNode node){try{return Instant.parse(node.asText());}catch(DateTimeException absent){try{return OffsetDateTime.parse(node.asText()).toInstant();}catch(DateTimeException local){try{return LocalDateTime.parse(node.asText()).atZone(ZoneId.of("Asia/Taipei")).toInstant();}catch(DateTimeException invalid){throw new Gap("SOURCE_TIMESTAMP_UNVERIFIED");}}}}
    static void verifyExactRadar(JsonNode body,DecisionInputCapturePort.Frozen f){JsonNode radar=body.path("radar"),stock=radar.path("stock");if(!body.path("symbol").asText().equals(stock.path("stockCode").asText())||!body.path("market").asText().equals(stock.path("market").asText())||!f.facts().date().toString().equals(stock.path("asOfDate").asText())||!"LIVE".equals(stock.path("quoteStatus").asText())||!stock.path("dataComplete").asBoolean()||radar.path("ruleVersion").asText().isBlank()||!SrppRadarPolicy.supportsVersion(radar))throw new Gap("EXACT_RADAR_UNVERIFIED");String compatibility=SrppRadarPolicy.decisionFailure(radar);if(compatibility!=null)throw new Gap(compatibility);Instant at=instant(radar.path("generatedAt"));if(at.isAfter(f.facts().capturedAt())||Duration.between(at,f.facts().capturedAt()).compareTo(Duration.ofHours(1))>0)throw new Gap("EXACT_RADAR_UNVERIFIED");}
    record Row(LocalDate date,BigDecimal value){}
    static List<Row> adjustedWindow(JsonNode body,LocalDate date,int count,Set<String>non,String field){if(count<1||!body.path("calendarVerified").asBoolean())throw new Gap("COMPLETED_CLOSES_UNVERIFIED");List<String>sessions=stringsOrdered(body.path("completedSessions"));if(sessions.size()<count)throw new Gap("COMPLETED_CLOSES_UNVERIFIED");List<String>wanted=sessions.subList(sessions.size()-count,sessions.size());Map<String,JsonNode>byDate=rows(body.path("daily"),"tradingDate");Map<LocalDate,BigDecimal>events=events(body,date,non);List<Row>out=new ArrayList<>();for(String day:wanted){LocalDate d=LocalDate.parse(day);JsonNode row=byDate.get(day);if(!d.isBefore(date)||row==null||!row.path("trusted").asBoolean())throw new Gap("COMPLETED_CLOSES_UNVERIFIED");BigDecimal value=required(row.get(field)).subtract(cashAfter(events,d));if(value.signum()<=0)throw new Gap("ADJUSTED_CLOSE_NONPOSITIVE");out.add(new Row(d,value));}return out;}
    private static List<Row> adjustedAvailable(JsonNode body,LocalDate date,int count,Set<String>non,String field){List<String>sessions=stringsOrdered(body.path("completedSessions"));if(sessions.isEmpty())throw new Gap("TRADING_CALENDAR_UNVERIFIED");Map<String,JsonNode>byDate=rows(body.path("daily"),"tradingDate");Map<LocalDate,BigDecimal>events=events(body,date,non);List<Row>out=new ArrayList<>();for(String day:sessions.subList(Math.max(0,sessions.size()-count),sessions.size())){JsonNode row=byDate.get(day);if(row==null)continue;if(!row.path("trusted").asBoolean())throw new Gap("PRICE_HISTORY_UNVERIFIED");BigDecimal value=num(row.get(field));if(value!=null)out.add(new Row(LocalDate.parse(day),value.subtract(cashAfter(events,LocalDate.parse(day)))));}return out;}
    private static Map<LocalDate,BigDecimal> events(JsonNode body,LocalDate date,Set<String>non){Map<LocalDate,BigDecimal>out=new TreeMap<>();if(non.contains(body.path("symbol").asText()))return out;JsonNode events=body.path("dividends");if(!events.isArray()||events.isEmpty())throw new Gap("DIVIDEND_HISTORY_UNVERIFIED");for(JsonNode row:events){if(!body.path("symbol").asText().equals(row.path("stockCode").asText())||!body.path("market").asText().equals(row.path("market").asText())||row.path("source").asText().isBlank())throw new Gap("DIVIDEND_HISTORY_UNVERIFIED");String ex=row.path("exDividendDate").asText();if(ex.isBlank())throw new Gap("DIVIDEND_HISTORY_UNVERIFIED");LocalDate day=LocalDate.parse(ex);BigDecimal cash=required(row.get("cashDividend")),stock=num(row.get("stockDividend"));if(cash.signum()<0||stock!=null&&stock.signum()!=0||!row.path("exRightsDate").isMissingNode()&&!row.path("exRightsDate").isNull())throw new Gap("STOCK_DIVIDEND_ADJUSTMENT_UNSUPPORTED");if(!day.isAfter(date)){BigDecimal old=out.putIfAbsent(day,cash);if(old!=null&&old.compareTo(cash)!=0)throw new Gap("DISTRIBUTION_CONFLICT");}}return out;}
    private static BigDecimal cashAfter(Map<LocalDate,BigDecimal>events,LocalDate date){return events.entrySet().stream().filter(e->e.getKey().isAfter(date)).map(Map.Entry::getValue).reduce(ZERO,BigDecimal::add);}
    private static JsonNode lastIndicators(JsonNode body){List<String>sessions=stringsOrdered(body.path("completedSessions"));if(sessions.isEmpty())throw new Gap("INDICATORS_UNVERIFIED");JsonNode row=rows(body.path("indicators"),"tradingDate").get(sessions.getLast());if(row==null)throw new Gap("INDICATORS_UNVERIFIED");return row;}
    private static int overheat(JsonNode ind){return overheat(ind,NullNode.instance);}
    private static int overheat(JsonNode ind,JsonNode policy){BigDecimal k=domain(ind.get("k"),ZERO,HUNDRED),d=domain(ind.get("d"),ZERO,HUNDRED),rsi=domain(ind.get("rsi5"),ZERO,HUNDRED),bias=required(ind.get("bias10")),wr=domain(ind.get("wr9"),ZERO,HUNDRED);return(k.compareTo(kdThreshold(policy,"kd_overbought_k_greater_than","90"))>0&&d.compareTo(kdThreshold(policy,"kd_overbought_d_greater_than","80"))>0?1:0)+(rsi.compareTo(new BigDecimal("80"))>=0?1:0)+(bias.compareTo(new BigDecimal("8"))>=0?1:0)+(wr.compareTo(new BigDecimal("20"))<=0?1:0);}
    private static int overheatRadar(JsonNode radar,JsonNode ind){return overheatRadar(radar,ind,NullNode.instance);}
    private static int overheatRadar(JsonNode radar,JsonNode ind,JsonNode policy){ObjectNode n=F.objectNode();n.set("k",radar.path("kValue"));n.set("d",radar.path("dValue"));for(String key:List.of("rsi5","bias10","wr9"))n.set(key,ind.path(key));return overheat(n,policy);}
    private static BigDecimal kdThreshold(JsonNode policy,String key,String legacy){JsonNode value=policy.get(key);return value==null?new BigDecimal(legacy):domain(value,ZERO,HUNDRED);}
    private static JsonNode symbol(JsonNode extra,String market,String code){JsonNode n=extra.path("symbols").path(market+":"+code);if(n.isMissingNode())n=extra.path("market:"+market+":"+code);if(n.isMissingNode())throw new Gap("SYMBOL_SOURCE_UNAVAILABLE");return n;}
    private static Map<String,JsonNode> rows(JsonNode array,String key){Map<String,JsonNode>out=new TreeMap<>();for(JsonNode row:array)if(out.put(row.path(key).asText(),row)!=null)throw new Gap("DUPLICATE_SOURCE_DATE");return out;}
    private static BigDecimal holdingValue(DecisionInputCapturePort.Frozen f,String code,String market){return holdingValue(f.input().path("sources").path("assets"),code,market);}
    private static BigDecimal holdingValue(JsonNode assets,String code,String market){BigDecimal total=ZERO;for(JsonNode h:assets.path("liveAssets").path("stocks"))if(code.equals(h.path("stockCode").asText())&&market.equals(h.path("market").asText()))total=total.add(required(h.get("liveValue")));return total;}
    static ObjectNode leg(String symbol,String market,String strategy,String status,String action,Integer lots){ObjectNode n=F.objectNode();n.put("symbol",symbol);n.put("market",market);n.putNull("broker");n.putNull("subaccount");n.put("strategy",strategy);n.put("status",status);n.put("action",action);if(lots==null)n.putNull("lots");else n.put("lots",lots);if(lots==null)n.put("units","0");else n.putNull("units");for(String field:List.of("limitPrice","amount","fees","netProfitSpace","rankingReason"))n.putNull(field);n.put("currency",market.equals("台股")?"TWD":"USD");n.putArray("blockingReasons");n.putArray("receipts");return n;}
    static ObjectNode receipt(String rule,String status,String reason,List<String>refs){ObjectNode n=F.objectNode();n.put("ruleId",rule);n.put("calculatorVersion",VERSION);n.put("status",status);n.put("reason",reason);n.putNull("scope");ArrayNode r=n.putArray("inputRefs");new TreeSet<>(refs).forEach(r::add);n.putArray("values");return n;}
    static ObjectNode fact(String name,String subject,BigDecimal value,String unit){return fact(name,subject,value,unit,"FIELD_SOURCE_UNVERIFIED");}
    /** A null value is UNAVAILABLE with the caller's exact reason; a present value is EXACT with a null reason. */
    static ObjectNode fact(String name,String subject,BigDecimal value,String unit,String nullReason){ObjectNode n=F.objectNode();n.put("name",name);if(subject==null)n.putNull("subject");else n.put("subject",subject);amount(n,"value",value);n.put("unit",unit);n.put("quality",value==null?"UNAVAILABLE":"EXACT");if(value==null)n.put("reason",nullReason);else n.putNull("reason");return n;}
    static final class M {final ObjectNode node=F.objectNode();final ArrayNode facts,legs,ranking,receipts;final SortedSet<String>missing=new TreeSet<>(),refs=new TreeSet<>();M(String id,String scope,List<String>sources){node.put("moduleId",id);node.put("formulaVersion",VERSION);node.putArray("scope").add(scope);ObjectNode data=node.putObject("data");facts=data.putArray("facts");legs=data.putArray("legs");ranking=data.putArray("ranking");data.put("eventEvidenceIntegrationStatus","NOT_BOUND");receipts=node.putArray("receipts");refs.addAll(sources);}void fact(String name,String subject,BigDecimal value,String unit){facts.add(SrppReportModuleCalculator.fact(name,subject,value,unit));if(value==null)missing(name+(subject==null?"":":"+subject));}void fact(String name,String subject,BigDecimal value,String unit,String nullReason){facts.add(SrppReportModuleCalculator.fact(name,subject,value,unit,nullReason));if(value==null)missing(nullReason+(subject==null?"":":"+subject));}void missing(String reason){missing.add(reason);}void receipt(String rule,String status,String reason,List<String>sources){receipts.add(SrppReportModuleCalculator.receipt(rule,status,reason,sources));refs.addAll(sources);}void unimplemented(String scope,List<String>sources){missing("CALCULATOR_SCOPE_NOT_VERIFIED:"+scope);receipt(scope,"NOT_EVALUATED","CALCULATOR_SCOPE_NOT_VERIFIED",sources);}ObjectNode notEvaluated(String reason){node.put("status","NOT_EVALUATED");node.putArray("missing");node.putArray("reasonCodes").add(reason);ArrayNode in=node.putArray("inputRefs");refs.forEach(in::add);return node;}ObjectNode done(){boolean any=java.util.stream.StreamSupport.stream(facts.spliterator(),false).anyMatch(n->!n.path("value").isNull())||!legs.isEmpty();node.put("status",missing.isEmpty()?"COMPLETE":any?"PARTIAL":"UNAVAILABLE");ArrayNode ms=node.putArray("missing"),rs=node.putArray("reasonCodes"),in=node.putArray("inputRefs");missing.forEach(ms::add);missing.forEach(rs::add);refs.forEach(in::add);return node;}}
    private static BigDecimal num(JsonNode n){if(n==null||n.isNull()||n.isMissingNode())return null;if(!n.isNumber()&&!n.isTextual())return null;try{return new BigDecimal(n.asText());}catch(NumberFormatException invalid){return null;}}
    private static BigDecimal required(JsonNode n){BigDecimal value=num(n);if(value==null)throw new Gap("REQUIRED_NUMERIC_SOURCE_UNAVAILABLE");return value;}
    private static BigDecimal required(BigDecimal n){if(n==null)throw new Gap("REQUIRED_NUMERIC_SOURCE_UNAVAILABLE");return n;}
    private static BigDecimal domain(JsonNode n,BigDecimal low,BigDecimal high){BigDecimal value=required(n);if(value.compareTo(low)<0||value.compareTo(high)>0)throw new Gap("INDICATOR_DOMAIN_INVALID");return value;}
    private static BigDecimal sum(JsonNode rows,String key){if(!rows.isArray())throw new IllegalArgumentException("ASSET_DETAIL_MISSING");BigDecimal out=ZERO;for(JsonNode row:rows)out=out.add(required(row.get(key)));return out;}
    private static boolean equal(BigDecimal a,BigDecimal b){return a!=null&&b!=null&&a.compareTo(b)==0;}
    private static BigDecimal div(BigDecimal a,BigDecimal b){if(b.signum()<=0)throw new Gap("DIVISION_BASE_UNVERIFIED");return a.divide(b,MC);}
    static String dec(BigDecimal value){return value.signum()==0?"0":value.stripTrailingZeros().toPlainString();}
    private static void amount(ObjectNode n,String key,BigDecimal value){if(value==null)n.putNull(key);else n.put(key,dec(value));}
    private static boolean positive(BigDecimal value){return value!=null&&value.signum()>0;}
    private static boolean verified(Evidence evidence){return evidence!=null&&evidence.verified();}
    private static boolean transit(JsonNode d){return d.path("currency").asText().startsWith("TRANSIT_")||d.path("depositType").asText().startsWith("TRANSIT_");}
    private static boolean term(JsonNode d){return Set.of("TERM","TERM_DEPOSIT","定存","定期存款").contains(d.path("depositType").asText())||d.path("depositType").asText().contains("TERM");}
    private static BigDecimal original(JsonNode d){String c=d.path("currency").asText();return c.equals("TWD")||c.equals("TRANSIT_TWD")?num(d.get("amount")):num(d.get("originalAmount"));}
    private static Set<String> strings(JsonNode n){return new TreeSet<>(stringsOrdered(n));}
    private static List<String> stringsOrdered(JsonNode n){List<String>out=new ArrayList<>();n.forEach(v->out.add(v.asText()));return out;}
    private static String market(String code){return Set.of("VOO","VT","SGOV","GOOGL").contains(code)||code.matches("[A-Z.]+")?"美股":"台股";}
    private static String numericJson(JsonNode n){if(n.isObject()){List<String>keys=new ArrayList<>();n.fieldNames().forEachRemaining(keys::add);Collections.sort(keys);List<String>parts=new ArrayList<>();for(String key:keys)parts.add(TextNode.valueOf(key).toString()+": "+numericJson(n.get(key)));return "{"+String.join(", ",parts)+"}";}if(n.isArray()){List<String>parts=new ArrayList<>();n.forEach(v->parts.add(numericJson(v)));return "["+String.join(", ",parts)+"]";}if(n.isNumber())return n.isIntegralNumber()?n.asText():n.decimalValue().stripTrailingZeros().toPlainString();return n.toString();}
    private static final class Gap extends IllegalArgumentException{Gap(String message){super(message);}}
}
