package com.steven.assets.externalmaterials.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NewsPollerScheduleTest {
    private static final Instant NOON_SLOT = Instant.parse("2026-12-30T03:45:02Z");
    private static final Instant MIDNIGHT_SLOT = Instant.parse("2026-12-30T16:00:02Z");

    @Mock CrawlerScheduleQuery schedule;
    @InjectMocks NewsPoller poller;

    @BeforeEach
    void enable() {
        ReflectionTestUtils.setField(poller, "enabled", true);
    }

    @Test
    void earlyCallbackStillReadsConfiguredMinuteIncludingMidnight() throws NoSuchMethodException {
        Scheduled trigger = NewsPoller.class.getMethod("tick").getAnnotation(Scheduled.class);
        assertThat(trigger.zone()).isEqualTo("Asia/Taipei");
        CronExpression ticker = CronExpression.parse(trigger.cron());
        CronExpression oldTicker = CronExpression.parse("0 * * * * *");
        when(schedule.enabledTimes("news-poller")).thenReturn(List.of(new int[]{11, 45}, new int[]{0, 0}));

        for (Instant slot : List.of(NOON_SLOT, MIDNIGHT_SLOT)) {
            ZonedDateTime before = slot.minusSeconds(3).atZone(ZoneId.of(trigger.zone()));
            Instant next = ticker.next(before).toInstant();
            assertThat(next).isEqualTo(slot);
            assertThat(ticker.next(next.atZone(before.getZone())).toInstant()).isEqualTo(slot.plusSeconds(60));
            assertThat(poller.isScheduledAt(oldTicker.next(before).toInstant().minusMillis(1))).isFalse();
            assertThat(poller.isScheduledAt(next.minusMillis(1))).isTrue();
            assertThat(poller.isScheduledAt(next.plusSeconds(60))).isFalse();
        }
    }

    @Test
    void onlyQueryFailureUsesDefaultTimes() {
        Instant morning = Instant.parse("2026-12-30T00:20:02Z");
        when(schedule.enabledTimes("news-poller")).thenReturn(List.of()).thenThrow(new IllegalStateException("offline"));
        assertThat(poller.isScheduledAt(morning)).isFalse();
        assertThat(poller.isScheduledAt(morning)).isTrue();
        assertThat(poller.isScheduledAt(Instant.parse("2026-12-30T03:30:02Z"))).isTrue();
        assertThat(poller.isScheduledAt(Instant.parse("2026-12-30T10:00:02Z"))).isTrue();
        assertThat(poller.isScheduledAt(NOON_SLOT)).isFalse();
    }

    @Test
    void disabledSkipsWarmupAndScheduleQuery() {
        ReflectionTestUtils.setField(poller, "enabled", false);
        assertThat(poller.shouldWarmupAt(NOON_SLOT)).isFalse();
        poller.tick();
        verifyNoInteractions(schedule);
    }

    @Test
    void onlyExactTaipeiMaintenanceDateSkipsWarmupAndNeverCancelsTick() {
        for (String value : List.of("", "invalid", "2026-12-30", "2026-12-31 ", "2027-01-01")) {
            ReflectionTestUtils.setField(poller, "skipWarmupDate", value);
            assertThat(poller.shouldWarmupAt(MIDNIGHT_SLOT)).isTrue();
        }
        ReflectionTestUtils.setField(poller, "skipWarmupDate", "2026-12-31");
        assertThat(poller.shouldWarmupAt(MIDNIGHT_SLOT.minusSeconds(3))).isTrue();
        assertThat(poller.shouldWarmupAt(MIDNIGHT_SLOT)).isFalse();
        when(schedule.enabledTimes("news-poller")).thenReturn(List.of(new int[]{0, 0}));
        assertThat(poller.isScheduledAt(MIDNIGHT_SLOT)).isTrue();
    }
}
