package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.repository.*;
import com.steven.assets.service.*;
import com.steven.assets.service.srpp.decision.DecisionInputCaptureAdapter.MarketReads;
import org.springframework.transaction.PlatformTransactionManager;
import com.steven.assets.srpp.SrppJcs;
import com.steven.assets.srpp.SrppTime;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import java.time.*;
import java.util.*;

/** Canonical DB/cache reads only; never logs into a broker, refreshes a cache, or reads L0 again. */
@Component
public final class SrppReportExtraCaptureAdapter implements SrppReportExtraCapturePort {
    private final MarketReads optional = new MarketReads();
    @Autowired void isolateOptionalReads(PlatformTransactionManager manager) { optional.configure(manager); }

    private final PriceQueryService prices;private final MarketDataService market;private final TradingRadarService radar;
    private final StockPriceHistoryRepository history;private final StockDividendHistoryRepository dividends;
    private final TechnicalIndicatorService indicators;private final ObjectMapper mapper;private final ExchangeRateHistoryRepository fxHistory;
    public SrppReportExtraCaptureAdapter(PriceQueryService prices,MarketDataService market,TradingRadarService radar,
            StockPriceHistoryRepository history,StockDividendHistoryRepository dividends,TechnicalIndicatorService indicators,ObjectMapper mapper){
        this(prices,market,radar,history,dividends,indicators,mapper,null,null,new DistributionAdjustedPriceService());
    }
    private final VooCompletedEvidenceReader vooEvidence;
    private final DistributionAdjustedPriceService priceAdjustment;

