package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.StockMarketData;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowCallbackHandler;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StockSourceQueryDatedCloseTest {

    @Test
    @SuppressWarnings("unchecked")
    void latestDateAndCloseComeFromOneOrderedRowQuery() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true);
        when(rows.getObject(1, LocalDate.class)).thenReturn(LocalDate.of(2026, 8, 20));
        when(rows.getBigDecimal(2)).thenReturn(new BigDecimal("52.30"));
        AtomicReference<String> sql = new AtomicReference<>();
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    sql.set(invocation.getArgument(0));
                    ResultSetExtractor<StockMarketData.DatedClose> extractor = invocation.getArgument(2);
                    return extractor.extractData(rows);
                });

        StockMarketData.DatedClose result = new StockSourceQuery(jdbc)
                .findLatestDatedClose("0056", "台股").orElseThrow();

        assertThat(result.date()).isEqualTo(LocalDate.of(2026, 8, 20));
        assertThat(result.close()).isEqualByComparingTo("52.30");
        assertThat(sql.get()).contains("SELECT trading_date, close_price")
                .contains("ORDER BY trading_date DESC LIMIT 1")
                .doesNotContain("MAX(trading_date)");
        verify(jdbc).query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class));
    }

    @Test
    void closesSinceBindAllConditionsAndKeepAscendingOrder() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        LocalDate since = LocalDate.of(2022, 12, 17);
        ResultSet rows = mock(ResultSet.class);
        when(rows.getObject(1, LocalDate.class))
                .thenReturn(LocalDate.of(2025, 6, 10), LocalDate.of(2025, 6, 18));
        when(rows.getBigDecimal(2)).thenReturn(new BigDecimal("188.65"), new BigDecimal("47.57"));
        AtomicReference<String> sql = new AtomicReference<>();
        doAnswer(invocation -> {
            sql.set(invocation.getArgument(0));
            RowCallbackHandler handler = invocation.getArgument(1);
            handler.processRow(rows);
            handler.processRow(rows);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), eq("0050"), eq("台股"), eq(since));

        List<StockMarketData.DatedClose> result = new StockSourceQuery(jdbc)
                .findDatedClosesSince("0050", "台股", since);

        assertThat(result).containsExactly(
                new StockMarketData.DatedClose(LocalDate.of(2025, 6, 10), new BigDecimal("188.65")),
                new StockMarketData.DatedClose(LocalDate.of(2025, 6, 18), new BigDecimal("47.57")));
        assertThat(sql.get()).contains("stock_code=? AND market=? AND trading_date >= ?")
                .contains("close_price > 0")
                .endsWith("ORDER BY trading_date");
    }
}
