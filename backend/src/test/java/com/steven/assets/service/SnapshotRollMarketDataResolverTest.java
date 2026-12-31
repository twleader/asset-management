package com.steven.assets.service;

import com.steven.assets.model.ExchangeRateHistory;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.model.marketdata.MarketDataResults.DividendRateResult;
import com.steven.assets.repository.ExchangeRateHistoryRepository;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.service.HistoricalDataService.SnapshotPriceDto;
import com.steven.assets.service.SnapshotRollMarketData.Key;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** SnapshotRollMarketDataResolver 單元測試（Requirement 35 / Task 727）。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@Timeout(20)
class SnapshotRollMarketDataResolverTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 31);
    private static final Key TW = new Key("台股", "0050");
    private static final Key US = new Key("美股", "VOO");

    @Mock ExchangeRateHistoryRepository rateHistRepo;
    @Mock HistoricalDataService historicalDataService;
    @Mock MarketDataService marketDataService;
    @Mock StockPriceHistoryRepository priceHistRepo;

    /** 模擬永不返回的查詢；測試結束才放行，且不理會 interrupt。 */
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void setUp() {
        rate("33.08", TODAY);
        prices(price(TW, "200", TODAY), price(US, "600", TODAY.minusDays(1)));
        dividend(TW, "0.0423914", "Yahoo");
        dividend(US, "0.011", "Yahoo");
    }

    @AfterEach
    void tearDown() {
        release.countDown();
    }

    @Test
    void 正常值全部採用且配息率取六位小數() {
        SnapshotRollMarketData data = resolve(TW, US);

        assertThat(data.usdRate()).isEqualByComparingTo("33.08");
        assertThat(data.prices()).containsOnlyKeys(TW, US);
        assertThat(data.prices().get(US)).isEqualByComparingTo("600");
        assertThat(data.dividendRates()).isEqualTo(Map.of(
                TW, new BigDecimal("0.042391"), US, new BigDecimal("0.011000")));
    }

    @Test
    void 預設值與歷年平均的配息率視為缺漏() {
        dividend(TW, "0.04", "TWSE(3Y平均)");
        dividend(US, "0.01", "預設值");

        SnapshotRollMarketData data = resolve(TW, US);

        assertThat(data.dividendRates()).isEmpty();
        assertThat(data.prices()).containsOnlyKeys(TW, US);
    }

    @Test
    void FinMind配息率須有近期分母收盤價() {
        dividend(TW, "0.04", "FinMind(3Y平均)");
        prices(price(TW, "200", TODAY));

        closestClose(TODAY.minusDays(14));
        assertThat(resolve(TW).dividendRates()).containsOnlyKeys(TW);

        closestClose(TODAY.minusDays(15));
        SnapshotRollMarketData stale = resolve(TW);
        assertThat(stale.dividendRates()).isEmpty();
        assertThat(stale.prices()).containsOnlyKeys(TW);

        when(priceHistRepo.findClosestPrice("0050", "台股", TODAY)).thenReturn(Optional.empty());
        assertThat(resolve(TW).dividendRates()).isEmpty();
    }

    @Test
    void 匯率與價格以十四天為界且不採用未來日期() {
        rate("33.08", TODAY.minusDays(14));
        prices(price(TW, "200", TODAY.minusDays(14)), price(US, "600", TODAY.plusDays(1)));
        SnapshotRollMarketData boundary = resolve(TW, US);
        assertThat(boundary.usdRate()).isEqualByComparingTo("33.08");
        assertThat(boundary.prices()).containsOnlyKeys(TW);

        rate("33.08", TODAY.minusDays(15));
        prices(price(TW, "200", TODAY.minusDays(15)));
        SnapshotRollMarketData stale = resolve(TW, US);
        assertThat(stale.usdRate()).isNull();
        assertThat(stale.prices()).isEmpty();
    }

    @Test
    void 非正值與空值視為缺漏() {
        rate("0", TODAY);
        prices(price(TW, "0", TODAY), new SnapshotPriceDto("VOO", "美股", null, TODAY.toString(),
                null, null, null, null));
        dividend(TW, "0", "Yahoo");
        dividend(US, null, "N/A");

        assertThat(resolve(TW, US)).isEqualTo(SnapshotRollMarketData.empty());
    }

    @Test
    void 單一來源拋例外不影響其他來源() {
        when(rateHistRepo.findClosestRate(anyString(), any())).thenThrow(new IllegalStateException("rate"));
        when(marketDataService.getDividendRate("VOO", "美股")).thenThrow(new IllegalStateException("dividend"));

        SnapshotRollMarketData data = resolve(TW, US);
        assertThat(data.usdRate()).isNull();
        assertThat(data.prices()).containsOnlyKeys(TW, US);
        assertThat(data.dividendRates()).containsOnlyKeys(TW);

        rate("33.08", TODAY);
        when(historicalDataService.getPricesOnDate(anyList(), any())).thenThrow(new IllegalStateException("price"));
        SnapshotRollMarketData withoutPrices = resolve(TW, US);
        assertThat(withoutPrices.usdRate()).isEqualByComparingTo("33.08");
        assertThat(withoutPrices.prices()).isEmpty();
        assertThat(withoutPrices.dividendRates()).containsOnlyKeys(TW);
    }

    @Test
    void 配息率逾時仍保留已完成值且事後完成不改動結果() throws Exception {
        CountDownLatch lateDone = new CountDownLatch(1);
        when(marketDataService.getDividendRate("VOO", "美股")).thenAnswer(call -> {
            awaitRelease();
            lateDone.countDown();
            return new DividendRateResult("VOO", "美股", new BigDecimal("0.01"), "Yahoo", null);
        });

        SnapshotRollMarketData data = resolver(Duration.ofSeconds(1)).resolve(Set.of(TW, US), TODAY);

        assertThat(data.usdRate()).isEqualByComparingTo("33.08");
        assertThat(data.prices()).containsOnlyKeys(TW, US);
        assertThat(data.dividendRates()).containsOnlyKeys(TW);

        release.countDown();
        lateDone.await();
        Thread.sleep(100);
        assertThat(data.dividendRates()).containsOnlyKeys(TW);
    }

    @Test
    void 價格查詢永不返回時在時限內返回並保留匯率與配息率() {
        when(historicalDataService.getPricesOnDate(anyList(), any())).thenAnswer(call -> {
            awaitRelease();
            return List.of();
        });

        long started = System.nanoTime();
        SnapshotRollMarketData data = resolver(Duration.ofSeconds(1)).resolve(Set.of(TW, US), TODAY);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        assertThat(data.usdRate()).isEqualByComparingTo("33.08");
        assertThat(data.prices()).isEmpty();
        assertThat(data.dividendRates()).containsOnlyKeys(TW, US);
    }

    @Test
    void 配息率最多四個並行() {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        when(marketDataService.getDividendRate(anyString(), anyString())).thenAnswer(call -> {
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            Thread.sleep(50);
            running.decrementAndGet();
            return new DividendRateResult(call.getArgument(0), "台股", new BigDecimal("0.01"), "Yahoo", null);
        });
        Set<Key> holdings = new HashSet<>();
        for (int i = 0; i < 12; i++) holdings.add(new Key("台股", "T" + i));

        assertThat(resolver(Duration.ofSeconds(10)).resolve(holdings, TODAY).dividendRates()).hasSize(12);
        assertThat(peak.get()).isEqualTo(4);
    }

    @Test
    void 被中斷時恢復旗標並返回() {
        when(historicalDataService.getPricesOnDate(anyList(), any())).thenAnswer(call -> {
            awaitRelease();
            return List.of();
        });
        Thread.currentThread().interrupt();

        SnapshotRollMarketData data = resolver(Duration.ofSeconds(10)).resolve(Set.of(TW), TODAY);

        assertThat(Thread.interrupted()).isTrue();
        assertThat(data.prices()).isEmpty();
    }

    @Test
    void 空持股仍查匯率但不查價格與配息率() {
        SnapshotRollMarketData data = resolve();

        assertThat(data.usdRate()).isEqualByComparingTo("33.08");
        assertThat(data.prices()).isEmpty();
        assertThat(data.dividendRates()).isEmpty();
        verifyNoInteractions(historicalDataService, marketDataService, priceHistRepo);
    }

    private SnapshotRollMarketData resolve(Key... holdings) {
        return resolver(Duration.ofSeconds(10)).resolve(Set.of(holdings), TODAY);
    }

    private SnapshotRollMarketDataResolver resolver(Duration timeout) {
        return new SnapshotRollMarketDataResolver(
                rateHistRepo, historicalDataService, marketDataService, priceHistRepo, timeout);
    }

    private void awaitRelease() {
        while (true) {
            try {
                release.await();
                return;
            } catch (InterruptedException ignored) {
                // 模擬不回應 interrupt 的外部呼叫。
            }
        }
    }

    private void rate(String mid, LocalDate date) {
        BigDecimal value = new BigDecimal(mid);
        doReturn(Optional.of(ExchangeRateHistory.builder().currency("USD").rateDate(date)
                .buyRate(value).sellRate(value).build())).when(rateHistRepo).findClosestRate("USD", TODAY);
    }

    private void prices(SnapshotPriceDto... rows) {
        when(historicalDataService.getPricesOnDate(anyList(), any())).thenReturn(List.of(rows));
    }

    private static SnapshotPriceDto price(Key key, String price, LocalDate date) {
        return new SnapshotPriceDto(key.stockCode(), key.market(), new BigDecimal(price), date.toString(),
                null, null, null, null);
    }

    private void dividend(Key key, String rate, String source) {
        when(marketDataService.getDividendRate(key.stockCode(), key.market())).thenReturn(new DividendRateResult(
                key.stockCode(), key.market(), rate == null ? null : new BigDecimal(rate), source, null));
    }

    private void closestClose(LocalDate date) {
        when(priceHistRepo.findClosestPrice("0050", "台股", TODAY)).thenReturn(Optional.of(
                StockPriceHistory.builder().stockCode("0050").market("台股").tradingDate(date).build()));
    }
}