    private final SrppStrategyAccountCapture strategy;
    public SrppReportExtraCaptureAdapter(PriceQueryService prices,MarketDataService market,TradingRadarService radar,
            StockPriceHistoryRepository history,StockDividendHistoryRepository dividends,TechnicalIndicatorService indicators,ObjectMapper mapper,ExchangeRateHistoryRepository fxHistory,
            VooCompletedEvidenceReader vooEvidence, DistributionAdjustedPriceService priceAdjustment){
        this(prices,market,radar,history,dividends,indicators,mapper,fxHistory,vooEvidence,priceAdjustment,null);
    }
    @Autowired
    public SrppReportExtraCaptureAdapter(PriceQueryService prices,MarketDataService market,TradingRadarService radar,
            StockPriceHistoryRepository history,StockDividendHistoryRepository dividends,TechnicalIndicatorService indicators,ObjectMapper mapper,ExchangeRateHistoryRepository fxHistory,
            VooCompletedEvidenceReader vooEvidence, DistributionAdjustedPriceService priceAdjustment, SrppStrategyAccountCapture strategy){
        this.strategy = strategy;
        this.prices=prices;this.market=market;this.radar=radar;this.history=history;this.dividends=dividends;this.indicators=indicators;this.mapper=mapper;this.fxHistory=fxHistory;
        this.vooEvidence=vooEvidence;this.priceAdjustment=priceAdjustment;
    }
    public ExtraCapture capture(long ownerId,LocalDate date,String slot,Instant at,JsonNode model,JsonNode assets,JsonNode frozenSources){
        ObjectNode sources=JsonNodeFactory.instance.objectNode(),vector=JsonNodeFactory.instance.objectNode();
        SortedSet<String> universe=new TreeSet<>();
        model.path("detailed_target_allocation_2027").fieldNames().forEachRemaining(c->{if(!Set.of("TWD_term_deposits","demand_deposits_and_cash").contains(c))universe.add(market(c)+":"+c);});
        assets.path("snapshot").path("stocks").forEach(h->{String m=h.path("market").asText(),c=h.path("stockCode").asText();if(Set.of("台股","美股").contains(m)&&!c.isBlank())universe.add(m+":"+c);});
        JsonNode e=model.path("execution_policy");for(String key:List.of("short_term_opportunity_d171","bond_short_term_opportunity_d185"))e.path(key).path("symbols").forEach(c->universe.add("台股:"+c.asText()));
        JsonNode named=e.path("named_cash_rotation_d223");if(named.path("enabled").asBoolean())for(String key:List.of("buy_symbol","sell_symbol"))if(!named.path(key).asText().isBlank())universe.add("台股:"+named.path(key).asText());
        Map<String,List<LocalDate>> calendarSessions=new HashMap<>();Map<String,Boolean> calendarQuality=new HashMap<>(),calendarComplete=new HashMap<>();Map<String,LocalDate>calendarStart=new HashMap<>(),calendarUnknown=new HashMap<>();
        for (String m : List.of("台股", "美股")) {
            List<LocalDate> dates = new ArrayList<>();
            LocalDate start = null, unknown = null;
            for (int offset = 1; offset <= MarketDataService.TW_REPORT_CALENDAR_LOOKBACK_DAYS; offset++) {
                LocalDate day = date.minusDays(offset);
                Optional<Boolean> flag = "台股".equals(m)
                        ? market.isTwReportTradingDayCachedOnly(day, date)
                        : market.isTradingDayCachedOnly(m, day);
                if (flag.isEmpty()) {
                    unknown = day;
                    break;
                }
                start = day;
                if (flag.get()) dates.add(day);
            }
            Collections.reverse(dates);
            calendarSessions.put(m, dates);
            calendarQuality.put(m, start != null);
            calendarComplete.put(m, unknown == null);
            calendarStart.put(m, start);
            calendarUnknown.put(m, unknown);
        }
        List<com.steven.assets.model.ExchangeRateHistory> d215FxRows=null;
        Set<String> reused=new HashSet<>();model.path("execution_policy").path("bond_price_selection_d195").path("strategic_symbols").forEach(c->reused.add(c.asText()));
        for(String key:universe){String m=key.substring(0,key.indexOf(':')),code=key.substring(key.indexOf(':')+1);ObjectNode body=JsonNodeFactory.instance.objectNode();body.put("market",m);body.put("symbol",code);body.put("volumeUnit","SHARES");
            if (VooCompletedEvidence.SYMBOL.equals(code) && VooCompletedEvidence.MARKET.equals(m)) {
                captureVerifiedVoo(body, ownerId, date, at);
                try {
                    if (fxHistory != null && d215FxRows == null) {
                        d215FxRows = fxHistory.findByCurrencyAndRateDateBetweenOrderByRateDateAsc(
                                "USD", date.minusYears(2), date.minusDays(1));
                    }
                    captureVooFx(body, at, calendarSessions.get("台股"), frozenSources, d215FxRows);
                } catch (RuntimeException unavailable) {
                    body.putObject("usdFxPurchase").put("evaluated", false)
                            .put("reason", "D222_FX_SELECTION_CONTEXT_UNAVAILABLE");
                }
                String id = "market:" + key;
                sources.set(id, body);
                SourceQuality quality = assess(body, date, at, model);
                source(vector, id, body, at, quality.coverage(), quality.validation());
                continue;
            }
            boolean reuse="台股".equals(m)&&reused.contains(code)&&frozenSources.has("daily:"+code);
            if(reuse){
                JsonNode q=frozenSources.path("quote:"+code);
                body.set("volumeUnit",q.get("rawVolumeUnit"));
                body.set("quote",q.path("rawQuote"));body.set("nav",q.path("rawNav"));body.set("book",frozenSources.path("book:"+code));body.set("radar",frozenSources.path("radar:"+code));body.set("dividends",frozenSources.path("dividends:"+code));body.set("daily",frozenSources.path("daily:"+code).deepCopy());for(JsonNode row:body.path("daily")){if(row instanceof ObjectNode object){boolean trusted=false;try{trusted=prices.isTrustedClose(mapper.treeToValue(row,StockPriceHistory.class));}catch(Exception invalid){}object.put("trusted",trusted);}}body.set("indicators",JsonNodeFactory.instance.arrayNode());}
            List<com.steven.assets.model.StockDividendHistory> currentDividends=null;
            if(reuse){currentDividends=optional.read(() -> dividends.findByStockSinceYear(code,m,date.getYear()-2));
                if(!financialDividends(currentDividends,model,code,date)
                        ||!json(currentDividends).equals(body.path("dividends")))body.putNull("dividends");}
            List<StockPriceHistory> rows=reuse?List.of():optional.read(() -> history.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(code,m,date.minusDays(730),date.minusDays(1)));
            if(!reuse){
            if (rows == null) rows = List.of();
            ArrayNode daily=body.putArray("daily");for(var row:rows){ObjectNode n=(ObjectNode)json(row);n.put("trusted",MarketReads.trusted(prices,row));daily.add(n);}
            try{body.set("quote",json(prices.getLiveBatch(Set.of(new PriceQueryService.PriceKey(code,m)),Map.of(new PriceQueryService.PriceKey(code,m),rows)).getOrDefault(new PriceQueryService.PriceKey(code,m),Optional.empty()).orElse(null)));}catch(RuntimeException absent){body.putNull("quote");}
            try{body.set("nav",json(prices.getEtfNav(code,m).orElse(null)));}catch(RuntimeException absent){body.putNull("nav");}
            if("台股".equals(m))try{body.set("book",json(market.getQuoteDetail(code,m)));}catch(RuntimeException absent){body.putNull("book");}else body.putNull("book");
            try{body.set("radar",json(radar.getStockDetailForOwner(ownerId,code,m)));}catch(RuntimeException absent){body.putNull("radar");}
            var dividendRows=optional.read(() -> dividends.findByStockSinceYear(code,m,date.getYear()-2));
            if(financialDividends(dividendRows,model,code,date))body.set("dividends",json(dividendRows));
            else body.putNull("dividends");
            if(Set.of("0050","00881","VT","00865B","00719B","00697B").contains(code)){
                if (rows.isEmpty() || dividendRows == null) {
                    body.put("priceOnlyBasisStatus","UNAVAILABLE").put("adjustedBasisStatus","UNAVAILABLE");
                } else try{
                    List<StockPriceHistory> desc=new ArrayList<>(rows);desc.sort(Comparator.comparing(StockPriceHistory::getTradingDate).reversed());
                    var adjustment=new DistributionAdjustedPriceService();
                    var priceOnly=adjustment.priceReturnBasis(desc,dividendRows,m);var totalReturn=adjustment.adjust(desc,dividendRows);
                    Set<LocalDate> trustedDates=new HashSet<>();for(var row:rows)if(MarketReads.trusted(prices,row))trustedDates.add(row.getTradingDate());
                    ArrayNode priceRows=body.putArray("priceOnlyDaily"),adjustedRows=body.putArray("adjustedDaily");
                    for(var row:priceOnly.rowsDesc()){ObjectNode raw=(ObjectNode)json(row);raw.put("trusted",trustedDates.contains(row.getTradingDate()));priceRows.add(raw);}
                    for(var row:totalReturn.rowsDesc()){ObjectNode raw=(ObjectNode)json(row);raw.put("trusted",trustedDates.contains(row.getTradingDate()));adjustedRows.add(raw);}
                    body.put("priceOnlyBasis",m.equals("台股")?"TW_SPLIT_STOCK_PRICE":"STORED_PRICE_ONLY").put("priceOnlyBasisStatus","AVAILABLE").put("adjustedBasisStatus","AVAILABLE");

                }catch(Exception unavailable){body.put("priceOnlyBasisStatus","UNAVAILABLE").put("adjustedBasisStatus","UNAVAILABLE");}
            }
            // Existing business indicator-series computes from canonical persisted rows; no vendor IO.
            try{body.set("indicators",json(indicators.indicatorSeries(code,m,date.minusDays(730),date.minusDays(1))));}catch(RuntimeException absent){body.set("indicators",JsonNodeFactory.instance.arrayNode());}
            }
            // Task 625: reused D-195 bonds carry only 100 frozen daily rows; one extra canonical read feeds the price-only exception basis.
            if(reuse&&D215_PRICE_ONLY_BONDS.contains(code)){
                List<StockPriceHistory> canonical=optional.read(() -> history.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(code,m,date.minusDays(730),date.minusDays(1)));
                if (currentDividends == null || canonical == null) body.put("priceOnlyBasisStatus","UNAVAILABLE");
                else try{
                    priceOnly(body,canonical,currentDividends,m);
                }catch(Exception unavailable){body.put("priceOnlyBasisStatus","UNAVAILABLE");}
            }
            if(D215_FX_CODES.contains(code)){
                try{
                    if(fxHistory==null)body.putObject("usdFxPurchase").put("evaluated",false);
                    else {
                        if(d215FxRows==null)d215FxRows=fxHistory.findByCurrencyAndRateDateBetweenOrderByRateDateAsc("USD",date.minusYears(2),date.minusDays(1));
                        var rate=mapper.treeToValue(frozenSources.path("fx"),UsdTwdLiveRateService.LiveRate.class);
                        List<LocalDate> tw=calendarSessions.get("台股");LocalDate completedTw=tw.isEmpty()?null:tw.getLast();
                        var context=UsdFxPurchaseContext.forAsset(code,m,"台股".equals(m)?"TWD":"USD",UsdFxPurchaseContext.live(rate,at,completedTw,d215FxRows,null));
                        body.set("usdFxPurchase",json(SrppReportD215FxPreference.orderChecked(context,d215FxRows)));
                    }
                }catch(Exception fxUnavailable){body.putObject("usdFxPurchase").put("evaluated",false).put("reason","D215_FX_CONTEXT_UNAVAILABLE");}
            }
            ArrayNode sessions=body.putArray("completedSessions");calendarSessions.get(m).forEach(d->sessions.add(d.toString()));body.put("calendarVerified",calendarQuality.get(m));body.put("lookbackComplete",calendarComplete.get(m));if(calendarStart.get(m)==null)body.putNull("calendarCoverageStart");else body.put("calendarCoverageStart",calendarStart.get(m).toString());body.put("calendarCoverageEnd",date.minusDays(1).toString());if(calendarUnknown.get(m)==null)body.putNull("calendarUnknownDate");else body.put("calendarUnknownDate",calendarUnknown.get(m).toString());
            if(SrppZeroTargetHighZoneExitCalculator.current(model)&&m.equals("台股")&&body.path("book").isObject()){
                ObjectNode regular=(ObjectNode)body.path("book");if(!regular.has("volumeUnit"))regular.put("volumeUnit","LOTS");if(!regular.has("bookType"))regular.put("bookType","REGULAR");
            }
            String sourceId="market:"+key;sources.set(sourceId,body);SourceQuality quality=assess(body,date,Instant.now(),model);source(vector,sourceId,body,at,quality.coverage(),quality.validation());
        }
        String exitKey = SrppZeroTargetHighZoneExitCalculator.STATE;
        if (strategy != null && SrppStrategyAccountRules.enabled(model)) {
            String policyHash = frozenSources.path("policy").path("bundleHash").asText();
            if (SrppTwBearHistory.applies(date)) {
                ObjectNode bear = strategy.bearHistory(ownerId, date, policyHash, at);
                String coverage = bear.path("coverage").asText();
                sources.set(SrppTwBearHistory.KEY, bear);
                source(vector, SrppTwBearHistory.KEY, bear, at, coverage, "NONE".equals(coverage) ? "UNAVAILABLE" : "VERIFIED");
            }
            if (!frozenSources.has("topup-state")) {
                ObjectNode topup = strategy.topup(ownerId, date, assets, policyHash);
                sources.set("topup-state", topup);
                String coverage = topup.path("coverage").asText();
                source(vector,"topup-state",topup,at,coverage,"NONE".equals(coverage) ? "UNAVAILABLE" : "VERIFIED");
            }
            if (SrppZeroTargetHighZoneExitCalculator.current(model) && !frozenSources.has(exitKey)) {
                ObjectNode exits = strategy.exitState(ownerId, date, model, assets, policyHash);
                sources.set(exitKey, exits);
                source(vector,exitKey,exits,at,exits.path("coverage").asText(),"UNAVAILABLE");
            }
        }
        for(String id:List.of("payroll","tax","core-state","global-pace","regime","short-sleeve","us-tactical","dca-identity","topup-state","report-reservations")){if(frozenSources.has(id)||sources.has(id))continue;ObjectNode unavailable=sources.putObject(id);unavailable.put("status","UNAVAILABLE");unavailable.put("reason",id.toUpperCase(Locale.ROOT).replace('-','_')+"_CANONICAL_SOURCE_UNAVAILABLE");source(vector,id,unavailable,at,"NONE","UNAVAILABLE");}
        if(SrppZeroTargetHighZoneExitCalculator.current(model)&&!frozenSources.has(exitKey)&&!sources.has(exitKey)){
            ObjectNode unavailable=JsonNodeFactory.instance.objectNode().put("verified",false).put("coverage","NONE").put("status","UNAVAILABLE").put("ownerUserId",ownerId).put("tradingDate",date.toString()).put("policyBundleSha256",frozenSources.path("policy").path("bundleHash").asText()).put("source_ref","CANONICAL_SOURCE_UNAVAILABLE").put("reason","D236_ZERO_TARGET_EXIT_STATE_CANONICAL_SOURCE_UNAVAILABLE");sources.set(SrppZeroTargetHighZoneExitCalculator.STATE,unavailable);source(vector,SrppZeroTargetHighZoneExitCalculator.STATE,unavailable,at,"NONE","UNAVAILABLE");
        }
        Instant completedAt=Instant.now();vector.forEach(v->((ObjectNode)v).put("capturedAt",completedAt.toString()));return new ExtraCapture(sources,vector);
    }
    private static final Set<String> D215_FX_CODES=Set.of("VT","00865B","00719B","00697B"),D215_PRICE_ONLY_BONDS=Set.of("00865B","00719B","00697B");
    private void captureVerifiedVoo(ObjectNode body, long ownerId, LocalDate date, Instant at) {
        body.putNull("quote").putNull("radar").putNull("nav").putNull("book").putNull("dividends");
        body.putArray("daily");
        body.putArray("indicators");
        body.putArray("completedSessions");
        body.put("calendarVerified", false).put("lookbackComplete", false)
                .putNull("calendarCoverageStart").putNull("calendarCoverageEnd").putNull("calendarUnknownDate");
        body.put("priceOnlyBasisStatus", "UNAVAILABLE").put("adjustedBasisStatus", "UNAVAILABLE")
                .put("adjustedBasisReason", SrppReportMediumDipCalculator.ADJUSTED_PRICE_BASIS_UNAVAILABLE);
        VooCompletedEvidence receipt;
        try {
            receipt = vooEvidence == null ? null : vooEvidence.load(at);
            if (receipt == null || !receipt.completedDate().isBefore(date))
                throw new IllegalArgumentException(VooCompletedEvidence.UNAVAILABLE);
        } catch (VooCompletedEvidenceReader.RecordedFailure currentFailure) {
            body.put("completedEvidenceReason", currentFailure.getMessage());
            return;
        } catch (RuntimeException unavailable) {
            body.put("completedEvidenceReason", VooCompletedEvidence.INVALID.equals(unavailable.getMessage())
                    ? VooCompletedEvidence.INVALID : VooCompletedEvidence.UNAVAILABLE);
            return;
        }
        var rows = receipt.rawRowsAsc();
        var dividendRows = receipt.dividendRows();
        body.set("quote", json(receipt.quote()));
        ArrayNode dividends = body.putArray("dividends");
        for (var row : dividendRows) dividends.add(((ObjectNode) json(row))
                .put("exDividendDate", row.getExDividendDate().toString()));
        writeVerifiedVooRows(body, "daily", rows);
        body.put("completedEvidenceSha256", receipt.sha256());
        body.put("calendarVerified", true).put("calendarCoverageStart", receipt.sessions().getFirst().toString())
                .put("calendarCoverageEnd", receipt.completedDate().toString())
                .put("calendarUnknownDate", receipt.sessions().getFirst().minusDays(1).toString());
        var sessions = body.withArray("completedSessions");
        receipt.sessions().forEach(day -> sessions.add(day.toString()));

        try {
            // Same raw bars, still subject to the existing D-222 FX exception's price-only guards.
            var priceOnly = priceAdjustment.priceReturnBasis(rows.reversed(), dividendRows, VooCompletedEvidence.MARKET);
            writeVerifiedVooRows(body, "priceOnlyDaily", priceOnly.rowsDesc());
            body.put("priceOnlyBasis", "STORED_PRICE_ONLY").put("priceOnlyBasisStatus", "AVAILABLE");
        } catch (RuntimeException unavailable) {
            body.remove("priceOnlyDaily");
        }
        try {
            var totalReturn = priceAdjustment.adjustVerifiedVoo(receipt);
            writeVerifiedVooRows(body, "adjustedDaily", totalReturn.rowsDesc());
            body.put("adjustedBasisStatus", "AVAILABLE").remove("adjustedBasisReason");
        } catch (RuntimeException unavailable) {
            body.remove("adjustedDaily");
            return;
        }
        try {
            var detail = radar.getCompletedVooDetailForOwner(ownerId, receipt);
            var stock = detail == null ? null : detail.stock();
            if (stock == null || !receipt.completedDate().toString().equals(stock.asOfDate())
                    || !"VERIFIED_CLOSE".equals(stock.quoteStatus()) || stock.price() == null
                    || receipt.quote().price().compareTo(stock.price()) != 0) {
                body.put("radarUnavailableReason", "VOO_COMPLETED_RADAR_UNAVAILABLE");
            } else {
                body.set("radar", json(detail));
                if (!stock.dataComplete()) body.put("radarUnavailableReason", "VOO_COMPLETED_RADAR_INPUT_INCOMPLETE");
                if (stock.weeklyIndicators() == null || stock.weeklyIndicators().completedWeeks() == null
                        || stock.weeklyIndicators().completedWeeks() < RadarInputAssembler.MIN_COMPLETED_WEEKS) {
                    body.put("radarWeeklyUnavailableReason", "VOO_RADAR_WEEKLY_WARMUP_INSUFFICIENT");
                }
            }
        } catch (RuntimeException unavailable) {
            body.put("radarUnavailableReason", "VOO_COMPLETED_RADAR_UNAVAILABLE");
        }
    }

