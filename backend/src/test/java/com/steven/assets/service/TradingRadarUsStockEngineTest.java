package com.steven.assets.service;

import com.steven.assets.dto.TradingRadarDto;
import com.steven.assets.dto.TreasuryYieldDto;
import com.steven.assets.model.CanonicalDividendFinancialGuard;
import com.steven.assets.model.Stock;
import com.steven.assets.model.StockDividendHistory;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.model.TwseIndexDailyHistory;
import com.steven.assets.model.UsIndexDailyHistory;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.repository.EtfNavHistoryRepository;
import com.steven.assets.repository.StockAlertRepository;
import com.steven.assets.repository.StockDividendHistoryRepository;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.repository.StockRepository;
import com.steven.assets.repository.TwseIndexDailyHistoryRepository;
import com.steven.assets.repository.UsIndexDailyHistoryRepository;
import com.steven.assets.security.CurrentUserContext;
import com.steven.assets.service.srpp.report.VooCompletedEvidenceTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 交易雷達規則引擎接入美股個股（Task 294）：IXIC 大盤情境 ＋ 移除台股限定 filter。
 *
 * <p>建構方式照抄同目錄 {@link TradingRadarMarketFreshnessTest}／{@link TradingRadarServiceOwnerScopeTest}：
 * 其餘依賴皆 mock。唯一差異是 {@code ruleEngine} 改用 {@link Mockito#spy}包住<b>真實</b>
 * {@link TradingRadarRuleEngine}——本檔要驗證的核心風險是「regime 變數傳錯」（294.3／294.6），
 * 用 spy 既能讓分數／確認狀態走真實計算（不必手刻假 StockResult），又能用
 * {@link ArgumentCaptor} 直接檢查餵進 {@code evaluateStock()}／{@code evaluateMarket()} 的
 * 實際參數，比只斷言最終 action 更直接、不受其他閘門條件（KD 過熱／乖離…）干擾。</p>
 */
@ExtendWith(MockitoExtension.class)
class TradingRadarUsStockEngineTest {

    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private static final ZoneId US_ZONE = ZoneId.of("America/New_York");

    @Mock private TechnicalIndicatorService indicatorService;
    @Mock private DistributionAdjustedPriceService adjustedPriceService;
    @Mock private AssetClassifier assetClassifier;
    @Mock private TwseIndexDailyHistoryRepository twseRepo;
    @Mock private UsIndexDailyHistoryRepository usIndexDailyHistoryRepo;
    @Mock private StockPriceHistoryRepository priceHistoryRepo;
    @Mock private StockDividendHistoryRepository dividendHistoryRepo;
    @Mock private PriceQueryService priceQueryService;
    @Mock private TaiexDisplayPriceService taiexDisplayPriceService;
    @Mock private AssetSnapshotRepository snapshotRepo;
    @Mock private StockAlertRepository alertRepo;
    @Mock private StockRepository stockRepo;
    @Mock private MarketDataService marketDataService;
    @Mock private TradingRadarMarketContextService marketContextService;
    @Mock private FundamentalAnalysisService fundamentalAnalysisService;
    @Mock private EtfNavHistoryRepository etfNavHistoryRepo;
    @Mock private TradingRadarSnapshotStore snapshotStore;
    @Mock private CurrentUserContext currentUserContext;
    @Mock private DividendEventEvidenceRepository dividendEventEvidenceRepository;
    @Mock private TreasuryYieldService treasuryYieldService;

    /** 真實 {@link TradingRadarRuleEngine} 包 spy；由 {@link #newService()} 建立並保留參照供 verify 用。 */
    private TradingRadarRuleEngine ruleEngine;

    private TradingRadarService newService() {
        return newService(null);
    }

    private TradingRadarService newService(BondYieldBetaEvidencePort bondYieldBetaEvidencePort) {
        ruleEngine = Mockito.spy(new TradingRadarRuleEngine());
        return new TradingRadarService(
                ruleEngine,
                indicatorService,
                adjustedPriceService,
                // 用真的 assembler 包同一組 mock（與既有兩檔同一慣例），並共用同一顆 spy ruleEngine，
                // 讓 RadarInputAssembler 內部的 confirm() 呼叫也一併被 spy 記錄。
                new RadarInputAssembler(indicatorService, adjustedPriceService, ruleEngine),
                assetClassifier,
                twseRepo,
                usIndexDailyHistoryRepo,
                priceHistoryRepo,
                dividendHistoryRepo,
                priceQueryService,
                taiexDisplayPriceService,
                snapshotRepo,
                alertRepo,
                stockRepo,
                marketDataService,
                marketContextService,
                fundamentalAnalysisService,
                etfNavHistoryRepo,
                snapshotStore,
                currentUserContext,
                dividendEventEvidenceRepository,
                treasuryYieldService,
                null,
                bondYieldBetaEvidencePort);
    }

    @Test
    void pinnedReportRadarUsesOneReceiptAndTheBatchQuoteWithoutReadingLegacyHistory() {
        stubBaseline();
        var service = newService();
        var date = LocalDate.parse("2026-12-03");
        var at = Instant.parse("2026-12-03T14:45:00Z");
        when(alertRepo.findDistinctStockCodeMarketByOwnerUserId(7L))
                .thenReturn(List.<Object[]>of(new Object[]{"AVGO", "美股"}));
        when(marketContextService.resolveDecisionSessionsCachedOnly("美股", at)).thenReturn(Optional.of(
                new RadarObservationResolver.DecisionSessions(date, date.minusDays(1), true)));
        when(indicatorService.computeFromSeries(anyList())).thenCallRealMethod();
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc("IXIC", 500))
                .thenReturn(usUpRowsAt(date.minusDays(1)));
        when(indicatorService.computeAllForNasdaqFromRows(anyList())).thenCallRealMethod();
        var quote = new PriceQueryService.LivePrice("AVGO", "Broadcom", "美股", new BigDecimal("106.20"),
                null, null, null, null, null, null, null, null, 1500L, date.toString(), at.toString(),
                false, "NASDAQ", "LIVE");
        for (boolean hasCash : List.of(true, false)) {
            var body = UsPriceBasisTestFixtures.body("AVGO", date.minusDays(1));
            if (!hasCash) body.putArray("appliedCashEvents");
            var snapshot = UsPriceBasisTestFixtures.snapshot(body);
            var session = mockSession(snapshot, date, at);
            when(adjustedPriceService.adjustVerifiedUs(snapshot)).thenCallRealMethod();
            var detail = service.getUsReportDetailForOwner(7L, session, quote);
            assertEquals(at, java.time.OffsetDateTime.parse(detail.generatedAt()).toInstant());
            assertEquals(0, quote.price().compareTo(detail.stock().price()));
            assertEquals("LIVE", detail.stock().quoteStatus());
            assertEquals(hasCash, detail.stock().distributionAdjusted());
            assertEquals(snapshot.completedDate().toString(), detail.stock().dailyCandle().asOfDate());
            assertNotNull(detail.stock().week52Position());
            assertNotNull(detail.stock().annualMa());
            assertFalse(Set.of("BUY_CANDIDATE", "ADD_CANDIDATE").contains(detail.stock().action()));
            verify(adjustedPriceService).adjustVerifiedUs(snapshot);
        }
        Mockito.verifyNoInteractions(priceHistoryRepo, dividendHistoryRepo, currentUserContext);
        verify(priceQueryService, times(2)).getEtfNav("AVGO", "美股");
        Mockito.verifyNoMoreInteractions(priceQueryService);
        verify(marketContextService, never()).resolveDecisionSessions(anyString(), any());
    }

    @Test
    void pinnedReportRadarRequiresSessionProofAndTheSamePriorTradingDay() {
        var service = newService();
        var date = LocalDate.parse("2026-12-03");
        var at = Instant.parse("2026-12-03T14:45:00Z");
        var basis = UsPriceBasisTestFixtures.snapshot("AVGO", date.minusDays(1));
        var session = mockSession(basis, date, at);
        assertThrows(IllegalArgumentException.class, () -> service.getUsReportDetailForOwner(7L, null, null));
        when(session.cash()).thenReturn(List.of(new UsCompletedPriceBasis.CashEvent(date, BigDecimal.ONE, "NASDAQ.stocks")));
        assertThrows(IllegalArgumentException.class, () -> service.getUsReportDetailForOwner(7L, session, null));
        when(session.cash()).thenReturn(List.of());
        when(marketContextService.resolveDecisionSessionsCachedOnly("美股", at)).thenReturn(Optional.of(
                new RadarObservationResolver.DecisionSessions(date, date.minusDays(2), true)));
        assertThrows(IllegalArgumentException.class, () -> service.getUsReportDetailForOwner(7L, session, null));
        Mockito.verifyNoInteractions(priceHistoryRepo, dividendHistoryRepo, priceQueryService, adjustedPriceService,
                snapshotRepo, alertRepo);
    }

    private static UsCurrentSessionDividendEvidence.Session mockSession(
            UsCompletedPriceBasis.Snapshot basis, LocalDate date, Instant at) {
        var session = Mockito.mock(UsCurrentSessionDividendEvidence.Session.class);
        when(session.snapshot()).thenReturn(basis);
        when(session.date()).thenReturn(date);
        when(session.cutoff()).thenReturn(at);
        return session;
    }

    @Test
    void completedVooRadarUsesOnlyVerifiedBarsAtOwnerCutoff() {
        var fixture = VooCompletedEvidenceTest.fixtureReceipt();
        var service = newService();
        when(alertRepo.findDistinctStockCodeMarketByOwnerUserId(7L))
                .thenReturn(List.<Object[]>of(new Object[]{"VOO", "美股"}));
        when(adjustedPriceService.adjustVerifiedVoo(fixture)).thenCallRealMethod();
        when(indicatorService.computeFromSeries(anyList())).thenReturn(US_RISK_ON_IND);
        var detail = service.getCompletedVooDetailForOwner(7L, fixture);
        assertEquals(fixture.cutoff(), java.time.OffsetDateTime.parse(detail.generatedAt()).toInstant());
        assertEquals("VOO", detail.stock().stockCode());
        assertEquals(fixture.completedDate().toString(), detail.stock().asOfDate());
        assertEquals("VERIFIED_CLOSE", detail.stock().quoteStatus());
        assertEquals(0, new BigDecimal("669.37").compareTo(detail.stock().price()));
        assertTrue(detail.stock().distributionAdjusted());
        assertNotNull(detail.stock().weeklyIndicators());
        assertTrue(detail.stock().weeklyIndicators().completedWeeks() >= RadarInputAssembler.MIN_COMPLETED_WEEKS);
        assertNotNull(detail.stock().weeklyIndicators().ma20());
        verify(snapshotRepo).findLatestWithStocksByOwnerUserId(7L);
        verify(adjustedPriceService).adjustVerifiedVoo(fixture);
        Mockito.verifyNoInteractions(priceHistoryRepo, dividendHistoryRepo, priceQueryService, currentUserContext);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.getCompletedVooDetailForOwner(8L, fixture));
        verify(alertRepo).findDistinctStockCodeMarketByOwnerUserId(8L);
    }

    @Test
    @EnabledIfSystemProperty(named = "t652.archiveIxicCsv", matches = ".+")
    void archivedCompletedVooUsesRealDailyAndWeeklyCalculationsAtSameTerminal() throws Exception {
        var receipt = VooCompletedEvidenceTest.archivedReceipt();
        var service = newService();
        var lines = java.nio.file.Files.readAllLines(java.nio.file.Path.of(System.getProperty("t652.archiveIxicCsv")));
        List<UsIndexDailyHistory> ixic = lines.stream().skip(1).map(line -> {
            String[] row = line.split(",", -1);
            var historical = new UsIndexDailyHistory();
            historical.setIndexCode(row[0]);
            historical.setTradingDate(LocalDate.parse(row[1]));
            historical.setOpenPoint(archiveDecimal(row[2]));
            historical.setHighPoint(archiveDecimal(row[3]));
            historical.setLowPoint(archiveDecimal(row[4]));
            historical.setClosePoint(archiveDecimal(row[5]));
            historical.setVolume(row[6].isBlank() ? null : Long.parseLong(row[6]));
            return historical;
        }).toList();
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc(eq("IXIC"), anyInt())).thenReturn(ixic);
        when(alertRepo.findDistinctStockCodeMarketByOwnerUserId(7L))
                .thenReturn(List.<Object[]>of(new Object[]{"VOO", "美股"}));
        when(adjustedPriceService.adjustVerifiedVoo(receipt)).thenCallRealMethod();
        when(indicatorService.computeAllForNasdaqFromRows(anyList())).thenCallRealMethod();
        when(indicatorService.computeFromSeries(anyList())).thenCallRealMethod();
        var stock = service.getCompletedVooDetailForOwner(7L, receipt).stock();
        assertEquals("2026-12-04", stock.asOfDate());
        assertEquals("VERIFIED_CLOSE", stock.quoteStatus());
        assertEquals(0, new BigDecimal("669.37").compareTo(stock.price()));
        assertTrue(stock.dataComplete());
        assertNotNull(stock.annualMa());
        assertNotNull(stock.weeklyIndicators());
        assertTrue(stock.weeklyIndicators().completedWeeks() >= RadarInputAssembler.MIN_COMPLETED_WEEKS);
        assertNotNull(stock.weeklyIndicators().ma20());
        System.out.printf("T652 archive radar terminal=%s complete=%s dailyMa240=%s completedWeeks=%s weeklyMa20=%s%n",
                stock.asOfDate(), stock.dataComplete(), stock.annualMa(), stock.weeklyIndicators().completedWeeks(),
                stock.weeklyIndicators().ma20());
        Mockito.verifyNoInteractions(priceHistoryRepo, dividendHistoryRepo, priceQueryService);
    }

    private static BigDecimal archiveDecimal(String text) {
        return text.isBlank() ? null : new BigDecimal(text);
    }

    /**
     * TW 組 FullIndicators：ma20/60/240 皆設 20000（遠高於 twDownRows() 的現價 15000）、K(30)&lt;D(70)。
     * 搭配 twDownRows() 的真實 confirm() 計算，會讓 buildMarket() 的 evaluateMarket() 產出 RISK_OFF。
     */
    private static final TechnicalIndicatorService.FullIndicators TW_RISK_OFF_IND =
            new TechnicalIndicatorService.FullIndicators(
                    BigDecimal.valueOf(20000), BigDecimal.valueOf(20000), BigDecimal.valueOf(20000),
                    BigDecimal.valueOf(30), BigDecimal.valueOf(70),
                    BigDecimal.valueOf(30), BigDecimal.valueOf(70),
                    null, TechnicalIndicatorService.ExtendedIndicators.EMPTY, null);

    /**
     * US（IXIC）組 FullIndicators：ma20/60/240 皆設 15000（遠低於 usUpRows() 的現價 19000）、K(70)&gt;D(50)。
     * 搭配 usUpRows() 的真實 confirm() 計算，會讓 buildUsMarket() 的 evaluateMarket() 產出 RISK_ON。
     */
    private static final TechnicalIndicatorService.FullIndicators US_RISK_ON_IND =
            new TechnicalIndicatorService.FullIndicators(
                    BigDecimal.valueOf(15000), BigDecimal.valueOf(15000), BigDecimal.valueOf(15000),
                    BigDecimal.valueOf(70), BigDecimal.valueOf(50),
                    BigDecimal.valueOf(70), BigDecimal.valueOf(50),
                    null, TechnicalIndicatorService.ExtendedIndicators.EMPTY, null);

    /** 241 筆「由新到舊」台股加權指數收盤：closes[i] = 15000+5i，近期最低（下跌趨勢）。 */
    private List<TwseIndexDailyHistory> twDownRows() {
        LocalDate completed = RadarObservationResolver.decisionSessionsStrict(
                "台股", Instant.now(), date -> Optional.of(true)).targetCompletedSession();
        List<TwseIndexDailyHistory> rows = new ArrayList<>();
        for (int i = 0; i < 241; i++) {
            TwseIndexDailyHistory h = new TwseIndexDailyHistory();
            h.setTradingDate(completed.minusDays(i));
            h.setClosePoint(BigDecimal.valueOf(15000 + i * 5));
            rows.add(h);
        }
        return rows;
    }

    /** 241 筆「由新到舊」IXIC 收盤：closes[i] = 19000-5i，近期最高（上漲趨勢）。 */
    private List<UsIndexDailyHistory> usUpRows() {
        LocalDate today = LocalDate.now(US_ZONE);
        List<UsIndexDailyHistory> rows = new ArrayList<>();
        for (int i = 0; i < 241; i++) {
            UsIndexDailyHistory h = new UsIndexDailyHistory();
            h.setIndexCode("IXIC");
            h.setTradingDate(today.minusDays(i));
            BigDecimal close = BigDecimal.valueOf(19000 - i * 5);
            h.setClosePoint(close);
            h.setHighPoint(close.add(BigDecimal.ONE));
            h.setLowPoint(close.subtract(BigDecimal.ONE));
            rows.add(h);
        }
        return rows;
    }

    /**
     * 「每日皆為交易日」前提下的最近一個已完成美股交易日：美東當日，收盤（16:00 ET）前退回前一日。
     * 等價於 {@code isTradingDay} 恆 true 時 {@code MarketDataService.mostRecentCompletedUsTradingDay} 的結果。
     */
    private static LocalDate everyDayTradingUsCompletedDay(Instant instant) {
        java.time.ZonedDateTime nowNy = instant.atZone(ZoneId.of("America/New_York"));
        return nowNy.toLocalTime().isBefore(java.time.LocalTime.of(16, 0))
                ? nowNy.toLocalDate().minusDays(1)
                : nowNy.toLocalDate();
    }

    /** holdings 恆空；watchlist／大盤資料由各測試自行決定。 */
    private void stubBaseline() {
        // V27 峰值另用價格報酬價基；保持既有 technical adjust/fallback 的 mock 與次數斷言。
        lenient().when(adjustedPriceService.priceReturnBasis(anyList(), anyList(), anyString()))
                .thenAnswer(inv -> new DistributionAdjustedPriceService().priceReturnBasis(
                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
        lenient().when(taiexDisplayPriceService.resolve()).thenReturn(
                new TaiexDisplayPriceService.DisplayQuote(
                        null, null, null, null, null, null,
                        null, null, true, "CLOSE_PENDING"));
        lenient().when(marketDataService.isTradingDay(anyString(), any(LocalDate.class))).thenReturn(true);
        org.mockito.Mockito.lenient().when(marketDataService.isTwTradingDayKnown(any(LocalDate.class)))
                .thenReturn(Optional.of(true));
        org.mockito.Mockito.lenient().when(marketDataService.isTwTradingDayCachedOnly(any(LocalDate.class)))
                .thenReturn(Optional.of(true));
        // Task 332：mostRecentCompletedUsTradingDay 由 TradingRadarService 的 private 方法提升為
        // MarketDataService 的共用方法（與 IndexDailyRefreshScheduler 的回補判準同源）。marketDataService
        // 是 @Mock，未 stub 會回 null，buildUsMarket 的 stale 判斷即 NPE、被 catch 吞成 DATA_INCOMPLETE。
        // 此處回填的是上一行「每日皆為交易日」stub 的等價語意：往回找永遠第一輪就命中，
        // 結果即美東當日（收盤前退回前一日）——搬移前後的期望值因此完全一致。
        lenient().when(marketDataService.mostRecentCompletedUsTradingDay(any(Instant.class)))
                .thenAnswer(inv -> everyDayTradingUsCompletedDay(inv.getArgument(0)));
        lenient().when(marketContextService.resolve(any())).thenReturn(
                new TradingRadarMarketContextService.Resolved(
                        TradingRadarMarketContextService.MarketContext.EMPTY, List.of()));
        // evaluateForNotification／buildMarketSnapshot 的台股分支改走 resolveMarket（Task 302），
        // 頁面路徑 assemble() 仍走上面的 resolve()；兩者都要 stub。
        lenient().when(marketContextService.resolveMarket(any()))
                .thenReturn(TradingRadarMarketContextService.MarketContext.EMPTY);
        // Task 323：buildUsMarket() 改由 resolveMarketFromRows 取得 IXIC 量能 context。
        // 這裡刻意回 EMPTY（＝量能缺值）而不是有值的 context——本檔的
        // 「美股完成收盤與marketSummary同日但量能context缺值時PRICE_MARKET仍開閘」
        // 前提正是量能 context 缺值；共用 stub 若統一回有值的 context，該迴歸會名存實亡。
        // 需要有值 context 的案例請用 per-test stub 覆寫（見 TradingRadarUsMarketVolumeWiringTest）。
        lenient().when(marketContextService.resolveMarketFromRows(
                        anyString(), any(), anyList(), anyList()))
                .thenReturn(TradingRadarMarketContextService.MarketContext.EMPTY);
        lenient().when(marketContextService.resolveFx(anyString(), any()))
                .thenReturn(TradingRadarMarketContextService.FxContext.EMPTY);
        lenient().when(fundamentalAnalysisService.resolve(any(), any(), any(), any()))
                .thenReturn(FundamentalAnalysisService.Resolved.unavailable(false));
        lenient().when(snapshotRepo.findLatestWithStocks()).thenReturn(Optional.empty());
        lenient().when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.of());
        lenient().when(priceHistoryRepo.findRecentN(anyString(), anyString(), anyInt())).thenReturn(List.of());
        lenient().when(priceQueryService.getLive(anyString(), anyString())).thenReturn(Optional.empty());
        lenient().when(priceQueryService.getDisplayPrice(anyString(), anyString())).thenReturn(Optional.empty());
        lenient().when(twseRepo.findTopNByOrderByTradingDateDesc(500)).thenReturn(List.of());
        lenient().when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc(anyString(), anyInt()))
                .thenReturn(List.of());
    }

    /** 把兩組大盤都設成互不相同、可觀測的 regime：TW 組 RISK_OFF、US（IXIC）組 RISK_ON。 */
    private void stubDivergentRegimes() {
        // lenient：evaluateForNotification() 依 market 只組裝其中一組（Task 294.6），
        // 另一組的 stub 在那些測試裡本來就不會被用到，屬預期行為。
        lenient().when(twseRepo.findTopNByOrderByTradingDateDesc(500)).thenReturn(twDownRows());
        lenient().when(indicatorService.computeAll("0000", "台股")).thenReturn(TW_RISK_OFF_IND);
        lenient().when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc("IXIC", 500))
                .thenReturn(usUpRows());
        lenient().when(indicatorService.computeAllForNasdaq()).thenReturn(US_RISK_ON_IND);
    }

    // ─────────────────────────── (a) addTarget 白名單回歸 ───────────────────────────

    @Test
    void addTarget對美股不再排除但英股與其他任意市場字串仍排除() {
        stubBaseline();
        when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.of(
                new Object[]{"AAPL", "美股"},
                new Object[]{"BP", "英股"},
                new Object[]{"7203", "日股"}));

        TradingRadarDto.Response resp = newService().get();

        List<String> codes = resp.stocks().stream().map(TradingRadarDto.StockDecision::stockCode).toList();
        assertTrue(codes.contains("AAPL"), "美股標的必須進入 decisions，不得再被 skippedNonTw 吞掉");
        assertFalse(codes.contains("BP"), "英股仍應被排除（回歸）");
        assertFalse(codes.contains("7203"), "其他任意市場字串仍應被排除（回歸）");
        assertEquals(2, resp.skippedNonTwStocks(), "只有英股／日股計入 skipped，美股不再計入");
    }

    // ─────────────────────────── (c) regime 依 target.market() 選對應組別 ───────────────────────────

    @Test
    void 美股個股的marketRegime來自IXIC組而非台股組() {
        stubBaseline();
        stubDivergentRegimes();
        when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.<Object[]>of(new Object[]{"AAPL", "美股"}));

        TradingRadarDto.Response resp = newService().get();

        assertEquals("RISK_OFF", resp.market().regime(), "前提：台股組必須真的是 RISK_OFF，測試才有意義");

        ArgumentCaptor<TradingRadarRuleEngine.StockInput> captor =
                ArgumentCaptor.forClass(TradingRadarRuleEngine.StockInput.class);
        verify(ruleEngine).evaluateStock(captor.capture());
        assertEquals(TradingRadarRuleEngine.MarketRegime.RISK_ON, captor.getValue().marketRegime(),
                "美股個股的 marketAllowsBuy 不受台股 regime（RISK_OFF）拖累——必須吃到 IXIC 組的 RISK_ON");
        assertFalse(captor.getValue().marketStale());
        assertEquals(1, resp.stocks().size());
    }

    @Test
    void 美股完成收盤與marketSummary同日但量能context缺值時PRICE_MARKET仍開閘() {
        stubBaseline();
        stubDivergentRegimes();
        Instant fixedAfterUsClose = Instant.parse("2026-08-10T21:00:00Z");
        List<UsIndexDailyHistory> indexRows = usUpRowsAt(LocalDate.of(2026, 8, 10));
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc("IXIC", 500))
                .thenReturn(indexRows);
        List<StockPriceHistory> stockRows = indexRows.stream()
                .map(row -> StockPriceHistory.builder()
                        .stockCode("AAPL").market("美股").tradingDate(row.getTradingDate())
                        .openPrice(row.getClosePoint()).highPrice(row.getClosePoint())
                        .lowPrice(row.getClosePoint()).closePrice(row.getClosePoint())
                        .volume(row.getVolume()).build())
                .toList();
        when(priceHistoryRepo.findRecentN("AAPL", "美股", 500)).thenReturn(stockRows);
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenAnswer(invocation -> new DistributionAdjustedPriceService.Adjustment(
                        invocation.getArgument(0), false));
        when(indicatorService.computeFromSeries(anyList())).thenReturn(US_RISK_ON_IND);
        when(alertRepo.findDistinctStockCodeMarket())
                .thenReturn(List.<Object[]>of(new Object[]{"AAPL", "美股"}));

        TradingRadarDto.Response response = newService().assembleAt(fixedAfterUsClose);
        assertEquals(TradingRadarRuleEngine.RULE_VERSION, response.ruleVersion());
        assertEquals(TradingRadarEvidenceGate.ACTION_POLICY_VERSION,
                response.actionPolicyVersion());
        TradingRadarDto.StockDecision decision = response.stocks().stream()
                .filter(row -> "AAPL".equals(row.stockCode())).findFirst().orElseThrow();
        TradingRadarDto.EvidenceGroup market = decision.evidence().evidenceGroups()
                .get("MARKET_LIQUIDITY");

        assertNotNull(market);
        assertTrue(market.shortFresh(),
                "US marketSummary.marketVolumeAsOfDate=null 不應取代 asOfDate 關閉 PRICE/MARKET gate");
        assertTrue(market.mediumFresh());
        assertEquals(indexRows.get(0).getTradingDate().toString(), decision.asOfDate());
    }

    @Test
    void 頁面與通知共用同一postGateStockDecision() {
        stubBaseline();
        stubDivergentRegimes();
        Instant fixedAfterUsClose = Instant.parse("2026-08-10T21:00:00Z");
        List<UsIndexDailyHistory> indexRows = usUpRowsAt(LocalDate.of(2026, 8, 10));
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc("IXIC", 500))
                .thenReturn(indexRows);
        List<StockPriceHistory> stockRows = indexRows.stream()
                .map(row -> StockPriceHistory.builder()
                        .stockCode("AAPL").market("美股").tradingDate(row.getTradingDate())
                        .openPrice(row.getClosePoint()).highPrice(row.getClosePoint())
                        .lowPrice(row.getClosePoint()).closePrice(row.getClosePoint())
                        .volume(row.getVolume()).build())
                .toList();
        when(priceHistoryRepo.findRecentN("AAPL", "美股", 500)).thenReturn(stockRows);
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenAnswer(invocation -> new DistributionAdjustedPriceService.Adjustment(
                        invocation.getArgument(0), false));
        when(indicatorService.computeFromSeries(anyList())).thenReturn(US_RISK_ON_IND);
        when(alertRepo.findDistinctStockCodeMarket())
                .thenReturn(List.<Object[]>of(new Object[]{"AAPL", "美股"}));

        TradingRadarService service = newService();
        TradingRadarDto.StockDecision page = service.assembleAt(fixedAfterUsClose).stocks()
                .stream().filter(row -> "AAPL".equals(row.stockCode())).findFirst().orElseThrow();
        TradingRadarDto.MarketSummary usSummary = new TradingRadarDto.MarketSummary(
                "RISK_ON", "多頭", 80, true, false,
                LocalDate.of(2026, 8, 10).toString(),
                indexRows.get(0).getClosePoint(), null, "VERIFIED_CLOSE",
                null, null, null, null, null, null,
                "ABOVE", "ABOVE", List.of(), List.of(), false, null, null);
        TradingRadarService.MarketSnapshot sameSnapshot = new TradingRadarService.MarketSnapshot(
                TradingRadarRuleEngine.MarketRegime.RISK_ON, false, fixedAfterUsClose,
                usSummary, null, false, null, false);
        TradingRadarDto.StockDecision notification = service.evaluateForNotification(
                "AAPL", "美股", false, sameSnapshot);

        assertEquals(page.action(), notification.action());
        assertEquals(page.shortAction(), notification.shortAction());
        assertEquals(page.candidateAction(), notification.candidateAction());
        assertEquals(page.shortCandidateAction(), notification.shortCandidateAction());
        assertEquals(page.actionGateReasons(), notification.actionGateReasons());
    }

    @Test
    void productionV12StableAvailableBetaRemainsDisclosureOnlyAndSellFailsClosed() {
        stubBaseline();
        Instant decisionInstant = Instant.parse("2026-08-10T21:00:00Z");
        LocalDate completedSession = LocalDate.of(2026, 8, 10);
        List<UsIndexDailyHistory> indexRows = usUpRowsAt(completedSession);
        List<StockPriceHistory> stockRows = new ArrayList<>();
        for (int i = 0; i < indexRows.size(); i++) {
            UsIndexDailyHistory row = indexRows.get(i);
            stockRows.add(StockPriceHistory.builder()
                    .stockCode("TLT").market("美股").tradingDate(row.getTradingDate())
                    .openPrice(row.getClosePoint()).highPrice(row.getHighPoint())
                    .lowPrice(row.getLowPoint()).closePrice(row.getClosePoint())
                    .volume(1_000_000L + i).build());
        }
        when(priceHistoryRepo.findRecentN("TLT", "美股", 500)).thenReturn(stockRows);
        when(stockRepo.findByCodeAndMarket("TLT", "美股")).thenReturn(Optional.of(
                Stock.builder().code("TLT").market("美股")
                        .name("iShares 20+ Year Treasury Bond ETF")
                        .assetClass(AssetClassifier.BOND).bondTerm(AssetClassifier.LONG)
                        .underlyingCurrency("USD").build()));
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenAnswer(invocation -> new DistributionAdjustedPriceService.Adjustment(
                        invocation.getArgument(0), false));
        when(indicatorService.computeFromSeries(anyList())).thenReturn(US_RISK_ON_IND);
        when(dividendEventEvidenceRepository.resolve(
                eq("TLT"), eq("美股"), eq(decisionInstant), anyList()))
                .thenReturn(new DividendEventEvidenceResolver.Resolution(
                        DividendEventEvidenceResolver.Status.EMPTY_COMPLETE,
                        null, 0, 0, "DIVIDEND_PROVIDER", List.of(),
                        decisionInstant.minusSeconds(60), decisionInstant.minusSeconds(60), null));
        TreasuryYieldDto.RateContext context = new TreasuryYieldDto.RateContext(
                17L, true, "Y30", new BigDecimal("4.3000"), completedSession,
                "US_TREASURY", java.util.Map.of(
                "M3", "m3", "Y5", "y5", "Y10", "y10", "Y30", "y30"),
                decisionInstant.minusSeconds(120), "CONSERVATIVE_NEXT_MIDNIGHT_ET",
                decisionInstant.minusSeconds(180), 0, null);
        when(treasuryYieldService.resolveRateContext(decisionInstant, "Y30"))
                .thenReturn(Optional.of(context));
        BondYieldBetaResolver.Result availableBeta = new BondYieldBetaResolver.Result(
                BondYieldBetaResolver.Status.AVAILABLE, "TLT", "美股", "Y30",
                BondYieldBetaResolver.FxControl.NONE, new BigDecimal("-5"), null, 750,
                List.of(), new BondYieldBetaResolver.Stability(3, true, BigDecimal.ONE, true),
                completedSession, decisionInstant.minusSeconds(60),
                Set.of("VERIFIED_CLOSE", "US_TREASURY"), null,
                BondYieldBetaResolver.RateSignalSpec.primaryOnly("Y30"),
                completedSession, new BigDecimal("0.10"), null,
                new BigDecimal("0.10"), decisionInstant.minusSeconds(60));
        BondYieldBetaEvidencePort betaPort = Mockito.mock(BondYieldBetaEvidencePort.class);
        when(betaPort.resolve(any())).thenReturn(availableBeta);

        TradingRadarService service = newService(betaPort);
        TradingRadarRuleEngine.StockResult sellCandidate = new TradingRadarRuleEngine.StockResult(
                20, TradingRadarRuleEngine.Action.EXIT_CANDIDATE,
                new TradingRadarRuleEngine.CounterTrendResult(
                        TradingRadarRuleEngine.CounterTrendState.NONE, List.of(), List.of()),
                List.of(), List.of(), TradingRadarRuleEngine.KdHeat.NORMAL,
                TradingRadarRuleEngine.TimingState.NEUTRAL, false, false,
                20, TradingRadarRuleEngine.Action.EXIT_CANDIDATE,
                List.of(), List.of(), false, false);
        Mockito.doReturn(sellCandidate).when(ruleEngine).evaluateStock(any());
        TradingRadarDto.MarketSummary usSummary = new TradingRadarDto.MarketSummary(
                "RISK_ON", "多頭", 80, true, false, completedSession.toString(),
                indexRows.get(0).getClosePoint(), null, "VERIFIED_CLOSE",
                null, null, null, null, null, null,
                "ABOVE", "ABOVE", List.of(), List.of(), false, null, null);
        TradingRadarService.MarketSnapshot snapshot = new TradingRadarService.MarketSnapshot(
                TradingRadarRuleEngine.MarketRegime.RISK_ON, false, decisionInstant,
                usSummary, null, false, null, false);

        TradingRadarEvidenceConfidenceResolver.RateObservation mapped =
                service.rateObservation(context, availableBeta);
        TradingRadarDto.StockDecision actual = service.evaluateForNotification(
                "TLT", "美股", true, snapshot);

        assertNull(mapped.riskUnit(),
                "未經 exact holdout promotion 的 stable beta 不得變成 production riskUnit");
        assertEquals(context, mapped.context());
        TradingRadarDto.EvidenceComponent bondRate = actual.evidence().evidenceGroups()
                .get("ASSET_SPECIFIC").components().stream()
                .filter(component -> component.name().equals("bond_rate"))
                .findFirst().orElseThrow();
        assertEquals("AVAILABLE", bondRate.applicability(),
                "fresh Treasury context 仍是可用的 disclosure evidence");
        assertTrue(actual.mediumRiskCoverage() >= .70);
        assertTrue(actual.shortRiskCoverage() >= .70);
        assertEquals("EXIT_CANDIDATE", actual.candidateAction());
        assertEquals("EXIT_CANDIDATE", actual.shortCandidateAction());
        assertEquals("HOLD", actual.action());
        assertEquals("HOLD", actual.shortAction());
        assertTrue(actual.actionGateReasons().stream()
                .anyMatch(reason -> reason.contains("bond beta/riskUnit")),
                "coverage 已過門檻時仍降級，可證 asset_rate 未成為可用風險單位");
        verify(betaPort).resolve(any());
        verify(treasuryYieldService).resolveRateContext(decisionInstant, "Y30");
    }

    private List<UsIndexDailyHistory> usUpRowsAt(LocalDate today) {
        List<UsIndexDailyHistory> rows = new ArrayList<>();
        for (int i = 0; i < 241; i++) {
            UsIndexDailyHistory h = new UsIndexDailyHistory();
            h.setIndexCode("IXIC");
            h.setTradingDate(today.minusDays(i));
            BigDecimal close = BigDecimal.valueOf(19000 - i * 5);
            h.setClosePoint(close);
            h.setHighPoint(close.add(BigDecimal.ONE));
            h.setLowPoint(close.subtract(BigDecimal.ONE));
            rows.add(h);
        }
        return rows;
    }

    @Test
    void 台股個股的marketRegime來自台股組而非IXIC組_反之亦然() {
        stubBaseline();
        stubDivergentRegimes();
        when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.<Object[]>of(new Object[]{"2330", "台股"}));

        TradingRadarDto.Response resp = newService().get();

        ArgumentCaptor<TradingRadarRuleEngine.StockInput> captor =
                ArgumentCaptor.forClass(TradingRadarRuleEngine.StockInput.class);
        verify(ruleEngine).evaluateStock(captor.capture());
        assertEquals(TradingRadarRuleEngine.MarketRegime.RISK_OFF, captor.getValue().marketRegime(),
                "台股個股不得被 IXIC 組的 RISK_ON 誤套用");
        assertEquals(1, resp.stocks().size());
    }

    // ─────────────────────────── (d) 美股 MarketInput 的跨市場欄位恆為缺值 ───────────────────────────

    @Test
    void 美股組MarketInput的跨市場領先訊號三欄為null且usTechAvailable為false() {
        stubBaseline();
        stubDivergentRegimes();
        // 本測試只關心 evaluateMarket() 的輸入，watchlist 留空即可（buildUsMarket 不論有無標的都會跑）。

        newService().get();

        ArgumentCaptor<TradingRadarRuleEngine.MarketInput> captor =
                ArgumentCaptor.forClass(TradingRadarRuleEngine.MarketInput.class);
        verify(ruleEngine, org.mockito.Mockito.times(2)).evaluateMarket(captor.capture());

        TradingRadarRuleEngine.MarketInput usInput = captor.getAllValues().stream()
                .filter(in -> in.price() != null && in.price().compareTo(BigDecimal.valueOf(19000)) == 0)
                .findFirst()
                .orElseThrow(() -> new AssertionError("找不到美股（IXIC，現價 19000）那組 MarketInput"));

        assertNull(usInput.nasdaqChangePercent());
        assertNull(usInput.soxChangePercent());
        assertNull(usInput.usTechCompositePercent());
        assertFalse(usInput.usTechAvailable());
    }

    // ─────────────────────────── (e) buildUsMarket() 例外不拖垮 buildMarket() ───────────────────────────

    @Test
    void buildUsMarket例外時不影響buildMarket的台股組正常回傳且美股個股優雅降級() {
        stubBaseline();
        when(twseRepo.findTopNByOrderByTradingDateDesc(500)).thenReturn(twDownRows());
        when(indicatorService.computeAll("0000", "台股")).thenReturn(TW_RISK_OFF_IND);
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc(anyString(), anyInt()))
                .thenThrow(new RuntimeException("IXIC 讀取失敗（模擬）"));
        when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.<Object[]>of(new Object[]{"AAPL", "美股"}));

        TradingRadarDto.Response resp = newService().get();

        assertEquals("RISK_OFF", resp.market().regime(), "美股組例外不得拖垮台股組的正常回傳");
        assertTrue(resp.market().dataComplete());
        assertEquals(1, resp.stocks().size());
        TradingRadarDto.StockDecision decision = resp.stocks().get(0);
        assertEquals("NO_TRADE", decision.action(),
                "美股大盤讀取失敗時，美股個股應優雅降級為今日不交易，而非讓整個請求失敗");
        assertFalse(decision.dataComplete());
    }

    // ─────────────────────────── (f) 美股個股走既有 FX 路徑 ───────────────────────────

    @Test
    void 美股個股確實算出非null的fxPercentile() {
        stubBaseline();
        stubDivergentRegimes();
        when(marketContextService.resolveFx(eq("USD"), any())).thenReturn(
                new TradingRadarMarketContextService.FxContext(BigDecimal.valueOf(72.5), LocalDate.now(TAIPEI)));
        when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.<Object[]>of(new Object[]{"AAPL", "美股"}));

        TradingRadarDto.Response resp = newService().get();

        assertEquals(1, resp.stocks().size());
        TradingRadarDto.StockDecision decision = resp.stocks().get(0);
        assertEquals("USD", decision.underlyingCurrency());
        assertNotNull(decision.fxPercentile(), "美股個股應走既有 FX 路徑算出非 null 的 fxPercentile");
        assertEquals(0, BigDecimal.valueOf(72.5).compareTo(decision.fxPercentile()));
    }

    // ─────────────────────────── (g) evaluateForNotification 依 market 選組別 ───────────────────────────

    @Test
    void evaluateForNotification對美股走IXIC組regime且不讀台股資料() {
        stubBaseline();
        stubDivergentRegimes();

        TradingRadarService service = newService();
        service.evaluateForNotification("AAPL", "美股", false);

        ArgumentCaptor<TradingRadarRuleEngine.StockInput> captor =
                ArgumentCaptor.forClass(TradingRadarRuleEngine.StockInput.class);
        verify(ruleEngine).evaluateStock(captor.capture());
        assertEquals(TradingRadarRuleEngine.MarketRegime.RISK_ON, captor.getValue().marketRegime());

        verify(twseRepo, never()).findTopNByOrderByTradingDateDesc(anyInt());
        verify(marketContextService, never()).resolve(any());
    }

    @Test
    void evaluateForNotification對台股走台股組regime且不讀IXIC資料() {
        stubBaseline();
        stubDivergentRegimes();

        TradingRadarService service = newService();
        service.evaluateForNotification("2330", "台股", false);

        ArgumentCaptor<TradingRadarRuleEngine.StockInput> captor =
                ArgumentCaptor.forClass(TradingRadarRuleEngine.StockInput.class);
        verify(ruleEngine).evaluateStock(captor.capture());
        assertEquals(TradingRadarRuleEngine.MarketRegime.RISK_OFF, captor.getValue().marketRegime());

        verify(usIndexDailyHistoryRepo, never())
                .findTopNByIndexCodeOrderByTradingDateDesc(anyString(), anyInt());
    }

    // ─────────────────────────── (h) 美股 ETF 折溢價因子明確排除 ───────────────────────────

    @Test
    void 美股ETF折溢價因子仍為null即使既有資料來源都查得到值() {
        stubBaseline();
        stubDivergentRegimes();
        // 模擬「若 294.5 的排除邏輯漏寫」時本應被讀到的既有資料
        // （比照既有 EtfNavPoller 對美股 ETF 寫入 etf_nav_history／Redis 的資料形狀）。
        lenient().when(priceQueryService.getEtfNav("VOO", "美股")).thenReturn(Optional.of(
                new PriceQueryService.EtfNav("VOO", "美股", BigDecimal.valueOf(400),
                        BigDecimal.valueOf(1.5), LocalDate.now(TAIPEI).toString(), "YAHOO")));
        lenient().when(etfNavHistoryRepo.findRecentPremiumPct(eq("VOO"), eq("美股"), any()))
                .thenReturn(List.of(BigDecimal.valueOf(2.0), BigDecimal.valueOf(1.8)));
        when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.<Object[]>of(new Object[]{"VOO", "美股"}));

        TradingRadarDto.Response resp = newService().get();

        assertEquals(1, resp.stocks().size());
        TradingRadarDto.StockDecision decision = resp.stocks().get(0);
        assertNull(decision.etfPremiumPct(),
                "294.5：market=\"美股\" 時折溢價恆為 null，不得依賴「查無資料自然為 null」的假設");
        assertNull(decision.etfPremiumPercentile());
        // Task 320：本護欄收窄為「不進 factor 路徑」。美股即時折溢價（etfPremiumLivePct）是明訂的驗收條件，
        // 而 EtfNav 沒有第二個取得路徑，故 getEtfNav 對美股<b>必然</b>會被呼叫；原本的
        // verify(never()).getEtfNav(..., "美股") 已不成立。294.5 真正要守的是上面兩條——
        // etfPremiumObservation() 對 US_MARKET 仍 early-return，dated 折溢價與其分位恆為 null、不進規則。
        // 反向釘子：不得為了讓上面的斷言綠而乾脆不對美股取 NAV——那會靜默砍掉 Task 320 一半的功能。
        assertEquals(0, decision.etfPremiumLivePct().compareTo(BigDecimal.valueOf(1.5)),
                "320：美股必須有即時折溢價（來源已提供權威值時原樣取用）");
        assertEquals(LocalDate.now(TAIPEI).toString(), decision.etfPremiumLiveNavAsOf());
        // dated 路徑的護欄維持不動：美股一律不查 etf_nav_history 的折溢價序列。
        verify(etfNavHistoryRepo, never()).findRecentPremiumPct(anyString(), eq("美股"), any());
    }

    // ─────────────────────────── (i) shouldAddLiveRow 用標的市場時區判斷「今日」（Task 297） ───────────────────────────

    /**
     * 冬令時段跨夜點：2026-01-15T16:30:00Z = 台北 2026-01-16 00:30 = 美東 2026-01-15 11:30。
     * 此時美東日期（D-1）與台北日期（D）錯開一天，是 297 背景所述 bug 的機械重現點。
     */
    private static final Instant WINTER_STRADDLE_INSTANT = Instant.parse("2026-01-15T16:30:00Z");

    private static PriceQueryService.LivePrice liveWithTradingDate(String tradingDate) {
        return new PriceQueryService.LivePrice(
                "AAPL", null, "美股", BigDecimal.valueOf(100), null, null, null,
                null, null, null, null, null, null,
                tradingDate, null, null, null, null);
    }

    private static StockPriceHistory completedRow(String tradingDate) {
        return StockPriceHistory.builder()
                .stockCode("AAPL")
                .market("美股")
                .tradingDate(LocalDate.parse(tradingDate))
                .closePrice(BigDecimal.valueOf(99))
                .build();
    }

    @Test
    void shouldAddLiveRow美股用美東日期判斷今日跨夜情境應併入() {
        stubBaseline();
        List<StockPriceHistory> rows = List.of(completedRow("2026-01-14"));
        PriceQueryService.LivePrice live = liveWithTradingDate("2026-01-15");

        boolean result = newService()
                .shouldAddLiveRow(rows, live, WINTER_STRADDLE_INSTANT, "美股");

        assertTrue(result,
                "台北 00:30／美東 11:30 時，tradingDate 為美東當日的美股 live 應併入序列（修正前為 false）");
    }

    @Test
    void shouldAddLiveRow台股仍用台北日期判斷今日行為不變() {
        List<StockPriceHistory> rows = List.of(completedRow("2026-01-14"));
        PriceQueryService.LivePrice live = liveWithTradingDate("2026-01-15");

        boolean result = newService()
                .shouldAddLiveRow(rows, live, WINTER_STRADDLE_INSTANT, "台股");

        assertFalse(result, "同一 instant 下台北日期為 01-16，live 為 01-15，台股既有行為不得改變");
    }

    @Test
    void shouldAddLiveRow美股live等於完成列最新日期時不重複併入() {
        List<StockPriceHistory> rows = List.of(completedRow("2026-01-15"));
        PriceQueryService.LivePrice live = liveWithTradingDate("2026-01-15");

        boolean result = newService()
                .shouldAddLiveRow(rows, live, WINTER_STRADDLE_INSTANT, "美股");

        assertFalse(result, "live tradingDate 已等於完成列最新日期時，既有防重複行為不得改變");
    }

    // ─────────────────────────── (j) 同一 assemble() 內同幣別 FX 只解析一次（Task 303） ───────────────────────────

    @Test
    void assemble內兩檔同幣別美股只呼叫一次resolveFx且台股短路不觸發() {
        stubBaseline();
        when(alertRepo.findDistinctStockCodeMarket()).thenReturn(List.<Object[]>of(
                new Object[]{"AAPL", "美股"},
                new Object[]{"MSFT", "美股"},
                new Object[]{"2330", "台股"}));

        TradingRadarDto.Response resp = newService().get();

        assertEquals(3, resp.stocks().size());
        verify(marketContextService, org.mockito.Mockito.times(1)).resolveFx(eq("USD"), any());
        verify(marketContextService, never()).resolveFx(eq("TWD"), any());
    }

    // ─────────────────────────── (k) Response.usMarket 回傳美股大盤（Task 335） ───────────────────────────

    /** {@code incompleteMarket()} 走 catch 時放進 risks 的唯一可辨識訊息（TradingRadarService 內逐字相同）。 */
    private static final String US_MARKET_INCOMPLETE_RISK =
            "讀取美股大盤資料失敗，美股個股暫停產生交易訊號。";

    /** 美股（IXIC）那一組的最新收盤點位；用來從兩次 {@code evaluateMarket()} 中辨識出美股那一次。 */
    private static final BigDecimal US_LATEST_CLOSE = BigDecimal.valueOf(19000);

    @Test
    void usMarket回傳的就是餵給美股個股評分的同一份大盤而非另算一次() {
        stubBaseline();
        stubDivergentRegimes();
        when(alertRepo.findDistinctStockCodeMarket())
                .thenReturn(List.<Object[]>of(new Object[]{"AAPL", "美股"}));

        TradingRadarService service = newService();
        // spy 上掛 doAnswer 保留真實回傳值：MarketResult.score() 是唯一能對照 usMarket().score() 的來源。
        List<TradingRadarRuleEngine.MarketInput> marketInputs = new ArrayList<>();
        List<TradingRadarRuleEngine.MarketResult> marketResults = new ArrayList<>();
        Mockito.doAnswer(invocation -> {
            TradingRadarRuleEngine.MarketResult result =
                    (TradingRadarRuleEngine.MarketResult) invocation.callRealMethod();
            marketInputs.add(invocation.getArgument(0));
            marketResults.add(result);
            return result;
        }).when(ruleEngine).evaluateMarket(any());

        TradingRadarDto.Response resp = service.get();

        assertNotNull(resp.usMarket(), "335.3：usMarket 必須回傳，不得再整份丟棄");
        assertEquals("RISK_OFF", resp.market().regime(),
                "前提：台股組必須真的是 RISK_OFF，兩組才有辨識度");

        // (1) regime：攔 evaluateStock() 實際吃到的大盤 regime。
        // StockInput.marketRegime 是 MarketRegime enum、MarketSummary.regime 是 String，
        // 直接比對會編譯過但恆為 false，必須 .name()。
        ArgumentCaptor<TradingRadarRuleEngine.StockInput> stockCaptor =
                ArgumentCaptor.forClass(TradingRadarRuleEngine.StockInput.class);
        verify(ruleEngine).evaluateStock(stockCaptor.capture());
        assertEquals(TradingRadarRuleEngine.MarketRegime.RISK_ON,
                stockCaptor.getValue().marketRegime(), "前提：美股個股吃到的必須是 IXIC 組的 RISK_ON");
        assertEquals(stockCaptor.getValue().marketRegime().name(), resp.usMarket().regime(),
                "usMarket.regime 必須就是美股個股評分吃到的那一個，不得是另算的第二份");

        // (2) score：StockInput 共 25 個 component，與大盤相關的只有 marketRegime／marketStale，
        // 沒有任何大盤分數欄位，所以 score 攔 evaluateStock() 是攔不到的；改比對 evaluateMarket()
        // 美股那一次的回傳。evaluateMarket() 每次 assemble() 會被呼叫兩次（台股先、美股後），
        // 必須依 MarketInput 內容辨識，不得取「最後一次」——那只是目前呼叫順序的巧合。
        assertEquals(2, marketInputs.size(), "每次 assemble() 應各為台股／美股呼叫一次 evaluateMarket()");
        int usIndex = -1;
        for (int i = 0; i < marketInputs.size(); i++) {
            BigDecimal price = marketInputs.get(i).price();
            if (price != null && price.compareTo(US_LATEST_CLOSE) == 0) usIndex = i;
        }
        assertTrue(usIndex >= 0, "找不到美股（IXIC，現價 19000）那組 MarketInput");
        assertNotNull(resp.usMarket().score(), "前提：美股組本應算得出分數，null 會讓下一條斷言失去意義");
        assertEquals(marketResults.get(usIndex).score(), resp.usMarket().score(),
                "usMarket.score 必須就是美股那次 evaluateMarket() 的分數");
        assertEquals(0, US_LATEST_CLOSE.compareTo(resp.usMarket().price()),
                "usMarket.price 必須是 IXIC 的最新收盤，不是台股那一份");
    }

    @Test
    void usMarket與market各自獨立可同時為不同regime() {
        stubBaseline();
        stubDivergentRegimes();

        TradingRadarDto.Response resp = newService().get();

        assertEquals("RISK_OFF", resp.market().regime());
        assertEquals("RISK_ON", resp.usMarket().regime());
        assertFalse(resp.market().regime().equals(resp.usMarket().regime()),
                "兩個 component 必須各自獨立，不得是同一份 summary 被塞了兩次");
    }

    // ── 335.4：quoteStatus 的四個分支各自獨立驗 ──

    /** 2026-08-10T21:00:00Z＝美東 17:00（EDT），已過 16:00 收盤邊界，故最近完成日為 2026-08-10。 */
    private static final Instant AFTER_US_CLOSE_2026_08_10 = Instant.parse("2026-08-10T21:00:00Z");

    @Test
    void usMarket最新日線等於最近完成美股交易日時quoteStatus為VERIFIED_CLOSE() {
        stubBaseline();
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc("IXIC", 500))
                .thenReturn(usUpRowsAt(LocalDate.of(2026, 8, 10)));
        when(indicatorService.computeAllForNasdaq()).thenReturn(US_RISK_ON_IND);

        TradingRadarDto.MarketSummary us =
                newService().assembleAt(AFTER_US_CLOSE_2026_08_10).usMarket();

        assertEquals("VERIFIED_CLOSE", us.quoteStatus(),
                "最新日線就是最近一個已完成美股交易日，語意上是已驗證收盤");
        assertFalse(us.stale());
        assertNotNull(us.price());
    }

    @Test
    void usMarket日線落後一盤時quoteStatus為PREVIOUS_CLOSE且stale為true價格仍非null() {
        stubBaseline();
        // 最新日線停在 08-07、最近完成日為 08-10：t324 實測過的穩態（stale=true 而 price!=null）。
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc("IXIC", 500))
                .thenReturn(usUpRowsAt(LocalDate.of(2026, 8, 7)));
        when(indicatorService.computeAllForNasdaq()).thenReturn(US_RISK_ON_IND);

        TradingRadarDto.MarketSummary us =
                newService().assembleAt(AFTER_US_CLOSE_2026_08_10).usMarket();

        assertEquals("PREVIOUS_CLOSE", us.quoteStatus(),
                "回補落後時是更舊的昨收，不得標成 VERIFIED_CLOSE（Requirement 7：不得拿更舊昨收冒充）");
        assertTrue(us.stale(), "落後一盤本來就該是 stale");
        assertNotNull(us.price(), "這正是「price 非 null 卻不是已驗證收盤」的分支，price 為 null 即測錯情境");
        assertEquals("2026-08-07", us.asOfDate());
    }

    @Test
    void usMarket在日線為空的正常路徑quoteStatus為CLOSE_PENDING且未落進incompleteMarket() {
        stubBaseline();
        // stubBaseline() 本來就把 IXIC repo stub 成空 list，但它「沒有」stub computeAllForNasdaq()
        // （那個 stub 只在 stubDivergentRegimes()）。未 stub 時 mock 回 null，求值順序上
        // indicators(ind) 會先解參考（實際擲出點在 RadarInputAssembler，本檔注入的是真的 assembler），
        // NPE 被 catch 吞成 incompleteMarket()——而該分支的期望值同樣是 CLOSE_PENDING，
        // 會綠燈卻驗錯路徑。故此處必須另外 stub，並以 risks 做互斥斷言。
        when(indicatorService.computeAllForNasdaq()).thenReturn(US_RISK_ON_IND);

        TradingRadarDto.MarketSummary us =
                newService().assembleAt(AFTER_US_CLOSE_2026_08_10).usMarket();

        assertEquals("CLOSE_PENDING", us.quoteStatus());
        assertNull(us.price(), "空 list 只會讓 price 為 null，不會擲例外");
        assertFalse(us.risks().contains(US_MARKET_INCOMPLETE_RISK),
                "必須走正常路徑；含此訊息代表被 catch 吞成 incompleteMarket()，驗到的是另一個分支");
    }

    @Test
    void usMarket走incompleteMarket時quoteStatus維持CLOSE_PENDING() {
        stubBaseline();
        // 明確 thenThrow，不靠未 stub 的 NPE 意外觸發。
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc(anyString(), anyInt()))
                .thenThrow(new RuntimeException("IXIC 讀取失敗（模擬）"));

        TradingRadarDto.MarketSummary us =
                newService().assembleAt(AFTER_US_CLOSE_2026_08_10).usMarket();

        assertEquals("CLOSE_PENDING", us.quoteStatus(), "incompleteMarket() 的佔位維持不變");
        assertEquals(TradingRadarRuleEngine.MarketRegime.DATA_INCOMPLETE.name(), us.regime());
        assertNull(us.price());
        assertTrue(us.risks().contains(US_MARKET_INCOMPLETE_RISK),
                "正向釘住：這一條驗的必須是 incompleteMarket() 分支，與上一條互斥");
    }

    // ─────────── Task 564：美股配息資料／還原價基未驗證時，雷達保留完成收盤價 ───────────

    /** 既有整列失敗訊息（{@code DecisionCore.failed}）；新分支命中時不得出現。 */
    private static final String WHOLE_ROW_FAILURE_RISK = "讀取個股資料失敗，該檔今日不交易。";
    private static final String UNVERIFIED_BASIS_REASON = "US_DIVIDEND_PRICE_BASIS_UNVERIFIED";
    private static final String UNRESOLVED_DIVIDEND_REASON =
            "CANONICAL_DIVIDEND_UNRESOLVED:僅有未驗證舊資料，尚無可採用的完整原始日期組";
    private static final LocalDate COMPLETED_2026_08_10 = LocalDate.of(2026, 8, 10);

    /**
     * 降序（新到舊）日 K；最新一列收 200.00，之後逐日遞減 0.10。{@code newestCloseSource} 只套在最新一列：
     * 美股不需要 provenance（傳 null），台股須命中 RadarObservationResolver 白名單才會被採納為完成收盤。
     */
    private static List<StockPriceHistory> stockRows564(
            String code, String market, LocalDate newest, int count, String newestCloseSource) {
        List<StockPriceHistory> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            BigDecimal close = new BigDecimal("200.00").subtract(new BigDecimal("0.10").multiply(BigDecimal.valueOf(i)));
            rows.add(StockPriceHistory.builder()
                    .stockCode(code).market(market).tradingDate(newest.minusDays(i))
                    .openPrice(close).highPrice(close).lowPrice(close).closePrice(close)
                    .volume(1_000_000L + i)
                    .closeSource(i == 0 ? newestCloseSource : null)
                    .build());
        }
        return rows;
    }

    /** 健康的美股大盤（IXIC RISK_ON、與完成日同日）＋單一美股標的的 DB 日 K；NO_TRADE 因此只能歸因於技術基準缺值。 */
    private void stubUsStock564(String code, List<StockPriceHistory> rows) {
        stubBaseline();
        stubDivergentRegimes();
        when(usIndexDailyHistoryRepo.findTopNByIndexCodeOrderByTradingDateDesc("IXIC", 500))
                .thenReturn(usUpRowsAt(COMPLETED_2026_08_10));
        when(priceHistoryRepo.findRecentN(code, "美股", 500)).thenReturn(rows);
        when(alertRepo.findDistinctStockCodeMarket())
                .thenReturn(List.<Object[]>of(new Object[]{code, "美股"}));
    }

    private TradingRadarDto.StockDecision decisionOf(TradingRadarService service, String code) {
        return service.assembleAt(AFTER_US_CLOSE_2026_08_10).stocks().stream()
                .filter(row -> code.equals(row.stockCode())).findFirst().orElseThrow();
    }

    private static boolean anyContains(List<String> lines, String needle) {
        return lines != null && lines.stream().anyMatch(line -> line != null && line.contains(needle));
    }

    // ─────────── Task 565：非債券美股改以未做配息還原的收盤價（price-only）恢復技術指標 ───────────

    private static final String PRICE_ONLY_BREAK_PREFIX = "US_PRICE_ONLY_BASIS_BREAK:";
    private static final String PRICE_ONLY_RECENT_EX_DIVIDEND_PREFIX = "US_PRICE_ONLY_RECENT_EX_DIVIDEND:";

    /** 固定 fixture：恰 241 根連續完成日 K（60 個完成週約需 420 列日曆日，241 根不會觸發週K 的 computeFromSeries）。 */
    private static List<StockPriceHistory> usRows565(String code) {
        return stockRows564(code, "美股", COMPLETED_2026_08_10, 241, null);
    }

    /** 美股現金配息事件（有效日 {@code canonicalDate}）；price-only 只看有效日與金額是否皆為 0。 */
    private static StockDividendHistory usDividendEvent565(String code, LocalDate canonicalDate) {
        return StockDividendHistory.builder()
                .id(565L).stockCode(code).market("美股").year(canonicalDate.getYear())
                .canonicalDate(canonicalDate).exDividendDate(canonicalDate)
                .cashDividend(new BigDecimal("1.50")).stockDividend(BigDecimal.ZERO)
                .resolutionStatus("RESOLVED").eventStatus("ACTIVE").build();
    }

    /**
     * Task 565 共用：{@code adjust} 拋 Unavailable(adjustReason)、{@code priceOnlyBasis} 為<b>真實呼叫</b>
     * （{@code adjustedPriceService} 是 @Mock，不明寫 thenCallRealMethod 會回 null 而 NPE 被外層 catch
     * 吞成整列失敗；若只 thenAnswer 回傳原列，斷言會變同義反覆）。事件由 {@code findAdjustmentEvents} 回傳，
     * 且整個流程只准讀一次。
     */
    private TradingRadarDto.StockDecision evaluateUsWithRealPriceOnly(
            String code, List<StockPriceHistory> rows, String adjustReason,
            List<StockDividendHistory> events) {
        stubUsStock564(code, rows);
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenThrow(new CanonicalDividendFinancialGuard.Unavailable(adjustReason));
        when(adjustedPriceService.priceOnlyBasis(anyList(), anyList())).thenCallRealMethod();
        when(dividendHistoryRepo.findAdjustmentEvents(eq(code), eq("美股"), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(events);
        // lenient：退回不可用的案例絕不應該呼叫序列指標（由 assertUsTechnicalUnavailableKeepsClose 以 never() 驗證）。
        lenient().when(indicatorService.computeFromSeries(anyList())).thenReturn(US_RISK_ON_IND);
        return decisionOf(newService(), code);
    }

    /** price-only 成立：技術指標恢復、真評估、揭露 price-only 句，且沒有退回 Task 564 的「暫不提供」句。 */
    @SuppressWarnings("unchecked")
    private void assertUsPriceOnlyRestored(
            String code, List<StockPriceHistory> rows, TradingRadarDto.StockDecision decision, String adjustReason) {
        verify(adjustedPriceService).adjust(anyList(), anyList());
        verify(adjustedPriceService).priceOnlyBasis(anyList(), anyList());
        verify(dividendHistoryRepo, times(1))
                .findAdjustmentEvents(eq(code), eq("美股"), any(LocalDate.class), any(LocalDate.class));
        assertFalse(anyContains(decision.risks(), WHOLE_ROW_FAILURE_RISK), "不是整列失敗：" + decision.risks());
        assertNotNull(decision.price());
        assertEquals(0, new BigDecimal("200.00").compareTo(decision.price()), "價格不變");
        assertEquals("VERIFIED_CLOSE", decision.quoteStatus(), "quoteStatus 不變");
        assertEquals(COMPLETED_2026_08_10.toString(), decision.asOfDate());
        // 真評估以 dataComplete 判斷（NO_TRADE 只出自資料不完整），不以 action != NO_TRADE 另行推論。
        assertTrue(decision.dataComplete(), "price-only 成立時規則引擎 complete() 必須為真：" + decision.risks());
        assertNotNull(decision.changePercent(), "ruleChangePercent 由 price-only 序列的前收而來");
        assertNotEquals("UNAVAILABLE", decision.monthlyConfirmation());
        assertNotEquals("UNAVAILABLE", decision.quarterlyConfirmation());
        assertNotEquals("UNAVAILABLE", decision.annualConfirmation());
        assertNotNull(decision.monthlyMa());
        assertNotNull(decision.quarterlyMa());
        assertNotNull(decision.annualMa());
        assertNotNull(decision.kValue());
        assertNotNull(decision.dValue());
        assertFalse(decision.distributionAdjusted(), "price-only 沒有還原，不得宣稱已使用還原權息價");
        // 日K 那次 computeFromSeries 收到的是 fixture 前 240 列、逐值相同（priceOnlyBasis 為真實呼叫，序列被改動就會失敗）。
        ArgumentCaptor<List<StockPriceHistory>> series = ArgumentCaptor.forClass(List.class);
        verify(indicatorService, atLeastOnce()).computeFromSeries(series.capture());
        List<StockPriceHistory> daily = series.getAllValues().get(0);
        assertEquals(240, daily.size());
        for (int i = 0; i < 240; i++) {
            assertEquals(rows.get(i).getTradingDate(), daily.get(i).getTradingDate());
            assertEquals(0, rows.get(i).getClosePrice().compareTo(daily.get(i).getClosePrice()),
                    "第 " + i + " 列收盤不得被改動");
        }
        // 三軌揭露：含 price-only 字首與首次還原不可用的原因碼，且不含 Task 564 句。
        String expected = TradingRadarService.US_PRICE_ONLY_TECHNICAL_RISK_PREFIX
                + "，除息缺口與 52 週位置可能使均線、KD 與高檔判定偏差（原因：" + adjustReason + "）。 ";
        for (List<String> risks : List.of(decision.risks(), decision.shortRisks(), decision.swingRisks())) {
            assertTrue(anyContains(risks, TradingRadarService.US_PRICE_ONLY_TECHNICAL_RISK_PREFIX), "risks：" + risks);
            assertTrue(anyContains(risks, "（原因：" + adjustReason + "）"), "risks：" + risks);
            assertFalse(anyContains(risks, TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        }
        assertTrue(decision.risks().contains(expected), "完整句（句尾一個空白）：" + decision.risks());
        assertTrue(decision.shortRisks().contains(expected));
        assertTrue(decision.swingRisks().contains(expected));
    }

    /**
     * 退回 Task 564「技術指標不可用」：保留完成收盤價，技術欄位缺值，三軌 NO_TRADE，三軌 risks 以 Task 564 句揭露，
     * 且沒有 price-only 句；序列指標一律沒被呼叫。{@code reasonCode} 是最終不可用的原因碼。
     */
    private void assertUsTechnicalUnavailableKeepsClose(TradingRadarDto.StockDecision decision, String reasonCode) {
        assertNotNull(decision.price(), "已驗證的完成收盤價必須保留，不得因技術基準不可用而丟掉：" + decision.risks());
        assertEquals(0, new BigDecimal("200.00").compareTo(decision.price()));
        assertEquals("VERIFIED_CLOSE", decision.quoteStatus());
        assertEquals(COMPLETED_2026_08_10.toString(), decision.asOfDate());
        assertFalse(decision.dataComplete());
        assertEquals("NO_TRADE", decision.action());
        assertEquals("NO_TRADE", decision.shortAction());
        assertEquals("NO_TRADE", decision.swingAction());
        assertNull(decision.changePercent(), "無 accepted live 時不得由歷史列相減自行推算漲跌幅");
        assertEquals("UNAVAILABLE", decision.monthlyConfirmation());
        assertEquals("UNAVAILABLE", decision.quarterlyConfirmation());
        assertEquals("UNAVAILABLE", decision.annualConfirmation());
        assertNull(decision.monthlyMa());
        assertNull(decision.quarterlyMa());
        assertNull(decision.annualMa());
        assertNull(decision.kValue());
        assertNull(decision.dValue());
        assertFalse(anyContains(decision.risks(), WHOLE_ROW_FAILURE_RISK), "不是整列失敗");
        String expectedSentence = TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX
                + "（原因：" + reasonCode + "）。 ";
        assertTrue(decision.risks().contains(expectedSentence), "1月~6月 軌須揭露：" + decision.risks());
        assertTrue(decision.shortRisks().contains(expectedSentence), "一周軌須揭露：" + decision.shortRisks());
        assertTrue(decision.swingRisks().contains(expectedSentence), "1周~1月 軌須揭露：" + decision.swingRisks());
        assertFalse(anyContains(decision.risks(), TradingRadarService.US_PRICE_ONLY_TECHNICAL_RISK_PREFIX));
        assertFalse(anyContains(decision.shortRisks(), TradingRadarService.US_PRICE_ONLY_TECHNICAL_RISK_PREFIX));
        assertFalse(anyContains(decision.swingRisks(), TradingRadarService.US_PRICE_ONLY_TECHNICAL_RISK_PREFIX));
        // 不得改用未還原價／未驗證價基算任何指標：序列指標一律沒被呼叫。
        verify(indicatorService, never()).computeFromSeries(anyList());
        // NO_TRADE 必須歸因於技術基準缺值而非大盤：餵進引擎的 regime 是健康的 RISK_ON。
        ArgumentCaptor<TradingRadarRuleEngine.StockInput> captor =
                ArgumentCaptor.forClass(TradingRadarRuleEngine.StockInput.class);
        verify(ruleEngine).evaluateStock(captor.capture());
        assertEquals(TradingRadarRuleEngine.MarketRegime.RISK_ON, captor.getValue().marketRegime());
    }

    @Test
    void 非債券美股配息價基未驗證時改用price_only恢復技術指標_UNVERIFIED() {
        List<StockPriceHistory> rows = usRows565("MSFT");
        TradingRadarDto.StockDecision decision = evaluateUsWithRealPriceOnly("MSFT", rows, UNVERIFIED_BASIS_REASON,
                List.of(usDividendEvent565("MSFT", COMPLETED_2026_08_10.minusDays(60))));

        assertUsPriceOnlyRestored("MSFT", rows, decision, UNVERIFIED_BASIS_REASON);
    }

    @Test
    void 非債券美股正配息列未解決時同樣改用price_only恢復技術指標_UNRESOLVED() {
        // 不比對訊息字串：另一種 Unavailable 原因碼同樣要救，且原因碼原樣進揭露句。
        List<StockPriceHistory> rows = usRows565("MSFT");
        TradingRadarDto.StockDecision decision = evaluateUsWithRealPriceOnly("MSFT", rows, UNRESOLVED_DIVIDEND_REASON,
                List.of(usDividendEvent565("MSFT", COMPLETED_2026_08_10.minusDays(60))));

        assertUsPriceOnlyRestored("MSFT", rows, decision, UNRESOLVED_DIVIDEND_REASON);
    }

    @Test
    void 債券型SGOV正配息列未解決時仍退回不可用_不嘗試price_only() {
        // AssetClassifier 債券名單含 SGOV：配息缺口占 9 日高低區間約 208%，price-only 對債券不成立。
        stubUsStock564("SGOV", usRows565("SGOV"));
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenThrow(new CanonicalDividendFinancialGuard.Unavailable(UNRESOLVED_DIVIDEND_REASON));

        TradingRadarDto.StockDecision decision = decisionOf(newService(), "SGOV");

        verify(adjustedPriceService).adjust(anyList(), anyList());
        verify(adjustedPriceService, never()).priceOnlyBasis(anyList(), anyList());
        assertUsTechnicalUnavailableKeepsClose(decision, UNRESOLVED_DIVIDEND_REASON);
    }

    @Test
    void 非債券美股價基斷層時price_only不成立_退回不可用並揭露斷層原因碼() {
        List<StockPriceHistory> rows = usRows565("MSFT");
        // 第 100 列（含）以前的舊列放大 2.5 倍：模擬沒有被還原的分割，斷層出現在第 99、100 列之間。
        for (int i = 100; i < rows.size(); i++) {
            StockPriceHistory old = rows.get(i);
            BigDecimal scaled = old.getClosePrice().multiply(new BigDecimal("2.5"));
            old.setOpenPrice(scaled);
            old.setHighPrice(scaled);
            old.setLowPrice(scaled);
            old.setClosePrice(scaled);
        }
        String breakReason = PRICE_ONLY_BREAK_PREFIX + rows.get(99).getTradingDate();

        TradingRadarDto.StockDecision decision = evaluateUsWithRealPriceOnly(
                "MSFT", rows, UNVERIFIED_BASIS_REASON, List.of());

        verify(adjustedPriceService).priceOnlyBasis(anyList(), anyList());
        assertUsTechnicalUnavailableKeepsClose(decision, breakReason);
    }

    @Test
    void 非債券美股除息日落在最近15根內時price_only不成立_退回不可用並揭露退避原因碼() {
        List<StockPriceHistory> rows = usRows565("MSFT");
        LocalDate recentExDate = rows.get(10).getTradingDate();   // 含除息日當根共 11 根
        String cooldownReason = PRICE_ONLY_RECENT_EX_DIVIDEND_PREFIX + recentExDate;

        TradingRadarDto.StockDecision decision = evaluateUsWithRealPriceOnly(
                "MSFT", rows, UNVERIFIED_BASIS_REASON, List.of(usDividendEvent565("MSFT", recentExDate)));

        verify(adjustedPriceService).priceOnlyBasis(anyList(), anyList());
        assertUsTechnicalUnavailableKeepsClose(decision, cooldownReason);
        assertFalse(anyContains(decision.risks(), UNVERIFIED_BASIS_REASON),
                "退回時原因碼改為 price-only 這次的訊息，不是首次還原不可用的訊息");
    }

    @Test
    void 美股缺完成收盤價時新分支不可達_仍是CLOSE_PENDING且不呼叫adjust_負向回歸釘() {
        // 負向回歸釘（修正前後皆綠）：只有早於 completedSession 的列、無 live → AcceptedPrice 為 MISSING，
        // 技術序列全空，prepareTechnicalBasis 於 combined 為空處直接回 Prepared.EMPTY，不經 adjust。
        // 新分支可達 ⇒ acceptedPrice.available()；缺完成收盤價時無從被新分支誤救。
        stubUsStock564("ASML", stockRows564("ASML", "美股", LocalDate.of(2026, 8, 7), 241, null));

        TradingRadarDto.StockDecision decision = decisionOf(newService(), "ASML");

        verify(adjustedPriceService, never()).adjust(anyList(), anyList());
        assertNull(decision.price());
        assertEquals("CLOSE_PENDING", decision.quoteStatus());
        assertFalse(anyContains(decision.risks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.shortRisks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.swingRisks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
    }

    @Test
    void 美股無配息時行為不變_技術欄位有值且無新增揭露句() {
        stubUsStock564("AMD", stockRows564("AMD", "美股", COMPLETED_2026_08_10, 241, null));
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenAnswer(invocation -> new DistributionAdjustedPriceService.Adjustment(
                        invocation.getArgument(0), false));
        when(indicatorService.computeFromSeries(anyList())).thenReturn(US_RISK_ON_IND);

        TradingRadarDto.StockDecision decision = decisionOf(newService(), "AMD");

        verify(adjustedPriceService).adjust(anyList(), anyList());
        assertEquals(0, new BigDecimal("200.00").compareTo(decision.price()));
        assertEquals("VERIFIED_CLOSE", decision.quoteStatus());
        assertNotNull(decision.monthlyMa(), "技術指標照舊計算");
        assertNotNull(decision.kValue());
        assertNotNull(decision.dValue());
        assertFalse(anyContains(decision.risks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.shortRisks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.swingRisks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.risks(), WHOLE_ROW_FAILURE_RISK));
    }

    @Test
    void 台股adjust拋Unavailable時仍整列失敗_不套用美股限定分支() {
        // fixture 防呆：completedSession（台北 2026-08-11 05:00 收盤前 → 08-10）當日列須命中 closeSource 白名單，
        // 否則 acceptedPrice 變 MISSING、不經 adjust，結果同樣 price=null 而與整列失敗無法區分。
        stubBaseline();
        stubDivergentRegimes();
        when(priceHistoryRepo.findRecentN("2330", "台股", 500))
                .thenReturn(stockRows564("2330", "台股", COMPLETED_2026_08_10, 241, "TWSE_MI_INDEX"));
        when(alertRepo.findDistinctStockCodeMarket())
                .thenReturn(List.<Object[]>of(new Object[]{"2330", "台股"}));
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenThrow(new CanonicalDividendFinancialGuard.Unavailable(UNRESOLVED_DIVIDEND_REASON));

        TradingRadarDto.StockDecision decision = decisionOf(newService(), "2330");

        verify(adjustedPriceService).adjust(anyList(), anyList());
        assertTrue(decision.risks().contains(WHOLE_ROW_FAILURE_RISK), "台股維持原整列失敗：" + decision.risks());
        assertFalse(anyContains(decision.risks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertNull(decision.price());
        assertEquals("CLOSE_PENDING", decision.quoteStatus());
    }

    private void assertUsOtherExceptionStillFailsWholeRow(RuntimeException probe) {
        stubUsStock564("ASML", stockRows564("ASML", "美股", COMPLETED_2026_08_10, 241, null));
        when(adjustedPriceService.adjust(anyList(), anyList())).thenThrow(probe);

        TradingRadarDto.StockDecision decision = decisionOf(newService(), "ASML");

        verify(adjustedPriceService).adjust(anyList(), anyList());
        assertTrue(decision.risks().contains(WHOLE_ROW_FAILURE_RISK),
                probe.getClass().getSimpleName() + " 必須仍整列失敗：" + decision.risks());
        assertFalse(anyContains(decision.risks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.shortRisks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.swingRisks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertEquals("CLOSE_PENDING", decision.quoteStatus());
        assertNull(decision.price());
    }

    @Test
    void 美股adjust拋IllegalArgumentException時仍整列失敗_偵測過寬的RuntimeException捕捉() {
        assertUsOtherExceptionStillFailsWholeRow(new IllegalArgumentException("probe"));
    }

    @Test
    void 美股adjust拋純IllegalStateException時仍整列失敗_偵測過寬的IllegalStateException捕捉() {
        // Unavailable 是 final 類別並繼承 IllegalStateException；若實作把 catch 寫成 IllegalStateException，
        // 這個純 ISE 會被誤救。
        assertUsOtherExceptionStillFailsWholeRow(new IllegalStateException("probe"));
    }

    private void assertUsPriceOnlyOtherExceptionStillFailsWholeRow(RuntimeException probe) {
        // Task 565 (E)：price-only 路徑中 Unavailable 以外的例外（NPE、IAE、純 ISE…）原樣上拋、整列失敗，
        // 與 Task 564 (f) 探針一致；不得被「price-only 不成立就退回」的 catch 吞掉。
        stubUsStock564("MSFT", usRows565("MSFT"));
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenThrow(new CanonicalDividendFinancialGuard.Unavailable(UNVERIFIED_BASIS_REASON));
        when(adjustedPriceService.priceOnlyBasis(anyList(), anyList())).thenThrow(probe);

        TradingRadarDto.StockDecision decision = decisionOf(newService(), "MSFT");

        verify(adjustedPriceService).adjust(anyList(), anyList());
        verify(adjustedPriceService).priceOnlyBasis(anyList(), anyList());
        assertTrue(decision.risks().contains(WHOLE_ROW_FAILURE_RISK),
                probe.getClass().getSimpleName() + " 必須仍整列失敗：" + decision.risks());
        assertFalse(anyContains(decision.risks(), TradingRadarService.US_DIVIDEND_BASIS_UNVERIFIED_RISK_PREFIX));
        assertFalse(anyContains(decision.risks(), TradingRadarService.US_PRICE_ONLY_TECHNICAL_RISK_PREFIX));
        assertEquals("CLOSE_PENDING", decision.quoteStatus());
        assertNull(decision.price());
    }

    @Test
    void 美股price_only路徑拋IllegalArgumentException時仍整列失敗() {
        assertUsPriceOnlyOtherExceptionStillFailsWholeRow(new IllegalArgumentException("probe"));
    }

    @Test
    void 美股price_only路徑拋純IllegalStateException時仍整列失敗() {
        assertUsPriceOnlyOtherExceptionStillFailsWholeRow(new IllegalStateException("probe"));
    }

    @Test
    void 台股adjust拋Unavailable時不嘗試price_only() {
        // 台股行為完全不變：Unavailable 原樣重拋整列失敗，且 priceOnlyBasis 從未被呼叫。
        stubBaseline();
        stubDivergentRegimes();
        when(priceHistoryRepo.findRecentN("2330", "台股", 500))
                .thenReturn(stockRows564("2330", "台股", COMPLETED_2026_08_10, 241, "TWSE_MI_INDEX"));
        when(alertRepo.findDistinctStockCodeMarket())
                .thenReturn(List.<Object[]>of(new Object[]{"2330", "台股"}));
        when(adjustedPriceService.adjust(anyList(), anyList()))
                .thenThrow(new CanonicalDividendFinancialGuard.Unavailable(UNRESOLVED_DIVIDEND_REASON));

        TradingRadarDto.StockDecision decision = decisionOf(newService(), "2330");

        verify(adjustedPriceService, never()).priceOnlyBasis(anyList(), anyList());
        assertTrue(decision.risks().contains(WHOLE_ROW_FAILURE_RISK));
        assertNull(decision.price());
    }
}
