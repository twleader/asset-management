package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.DividendEvidencePort;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import static com.steven.assets.externalmaterials.model.marketdata.FubonMarketData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FubonDividendEvidenceSyncServiceTest {
    private static final LocalDate HOLIDAY = LocalDate.of(2027, 1, 1);
    private static final Instant NOW = Instant.parse("2027-01-01T05:30:00Z");
    private final FubonMarketAccess access = mock(FubonMarketAccess.class);
    private final MarketCalendar calendar = mock(MarketCalendar.class);
    private final MarketClock clock = mock(MarketClock.class);
    private final FubonRadarScope radar = mock(FubonRadarScope.class);
    private final FubonMarketDataPort client = mock(FubonMarketDataPort.class);
    private final DividendEvidencePort store = mock(DividendEvidencePort.class);

    @BeforeEach void setup() {
        when(clock.instant()).thenReturn(NOW);
        when(calendar.isTwTradingDayKnown(HOLIDAY)).thenReturn(Optional.of(false));
        when(radar.current(2000)).thenReturn(List.of("0056"));
        when(client.dividends(List.of("0056"), HOLIDAY)).thenReturn(new DividendBatch(HOLIDAY, NOW,
                HOLIDAY.minusDays(320), HOLIDAY.plusDays(45),
                List.of(new DividendRow("0056", "PARTIAL", false, "NO_MATCHING_EVENTS", List.of()))));
    }
    private FubonDividendEvidenceSyncService service(String enabled) {
        return new FubonDividendEvidenceSyncService(enabled, new FubonMarketRunGate(access, calendar, clock),
                radar, client, store, clock);
    }

    @Test void runsOnAMarketHolidayWithoutConsultingTheCalendar() {
        var result = service("true").sync(true);
        assertThat(result.outcome()).isEqualTo("DRY_RUN");
        assertThat(result.processedCount()).isEqualTo(1);
        verify(client).dividends(List.of("0056"), HOLIDAY);
        verifyNoInteractions(calendar, store);
    }

    @Test void disabledFlagAndUnreadyAccessStillStopBeforeAnyRead() {
        assertThat(service("false").sync(false).reason()).isEqualTo("DIVIDEND_SYNC_DISABLED");
        when(access.unavailableReason()).thenReturn("MISCONFIGURED");
        assertThat(service("true").sync(false).reason()).isEqualTo("MISCONFIGURED");
        verify(client, never()).dividends(any(), any());
        verifyNoInteractions(radar, store);
    }

    @Test void scheduleCoversEveryDayAtBothTaipeiTimes() throws Exception {
        var schedules = FubonDividendEvidenceSyncService.class.getMethod("scheduled").getAnnotationsByType(Scheduled.class);
        assertThat(schedules).extracting(Scheduled::cron).containsExactly("0 0 9 * * *", "0 30 13 * * *");
        assertThat(schedules).extracting(Scheduled::zone).containsOnly("Asia/Taipei");
    }
}
