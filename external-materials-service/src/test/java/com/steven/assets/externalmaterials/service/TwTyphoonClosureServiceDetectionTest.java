package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.service.port.TyphoonNoticeSourcePort;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class TwTyphoonClosureServiceDetectionTest {
    private final TwMarketClosureQuery store = mock(TwMarketClosureQuery.class);
    private final StockSourceQuery stockSource = mock(StockSourceQuery.class);
    private final IntradayTickStore tickStore = mock(IntradayTickStore.class);

    @Test
    void closureNoticeIsPersistedReloadedAndPurged() {
        assertThat(service(() -> notice("今天停止上班、停止上課。")).detectAndPersistToday()).isTrue();

        verify(store).upsert(any(LocalDate.class), eq("颱風假（臺北市停止上班）"), eq("DGPA"),
                eq("今天停止上班、停止上課。"));
        verify(store).findAll();
        verify(stockSource).deleteTwHistoryOn(any(LocalDate.class));
        verify(tickStore).purgeTwTicksOn(any(LocalDate.class));
    }

    @Test
    void normalOrMissingStatusKeepsTradingDay() {
        assertKeepsTradingDay(() -> notice("今天照常上班、照常上課。"));
        assertKeepsTradingDay(() -> "<html></html>");
    }

    @Test
    void sourceFailureOrInterruptionKeepsTradingDay() {
        assertKeepsTradingDay(() -> { throw new IllegalStateException("DGPA HTTP 503"); });
        assertKeepsTradingDay(() -> { throw new InterruptedException(); });
    }

    private void assertKeepsTradingDay(TyphoonNoticeSourcePort source) {
        assertThat(service(source).detectAndPersistToday()).isFalse();
        verifyNoInteractions(store, stockSource, tickStore);
    }

    private TwTyphoonClosureService service(TyphoonNoticeSourcePort source) {
        return new TwTyphoonClosureService(store, stockSource, tickStore, source);
    }

    private static String notice(String status) {
        return "<TR><TD><FONT>臺北市</FONT></TD><TD><FONT color=#FF0000>" + status + "</FONT></TD></TR>";
    }
}
