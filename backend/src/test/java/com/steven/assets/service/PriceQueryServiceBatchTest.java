package com.steven.assets.service;

import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.repository.StockPriceHistoryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Task 428: Redis misses use the already-bounded exact-pair series, never a hidden repository N+1. */
@ExtendWith(MockitoExtension.class)
class PriceQueryServiceBatchTest {
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> values;
    @Mock private StockPriceHistoryRepository historyRepository;
    @Mock private MarketDataService marketDataService;

    @Test
    void quoteBatch以完整market加code鍵讀取且miss不再查repository() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.multiGet(anyList())).thenReturn(Arrays.asList(
                "{\"stockCode\":\"2330\",\"market\":\"台股\",\"price\":100,\"tradingDate\":\"2026-09-12\"}",
                null));
        PriceQueryService service = new PriceQueryService(new com.steven.assets.integration.marketdata.RedisPriceCacheReadAdapter(redis), historyRepository, new com.steven.assets.integration.marketdata.PriceRefreshHttpAdapter("http://unused"),
                marketDataService, Clock.systemUTC());
        PriceQueryService.PriceKey tw = new PriceQueryService.PriceKey("2330", "台股");
        PriceQueryService.PriceKey us = new PriceQueryService.PriceKey("2330", "美股");
        Map<PriceQueryService.PriceKey, Optional<PriceQueryService.LivePrice>> result = service.getLiveBatch(
                Set.of(tw, us), Map.of(tw, List.of(), us, List.of(
                        history("2330", "美股", "2026-09-11", "90"),
                        history("2330", "美股", "2026-09-10", "80"))));

        assertThat(result.get(tw)).isPresent();
        assertThat(result.get(us)).isPresent();
        assertThat(result.get(us).orElseThrow().price()).isEqualByComparingTo("90");
        verify(historyRepository, never()).findRecentN(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void taiwanCacheRequiresExactSharesAndExplicitTradeEvidence() {
        when(redis.opsForValue()).thenReturn(values);
        PriceQueryService service = new PriceQueryService(new com.steven.assets.integration.marketdata.RedisPriceCacheReadAdapter(redis), historyRepository,
                new com.steven.assets.integration.marketdata.PriceRefreshHttpAdapter("http://unused"), marketDataService, Clock.systemUTC());
        var key = new PriceQueryService.PriceKey("2330", "台股");
        String live = """
                {"stockCode":"2330","market":"台股","price":100,"previousClose":99,
                 "closed":false,"quoteStatus":"LIVE","source":"FUBON","volume":%s}
                """;
        for (String raw : List.of("599000", "\"599000\"", "599001", "599000.1", "18446744073710150616", "true", "null")) {
            when(values.multiGet(anyList())).thenReturn(List.of(live.formatted(raw)));
            var quote = service.getLiveBatch(Set.of(key), Map.of()).get(key).orElseThrow();
            assertThat(quote.quoteStatus()).isEqualTo("LIVE");
            assertThat(quote.closed()).isFalse();
            if (raw.equals("599000") || raw.equals("\"599000\"")) assertThat(quote.volume()).isEqualTo(599000L);
            else if (raw.equals("599001")) assertThat(quote.volume()).isEqualTo(599001L);
            else assertThat(quote.volume()).as(raw).isNull();
        }
        String invalid = live.formatted("599000").replace("\"LIVE\"", "null")
                .replace("false", "\"unverified\"").replace("\"FUBON\"", "42");
        when(values.multiGet(anyList())).thenReturn(List.of(invalid));
        var quote = service.getLiveBatch(Set.of(key), Map.of()).get(key).orElseThrow();
        assertThat(quote.closed()).isNull();
        assertThat(quote.quoteStatus()).isNull();
        assertThat(quote.source()).isNull();
    }

    private static StockPriceHistory history(String code, String market, String date, String close) {
        return StockPriceHistory.builder().stockCode(code).market(market).tradingDate(LocalDate.parse(date))
                .closePrice(new BigDecimal(close)).build();
    }
}
