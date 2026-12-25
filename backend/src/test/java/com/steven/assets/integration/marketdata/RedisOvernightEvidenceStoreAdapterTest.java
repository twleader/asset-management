package com.steven.assets.integration.marketdata;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers
class RedisOvernightEvidenceStoreAdapterTest {
    private static final String KEY = "market-analysis:overnight:v1:us:2026-11-24";

    @Container static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static LettuceConnectionFactory connection;
    static StringRedisTemplate redis;

    @BeforeAll static void connect() {
        connection = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connection.afterPropertiesSet();
        connection.start();
        redis = new StringRedisTemplate(connection);
        redis.afterPropertiesSet();
    }

    @AfterAll static void close() { connection.destroy(); }

    @Test void keepsTheExactKeyAndTtlAndTheFirstWriteWins() {
        var store = new RedisOvernightEvidenceStoreAdapter(redis);
        assertThat(store.exists(KEY)).isFalse();
        assertThat(store.find(KEY)).isEmpty();

        store.putIfAbsent(KEY, "{\"first\":true}", Duration.ofDays(14));
        assertThat(redis.opsForValue().get(KEY)).isEqualTo("{\"first\":true}");
        assertThat(redis.getExpire(KEY, TimeUnit.SECONDS)).isBetween(14 * 86_400L - 30, 14 * 86_400L);

        store.putIfAbsent(KEY, "{\"first\":false}", Duration.ofMinutes(1));
        assertThat(store.exists(KEY)).isTrue();
        assertThat(store.find(KEY)).contains("{\"first\":true}");
        assertThat(redis.getExpire(KEY, TimeUnit.SECONDS)).isGreaterThan(86_400L);
    }

    @Test void storageFailuresPropagateToTheCaller() {
        StringRedisTemplate broken = mock(StringRedisTemplate.class);
        when(broken.hasKey(anyString())).thenThrow(new IllegalStateException("down"));
        when(broken.opsForValue()).thenThrow(new IllegalStateException("down"));
        var store = new RedisOvernightEvidenceStoreAdapter(broken);
        assertThatThrownBy(() -> store.exists(KEY)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> store.find(KEY)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> store.putIfAbsent(KEY, "{}", Duration.ofDays(14)))
                .isInstanceOf(IllegalStateException.class);
    }
}
