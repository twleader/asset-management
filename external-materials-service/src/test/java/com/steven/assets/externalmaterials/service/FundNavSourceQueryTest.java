package com.steven.assets.externalmaterials.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** fetched_at 為 timestamptz（Task 704），寫入時綁 UTC 的 OffsetDateTime。 */
class FundNavSourceQueryTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 1);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final FundNavSourceQuery query = new FundNavSourceQuery(jdbc);

    @Test
    void navFetchedAtIsUtcOffsetDateTime() {
        query.upsertNav("F1", DATE, BigDecimal.ONE, "FUNDCLEAR");

        assertUtcFetchedAt("INSERT INTO fund_nav", 5);
    }

    @Test
    void dividendFetchedAtIsUtcOffsetDateTime() {
        query.upsertDividend("F1", DATE, BigDecimal.ONE, "TWD", "MONTHLY");

        assertUtcFetchedAt("INSERT INTO fund_dividend_history", 6);
    }

    private void assertUtcFetchedAt(String sql, int count) {
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(startsWith(sql), args.capture());
        assertThat(args.getValue()).hasSize(count);
        assertThat(args.getValue()[count - 1]).isInstanceOfSatisfying(OffsetDateTime.class,
                at -> assertThat(at.getOffset()).isEqualTo(ZoneOffset.UTC));
    }
}
