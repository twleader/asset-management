package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.externalmaterials.service.port.TxNightReportSourcePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TxNightSessionPollerTest {
    private static final LocalDate DATE = LocalDate.of(2026, 11, 24);
    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private static final String KEY = "market-analysis:overnight:v1:tx:2026-11-24";

    private final MarketCalendar calendar = mock(MarketCalendar.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);

    @BeforeEach
    void tradingDayWithoutEvidence() {
        when(calendar.isTwTradingDayKnown(DATE)).thenReturn(Optional.of(true));
        when(redis.hasKey(KEY)).thenReturn(false);
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void storesParsedReportOnceForFourteenDays() throws Exception {
        poller(() -> Optional.of(report(row("202612", "39,829", "▲8.65%", "92,939")))).capture(at(5, 10));

        var json = ArgumentCaptor.forClass(String.class);
        verify(values).setIfAbsent(eq(KEY), json.capture(), eq(Duration.ofDays(14)));
        var saved = new ObjectMapper().readTree(json.getValue());
        assertEquals("2026-11-24", saved.path("sessionDate").asText());
        assertEquals("2026-11-23", saved.path("nightStartDate").asText());
        assertEquals("202612", saved.path("contractMonth").asText());
        assertEquals("8.65", saved.path("changePct").asText());
        assertEquals("2026-11-23T21:10:00Z", saved.path("observedAt").asText());
    }

    @Test
    void skipsSourceBeforeWindowOnClosedDayOrWhenEvidenceExists() {
        TxNightReportSourcePort source = mock(TxNightReportSourcePort.class);
        poller(source).capture(at(5, 4));
        when(calendar.isTwTradingDayKnown(DATE)).thenReturn(Optional.empty());
        poller(source).capture(at(5, 10));
        when(calendar.isTwTradingDayKnown(DATE)).thenReturn(Optional.of(true));
        when(redis.hasKey(KEY)).thenReturn(true);
        poller(source).capture(at(5, 10));
        verifyNoInteractions(source, values);
    }

    @Test
    void writesNothingWhenSourceIsEmptyFailsOrArrivesAfterOpen() {
        poller(Optional::empty).capture(at(5, 10));
        poller(() -> { throw new HttpTimeoutException("timeout"); }).capture(at(5, 10));
        poller(() -> Optional.of(report(row("202612", "39,829", "▲8.65%", "92,939")))).capture(at(9, 0));
        verifyNoInteractions(values);
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void keepsInterruptFlagWhenSourceIsInterrupted() {
        try {
            poller(() -> { throw new InterruptedException(); }).capture(at(5, 10));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(values);
    }

    private TxNightSessionPoller poller(TxNightReportSourcePort source) {
        return new TxNightSessionPoller(calendar, redis, new ObjectMapper(), source);
    }

    private static Clock at(int hour, int minute) {
        return Clock.fixed(DATE.atTime(hour, minute).atZone(TAIPEI).toInstant(), TAIPEI);
    }

    @Test
    void identifiesNearMonthFromOfficialReportShape() {
        var quote = TxNightSessionPoller.parseReport(report(
                row("202701", "39,962", "▲8.63%", "1,348")
                        + row("202612", "39,829", "▲8.65%", "92,939")), DATE).orElseThrow();
        assertEquals("202612", quote.contractMonth());
        assertEquals(DATE.minusDays(1), quote.nightStartDate());
        assertEquals(new BigDecimal("8.65"), quote.changePct());
    }

    @Test
    void cannotReplaceInvalidFrontMonthWithAValidLaterMonth() {
        assertTrue(TxNightSessionPoller.parseReport(report(
                row("202612", "-", "-", "0")
                        + row("202701", "39,962", "▲8.63%", "1,348")), DATE).isEmpty());
    }

    @Test
    void handlesNegativeMoveAndIgnoresNonMonthlyRows() {
        var quote = TxNightSessionPoller.parseReport(report(
                row("202611W4", "39,962", "▲8.63%", "1,348")
                        + row("202612", "34,829", "▼8.65%", "92,939")), DATE).orElseThrow();
        assertEquals(new BigDecimal("-8.65"), quote.changePct());
    }

    @Test
    void rejectsStaleDateAndRegularSession() {
        String night = report(row("202612", "39,829", "▲8.65%", "92,939"));
        assertTrue(TxNightSessionPoller.parseReport(night, DATE.plusDays(1)).isEmpty());
        assertTrue(TxNightSessionPoller.parseReport(
                night.replace("盤後交易時段行情表", "一般交易時段行情表"), DATE).isEmpty());
    }

    private static String report(String rows) {
        return "<p>日期： 2026/11/24</p><h3>2026/11/23&nbsp;&nbsp;15:00~次日05:00 盤後交易時段行情表</h3>"
                + "<table><tbody>" + rows + "</tbody></table>";
    }

    private static String row(String contract, String last, String change, String volume) {
        return "<tr><td>TX</td><td>" + contract + "</td><td>36,671</td><td>40,324</td><td>36,280</td><td>"
                + last + "</td><td>▲3170</td><td>" + change + "</td><td>" + volume + "</td></tr>";
    }
}