    private void writeVerifiedVooRows(ObjectNode body, String field, List<StockPriceHistory> basisRows) {
        ArrayNode array = body.putArray(field);
        for (var row : basisRows) array.add(((ObjectNode) json(row))
                .put("tradingDate", row.getTradingDate().toString()).put("trusted", true));
    }

    private void captureVooFx(ObjectNode body, Instant at, List<LocalDate> twSessions, JsonNode frozenSources,
                              List<com.steven.assets.model.ExchangeRateHistory> fxRows) {
        try {
            if (fxHistory == null) {
                body.putObject("usdFxPurchase").put("evaluated", false);
                return;
            }
            var rate = mapper.treeToValue(frozenSources.path("fx"), UsdTwdLiveRateService.LiveRate.class);
            LocalDate completedTw = twSessions.isEmpty() ? null : twSessions.getLast();
            body.set("usdFxPurchase", json(UsdFxPurchaseContext.forAsset("VOO", "美股", "USD",
                    UsdFxPurchaseContext.live(rate, at, completedTw, fxRows, null))));
        } catch (Exception unavailable) {
            body.putObject("usdFxPurchase").put("evaluated", false)
                    .put("reason", "D222_FX_SELECTION_CONTEXT_UNAVAILABLE");
        }
    }

    /** Price-only (split-adjusted, no cash dividend) completed rows for the D-215 exception basis; trusted flag per canonical row. */
    private void priceOnly(ObjectNode body,List<StockPriceHistory> rows,List<com.steven.assets.model.StockDividendHistory> dividendRows,String m){
        List<StockPriceHistory> desc=new ArrayList<>(rows);desc.sort(Comparator.comparing(StockPriceHistory::getTradingDate).reversed());
        var basis=new DistributionAdjustedPriceService().priceReturnBasis(desc,dividendRows,m);
        writePriceRows(body, "priceOnlyDaily", basis.rowsDesc(), rows);
        body.put("priceOnlyBasis", m.equals("台股") ? "TW_SPLIT_STOCK_PRICE" : "STORED_PRICE_ONLY")
                .put("priceOnlyBasisStatus", "AVAILABLE");
    }

