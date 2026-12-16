package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.LivePriceFetchPort;
import com.steven.assets.externalmaterials.service.port.PriceProjectionPort;
import com.steven.assets.externalmaterials.service.port.StockMarketRepository;
import com.steven.assets.externalmaterials.service.port.StockUniversePort;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PricePollerUsOpeningTest {
    private final LivePriceFetchPort prices = mock(LivePriceFetchPort.class);
    private final UsPriceBasisProducer producer = mock(UsPriceBasisProducer.class);
    private final StockUniversePort universe = mock(StockUniversePort.class);
    private final TwLiveQuoteDispatcher tw = mock(TwLiveQuoteDispatcher.class);

    private PricePoller poller(MarketClock clock) {
        return new PricePoller(prices, mock(PriceProjectionPort.class), mock(StockMarketRepository.class),
                universe, clock, tw, producer, Runnable::run);
    }

    private void includeHolding() {
        doAnswer(call -> {
            call.<Set<String>>getArgument(1).add("VT");
            return null;
        }).when(universe).collectHeldStockCodes(anySet(), anySet(), anySet());
    }

    @Test
    void onlyTheOpeningWindowInNewYorkIsEligibleAcrossDstAndHolidays() {
        includeHolding();
        for (String tick : List.of("2026-06-18T13:29:59Z", "2026-06-18T13:30:00Z",
                "2026-06-18T13:35:00Z", "2026-06-19T13:30:00Z", "2026-12-13T14:30:00Z",
                "2026-12-14T14:34:59Z", "2026-12-14T14:35:00Z")) {
            var clock = new MarketClock(new MarketCalendar(null), Clock.fixed(Instant.parse(tick), ZoneOffset.UTC));
            poller(clock).scheduledUsIntradayUpdate();
        }
        verify(producer).requestCapture(Instant.parse("2026-06-18T13:30:00Z"));
        verify(producer).requestCapture(Instant.parse("2026-12-14T14:34:59Z"));
        verifyNoMoreInteractions(producer);
        verify(prices, times(4)).getStockPrice("VT", "美股");
    }

    @Test
    void emptyPollWarmupAndManualRefreshDoNotUseTheOpeningRetry() {
        var tick = Instant.parse("2026-12-14T14:30:00Z");
        var clock = new MarketClock(new MarketCalendar(null), Clock.fixed(tick, ZoneOffset.UTC));
        var poller = poller(clock);
        poller.scheduledUsIntradayUpdate();
        includeHolding();
        doAnswer(call -> {
            call.<Set<String>>getArgument(1).add("VT");
            return null;
        }).when(universe).collectAllStockCodes(anySet(), anySet(), anySet());
        when(tw.refresh(anySet())).thenReturn(TwLiveQuoteBatchResult.open(0, 0, 0, 0));
        poller.warmCacheOnStartup();
        poller.refreshAll();
        verifyNoInteractions(producer);
        poller.scheduledUsIntradayUpdate();
        verify(producer).requestCapture(tick);
        verify(prices, times(3)).getStockPrice("VT", "美股");
    }

    @Test
    void concurrentTicksRollbackAndLaunchFailureCannotRepeatOrBlockLiveQuotes() throws Exception {
        includeHolding();
        var first = Instant.parse("2026-12-14T14:30:00Z");
        var next = Instant.parse("2026-12-15T14:32:00Z");
        var clock = mock(MarketClock.class);
        when(clock.isUsMarketOpen()).thenReturn(true);
        when(clock.instant()).thenReturn(first);
        doThrow(new IllegalStateException()).when(producer).requestCapture(first);
        var poller = poller(clock);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = IntStream.range(0, 8).mapToObj(i -> pool.submit(poller::scheduledUsIntradayUpdate)).toList();
            for (Future<?> task : tasks) task.get();
        }
        when(clock.instant()).thenReturn(next, first, next.plusSeconds(120));
        poller.scheduledUsIntradayUpdate();
        poller.scheduledUsIntradayUpdate();
        poller.scheduledUsIntradayUpdate();
        verify(producer).requestCapture(first);
        verify(producer).requestCapture(next);
        verifyNoMoreInteractions(producer);
        verify(prices, times(11)).getStockPrice("VT", "美股");
    }
}
