package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.model.StockDividendHistory;
import java.math.BigDecimal;
import com.steven.assets.dto.*;
import com.steven.assets.repository.*;
import com.steven.assets.service.*;
import com.steven.assets.service.srpp.PublishedSwaggerIdentity;
import com.steven.assets.service.srpp.report.SrppReportFixtures;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static com.steven.assets.service.srpp.us.UsReportFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class UsReportCaptureAdapterTest {
    private static final LocalDate COMPLETED = DAY.minusDays(3); // Monday session after the Friday close
    private static final String CODE = "GOOGL";
    private static final PriceQueryService.PriceKey KEY = new PriceQueryService.PriceKey(CODE, "美股");

    private static final class Capture {
        final StockPriceHistoryRepository history = mock(StockPriceHistoryRepository.class);
        final StockDividendHistoryRepository dividends = mock(StockDividendHistoryRepository.class);
        final UsCompletedPriceBasis reader = mock(UsCompletedPriceBasis.class);
        final UsCurrentSessionDividendEvidence current = mock(UsCurrentSessionDividendEvidence.class);
        final PriceQueryService prices = mock(PriceQueryService.class);
        final TradingRadarService radar = mock(TradingRadarService.class);
        final PriceQueryService.LivePrice live = new PriceQueryService.LivePrice(CODE, "Google", "美股",
                new BigDecimal("97"), null, null, null, null, null, null, new BigDecimal("99"), null,
                100L, DAY.toString(), AT.toString(), false, "NASDAQ", "LIVE");
        final TechnicalIndicatorService indicators = new TechnicalIndicatorService(history, prices,
                mock(TwseIndexDailyHistoryRepository.class), mock(UsIndexDailyHistoryRepository.class));
        final UsReportCaptureAdapter adapter;

        Capture() {
            var assets = mock(LatestAssetsService.class);
            when(assets.getLatestForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(
                    assets(), LatestAssetsDto.Response.class));
            var list = JsonNodeFactory.instance.objectNode();
            list.putArray("stocks");
            when(radar.getListForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(
                    list, TradingRadarDto.ListResponse.class));
            when(prices.getLiveBatch(anySet(), anyMap())).thenReturn(Map.of(KEY, Optional.of(live)));
            var swagger = mock(PublishedSwaggerIdentity.class);
            when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));
            adapter = new UsReportCaptureAdapter(assets, prices, radar, history, dividends, indicators, calendar(),
                    AUTHORITY, swagger, SrppReportFixtures.MAPPER, Clock.fixed(AT, ZoneOffset.UTC), null, reader,
                    new DistributionAdjustedPriceService(), current);
        }

        UsCurrentSessionDividendEvidence.Session pin(UsCompletedPriceBasis.Snapshot snapshot,
                                                     List<UsCompletedPriceBasis.CashEvent> cash) {
            when(reader.find(CODE, COMPLETED, AT)).thenReturn(new UsCompletedPriceBasis.Lookup(snapshot, null));
            var session = mock(UsCurrentSessionDividendEvidence.Session.class);
            when(session.cash()).thenReturn(cash);
            when(current.find(snapshot, DAY, AT)).thenReturn(Optional.of(session));
            return session;
        }

        UsReportCapturePort.Frozen freeze() {
            return adapter.capture(7, DAY, Set.of(CODE), null);
        }
    }

    private static JsonNode symbol(UsReportCapturePort.Frozen frozen) {
        return frozen.sources().at("/market/symbols/0");
    }

    @Test void rawHistoryMatchesChartAndWatchSubtractsOneDollarOnlyOnce() {
        var body = UsPriceBasisTestFixtures.body(CODE, COMPLETED);
        var bars = body.path("rows");
        int peak = bars.size() - 7;
        for (int i = bars.size() - 25; i < bars.size(); i++) {
            ((ObjectNode) bars.get(i)).put("open", "97").put("high", i == peak ? "101" : "99")
                    .put("low", "96").put("close", "98");
        }
        body.put("officialClose", "98");
        ((ObjectNode) body.at("/appliedCashEvents/0")).put("cash", "1");
        var snapshot = UsPriceBasisTestFixtures.snapshot(UsPriceBasisTestFixtures.rebindSources(body));
        var c = new Capture();
        var session = c.pin(snapshot, List.of());
        var frozen = c.freeze();
        verify(c.reader).find(CODE, COMPLETED, AT);
        verifyNoMoreInteractions(c.reader);
        verify(c.current).find(snapshot, DAY, AT);
        verify(c.radar).getUsReportDetailForOwner(7L, session, c.live);
        verify(c.radar, never()).getStockDetailForOwner(anyLong(), anyString(), anyString());
        verifyNoInteractions(c.history, c.dividends);
        JsonNode row = symbol(frozen);
        assertThat(row.path("historyTrusted").asBoolean()).isTrue();
        var history = row.path("priceHistory");
        var daily = row.at("/quote/marketData/chart/series/daily");
        assertThat(history).hasSize(bars.size());
        assertThat(daily.path("dates")).hasSize(bars.size());
        for (int i = 0; i < bars.size(); i++) {
            var raw = history.get(i);
            assertThat(raw.has("volume")).isFalse();
            assertThat(raw.path("tradingDate")).isEqualTo(daily.path("dates").get(i));
            assertThat(raw.path("closeSource").asText()).isEqualTo(snapshot.closeSource());
            for (String field : List.of("open", "high", "low", "close")) {
                assertThat(raw.path(field).decimalValue()).isEqualByComparingTo(bars.get(i).path(field).asText());
                assertThat(daily.path(field + "s").get(i).decimalValue()).isEqualByComparingTo(raw.path(field).decimalValue());
            }
            assertThat(daily.path("volumes").get(i).longValue()).isEqualTo(bars.get(i).path("volume").asLong());
        }
        var rawRows = snapshot.rawRowsAsc();
        var adjusted = new DistributionAdjustedPriceService().adjustVerifiedUs(snapshot).rowsDesc().reversed();
        var start = rawRows.getFirst().getTradingDate();
        var rawK = c.indicators.indicatorSeriesFromOrderedRows(rawRows, start).get(peak + 1).k();
        var expected = c.indicators.indicatorSeriesFromOrderedRows(adjusted, start).get(peak + 1);
        assertThat(expected.k()).isNotEqualByComparingTo(rawK);
        assertThat(daily.path("k").get(peak + 1).decimalValue()).isEqualByComparingTo(expected.k());
        assertThat(daily.path("d").get(peak + 1).decimalValue()).isEqualByComparingTo(expected.d());

        var state = state(7, "Codex", true);
        ((ObjectNode)state.wrapper().at("/ledger/states/GOOGL")).put("basis_date", "2026-10-01").put("high_water", "99");
        var publisher = new UsReportPublisher(mock(UsReportRepository.class), c.adapter, AUTHORITY, calendar());
        var saved = publisher.publish(scope(7, "Codex"), frozen, state, AT);
        var wire = UsReportEnvelopeValidator.validate(saved.content());
        var watch = wire.at("/modules/0/data/stateAfter/GOOGL");
        assertThat(watch.path("high_water").asText()).isEqualTo("100");
        assertThat(watch.path("high_date").asText()).isEqualTo(bars.get(peak).path("date").asText());
        assertThat(wire.at("/modules/0/data/results/0/timing_pass").asBoolean()).isFalse();
        assertThat(wire.path("tradeAuthorization").asBoolean()).isFalse();
        assertThat(wire.path("placesOrders").asBoolean()).isFalse();
        var legs = wire.at("/modules/2/data/legs");
        assertThat(legs).hasSize(1);
        var leg = legs.get(0);
        assertThat(leg.path("status").asText()).isEqualTo("BLOCKED");
        assertThat(leg.path("units").asText()).isEqualTo("0");
        assertThat(leg.path("planId").isNull()).isTrue();
        assertThat(leg.path("blockingReasons")).extracting(JsonNode::asText)
                .contains("D236_EXACT_RADAR_UNVERIFIED", "D236_SOURCE_UNAVAILABLE:zero-target-exit-state");
    }

    @Test void unknownSessionAndTodaysDividendBothPreventMixingLiveAndCompletedRadar() {
        var snapshot = UsPriceBasisTestFixtures.snapshot(CODE, COMPLETED);
        var cash = new UsCompletedPriceBasis.CashEvent(DAY, new BigDecimal("0.4084"), "NASDAQ.stocks");
        var c = new Capture();
        c.pin(snapshot, List.of(cash));
        var ex = symbol(c.freeze());
        assertThat(ex.path("radar").isNull()).isTrue();
        assertThat(ex.at("/quote/dividendHistory/rows")).hasSize(2);
        assertThat(ex.at("/quote/dividendHistory/rows/1/cashDividend").decimalValue()).isEqualByComparingTo(cash.cash());
        assertThat(ex.at("/quote/dividendHistory/rows/1/exDividendDate").asText()).isEqualTo(DAY.toString());
        assertThat(ex.at("/quote/dividendHistory/message").isNull()).isTrue();
        when(c.current.find(snapshot, DAY, AT)).thenReturn(Optional.empty());
        var unknown = symbol(c.freeze());
        assertThat(unknown.path("radar").isNull()).isTrue();
        assertThat(unknown.at("/quote/dividendHistory/source").isNull()).isTrue();
        assertThat(unknown.at("/quote/dividendHistory/message").asText()).isEqualTo(UsCurrentSessionDividendEvidence.UNVERIFIED);
        assertThat(unknown.path("reasonCodes")).extracting(JsonNode::asText)
                .contains("US_EXACT_RADAR_SOURCE_UNAVAILABLE", "US_DISTRIBUTION_HISTORY_UNVERIFIED");
        verify(c.radar, times(2)).getListForOwner(7L);
        verifyNoMoreInteractions(c.radar);
        verifyNoInteractions(c.history, c.dividends);
    }

    @Test void missingReceiptRetainsNoEventHistoryButAPositiveActionOrConflictBlocksLegacyRows() {
        var c = new Capture();
        var raw = StockPriceHistory.builder().stockCode(CODE).market("美股").tradingDate(COMPLETED)
                .closePrice(BigDecimal.TEN).closeSource("NASDAQ_REDIS_CLOSE").build();
        when(c.reader.find(CODE, COMPLETED, AT)).thenReturn(new UsCompletedPriceBasis.Lookup(null, UsCompletedPriceBasis.MISSING));
        when(c.prices.isTrustedClose(raw)).thenReturn(true);
        when(c.history.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(
                CODE, "美股", DAY.minusYears(2), DAY.minusDays(1))).thenReturn(List.of(raw));
        var noEvent = symbol(c.freeze());
        assertThat(noEvent.path("historyTrusted").asBoolean()).isTrue();
        assertThat(noEvent.at("/priceHistory/0/closeSource").asText()).isEqualTo(raw.getCloseSource());
        assertThat(noEvent.at("/quote/dividendHistory/message").asText()).isEqualTo("CANONICAL_DIVIDEND_HISTORY_UNVERIFIED");
        clearInvocations(c.history, c.radar);
        when(c.dividends.findByStockSinceYear(eq(CODE), eq("美股"), anyInt())).thenReturn(List.of(
                StockDividendHistory.builder().id(1L).stockCode(CODE).market("美股").sourceSnapshotId(1L)
                        .resolutionStatus("RESOLVED").canonicalDate(COMPLETED).exDividendDate(COMPLETED)
                        .cashDividend(BigDecimal.ONE).stockDividend(BigDecimal.ZERO).source("NASDAQ.stocks").build()));
        var missing = symbol(c.freeze());
        assertThat(missing.path("priceHistory")).isEmpty();
        assertThat(missing.path("historyTrusted").asBoolean()).isFalse();
        assertThat(missing.at("/quote/dividendHistory/message").asText()).isEqualTo("US_DIVIDEND_PRICE_BASIS_UNVERIFIED");
        when(c.reader.find(CODE, COMPLETED, AT)).thenReturn(new UsCompletedPriceBasis.Lookup(null, UsCompletedPriceBasis.CONFLICT));
        when(c.dividends.findByStockSinceYear(eq(CODE), eq("美股"), anyInt())).thenReturn(List.of());
        var conflict = symbol(c.freeze());
        assertThat(conflict.path("priceHistory")).isEmpty();
        assertThat(conflict.path("reasonCodes")).extracting(JsonNode::asText).contains(UsCompletedPriceBasis.CONFLICT);
        verifyNoInteractions(c.history, c.current);
        verify(c.radar, times(2)).getListForOwner(7L);
        verifyNoMoreInteractions(c.radar);
    }

    @Test void failedLookupDoesNotChangeAnotherSymbolsPinnedReceipt() {
        var c = new Capture();
        var snapshot = UsPriceBasisTestFixtures.snapshot(CODE, COMPLETED);
        c.pin(snapshot, List.of());
        when(c.reader.find("BAD", COMPLETED, AT)).thenThrow(new IllegalStateException("broken receipt"));
        var frozen = c.adapter.capture(7, DAY, Set.of("BAD", CODE), null);
        var rows = frozen.sources().at("/market/symbols");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).path("reasonCodes")).extracting(JsonNode::asText)
                .contains(UsCompletedPriceBasis.INVALID, "US_EXACT_RADAR_SOURCE_UNAVAILABLE");
        assertThat(rows.get(0).path("priceHistory")).isEmpty();
        assertThat(rows.get(1).at("/priceHistory/0/closeSource").asText()).isEqualTo(snapshot.closeSource());
        verify(c.reader).find("BAD", COMPLETED, AT);
        verify(c.reader).find(CODE, COMPLETED, AT);
        verifyNoMoreInteractions(c.reader);
        verifyNoInteractions(c.history, c.dividends);
    }

    @Test void positiveLegacySourceAndUnexplainedEmptyHistoryStayUnavailableInNewCapture(){
        var assets=mock(LatestAssetsService.class);when(assets.getLatestForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(assets(),LatestAssetsDto.Response.class));
        var radar=mock(TradingRadarService.class);ObjectNode list=JsonNodeFactory.instance.objectNode();list.putArray("stocks");
        when(radar.getListForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(list,TradingRadarDto.ListResponse.class));
        var prices=mock(PriceQueryService.class);var key=new PriceQueryService.PriceKey("GOOGL","美股");
        var live=new PriceQueryService.LivePrice("GOOGL","Google","美股",java.math.BigDecimal.TEN,java.math.BigDecimal.TEN,
                null,null,null,null,null,null,null,100L,DAY.toString(),AT.toString(),false,"NASDAQ","LIVE");
        when(prices.getLiveBatch(anySet(),anyMap())).thenReturn(Map.of(key,Optional.of(live)));
        var dividends=mock(StockDividendHistoryRepository.class);var swagger=mock(PublishedSwaggerIdentity.class);
        when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));
        var adapter=new UsReportCaptureAdapter(assets,prices,radar,mock(StockPriceHistoryRepository.class),dividends,
                mock(TechnicalIndicatorService.class),calendar(),AUTHORITY,swagger,SrppReportFixtures.MAPPER,Clock.fixed(AT,ZoneOffset.UTC));
        for(String quality:List.of("EMPTY","LEGACY","RESOLVED")){
            when(dividends.findByStockSinceYear(eq("GOOGL"),eq("美股"),anyInt())).thenReturn(!"EMPTY".equals(quality)?List.of(
                    com.steven.assets.model.StockDividendHistory.builder().stockCode("GOOGL").market("美股")
                            .id(1L).canonicalDate(DAY.minusDays(10)).exDividendDate(DAY.minusDays(10)).sourceSnapshotId(1L)
                            .source("NASDAQ").cashDividend(java.math.BigDecimal.ONE).stockDividend(java.math.BigDecimal.ZERO)
                            .resolutionStatus(quality).build()):List.of());
            var capture=adapter.capture(7,DAY,Set.of(),null);
            var rows=capture.sources().path("market").path("symbols");
            var google=java.util.stream.StreamSupport.stream(rows.spliterator(),false).filter(n->"GOOGL".equals(n.path("stockCode").asText())).findFirst().orElseThrow();
            var distribution=google.path("quote").path("dividendHistory");
            assertThat(distribution.path("source").isNull()).isTrue();
            assertThat(distribution.path("message").asText()).isEqualTo("RESOLVED".equals(quality)
                    ?"US_DIVIDEND_PRICE_BASIS_UNVERIFIED":"CANONICAL_DIVIDEND_HISTORY_UNVERIFIED");
            assertThat(distribution.path("rows")).isEmpty();
        }
    }
    @Test void nonNullStaleOrFutureAssetsCannotSupplyMoneyOrHoldingMembership(){for(Instant generated:List.of(AT.minusSeconds(301),AT.plusSeconds(1))){ObjectNode source=assets();source.put("generatedAt",generated.toString());var f=captureWithClock(source,Clock.fixed(AT,ZoneOffset.UTC));assertThat(f.sources().path("assets").isNull()).isTrue();assertThat(f.sourceVector().path("assets").path("validation").asText()).isEqualTo("UNAVAILABLE");assertThat(f.sources().path("us-tactical").path("total_assets_twd").isNull()).isTrue();assertThat(f.sources().path("universe").path("holdingSymbols")).isEmpty();assertThat(f.sources().path("universe").path("reasonCodes")).extracting(n->n.asText()).contains("ASSETS_CURRENT_ROUND_STALE");}}
    @Test void assetsAreRecheckedAtCaptureEndAndFiveMinuteBoundaryRemainsInclusive(){for(long seconds:List.of(300L,301L)){var calls=new java.util.concurrent.atomic.AtomicInteger();Clock clock=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return calls.getAndIncrement()==0?AT:AT.plusSeconds(seconds);}};var f=captureWithClock(assets(),clock);if(seconds==300){assertThat(f.sources().path("assets").isNull()).isFalse();assertThat(f.sources().path("universe").path("holdingSymbols")).extracting(n->n.asText()).containsExactly("GOOGL");}else{assertThat(f.sources().path("assets").isNull()).isTrue();assertThat(f.sourceVector().path("assets").path("coverage").asText()).isEqualTo("NONE");assertThat(f.sources().path("market").path("symbols")).isEmpty();assertThat(f.sources().path("us-tactical").path("candidates")).isEmpty();assertThat(f.sources().path("us-tactical").path("total_assets_twd").isNull()).isTrue();assertThat(f.sources().path("universe").path("symbols")).isEmpty();assertThat(f.sources().path("universe").path("reasonCodes")).extracting(n->n.asText()).contains("ASSETS_CURRENT_ROUND_STALE");}}}
    @Test void publishesSameOwnerPlanningSourceAndReadsOnlyTheBankCacheWhenPolicyEnablesIt(){
        var model=AUTHORITY.model().deepCopy();
        ((ObjectNode)model.path("execution_policy")).putObject("cathay_us_funding_planning").put("enabled",true);
        var authority=mock(com.steven.assets.service.srpp.report.SrppReportAuthority.class);
        when(authority.model()).thenReturn(model);when(authority.decision()).thenReturn(AUTHORITY.decision());
        var assets=mock(LatestAssetsService.class);
        when(assets.getLatestForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(assets(),LatestAssetsDto.Response.class));
        var rates=mock(UsdTwdLiveRateService.class);
        when(rates.getCachedLiveRate()).thenReturn(new UsdTwdLiveRateService.LiveRate("USD/TWD","USD","TWD",DAY,
                new java.math.BigDecimal("31"),new java.math.BigDecimal("32"),"BANK_OF_TAIWAN",AT.minusSeconds(1),null,"ACTIVE","LIVE"));
        var radar=mock(TradingRadarService.class);var prices=mock(PriceQueryService.class);
        when(prices.getLiveBatch(anySet(),anyMap())).thenReturn(Map.of());
        var swagger=mock(PublishedSwaggerIdentity.class);when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));
        var adapter=new UsReportCaptureAdapter(assets,prices,radar,mock(StockPriceHistoryRepository.class),
                mock(StockDividendHistoryRepository.class),mock(TechnicalIndicatorService.class),calendar(),authority,swagger,
                SrppReportFixtures.MAPPER,Clock.fixed(AT,ZoneOffset.UTC),rates);
        var frozen=adapter.capture(7,DAY,Set.of(),null);
        String id="cathay-funding-planning";var planning=frozen.sources().path(id);var receipt=frozen.sourceVector().path(id);
        assertThat(planning.path("ownerUserId").longValue()).isEqualTo(7);
        assertThat(planning.path("settledTwd").asText()).isEqualTo("100000");
        assertThat(planning.path("twdUpperBoundBeforeCommitments").asText()).isEqualTo("0");
        assertThat(planning.path("bankFx").path("buyRate").asText()).isEqualTo("31");
        assertThat(planning.path("executableBuyCapacity").isNull()).isTrue();
        assertThat(receipt.path("sha256").asText()).isEqualTo(com.steven.assets.srpp.SrppJcs.hash(planning));
        assertThat(receipt.path("coverage").asText()).isEqualTo("COMPLETE");
        verify(assets).getLatestForOwner(7);
        verify(rates).getCachedLiveRate();verifyNoMoreInteractions(rates);
    }

    private static UsReportCapturePort.Frozen captureWithClock(ObjectNode source,Clock clock){var assets=mock(LatestAssetsService.class);when(assets.getLatestForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(source,LatestAssetsDto.Response.class));var radar=mock(TradingRadarService.class);ObjectNode list=JsonNodeFactory.instance.objectNode();list.putArray("stocks");when(radar.getListForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(list,TradingRadarDto.ListResponse.class));var prices=mock(PriceQueryService.class);when(prices.getLiveBatch(anySet(),anyMap())).thenReturn(Map.of());var history=mock(StockPriceHistoryRepository.class);when(history.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(any(),any(),any(),any())).thenReturn(List.of());var swagger=mock(PublishedSwaggerIdentity.class);when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));var adapter=new UsReportCaptureAdapter(assets,prices,radar,history,mock(StockDividendHistoryRepository.class),mock(TechnicalIndicatorService.class),calendar(),AUTHORITY,swagger,SrppReportFixtures.MAPPER,clock);return adapter.capture(7,DAY,Set.of(),null);}
    @Test void nonNullButInvalidL0NeverRetainsAssetsMoneyOrHoldingMembership(){
        ObjectNode invalid=assets();invalid.put("generatedAt",Instant.now().toString());invalid.withObject("liveAssets").put("liveStockValue",9999);var assets=mock(LatestAssetsService.class);when(assets.getLatestForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(invalid,LatestAssetsDto.Response.class));var radar=mock(TradingRadarService.class);ObjectNode list=JsonNodeFactory.instance.objectNode();list.putArray("stocks");when(radar.getListForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(list,TradingRadarDto.ListResponse.class));var prices=mock(PriceQueryService.class);when(prices.getLiveBatch(anySet(),anyMap())).thenReturn(Map.of());var swagger=mock(PublishedSwaggerIdentity.class);when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));var adapter=new UsReportCaptureAdapter(assets,prices,radar,mock(StockPriceHistoryRepository.class),mock(StockDividendHistoryRepository.class),mock(TechnicalIndicatorService.class),calendar(),AUTHORITY,swagger,SrppReportFixtures.MAPPER);var f=adapter.capture(7,DAY,Set.of(),null);
        assertThat(f.sources().path("assets").isNull()).isTrue();assertThat(f.sourceVector().path("assets").path("coverage").asText()).isEqualTo("NONE");assertThat(f.sourceVector().path("assets").path("validation").asText()).isEqualTo("UNAVAILABLE");assertThat(f.sources().path("us-tactical").path("total_assets_twd").isNull()).isTrue();assertThat(f.sources().path("universe").path("holdingSymbols")).isEmpty();assertThat(f.sources().path("universe").path("coverage").asText()).isEqualTo("PARTIAL");assertThat(f.sources().path("universe").path("reasonCodes")).extracting(n->n.asText()).contains("ASSETS_L0_SOURCE_UNAVAILABLE");
    }
    @Test void capturesFullHoldingsRadarWatchUnionAndEachDetailExactlyOnceWithoutBook(){
        var assets=mock(LatestAssetsService.class);ObjectNode direct=assets();direct.put("generatedAt",Instant.now().toString());when(assets.getLatestForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(direct,LatestAssetsDto.Response.class));var prices=mock(PriceQueryService.class);when(prices.getLiveBatch(anySet(),anyMap())).thenReturn(Map.of());var radar=mock(TradingRadarService.class);ObjectNode list=JsonNodeFactory.instance.objectNode().put("ruleVersion","SYNTHETIC").put("actionPolicyVersion","EVIDENCE_GATE_V2").put("generatedAt",AT.toString());ArrayNode stocks=list.putArray("stocks");for(String code:List.of("RADAR1","RADAR2","GOOGL"))stocks.addObject().put("stockCode",code).put("market","美股");when(radar.getListForOwner(7)).thenReturn(SrppReportFixtures.MAPPER.convertValue(list,TradingRadarDto.ListResponse.class));when(radar.getStockDetailForOwner(eq(7L),anyString(),eq("美股"))).thenThrow(new NoSuchElementException("synthetic missing source"));var history=mock(StockPriceHistoryRepository.class);when(history.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(any(),any(),any(),any())).thenReturn(List.of());var dividends=mock(StockDividendHistoryRepository.class);var indicators=mock(TechnicalIndicatorService.class);var swagger=mock(PublishedSwaggerIdentity.class);when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));var adapter=new UsReportCaptureAdapter(assets,prices,radar,history,dividends,indicators,calendar(),AUTHORITY,swagger,SrppReportFixtures.MAPPER);
        var result=adapter.capture(7,DAY,Set.of("WATCH1"),null);assertThat(result.sources().path("universe").path("symbols")).extracting(n->n.asText()).containsExactly("GOOGL","RADAR1","RADAR2","WATCH1");assertThat(result.sources().path("market").path("symbols")).hasSize(4);assertThat(result.sources().path("us-tactical").path("candidates")).hasSize(4);for(String code:List.of("GOOGL","RADAR1","RADAR2","WATCH1"))verify(radar,times(1)).getStockDetailForOwner(7L,code,"美股");verify(radar,times(1)).getListForOwner(7);verifyNoMoreInteractions(radar);for(var row:result.sources().path("market").path("symbols"))for(String field:List.of("bidLevels","askLevels","quoteDetail"))assertThat(row.path("quote").has(field)).isFalse();
    }
    @Test void missingAssetsAndRadarCannotBeRepresentedAsCompleteEmptyUniverse(){var assets=mock(LatestAssetsService.class);when(assets.getLatestForOwner(7)).thenThrow(new NoSuchElementException("missing"));var radar=mock(TradingRadarService.class);when(radar.getListForOwner(7)).thenThrow(new NoSuchElementException("missing"));var prices=mock(PriceQueryService.class);when(prices.getLiveBatch(anySet(),anyMap())).thenReturn(Map.of());var swagger=mock(PublishedSwaggerIdentity.class);when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));var adapter=new UsReportCaptureAdapter(assets,prices,radar,mock(StockPriceHistoryRepository.class),mock(StockDividendHistoryRepository.class),mock(TechnicalIndicatorService.class),calendar(),AUTHORITY,swagger,SrppReportFixtures.MAPPER);var f=adapter.capture(7,DAY,Set.of(),null);assertThat(f.sources().path("universe").path("symbols")).isEmpty();assertThat(f.sources().path("universe").path("coverage").asText()).isEqualTo("PARTIAL");assertThat(f.sources().path("universe").path("reasonCodes")).extracting(n->n.asText()).contains("ASSETS_L0_SOURCE_UNAVAILABLE","US_RADAR_LIST_SOURCE_UNAVAILABLE");assertThat(f.sourceVector().path("assets").path("validation").asText()).isEqualTo("UNAVAILABLE");assertThat(f.sourceVector().path("us-tactical").path("validation").asText()).isEqualTo("UNAVAILABLE");assertThat(f.sources().path("us-tactical").path("reasonCodes")).isNotEmpty();}
}
