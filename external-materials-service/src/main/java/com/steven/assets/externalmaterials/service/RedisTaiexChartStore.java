package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.TaiexChartStore;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import static com.steven.assets.externalmaterials.service.FubonTaiexIndexContract.parsePositiveCanonicalIndex;

/** Each hash field stores the last provider microsecond and all four exact decimal prices. */
@Component
@RequiredArgsConstructor
public class RedisTaiexChartStore implements TaiexChartStore {
    private static final String TTL = Long.toString(Duration.ofDays(7).toSeconds());
    private static final int MAX_ATTEMPTS = 5;
    // Only compare bytes in Redis. Java computes the extrema with BigDecimal from the exact prior bar.
    private static final RedisScript<Long> REPLACE = RedisScript.of("""
            local old = redis.call('HGET', KEYS[1], ARGV[1])
            if (old and old ~= ARGV[2]) or (not old and ARGV[2] ~= '') then return 0 end
            redis.call('HSET', KEYS[1], ARGV[1], ARGV[3])
            redis.call('EXPIRE', KEYS[1], ARGV[4])
            return 1
            """, Long.class);
    private final StringRedisTemplate redis;

    static String key(String symbol, LocalDate day) {
        return "chart:taiex:fubon:5m:" + symbol + ":" + day;
    }

    @Override
    public void advance(String symbol, LocalDate day, int slot, Sample sample) {
        String key = key(symbol, day);
        String field = Integer.toString(slot);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String raw = redis.<String, String>opsForHash().get(key, field);
            Bar old = raw == null ? null : decode(day, slot, raw);
            if (raw != null && old == null) throw new IllegalStateException("Invalid stored chart bar");
            Bar next = TaiexChartSeries.advance(old, sample);
            if (old == next) return;
            if (!TaiexChartSeries.valid(day, slot, next)) throw new IllegalArgumentException("Invalid chart slot");
            Long updated = redis.execute(REPLACE, List.of(key), field, raw == null ? "" : raw, encode(next), TTL);
            if (Long.valueOf(1).equals(updated)) return;
        }
        throw new IllegalStateException("Concurrent chart updates exhausted retries");
    }

    @Override
    public Map<Integer, Bar> read(String symbol, LocalDate day) {
        var rows = redis.<String, String>opsForHash().entries(key(symbol, day));
        Map<Integer, Bar> bars = new HashMap<>();
        for (var entry : rows.entrySet()) {
            if (!entry.getKey().matches("0|[1-9][0-9]?")) return Map.of();
            int slot = Integer.parseInt(entry.getKey());
            Bar bar = decode(day, slot, entry.getValue());
            if (bar == null) return Map.of();
            bars.put(slot, bar);
        }
        return bars;
    }

    private static String encode(Bar bar) {
        Instant time = bar.providerTime();
        long micros = Math.addExact(Math.multiplyExact(time.getEpochSecond(), 1_000_000L), time.getNano() / 1_000);
        return String.join(":", Long.toString(micros), bar.open().toPlainString(), bar.high().toPlainString(),
                bar.low().toPlainString(), bar.close().toPlainString());
    }

    private static Bar decode(LocalDate day, int slot, String raw) {
        // At most 19 epoch digits and four decimal values of up to 20 digits plus separator and dot.
        if (raw.length() > 19 + 4 * 22) return null;
        String[] fields = raw.split(":", -1);
        if (fields.length != 5) return null;
        try {
            long micros = Long.parseLong(fields[0]);
            if (!Long.toString(micros).equals(fields[0])) return null;
            var bar = new Bar(FubonTaiexIndexContract.instantFromMicros(micros),
                    parsePositiveCanonicalIndex(fields[1]), parsePositiveCanonicalIndex(fields[2]),
                    parsePositiveCanonicalIndex(fields[3]), parsePositiveCanonicalIndex(fields[4]));
            return TaiexChartSeries.valid(day, slot, bar) ? bar : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
