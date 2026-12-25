package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.MarketDataTransportPort;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class MarketCalendarSpringWiringTest {

    @Test
    void springContextUsesTheProductionMarketDataConstructor() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            DgpaCalendarAuthority dgpa = year -> Optional.empty();
            context.registerBean(MarketDataFetchService.class,
                    () -> new MarketDataFetchService(null, null, mock(MarketDataTransportPort.class), dgpa));
            context.register(MarketCalendar.class);
            context.refresh();

            MarketCalendar calendar = context.getBean(MarketCalendar.class);
            assertThat(calendar).isNotNull();
            assertThat(context.getBean(MarketDataFetchService.class)).isNotNull();
            assertThat(calendar.isUsTradingDay(LocalDate.of(2026, 8, 13))).isTrue();
        }
    }
}