    private void writePriceRows(ObjectNode body, String field, List<StockPriceHistory> basisRows,
                                List<StockPriceHistory> originalRows) {
        Set<LocalDate> trusted = new HashSet<>();
        for (var row : originalRows) if (MarketReads.trusted(prices,row)) trusted.add(row.getTradingDate());
        ArrayNode result = body.putArray(field);
        for (var row : basisRows) {
            ObjectNode raw = (ObjectNode) json(row);
            raw.put("trusted", trusted.contains(row.getTradingDate()));
            result.add(raw);
        }
    }

    public record SourceQuality(String coverage,String validation){}
    /** Composite validation proves captured identity and provenance; each calculator still checks its own horizon/age/gates. */
    public static SourceQuality assess(JsonNode body,LocalDate date,Instant at,JsonNode model){
        String symbol=body.path("symbol").asText(),market=body.path("market").asText();JsonNode quote=body.path("quote"),radar=body.path("radar"),stock=radar.path("stock");
        boolean known=body.path("calendarVerified").asBoolean()&&body.path("completedSessions").isArray()&&!body.path("completedSessions").isEmpty()&&body.path("daily").isArray()&&!body.path("daily").isEmpty();
        String expectedQuoteDate=date.toString();if("美股".equals(market)&&body.path("completedSessions").isArray()&&!body.path("completedSessions").isEmpty())expectedQuoteDate=body.path("completedSessions").get(body.path("completedSessions").size()-1).asText();
        boolean fullRadar = "台股".equals(market) && "009826".equals(symbol)
                ? BooleanNode.TRUE.equals(stock.path("dataComplete")) : stock.path("dataComplete").asBoolean();
        boolean valid = known && body.path("dividends").isArray() && !symbol.isBlank()
                && Set.of("台股", "美股").contains(market)
                && symbol.equals(quote.path("stockCode").asText()) && market.equals(quote.path("market").asText())
                && !quote.path("source").asText().isBlank()
                && Set.of("LIVE", "VERIFIED_CLOSE").contains(quote.path("quoteStatus").asText())
                && positive(quote.path("price")) && quote.path("closed").isBoolean()
                && validTime(quote.path("updatedAt").asText(), at) && expectedQuoteDate.equals(quote.path("tradingDate").asText())
                && symbol.equals(stock.path("stockCode").asText()) && market.equals(stock.path("market").asText())
                && expectedQuoteDate.equals(stock.path("asOfDate").asText()) && !radar.path("ruleVersion").asText().isBlank()
                && SrppRadarPolicy.supportsVersion(radar) && validTime(radar.path("generatedAt").asText(), at)
                && (fullRadar || verifiedListingHistory(body, date, at, model));
        Set<String> sessionDates=new HashSet<>(),dailyDates=new HashSet<>();try{for(JsonNode session:body.path("completedSessions")){String day=session.asText();valid&=LocalDate.parse(day).isBefore(date)&&sessionDates.add(day);}for(JsonNode row:body.path("daily")){String day=row.path("tradingDate").asText();valid&=LocalDate.parse(day).isBefore(date)&&dailyDates.add(day)&&row.path("trusted").isBoolean()&&positive(row.path("closePrice"));if(row.hasNonNull("stockCode"))valid&=symbol.equals(row.path("stockCode").asText());if(row.hasNonNull("market"))valid&=market.equals(row.path("market").asText());}}catch(RuntimeException malformed){valid=false;}
        boolean complete=valid&&fullRadar&&body.path("lookbackComplete").asBoolean(true)&&dailyDates.containsAll(sessionDates)&&body.path("dividends").isArray()&&body.path("indicators").isArray()&&!body.path("indicators").isEmpty();if("台股".equals(market))complete&=body.path("book").path("available").asBoolean()&&body.path("book").path("levels").size()==5&&positive(body.path("nav").path("nav"));
        return new SourceQuality(!known?"NONE":complete?"COMPLETE":"PARTIAL",valid?"VERIFIED":"UNAVAILABLE");
    }

