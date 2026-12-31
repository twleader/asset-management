package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.StockDividendHistory;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.repository.*;
import com.steven.assets.service.*;
import com.steven.assets.service.srpp.decision.DecisionPolicyAuthority;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SrppReportExtraCaptureAdapterTest {
    @Test void captureDoesNotPromoteEmptyOrLegacyDividendsWithoutAuthoredNonDistribution(){
        ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
        var prices=mock(PriceQueryService.class);var market=mock(MarketDataService.class);var radar=mock(TradingRadarService.class);
        var history=mock(StockPriceHistoryRepository.class);var dividends=mock(StockDividendHistoryRepository.class);
        when(market.isTradingDayCachedOnly(anyString(),any())).thenReturn(Optional.empty());
        ObjectNode model=mapper.createObjectNode();model.putObject("detailed_target_allocation_2027").put("2330",1);
        var adapter=new SrppReportExtraCaptureAdapter(prices,market,radar,history,dividends,mock(TechnicalIndicatorService.class),mapper);
        var empty=adapter.capture(7,LocalDate.parse("2026-10-08"),"12:00",Instant.now(),model,mapper.createObjectNode(),mapper.createObjectNode());
        assertThat(empty.sources().path("market:台股:2330").path("dividends").isNull()).isTrue();
        model.putObject("execution_policy").putObject("core_sell_guard_d174").putArray("non_distributing_symbols").add("2330");
        var exempt=adapter.capture(7,LocalDate.parse("2026-10-08"),"12:00",Instant.now(),model,mapper.createObjectNode(),mapper.createObjectNode());
        assertThat(exempt.sources().path("market:台股:2330").path("dividends").isArray()).isTrue();
        when(dividends.findByStockSinceYear(eq("2330"),anyString(),anyInt())).thenReturn(List.of(
                com.steven.assets.model.StockDividendHistory.builder().stockCode("2330").market("台股")
                        .source("nonblank-is-not-proof").cashDividend(java.math.BigDecimal.ONE).resolutionStatus("LEGACY").build()));
        var legacy=adapter.capture(7,LocalDate.parse("2026-10-08"),"12:00",Instant.now(),model,mapper.createObjectNode(),mapper.createObjectNode());
        assertThat(legacy.sources().path("market:台股:2330").path("dividends").isNull()).isTrue();
    }
    @Test void alreadyFrozenBondMarketSourcesAreReusedButDividendQualityIsRecheckedWithoutChangingFrozenBytes()throws Exception{
        ObjectMapper mapper=new ObjectMapper().findAndRegisterModules().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        PriceQueryService prices=mock(PriceQueryService.class);MarketDataService market=mock(MarketDataService.class);TradingRadarService radar=mock(TradingRadarService.class);StockPriceHistoryRepository history=mock(StockPriceHistoryRepository.class);StockDividendHistoryRepository dividends=mock(StockDividendHistoryRepository.class);TechnicalIndicatorService indicators=mock(TechnicalIndicatorService.class);
        when(market.isTradingDayCachedOnly(eq("美股"), any())).thenReturn(Optional.of(false));
        when(market.isTwReportTradingDayCachedOnly(any(), any())).thenReturn(Optional.of(false));
        ObjectNode frozen=mapper.createObjectNode();Set<String> bonds=Set.of("00865B","00719B","00697B");for(String code:bonds){ObjectNode q=frozen.putObject("quote:"+code);q.putObject("rawQuote").put("stockCode",code).put("market","台股").put("price","10");q.putObject("rawNav").put("premiumDiscountPct","0");frozen.putArray("daily:"+code);frozen.putArray("dividends:"+code);frozen.putObject("book:"+code).put("source","FUBON_BOOKS");frozen.putObject("radar:"+code).put("ownerUserId",7);}
        frozen.withObject("quote:00865B").put("rawVolumeUnit","LOTS");
        frozen.withObject("quote:00719B").put("rawVolumeUnit","SHARES");
        JsonNode model=mapper.readTree(new DecisionPolicyAuthority().modelBytes());Instant at=Instant.now();var capture=new SrppReportExtraCaptureAdapter(prices,market,radar,history,dividends,indicators,mapper).capture(7,LocalDate.parse("2026-10-08"),"12:00",at,model,mapper.createObjectNode(),frozen);
        assertThat(capture.sources().at("/market:台股:00865B/volumeUnit").asText()).isEqualTo("LOTS");
        assertThat(capture.sources().at("/market:台股:00719B/volumeUnit").asText()).isEqualTo("SHARES");
        assertThat(capture.sources().at("/market:台股:00697B/volumeUnit").isNull()).isTrue();
        for(String code:bonds){JsonNode body=capture.sources().path("market:台股:"+code);assertThat(body.path("quote")).isEqualTo(frozen.path("quote:"+code).path("rawQuote"));verify(history,times(1)).findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(eq(code),eq("台股"),eq(LocalDate.parse("2026-10-08").minusDays(730)),eq(LocalDate.parse("2026-10-07")));assertThat(body.path("daily")).isEqualTo(frozen.path("daily:"+code));assertThat(body.path("priceOnlyBasis").asText()).isEqualTo("TW_SPLIT_STOCK_PRICE");assertThat(body.path("usdFxPurchase").toString()).isEqualTo("{\"evaluated\":false}");verify(dividends,times(1)).findByStockSinceYear(eq(code),anyString(),anyInt());verify(radar,never()).getStockDetailForOwner(anyLong(),eq(code),anyString());verify(indicators,never()).indicatorSeries(eq(code),anyString(),any(),any());verify(market,never()).getQuoteDetail(eq(code),anyString());}
        verify(market,times(550)).isTwReportTradingDayCachedOnly(any(),eq(LocalDate.parse("2026-10-08")));verify(market,times(550)).isTradingDayCachedOnly(eq("美股"),any());verify(market,never()).isTradingDayCachedOnly(eq("台股"),any());assertThat(capture.sourceVector().path("dca-identity").path("validation").asText()).isEqualTo("UNAVAILABLE");Set<String> sourceIds=new TreeSet<>(),vectorIds=new TreeSet<>();capture.sources().fieldNames().forEachRemaining(sourceIds::add);capture.sourceVector().fieldNames().forEachRemaining(vectorIds::add);assertThat(vectorIds).isEqualTo(sourceIds);
    }    @Test void validCompositeCanBeVerifiedAndMissingIdentityOrCalendarStaysUnknown()throws Exception{
        ObjectMapper mapper=new ObjectMapper();ObjectNode body=mapper.createObjectNode();body.put("symbol","00713").put("market","台股").put("calendarVerified",true);body.putArray("completedSessions").add("2026-10-07");body.putArray("daily").addObject().put("tradingDate","2026-10-07").put("trusted",true).put("closePrice","50");body.putArray("dividends");body.putArray("indicators").addObject().put("tradingDate","2026-10-07");body.putObject("nav").put("nav","50");ObjectNode book=body.putObject("book");book.put("available",true);for(int i=0;i<5;i++)book.withArray("levels").addObject().put("askPrice","50");body.putObject("quote").put("stockCode","00713").put("market","台股").put("source","FUBON_LIVE_CACHE").put("quoteStatus","LIVE").put("closed",false).put("price","50").put("updatedAt","2026-10-08T04:00:00Z").put("tradingDate","2026-10-08");ObjectNode radar=body.putObject("radar");radar.put("ruleVersion","CURRENT").put("actionPolicyVersion","EVIDENCE_GATE_V1").put("generatedAt","2026-10-08T04:00:00Z");radar.putObject("stock").put("stockCode","00713").put("market","台股").put("asOfDate","2026-10-08").put("dataComplete",true);Instant at=Instant.parse("2026-10-08T04:01:00Z");assertThat(SrppReportExtraCaptureAdapter.assess(body,LocalDate.parse("2026-10-08"),at,SrppReportFixtures.AUTHORITY.model())).isEqualTo(new SrppReportExtraCaptureAdapter.SourceQuality("COMPLETE","VERIFIED"));((ObjectNode)body.path("quote")).put("market","美股");assertThat(SrppReportExtraCaptureAdapter.assess(body,LocalDate.parse("2026-10-08"),at,SrppReportFixtures.AUTHORITY.model()).validation()).isEqualTo("UNAVAILABLE");body.put("calendarVerified",false);assertThat(SrppReportExtraCaptureAdapter.assess(body,LocalDate.parse("2026-10-08"),at,SrppReportFixtures.AUTHORITY.model()).coverage()).isEqualTo("NONE");
    }
    @Test void verifiedCurrentYearCalendarPrefixDoesNotLoseUsableRecentSessionsAtOlderUnknownYear()throws Exception{ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();PriceQueryService prices=mock(PriceQueryService.class);MarketDataService market=mock(MarketDataService.class);TradingRadarService radar=mock(TradingRadarService.class);StockPriceHistoryRepository history=mock(StockPriceHistoryRepository.class);StockDividendHistoryRepository dividends=mock(StockDividendHistoryRepository.class);TechnicalIndicatorService indicators=mock(TechnicalIndicatorService.class);when(market.isTwReportTradingDayCachedOnly(any(),any())).thenAnswer(call->{LocalDate day=call.getArgument(0);return day.getYear()==2026?Optional.of(day.getDayOfWeek().getValue()<=5):Optional.empty();});var capture=new SrppReportExtraCaptureAdapter(prices,market,radar,history,dividends,indicators,mapper).capture(7,LocalDate.parse("2026-10-08"),"12:00",Instant.now(),mapper.readTree(new DecisionPolicyAuthority().modelBytes()),mapper.createObjectNode(),mapper.createObjectNode());JsonNode body=capture.sources().path("market:台股:00865B");assertThat(body.path("calendarVerified").asBoolean()).isTrue();assertThat(body.path("lookbackComplete").asBoolean()).isFalse();assertThat(body.path("calendarCoverageStart").asText()).isEqualTo("2026-01-01");assertThat(body.path("calendarUnknownDate").asText()).isEqualTo("2025-12-31");assertThat(body.path("completedSessions").size()).isGreaterThan(20);assertThat(body.path("completedSessions").get(0).asText()).startsWith("2026-");}

    @Test void missingVooReceiptCannotPromoteLegacyPricesButRetainsIndependentLiveFx() {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        var prices = mock(PriceQueryService.class);
        var market = mock(MarketDataService.class);
        var history = mock(StockPriceHistoryRepository.class);
        var dividends = mock(StockDividendHistoryRepository.class);
        var fxHistory = mock(ExchangeRateHistoryRepository.class);
        LocalDate day = LocalDate.of(2026, 10, 8);
        Instant at = Instant.parse("2026-10-08T04:00:00Z");
        when(market.isTradingDayCachedOnly(eq("美股"), any())).thenAnswer(call ->
                Optional.of(((LocalDate) call.getArgument(1)).getDayOfWeek().getValue() <= 5));
        when(market.isTwReportTradingDayCachedOnly(any(), eq(day))).thenAnswer(call ->
                Optional.of(((LocalDate) call.getArgument(0)).getDayOfWeek().getValue() <= 5));
        List<StockPriceHistory> rows = day.minusDays(45).datesUntil(day)
                .filter(d -> d.getDayOfWeek().getValue() <= 5)
                .map(d -> StockPriceHistory.builder().stockCode("VOO").market("美股").tradingDate(d)
                        .closePrice(new BigDecimal("90")).highPrice(new BigDecimal("95")).build()).toList();
        when(history.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(
                "VOO", "美股", day.minusDays(730), day.minusDays(1))).thenReturn(rows);
        when(prices.isTrustedClose(any())).thenReturn(true);
        LocalDate exDate = LocalDate.of(2026, 9, 8);
        StockDividendHistory cash = StockDividendHistory.builder().id(732L).sourceSnapshotId(11L)
                .stockCode("VOO").market("美股").year(2026).canonicalDate(exDate).exDividendDate(exDate)
                .cashDividend(BigDecimal.ONE).stockDividend(BigDecimal.ZERO).resolutionStatus("RESOLVED")
                .eventStatus("ACTIVE").build();
        when(dividends.findByStockSinceYear("VOO", "美股", 2024)).thenReturn(List.of(cash));
        when(fxHistory.findByCurrencyAndRateDateBetweenOrderByRateDateAsc("USD", day.minusYears(2), day.minusDays(1)))
                .thenReturn(List.of());
        ObjectNode model = mapper.createObjectNode();
        model.putObject("detailed_target_allocation_2027").put("VOO", 1);
        ObjectNode sources = mapper.createObjectNode();
        sources.putObject("fx").put("pair", "USD/TWD").put("baseCurrency", "USD").put("quoteCurrency", "TWD")
                .put("date", day.toString()).put("buyRate", "32.0").put("sellRate", "32.1")
                .put("source", "BANK_OF_TAIWAN").put("polledAt", at.toString())
                .put("liveUpdateStatus", "ACTIVE").put("quoteStatus", "LIVE");

        var adapter = new SrppReportExtraCaptureAdapter(prices, market, mock(TradingRadarService.class), history,
                dividends, mock(TechnicalIndicatorService.class), mapper, fxHistory,
                mock(VooCompletedEvidenceReader.class), new DistributionAdjustedPriceService());
        JsonNode body = adapter.capture(7, day, "12:00", at, model, mapper.createObjectNode(), sources)
                .sources().path("market:美股:VOO");
        assertThat(body.path("priceOnlyBasisStatus").asText()).isEqualTo("UNAVAILABLE");
        assertThat(body.has("priceOnlyDaily")).isFalse();
        assertThat(body.path("quote").isNull()).isTrue();
        assertThat(body.path("daily").isEmpty()).isTrue();
        verifyNoInteractions(history, prices, dividends);
        assertThat(body.path("adjustedBasisStatus").asText()).isEqualTo("UNAVAILABLE");
        assertThat(body.path("adjustedBasisReason").asText()).isEqualTo("D222_ADJUSTED_PRICE_BASIS_UNAVAILABLE");
        assertThat(body.has("adjustedDaily")).isFalse();
        assertThat(body.path("usdFxPurchase").path("evaluated").asBoolean()).isTrue();
        assertThat(body.path("usdFxPurchase").path("data").path("quality").asText()).isEqualTo("LIVE");
        assertThat(body.path("usdFxPurchase").path("data").path("currentRate").asText()).isEqualTo("32.1");
        verify(fxHistory, times(1)).findByCurrencyAndRateDateBetweenOrderByRateDateAsc(
                "USD", day.minusYears(2), day.minusDays(1));
    }

    @Test void vooFreezesSameCompletedQuoteRadarAndExactCashWithScopedPartialCoverage() {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var market = mock(MarketDataService.class);
        var radar = mock(TradingRadarService.class);
        var prices = mock(PriceQueryService.class);
        var history = mock(StockPriceHistoryRepository.class);
        var dividends = mock(StockDividendHistoryRepository.class);
        var indicators = mock(TechnicalIndicatorService.class);
        var reader = mock(VooCompletedEvidenceReader.class);
        var receipt = VooCompletedEvidenceTest.fixtureReceipt();
        var at = receipt.cutoff();
        when(reader.load(at)).thenReturn(receipt);
        String terminal = receipt.completedDate().toString();
        var stock = mock(com.steven.assets.dto.TradingRadarDto.StockDecision.class);
        when(stock.stockCode()).thenReturn("VOO");
        when(stock.market()).thenReturn("美股");
        when(stock.price()).thenReturn(new BigDecimal("669.37"));
        when(stock.asOfDate()).thenReturn(terminal);
        when(stock.quoteStatus()).thenReturn("VERIFIED_CLOSE");
        when(stock.dataComplete()).thenReturn(true);
        when(radar.getCompletedVooDetailForOwner(7, receipt)).thenReturn(new com.steven.assets.dto.TradingRadarDto.StockDetailResponse(
                TradingRadarRuleEngine.RULE_VERSION, TradingRadarEvidenceGate.ACTION_POLICY_VERSION, at.toString(), stock));
        var model = mapper.createObjectNode();
        model.putObject("detailed_target_allocation_2027").put("VOO", 1);
        var adjustment = spy(new DistributionAdjustedPriceService());
        var adapter = new SrppReportExtraCaptureAdapter(prices, market, radar, history, dividends, indicators, mapper,
                null, reader, adjustment);
        var capture = adapter.capture(7, LocalDate.parse("2026-12-07"), "09:05", at, model,
                mapper.createObjectNode(), mapper.createObjectNode());
        JsonNode body = capture.sources().path("market:美股:VOO");
        assertThat(body.path("quote").path("price").asText()).isEqualTo("669.37");
        assertThat(body.path("quote").path("quoteStatus").asText()).isEqualTo("VERIFIED_CLOSE");
        assertThat(body.path("daily").size()).isEqualTo(320);
        assertThat(body.path("adjustedDaily").size()).isEqualTo(320);
        assertThat(body.path("priceOnlyBasisStatus").asText()).isEqualTo("AVAILABLE");
        assertThat(body.path("dividends").get(0).path("cashDividend").asText()).isEqualTo("3.7955");
        assertThat(body.path("completedEvidenceSha256").asText()).isEqualTo(receipt.sha256());
        assertThat(body.path("lookbackComplete").asBoolean()).isFalse();
        assertThat(body.path("radar").path("stock").path("asOfDate").asText()).isEqualTo(terminal);
        assertThat(body.path("radarWeeklyUnavailableReason").asText()).isEqualTo("VOO_RADAR_WEEKLY_WARMUP_INSUFFICIENT");
        var binding = capture.sourceVector().path("market:美股:VOO");
        assertThat(binding.path("coverage").asText()).isEqualTo("PARTIAL");
        assertThat(binding.path("validation").asText()).isEqualTo("VERIFIED");

        doThrow(new IllegalArgumentException("probe-adjustment")).when(adjustment).adjustVerifiedVoo(receipt);
        JsonNode unavailable = adapter.capture(7, LocalDate.parse("2026-12-07"), "09:05", at, model,
                mapper.createObjectNode(), mapper.createObjectNode()).sources().path("market:美股:VOO");
        assertThat(unavailable.path("priceOnlyBasisStatus").asText()).isEqualTo("AVAILABLE");
        assertThat(unavailable.path("adjustedBasisReason").asText()).isEqualTo("D222_ADJUSTED_PRICE_BASIS_UNAVAILABLE");
        assertThat(unavailable.path("radar").isNull()).isTrue();
        verify(radar).getCompletedVooDetailForOwner(7, receipt);
        verifyNoMoreInteractions(radar);
        verifyNoInteractions(prices, history, dividends, indicators);
    }


    @Test void optionalReadFailureStaysWithItsSymbolAndSecurityFailuresPropagate() {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var prices = mock(PriceQueryService.class);
        var market = mock(MarketDataService.class);
        var history = mock(StockPriceHistoryRepository.class);
        var dividends = mock(StockDividendHistoryRepository.class);
        var date = LocalDate.parse("2026-10-08");
        var model = mapper.createObjectNode();
        model.putObject("detailed_target_allocation_2027").put("1001",1).put("1002",1).put("1003",1).put("1004",1);
        model.putObject("execution_policy").putObject("core_sell_guard_d174").putArray("non_distributing_symbols")
                .add("1001").add("1002").add("1003").add("1004");
        var adapter = new SrppReportExtraCaptureAdapter(prices,market,mock(TradingRadarService.class),history,dividends,
                mock(TechnicalIndicatorService.class),mapper);
        when(market.isTwReportTradingDayCachedOnly(any(),eq(date))).thenReturn(Optional.of(true));
        when(history.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(any(),eq("台股"),any(),any()))
                .thenAnswer(call -> {
                    String symbol = call.getArgument(0);
                    if ("1001".equals(symbol)) throw new org.springframework.dao.DataRetrievalFailureException("bad bar");
                    return List.of(StockPriceHistory.builder().stockCode(symbol).market("台股").tradingDate(date.minusDays(1))
                            .closePrice(BigDecimal.TEN).build());
                });
        when(prices.isTrustedClose(any())).thenAnswer(call -> {
            StockPriceHistory row = call.getArgument(0);
            if ("1003".equals(row.getStockCode())) throw new IllegalStateException("source offline");
            return true;
        });
        when(dividends.findByStockSinceYear(eq("1002"),any(),anyInt()))
                .thenThrow(new org.springframework.dao.DataRetrievalFailureException("bad dividend"));
        var capture = adapter.capture(7,date,"12:00",Instant.now(),model,mapper.createObjectNode(),mapper.createObjectNode());
        var sources = capture.sources();
        assertThat(sources.path("market:台股:1001").path("daily")).isEmpty();
        assertThat(sources.path("market:台股:1002").path("dividends").isNull()).isTrue();
        assertThat(sources.path("market:台股:1003").path("daily").get(0).path("trusted").asBoolean()).isFalse();
        assertThat(sources.path("market:台股:1004").path("daily").get(0).path("trusted").asBoolean()).isTrue();
        assertThat(sources.path("market:台股:1004").path("dividends").isArray()).isTrue();
        doThrow(new SecurityException("denied")).when(dividends).findByStockSinceYear(eq("1002"),any(),anyInt());
        assertThatThrownBy(() -> adapter.capture(7,date,"12:00",Instant.now(),model,mapper.createObjectNode(),mapper.createObjectNode()))
                .isInstanceOf(SecurityException.class);
    }

    private static final LocalDate BUILD_DATE = LocalDate.of(2026, 12, 16);
    private static final Instant BUILD_CAPTURE = Instant.parse("2026-12-16T01:09:00Z");

    private static ObjectNode listing() {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        body.put("symbol", "009826").put("market", "台股").put("calendarVerified", true)
                .put("lookbackComplete", true).put("calendarCoverageStart", "2025-06-14")
                .put("calendarCoverageEnd", "2026-12-15").putNull("calendarUnknownDate");
        body.putArray("dividends");
        body.putArray("indicators").addObject().put("tradingDate", "2026-12-15");
        body.putObject("nav").put("nav", "9.36");
        body.set("book", SrppSatelliteBuildFixtures.book009826(BUILD_CAPTURE));
        ArrayNode sessions = body.putArray("completedSessions"), daily = body.putArray("daily");
        Set<String> closed = Set.of("2026-09-25", "2026-09-28", "2026-10-09", "2026-10-23", "2026-10-26");
        LocalDate listing = LocalDate.of(2026, 8, 3);
        listing.minusDays(3).datesUntil(BUILD_DATE)
                .filter(d -> d.getDayOfWeek().getValue() < 6 && !closed.contains(d.toString()))
                .forEach(d -> {
                    sessions.add(d.toString());
                    if (!d.isBefore(listing)) daily.addObject().put("tradingDate", d.toString())
                            .put("trusted", true).put("closePrice", "9.56").put("market", "台股").put("stockCode", "009826");
                });
        String priceTime = "2026-12-16T09:07:25.880401000";
        body.putObject("quote").put("stockCode", "009826").put("market", "台股").put("source", "FUBON_WS_AGGREGATES")
                .put("quoteStatus", "LIVE").put("closed", false).put("price", "9.35").put("updatedAt", priceTime)
                .put("tradingDate", BUILD_DATE.toString());
        ObjectNode radar = body.putObject("radar").put("ruleVersion", "TW_RULES_V28")
                .put("actionPolicyVersion", "EVIDENCE_GATE_V2").put("generatedAt", "2026-12-16T09:08:59.797070382+08:00");
        ObjectNode stock = radar.putObject("stock").put("stockCode", "009826").put("market", "台股")
                .put("asOfDate", BUILD_DATE.toString()).put("quoteStatus", "LIVE").put("dataComplete", false)
                .put("action", "NO_TRADE").put("candidateAction", "NO_TRADE").put("price", "9.350")
                .put("priceUpdatedAt", priceTime).putNull("annualMa").put("annualConfirmation", "UNAVAILABLE")
                .put("weeklyMa", "9.57").put("monthlyMa", "9.72").put("quarterlyMa", "9.96")
                .put("kValue", "13.69").put("dValue", "26.19");
        stock.putObject("officialSma20Verification").put("status", "UNAVAILABLE").put("gateApplied", false);
        stock.putObject("dailyCandle").put("asOfDate", "2026-12-15").put("close", "9.560");
        return body;
    }

    @Test void verifiedListingStaysPartialAndCannotSupplyTheFullRadar() throws Exception {
        var body = listing();
        assertThat(body.path("daily").size()).isEqualTo(92);
        String before = com.steven.assets.srpp.SrppJcs.hash(body);
        var partial = new SrppReportExtraCaptureAdapter.SourceQuality("PARTIAL", "VERIFIED");
        assertThat(SrppReportExtraCaptureAdapter.assess(body, BUILD_DATE, BUILD_CAPTURE, SrppReportFixtures.AUTHORITY.model())).isEqualTo(partial);
        assertThat(com.steven.assets.srpp.SrppJcs.hash(body)).isEqualTo(before);
        var frame = mock(com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen.class);
        var facts = mock(com.steven.assets.service.srpp.decision.DecisionFacts.Input.class);
        when(frame.facts()).thenReturn(facts);
        when(facts.date()).thenReturn(BUILD_DATE);
        when(facts.capturedAt()).thenReturn(BUILD_CAPTURE);
        assertThatThrownBy(() -> SrppReportModuleCalculator.verifyExactRadar(body, frame))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("EXACT_RADAR_UNVERIFIED");
        var model = new ObjectMapper().readTree(new DecisionPolicyAuthority().modelBytes());
        var bundle = JsonNodeFactory.instance.objectNode().put("trading_date", BUILD_DATE.toString());
        bundle.putArray("items").add(body.deepCopy().put("stock_code", "009826"));
        var screen = SrppReportShortUsCalculator.screen(bundle, model, "short_term_opportunity_d171");
        assertThat(screen.at("/results/0/reasons").toString()).contains("RADAR_ANALYSIS_EVIDENCE_UNVERIFIED");
        assertThat(screen.at("/results/0/share_ceiling_before_funding").asInt(-1)).isZero();

        // Even if every session in the capture has a bar and all other coverage fields are supplied.
        body.withArray("completedSessions").remove(0);
        assertThat(SrppReportExtraCaptureAdapter.assess(body, BUILD_DATE, BUILD_CAPTURE, SrppReportFixtures.AUTHORITY.model())).isEqualTo(partial);
        body.withObject("/radar/stock").put("dataComplete", true);
        assertThat(SrppReportExtraCaptureAdapter.assess(body, BUILD_DATE, BUILD_CAPTURE, SrppReportFixtures.AUTHORITY.model()))
                .isEqualTo(new SrppReportExtraCaptureAdapter.SourceQuality("COMPLETE", "VERIFIED"));
    }

    private static void rejected(String reason, java.util.function.Consumer<ObjectNode> mutate) {
        ObjectNode body = listing();
        mutate.accept(body);
        assertThat(SrppReportExtraCaptureAdapter.assess(body, BUILD_DATE, BUILD_CAPTURE, SrppReportFixtures.AUTHORITY.model()).validation())
                .as(reason).isEqualTo("UNAVAILABLE");
    }

    @Test void rejectsIncompleteOrContradictoryListingEvidence() {
        rejected("other ticker", b -> {
            b.put("symbol", "0050");
            b.withObject("quote").put("stockCode", "0050");
            b.withObject("/radar/stock").put("stockCode", "0050");
            b.path("daily").forEach(row -> ((ObjectNode) row).put("stockCode", "0050"));
        });
        rejected("wrong market", b -> b.put("market", "美股"));
        rejected("incomplete calendar", b -> b.put("lookbackComplete", false));
        rejected("unknown day", b -> b.put("calendarUnknownDate", "2026-12-03"));
        rejected("unverified calendar", b -> b.put("calendarVerified", "true"));
        rejected("late coverage", b -> b.put("calendarCoverageStart", "2026-08-04"));
        rejected("early ending", b -> b.put("calendarCoverageEnd", "2026-12-14"));
        rejected("missing listing day", b -> { b.withArray("daily").remove(0); b.withArray("completedSessions").remove(1); });
        rejected("extra session", b -> b.withArray("completedSessions").add("2026-12-16"));
        rejected("malformed date", b -> b.withArray("completedSessions").set(8, TextNode.valueOf("not-a-date")));
        rejected("unsorted calendar", b -> b.withArray("completedSessions").insert(3, "2026-07-29"));
        rejected("missing bar", b -> b.withArray("daily").remove(65));
        rejected("duplicate bar", b -> b.withArray("daily").add(b.at("/daily/0").deepCopy()));
        rejected("extra pre-listing row", b -> b.withArray("daily").insert(0,
                b.withObject("/daily/0").deepCopy().put("tradingDate", "2026-07-31")));
        rejected("shuffled bars", b -> b.withArray("daily").add(b.withArray("daily").remove(30)));
        rejected("wrong ticker", b -> b.withObject("/daily/13").put("stockCode", "0050"));
        rejected("missing identity", b -> b.withObject("/daily/10").remove("market"));
        rejected("untrusted bar", b -> b.withObject("/daily/0").put("trusted", false));
        rejected("non-positive close", b -> b.withObject("/daily/90").put("closePrice", "0"));
        rejected("candle date", b -> b.withObject("/radar/stock/dailyCandle").put("asOfDate", "2026-12-14"));
        rejected("candle mismatch", b -> b.withObject("/radar/stock/dailyCandle").put("close", "9.55"));
        rejected("malformed candle", b -> b.withObject("/radar/stock/dailyCandle").put("close", "NaN"));
        rejected("dividend", b -> b.withArray("dividends").addObject());
        rejected("missing dividend evidence", b -> b.putNull("dividends"));
    }

    @Test void rejectsStaleQuotesAndUnsafeOrMalformedRadar() {
        rejected("quote date", b -> b.withObject("quote").put("tradingDate", "2026-12-15"));
        rejected("quote status", b -> b.withObject("quote").put("quoteStatus", "VERIFIED_CLOSE"));
        rejected("quote closed", b -> b.withObject("quote").put("closed", true));
        rejected("quote provenance", b -> b.withObject("quote").putNull("source"));
        rejected("quote missing price", b -> b.withObject("quote").remove("price"));
        rejected("divergent price", b -> b.withObject("/radar/stock").put("price", "9.36"));
        rejected("divergent price time", b -> b.withObject("/radar/stock").put("priceUpdatedAt", "2026-12-16T09:08:00"));
        rejected("future quote", b -> quoteTime(b, "2026-12-16T09:09:00.000000001"));
        rejected("stale quote", b -> quoteTime(b, "2026-12-16T09:03:59.999999999"));
        rejected("future radar", b -> b.withObject("radar").put("generatedAt", "2026-12-16T09:09:01+08:00"));
        rejected("stale radar", b -> b.withObject("radar").put("generatedAt", "2026-12-16T09:03:59+08:00"));
        rejected("unknown radar", b -> b.withObject("radar").put("ruleVersion", "TW_RULES_V29"));
        rejected("legacy policy", b -> b.withObject("radar").put("actionPolicyVersion", "EVIDENCE_GATE_V1"));
        rejected("official conflict", b -> b.withObject("/radar/stock/officialSma20Verification").put("status", "CONFLICT"));
        rejected("confirmation veto", b -> b.withObject("/radar/stock/officialSma20Verification").put("gateApplied", true));
        rejected("missing verification", b -> b.withObject("/radar/stock").remove("officialSma20Verification"));
        rejected("wrong status", b -> b.withObject("/radar/stock").put("quoteStatus", "CLOSE"));
        rejected("action", b -> b.withObject("/radar/stock").put("action", "AVOID"));
        rejected("candidate action", b -> b.withObject("/radar/stock").put("candidateAction", "REDUCE_CANDIDATE"));
        rejected("missing dataComplete", b -> b.withObject("/radar/stock").remove("dataComplete"));
        rejected("invalid dataComplete", b -> b.withObject("/radar/stock").put("dataComplete", "true"));
        rejected("annual MA", b -> b.withObject("/radar/stock").put("annualMa", "0"));
        rejected("missing annual field", b -> b.withObject("/radar/stock").remove("annualMa"));
        rejected("bad annual status", b -> b.withObject("/radar/stock").put("annualConfirmation", "CONFIRMED"));
        rejected("MA60", b -> b.withObject("/radar/stock").put("quarterlyMa", 0));
        rejected("MA20", b -> b.withObject("/radar/stock").remove("monthlyMa"));
        rejected("MA5", b -> b.withObject("/radar/stock").put("weeklyMa", "invalid"));
        rejected("K", b -> b.withObject("/radar/stock").put("kValue", "-0.01"));
        rejected("D", b -> b.withObject("/radar/stock").put("dValue", 101));
        var edge = listing();
        edge.withObject("/radar/stock").put("kValue", 0).put("dValue", 100);
        quoteTime(edge, "2026-12-16T09:04:00");
        edge.withObject("radar").put("generatedAt", "2026-12-16T01:04:00Z");
        assertThat(SrppReportExtraCaptureAdapter.assess(edge, BUILD_DATE, BUILD_CAPTURE, SrppReportFixtures.AUTHORITY.model()).validation()).isEqualTo("VERIFIED");
    }

    private static void quoteTime(ObjectNode b, String time) {
        b.withObject("quote").put("updatedAt", time);
        b.withObject("/radar/stock").put("priceUpdatedAt", time);
    }

    @Test void shortHistoryIsBoundedByTheBuildWindowAndTheAnnualWarmup() {
        assertListingBoundary("2026-11-01", 61, "UNAVAILABLE");
        assertListingBoundary("2026-11-02", 60, "UNAVAILABLE");
        assertListingBoundary("2026-11-02", 61, "VERIFIED");
        assertListingBoundary("2026-12-28", 61, "VERIFIED");
        assertListingBoundary("2026-12-29", 61, "UNAVAILABLE");
        ObjectNode longer = SrppReportFixtures.AUTHORITY.model().deepCopy();
        longer.withObject("/execution_policy_overrides/global_equity_build_cadence_d141/009826").put("window","2026-11-02 to 2028-12-31");
        assertListingBoundary("2027-06-30", 240, "VERIFIED", longer);
        assertListingBoundary("2027-06-30", 241, "UNAVAILABLE", longer);
        assertListingBoundary("2027-07-01", 240, "VERIFIED", longer);
        assertListingBoundary("2028-12-31", 240, "VERIFIED", longer);
        assertListingBoundary("2028-12-31", 241, "UNAVAILABLE", longer);
        assertListingBoundary("2029-01-01", 240, "UNAVAILABLE", longer);
        ObjectNode old = SrppReportFixtures.AUTHORITY.model().deepCopy();
        old.withObject("/execution_policy_overrides/global_equity_build_cadence_d141/009826").put("window","2026-11-02 to 2027-06-30");
        assertListingBoundary("2027-07-01", 240, "UNAVAILABLE", old);
    }

    /** Synthetic session counts isolate numeric boundaries independently of the real calendar fixture. */
    private static void assertListingBoundary(String day, int count, String expected) {
        assertListingBoundary(day, count, expected, SrppReportFixtures.AUTHORITY.model());
    }

    private static void assertListingBoundary(String day, int count, String expected, JsonNode model) {
        ObjectNode body = listing();
        LocalDate date = LocalDate.parse(day);
        Instant at = Instant.parse(day + "T01:09:00Z");
        body.put("calendarCoverageEnd", date.minusDays(1).toString());
        body.withObject("quote").put("tradingDate", day);
        body.withObject("radar").put("generatedAt", at.toString());
        body.withObject("/radar/stock").put("asOfDate", day);
        body.withObject("/radar/stock/dailyCandle").put("asOfDate", date.minusDays(1).toString());
        quoteTime(body, at.toString());
        ObjectNode sample = body.withObject("/daily/0").deepCopy();
        ArrayNode sessions = body.putArray("completedSessions"), rows = body.putArray("daily");
        for (int i = 0; i < count; i++) {
            String d = i == 0 ? "2026-08-03" : date.minusDays(count - i).toString();
            sessions.add(d);
            rows.add(sample.deepCopy().put("tradingDate", d));
        }
        assertThat(SrppReportExtraCaptureAdapter.assess(body, date, at, model))
                .as("day=%s, sessions=%s", day, count)
                .isEqualTo(new SrppReportExtraCaptureAdapter.SourceQuality("PARTIAL", expected));
    }
}
