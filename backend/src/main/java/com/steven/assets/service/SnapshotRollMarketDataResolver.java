package com.steven.assets.service;

import com.steven.assets.model.marketdata.MarketDataResults.DividendRateResult;
import com.steven.assets.repository.ExchangeRateHistoryRepository;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.service.SnapshotRollMarketData.Key;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 在快照寫入交易之外取得換日所需的匯率、價格與配息率（Task 727）。
 *
 * <p>各來源失敗或逾時都只降級為缺漏，不拋例外。所有查詢都在 virtual thread 執行並共用同一個截止時間，
 * 因為價格查詢會間接觸發沒有 timeout 的交易日曆 HTTP 查詢，不可占住排程執行緒。
 */
@Slf4j
@Service
public class SnapshotRollMarketDataResolver {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(120);
    private static final int MAX_AGE_DAYS = 14;
    private static final int DIVIDEND_CONCURRENCY = 4;
    /** 固定參考值與歷年殖利率平均，都不是以近期股價計算。 */
    private static final Set<String> UNUSABLE_DIVIDEND_SOURCES = Set.of("預設值", "TWSE(3Y平均)");

    private final ExchangeRateHistoryRepository rateHistRepo;
    private final HistoricalDataService historicalDataService;
    private final MarketDataService marketDataService;
    private final StockPriceHistoryRepository priceHistRepo;
    private final Duration timeout;

    @Autowired
    public SnapshotRollMarketDataResolver(ExchangeRateHistoryRepository rateHistRepo,
                                          HistoricalDataService historicalDataService,
                                          MarketDataService marketDataService,
                                          StockPriceHistoryRepository priceHistRepo) {
        this(rateHistRepo, historicalDataService, marketDataService, priceHistRepo, DEFAULT_TIMEOUT);
    }

    SnapshotRollMarketDataResolver(ExchangeRateHistoryRepository rateHistRepo,
                                   HistoricalDataService historicalDataService,
                                   MarketDataService marketDataService,
                                   StockPriceHistoryRepository priceHistRepo,
                                   Duration timeout) {
        this.rateHistRepo = rateHistRepo;
        this.historicalDataService = historicalDataService;
        this.marketDataService = marketDataService;
        this.priceHistRepo = priceHistRepo;
        this.timeout = timeout;
    }

    public SnapshotRollMarketData resolve(Set<Key> holdings, LocalDate today) {
        long deadline = System.nanoTime() + timeout.toNanos();
        LocalDate oldest = today.minusDays(MAX_AGE_DAYS);
        AtomicReference<BigDecimal> usdRate = new AtomicReference<>();
        AtomicReference<Map<Key, BigDecimal>> prices = new AtomicReference<>(Map.of());
        Map<Key, BigDecimal> dividendRates = new ConcurrentHashMap<>();
        Semaphore dividendSlots = new Semaphore(DIVIDEND_CONCURRENCY);
        CountDownLatch pending = new CountDownLatch(holdings.isEmpty() ? 1 : 2 + holdings.size());

        // 不用 try-with-resources：close() 會等待未完成的工作。
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            submit(executor, pending, "匯率", () -> usdRate.set(findUsdRate(today, oldest)));
            if (!holdings.isEmpty()) {
                submit(executor, pending, "價格", () -> prices.set(findPrices(holdings, today, oldest)));
                for (Key key : holdings) {
                    submit(executor, pending, "配息率 " + key, () -> {
                        dividendSlots.acquire();
                        try {
                            BigDecimal rate = findDividendRate(key, today, oldest);
                            if (rate != null) dividendRates.put(key, rate);
                        } finally {
                            dividendSlots.release();
                        }
                    });
                }
            }
            if (!pending.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                log.warn("換日市場資料逾時，未完成 {} 項，只採用已完成者", pending.getCount());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("換日市場資料查詢被中斷，只採用已完成者");
        } finally {
            executor.shutdownNow();
        }
        // record 會複製 map，之後才完成的背景工作不影響已回傳的結果。
        return new SnapshotRollMarketData(usdRate.get(), prices.get(), dividendRates);
    }

    private static void submit(ExecutorService executor, CountDownLatch pending, String label, Lookup lookup) {
        executor.execute(() -> {
            try {
                lookup.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("換日市場資料查詢失敗 {}: {}", label, e.getMessage());
            } finally {
                pending.countDown();
            }
        });
    }

    private BigDecimal findUsdRate(LocalDate today, LocalDate oldest) {
        BigDecimal rate = rateHistRepo.findClosestRate("USD", today)
                .filter(row -> !row.getRateDate().isBefore(oldest))
                .map(row -> row.getMidRate())
                .filter(SnapshotRollMarketDataResolver::positive)
                .orElse(null);
        if (rate == null) log.warn("換日查無 {} 天內的 USD 中價", MAX_AGE_DAYS);
        return rate;
    }

    private Map<Key, BigDecimal> findPrices(Set<Key> holdings, LocalDate today, LocalDate oldest) {
        List<Map<String, String>> stocks = holdings.stream()
                .map(key -> Map.of("code", key.stockCode(), "market", key.market()))
                .toList();
        Map<Key, BigDecimal> result = new HashMap<>();
        for (HistoricalDataService.SnapshotPriceDto row : historicalDataService.getPricesOnDate(stocks, today)) {
            if (!positive(row.price()) || row.tradingDate() == null) continue;
            LocalDate tradingDate = LocalDate.parse(row.tradingDate());
            if (tradingDate.isBefore(oldest) || tradingDate.isAfter(today)) continue;
            result.put(new Key(row.market(), row.stockCode()), row.price());
        }
        if (result.size() < holdings.size()) {
            log.warn("換日缺少近期價格: {}", holdings.stream().filter(key -> !result.containsKey(key)).toList());
        }
        return result;
    }

    private BigDecimal findDividendRate(Key key, LocalDate today, LocalDate oldest) {
        DividendRateResult result = marketDataService.getDividendRate(key.stockCode(), key.market());
        if (result == null || !positive(result.dividendRate())) {
            log.info("換日查無配息率 {}", key);
            return null;
        }
        String source = result.source();
        if (source != null && UNUSABLE_DIVIDEND_SOURCES.contains(source)) {
            log.info("換日不採用配息率 {} source={}", key, source);
            return null;
        }
        // FinMind 配息率的分母是本庫最近一筆收盤價，來源不檢查日期。
        if (source != null && source.startsWith("FinMind")
                && priceHistRepo.findClosestPrice(key.stockCode(), key.market(), today)
                        .filter(row -> !row.getTradingDate().isBefore(oldest)).isEmpty()) {
            log.info("換日不採用配息率 {} source={}，分母收盤價過舊或查無", key, source);
            return null;
        }
        BigDecimal rate = result.dividendRate().setScale(6, RoundingMode.HALF_UP);
        return positive(rate) ? rate : null;
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    @FunctionalInterface
    private interface Lookup {
        void run() throws InterruptedException;
    }
}