    private static final LocalDate LISTING_009826 = LocalDate.of(2026, 8, 3);
    private static final LocalDate FIRST_BUILD_009826 = LocalDate.of(2026, 11, 2);

    /** D-143 build ceiling only. Keep dataComplete=false and never claim a full radar or a verified annual MA. */
    private static boolean verifiedListingHistory(JsonNode body, LocalDate date, Instant at, JsonNode model) {
        if (!"台股".equals(body.path("market").textValue()) || !"009826".equals(body.path("symbol").textValue())
                || date.isBefore(FIRST_BUILD_009826)) return false;
        var cadence = SrppSatelliteBuildPolicy.parse(SrppSatelliteBuildPolicy.cadence(model));
        if (cadence.isEmpty()) return false;
        JsonNode lots = cadence.get().policy009826();
        String[] window = lots.path("window").textValue().split(" to ");
        if (!FIRST_BUILD_009826.toString().equals(window[0]) || !window[0].equals(lots.path("earliest_buy_date").textValue())
                || date.isAfter(LocalDate.parse(window[1]))) return false;
        JsonNode q = body.path("quote"), radar = body.path("radar"), stock = radar.path("stock");
        try {
            return BooleanNode.FALSE.equals(stock.path("dataComplete"))
                    && "TW_RULES_V28".equals(radar.path("ruleVersion").textValue())
                    && "EVIDENCE_GATE_V2".equals(radar.path("actionPolicyVersion").textValue())
                    && SrppRadarPolicy.decisionFailure(radar) == null
                    && "NO_TRADE".equals(stock.path("action").textValue())
                    && "NO_TRADE".equals(stock.path("candidateAction").textValue())
                    && stock.path("annualMa").isNull() && "UNAVAILABLE".equals(stock.path("annualConfirmation").textValue())
                    && positive(stock.path("weeklyMa")) && positive(stock.path("monthlyMa")) && positive(stock.path("quarterlyMa"))
                    && inKdRange(stock.path("kValue")) && inKdRange(stock.path("dValue"))
                    && q.path("source").isTextual() && "LIVE".equals(q.path("quoteStatus").textValue())
                    && !q.path("closed").booleanValue() && "LIVE".equals(stock.path("quoteStatus").textValue())
                    && q.path("updatedAt").equals(stock.path("priceUpdatedAt"))
                    && sameNumber(q.path("price"), stock.path("price"))
                    && recent(q.path("updatedAt"), date, at) && recent(radar.path("generatedAt"), date, at)
                    && body.path("dividends").isEmpty()
                    && listingDatesMatch(body, date, stock.path("dailyCandle"));
        } catch (DateTimeException | NumberFormatException invalid) {
            return false;
        }
    }

