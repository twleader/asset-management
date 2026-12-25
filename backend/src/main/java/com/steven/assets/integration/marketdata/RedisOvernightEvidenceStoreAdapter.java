package com.steven.assets.integration.marketdata;

import com.steven.assets.service.port.OvernightEvidenceStorePort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

@Component
public class RedisOvernightEvidenceStoreAdapter implements OvernightEvidenceStorePort {
    private final StringRedisTemplate redis;

    public RedisOvernightEvidenceStoreAdapter(StringRedisTemplate redis) { this.redis = redis; }

    @Override public boolean exists(String key) { return Boolean.TRUE.equals(redis.hasKey(key)); }
    @Override public Optional<String> find(String key) { return Optional.ofNullable(redis.opsForValue().get(key)); }
    @Override public void putIfAbsent(String key, String json, Duration ttl) {
        redis.opsForValue().setIfAbsent(key, json, ttl);
    }
}
