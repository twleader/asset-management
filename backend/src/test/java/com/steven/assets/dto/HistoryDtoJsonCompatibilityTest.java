package com.steven.assets.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.steven.assets.model.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.assertThat;

class HistoryDtoJsonCompatibilityTest {
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    static Stream<Class<?>> entities() {
        return Stream.of(StockPriceHistory.class, ExchangeRateHistory.class, CommodityPriceHistory.class,
                TaiwanGdpPerCapitaHistory.class, JapanGdpPerCapitaHistory.class, KoreaGdpPerCapitaHistory.class,
                TwseIndexDailyHistory.class, UsIndexDailyHistory.class);
    }
    @ParameterizedTest
    @MethodSource("entities")
    void everySerializedFieldIncludingNullAndSourceMetadataSurvivesProjection(Class<?> type) throws Exception {
        Object row = type.getConstructor().newInstance();
        assertSameJson(row);
        int ordinal = 1;
        for (var field : type.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            Object value;
            if (field.getType() == BigDecimal.class) value = new BigDecimal(ordinal + ".1234");
            else if (field.getType() == String.class) value = field.getName() + "-來源";
            else if (field.getType() == LocalDate.class) value = LocalDate.of(2026, 10, 20).plusDays(ordinal);
            else if (field.getType() == Instant.class) value = Instant.parse("2026-10-20T01:02:03Z").plusSeconds(ordinal);
            else if (field.getType() == Long.class) value = 10000000000L + ordinal;
            else if (field.getType() == Integer.class) value = 2020 + ordinal;
            else if (field.getType() == ExchangeRateSourceCapture.class) value = capture();
            else throw new AssertionError("Add fixture for " + field);
            field.set(row, value);
            ordinal++;
        }
        assertSameJson(row);
    }
    @Test
    void exchangeRateComputedGetterFallbacksRemainPresent() throws Exception {
        ExchangeRateHistory row = ExchangeRateHistory.builder().buyRate(new BigDecimal("31.1")).build();
        assertSameJson(row);
        row.setBuyRate(null);
        row.setSellRate(new BigDecimal("32.2"));
        assertSameJson(row);
        assertThat(mapper.valueToTree(HistoryDto.ExchangeRateHistory.from(row)).has("midRate")).isTrue();
        assertThat(mapper.valueToTree(HistoryDto.ExchangeRateHistory.from(row)).has("fundValuationRate")).isTrue();
    }
    @Test
    void verifiedExchangeRateMetadataIsProjectedWithoutInternalCapture() throws Exception {
        var capture = capture();
        var date = LocalDate.of(2026, 7, 30);
        var buy = new BigDecimal("32.0000");
        var sell = new BigDecimal("32.2000");
        var member = ExchangeRateSourceCapture.memberSha(capture.getSourceSha256(), "USD", date, buy, sell);
        var row = ExchangeRateHistory.builder().id(42L).currency("USD").rateDate(date)
                .buyRate(buy).sellRate(sell).sourceCapture(capture).sourceMemberSha256(member).build();
        assertSameJson(row);
        var json = mapper.valueToTree(HistoryDto.ExchangeRateHistory.from(row));
        assertThat(json.path("id").asLong()).isEqualTo(42L); // history ID, not capture ID
        assertThat(json.path("rateBasis").asText()).isEqualTo("BANK_SPOT_SELLING");
        assertThat(json.path("source").asText()).isEqualTo("BANK_OF_TAIWAN");
        assertThat(json.path("sourceSha256").asText()).isEqualTo("a".repeat(64));
        assertThat(json.path("sourceMemberSha256").asText()).isEqualTo(member);
        assertThat(json.path("sourceUrl").asText()).isEqualTo("https://rate.bot.com.tw/xrt/flcsv/0/day");
        assertThat(json.path("fetchedAt")).isEqualTo(mapper.valueToTree(capture.getCapturedAt()));
        assertThat(json.path("spotBasisVerified").asBoolean()).isTrue();
        assertThat(json.has("sourceCapture")).isFalse();
        assertThat(json.has("rawBody")).isFalse();
        assertThat(json.toString()).doesNotContain("987654321", "raw_body");
    }

    private static ExchangeRateSourceCapture capture() {
        return ExchangeRateSourceCapture.builder().id(987654321L).provider("BANK_OF_TAIWAN")
                .rateBasis("BANK_SPOT_SELLING").sourceUrl("https://rate.bot.com.tw/xrt/flcsv/0/day")
                .capturedAt(Instant.parse("2026-07-30T01:00:00Z")).sourceSha256("a".repeat(64)).build();
    }
    private void assertSameJson(Object row) throws Exception {
        Class<?> dto = Class.forName(HistoryDto.class.getName() + "$" + row.getClass().getSimpleName());
        Object projection = dto.getMethod("from", row.getClass()).invoke(null, row);
        com.fasterxml.jackson.databind.JsonNode projectedJson = mapper.valueToTree(projection);
        com.fasterxml.jackson.databind.JsonNode originalJson = mapper.valueToTree(row);
        // Task 583: the metadata-only ORM relation is internal, not an HTTP field.
        // Keep comparing every other field (including nulls and derived metadata).
        if (row instanceof ExchangeRateHistory) {
            assertThat(projectedJson.has("sourceCapture")).isFalse();
            ((com.fasterxml.jackson.databind.node.ObjectNode) originalJson).remove("sourceCapture");
            // Task 685 keeps every single-currency API unchanged: quote_basis is internal as well.
            assertThat(projectedJson.has("quoteBasis")).isFalse();
            ((com.fasterxml.jackson.databind.node.ObjectNode) originalJson).remove("quoteBasis");
        }
        assertThat(projectedJson).isEqualTo(originalJson);
    }
}