    /** The capture calendar is built day by day from cached, verified TW sessions. No synthetic pre-listing bars. */
    private static boolean listingDatesMatch(JsonNode body, LocalDate date, JsonNode candle) {
        JsonNode rows = body.path("daily");
        if (!BooleanNode.TRUE.equals(body.path("calendarVerified")) || !BooleanNode.TRUE.equals(body.path("lookbackComplete"))
                || !body.path("calendarUnknownDate").isNull()
                || !date.minusDays(1).toString().equals(body.path("calendarCoverageEnd").textValue())
                || rows.size() < 61 || rows.size() > 240) return false;
        LocalDate start = LocalDate.parse(body.path("calendarCoverageStart").asText());
        if (start.isAfter(LISTING_009826)) return false;
        LocalDate previous = null;
        int index = 0;
        for (JsonNode session : body.path("completedSessions")) {
            LocalDate day = LocalDate.parse(session.asText());
            if (!day.toString().equals(session.textValue()) || day.isBefore(start) || !day.isBefore(date)
                    || previous != null && !day.isAfter(previous)) return false;
            previous = day;
            if (day.isBefore(LISTING_009826)) continue;
            if (index == 0 && !day.equals(LISTING_009826)) return false;
            JsonNode row = rows.path(index++);
            if (!session.equals(row.path("tradingDate")) || !BooleanNode.TRUE.equals(row.path("trusted"))
                    || !"台股".equals(row.path("market").textValue()) || !"009826".equals(row.path("stockCode").textValue())
                    || !positive(row.path("closePrice"))) return false;
        }
        JsonNode last = rows.path(rows.size() - 1);
        return index == rows.size() && last.path("tradingDate").equals(candle.path("asOfDate"))
                && sameNumber(last.path("closePrice"), candle.path("close"));
    }

