package com.steven.assets.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.steven.assets.model.AppUser;
import com.steven.assets.model.StockDividendHistory;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** Task 704：欄位改用 Instant 後，對外 JSON 仍是不含時區的台北時間，格式與 LocalDateTime 相同。 */
class TimestampBoundaryFormatTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void dividendEntityJsonKeepsTaipeiLocalDateTime() {
        assertThat(updatedAt("2026-07-15T13:35:12.123456Z")).isEqualTo(plain(LocalDateTime.of(2026, 7, 15, 21, 35, 12, 123_456_000)));
        assertThat(updatedAt("2026-07-15T13:35:00Z")).isEqualTo(plain(LocalDateTime.of(2026, 7, 15, 21, 35)))
                .isEqualTo("2026-07-15T21:35:00");
        var empty = mapper.valueToTree(StockDividendHistory.builder().build());
        assertThat(empty.has("updatedAt")).isTrue();
        assertThat(empty.get("updatedAt").isNull()).isTrue();
    }

    @Test
    void userResponseKeepsTaipeiLocalDateTime() {
        var user = AppUser.builder().id(1L).createdAt(Instant.parse("2026-01-15T16:00:00.5Z")).build();
        assertThat(UserDto.UserResponse.from(user, false).createdAt())
                .isEqualTo(LocalDateTime.of(2026, 1, 16, 0, 0, 0, 500_000_000));
    }

    private String updatedAt(String instant) {
        return mapper.valueToTree(StockDividendHistory.builder().updatedAt(Instant.parse(instant)).build())
                .get("updatedAt").asText();
    }

    private String plain(LocalDateTime value) {
        return mapper.valueToTree(value).asText();
    }
}
