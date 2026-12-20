package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.TaiexChartStore.Bar;
import com.steven.assets.externalmaterials.service.port.TaiexChartStore.Sample;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class RedisTaiexChartStoreIntegrationTest {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    private static final String SYMBOL = "TESTIDX";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);
    private static final String KEY = RedisTaiexChartStore.key(SYMBOL, DAY);
    private static final Instant INITIAL = Instant.parse("2026-12-18T01:04:59.123456Z");
    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;
    private RedisTaiexChartStore store;

    @BeforeEach
    void setUp() {
        factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
        redis.delete(KEY);
        store = new RedisTaiexChartStore(redis);
    }

    @AfterEach
    void tearDown() {
        factory.destroy();
    }

    @Test
    void exactDecimalsAndMicrosecondsAdvanceOnlyTheirSlotAndReplaysNeverChangeExtremaOrTtl() {
        var open = new BigDecimal("9876543210.1234567893");
        var high = new BigDecimal("9876543210.1234567895");
        var low = new BigDecimal("9876543210.1234567892");
        var close = new BigDecimal("9876543210.1234567894");
        store.advance(SYMBOL, DAY, 0, new Sample(INITIAL, open));
        store.advance(SYMBOL, DAY, 0, new Sample(INITIAL.plusNanos(1_000), high));
        store.advance(SYMBOL, DAY, 0, new Sample(INITIAL.plusNanos(2_000), low));
        Instant last = INITIAL.plusNanos(3_000);
        store.advance(SYMBOL, DAY, 0, new Sample(last, close));
        store.advance(SYMBOL, DAY, 1, new Sample(INITIAL.plusSeconds(10),
                new BigDecimal("12345678901234567890.0000000000")));
        assertThat(redis.getExpire(KEY, TimeUnit.SECONDS)).isBetween(604_795L, 604_800L);
        redis.expire(KEY, Duration.ofSeconds(60));
        store.advance(SYMBOL, DAY, 0, new Sample(INITIAL, BigDecimal.ONE));
        store.advance(SYMBOL, DAY, 0, new Sample(last, new BigDecimal("99999999999999999999")));
        assertThat(redis.getExpire(KEY, TimeUnit.SECONDS)).isBetween(55L, 60L);
        var series = store.read(SYMBOL, DAY);
        assertThat(series).hasSize(2).containsEntry(0, new Bar(last, open, high, low, close));
        assertThat(series.get(1)).isEqualTo(new Bar(INITIAL.plusSeconds(10), new BigDecimal("12345678901234567890")));
        assertThat(store.read("OTHER", DAY)).isEmpty();
        assertThat(store.read(SYMBOL, DAY.plusDays(1))).isEmpty();
        assertThat(TaiexChartSeries.render(INITIAL.plusSeconds(11), series)).hasSize(55)
                .first().satisfies(point -> assertThat(point.close()).isEqualTo(close));
    }

    @Test
    void retryWithNewPriorBarRetainsThePeakWrittenBetweenReadAndReplace() {
        store.advance(SYMBOL, DAY, 0, new Sample(INITIAL, BigDecimal.TWO));
        var competing = new RedisTaiexChartStore(new StringRedisTemplate(factory) {
            private boolean first = true;

            @Override
            public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
                if (first) {
                    first = false;
                    store.advance(SYMBOL, DAY, 0, new Sample(INITIAL.plusNanos(1_000), BigDecimal.TEN));
                }
                return super.execute(script, keys, args);
            }
        });
        Instant last = INITIAL.plusNanos(2_000);
        competing.advance(SYMBOL, DAY, 0, new Sample(last, BigDecimal.ONE));
        assertThat(store.read(SYMBOL, DAY)).containsEntry(0, new Bar(last, BigDecimal.TWO, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ONE));
    }

    @Test
    void closingMinuteUsesTheSameOhlcRulesAndRejectsLaterEvents() {
        Instant start = Instant.parse("2026-12-18T05:30:00Z");
        Instant end = start.plusSeconds(60).minusNanos(1_000);
        store.advance(SYMBOL, DAY, 54, new Sample(start, BigDecimal.TEN));
        store.advance(SYMBOL, DAY, 54, new Sample(start.plusSeconds(15), new BigDecimal("0.0000000001")));
        store.advance(SYMBOL, DAY, 54, new Sample(start.plusSeconds(30), new BigDecimal("20.0000000000")));
        store.advance(SYMBOL, DAY, 54, new Sample(end, BigDecimal.ONE));
        assertThatThrownBy(() -> store.advance(SYMBOL, DAY, 54, new Sample(start.plusSeconds(60), BigDecimal.TWO)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(store.read(SYMBOL, DAY)).containsEntry(54, new Bar(end, BigDecimal.TEN, new BigDecimal("20"),
                new BigDecimal("0.0000000001"), BigDecimal.ONE));
    }

    @Test
    void invalidDecimalRangeOrSlotRejectsTheWholeSeries() {
        store.advance(SYMBOL, DAY, 0, new Sample(INITIAL, BigDecimal.TEN));
        Instant time = INITIAL.plusSeconds(10);
        String stamp = Long.toString(time.getEpochSecond() * 1_000_000 + time.getNano() / 1_000);
        for (String price : List.of("0", "-1", "0.00000000001", "123456789012345678901")) {
            assertThatThrownBy(() -> store.advance(SYMBOL, DAY, 1, new Sample(time, new BigDecimal(price))))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(store.read(SYMBOL, DAY)).hasSize(1);
        for (String invalid : List.of("1E5:100000:1:2", "01:2:1:2", "1:2:0:2", "1:2:1:3", "1:2:2:2",
                "2:2:1:0.00000000001", "1:123456789012345678901:1:1", "1:2:1:", "1:2:1")) {
            redis.opsForHash().put(KEY, "1", stamp + ":" + invalid);
            assertThat(store.read(SYMBOL, DAY)).as("malformed OHLC %s", invalid).isEmpty();
        }
        redis.opsForHash().put(KEY, "1", stamp + ":1:2:1:2");
        assertThat(store.read(SYMBOL, DAY)).hasSize(2);
        redis.opsForHash().put(KEY, "0", stamp + ":1:2:1:2");
        assertThat(store.read(SYMBOL, DAY)).isEmpty();
    }
}