    private static boolean inKdRange(JsonNode node) {
        BigDecimal value = new BigDecimal(node.asText());
        return value.signum() >= 0 && value.compareTo(BigDecimal.valueOf(100)) <= 0;
    }

    private static boolean sameNumber(JsonNode first, JsonNode second) {
        return new BigDecimal(first.asText()).compareTo(new BigDecimal(second.asText())) == 0;
    }

    private static boolean recent(JsonNode timestamp, LocalDate date, Instant at) {
        Instant value = quoteInstant(timestamp.asText());
        return value.atZone(SrppTime.TW_ZONE).toLocalDate().equals(date)
                && !value.isAfter(at) && Duration.between(value, at).compareTo(Duration.ofMinutes(5)) <= 0;
    }

    private static boolean financialDividends(List<com.steven.assets.model.StockDividendHistory> rows,JsonNode model,String code,LocalDate date){
        if(rows==null||!CanonicalDividendFinancialFacts.assess(rows).available())return false;
        try{CanonicalDividendFinancialFacts.assess(rows,date.minusDays(730),date).requireComparablePriceBasis();}
        catch(com.steven.assets.model.CanonicalDividendFinancialGuard.Unavailable unavailable){return false;}
        if(!rows.isEmpty())return true;
        for(String rule:List.of("daily_topup_tier_policy","short_term_opportunity_d171","bond_short_term_opportunity_d185","core_sell_guard_d174","strategic_buy_high_gate_d188"))
            for(JsonNode symbol:model.path("execution_policy").path(rule).path("non_distributing_symbols"))if(code.equals(symbol.asText()))return true;
        return false;
    }
    private static boolean positive(JsonNode n){try{return new BigDecimal(n.asText()).signum()>0;}catch(RuntimeException absent){return false;}}
    private static Instant quoteInstant(String time) {
        try { return Instant.parse(time); }
        catch (DateTimeException local) { return LocalDateTime.parse(time).atZone(SrppTime.TW_ZONE).toInstant(); }
    }
    private static boolean validTime(String time, Instant at) {
        try { return !quoteInstant(time).isAfter(at); }
        catch (DateTimeException absent) { return false; }
    }
    private JsonNode json(Object value){return SrppReportModuleCalculator.normalize(mapper.valueToTree(value));}
    private static void source(ObjectNode vector,String id,JsonNode body,Instant at,String coverage,String validation){ObjectNode n=vector.putObject(id);n.put("sourceId",id);n.put("revision",SrppJcs.hash(body));n.put("capturedAt",at.toString());n.put("sha256",SrppJcs.hash(body));n.put("coverage",coverage);n.put("validation",validation);}
    private static String market(String code){return Set.of("VOO","VT","SGOV","GOOGL").contains(code)||code.matches("[A-Z.]+")?"美股":"台股";}
}
