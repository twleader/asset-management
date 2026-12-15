package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.client.DividendFetchClient;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendFetchResult;
import com.steven.assets.externalmaterials.model.marketdata.DividendData.FetchStatus;
import com.steven.assets.externalmaterials.model.marketdata.DividendEvidenceData.PersistResult;
import com.steven.assets.externalmaterials.service.port.UsDividendDaySource;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class UsDividendBackgroundTest {
    private static final Instant NOW = Instant.parse("2026-12-16T02:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-15");
    private final DividendFetchClient client = mock(DividendFetchClient.class);
    private final DividendSnapshotStore snapshots = mock(DividendSnapshotStore.class);
    private final MarketClock clock = mock(MarketClock.class);
    private final UsDividendDaySource source = mock(UsDividendDaySource.class);
    private final DividendPersister persister = new DividendPersister(
            client, mock(StockSourceQuery.class), snapshots, clock, source);

    private DividendFetchResult result(LocalDate from, LocalDate to, Instant at, FetchStatus status) {
        boolean complete = status == FetchStatus.EMPTY_COMPLETE;
        return new DividendFetchResult(UsDividendDaySource.PROVIDER, List.of(), status, from, to,
                at, complete ? null : "missing", List.of("https://example.org"), 2,
                "NOMINAL_PER_EX_DATE", complete, at);
    }

    @BeforeEach
    void initialize() {
        when(clock.instant()).thenReturn(NOW);
        when(snapshots.record(anyString(), anyString(), any(), any())).thenAnswer(invocation -> {
            DividendFetchResult row = invocation.getArgument(2);
            return new PersistResult(1L, "hash", row.complete(), row.status().name());
        });
        when(client.fetchObservations(anyString(), eq("美股"), anyInt()))
                .thenReturn(List.of(result(TODAY, TODAY.plusDays(45), NOW, FetchStatus.PARTIAL)));
    }

    @Test
    void oneTransportPerRoundIncludingFailuresAndNoManualSupplement() {
        var success = result(TODAY, TODAY, NOW, FetchStatus.EMPTY_COMPLETE);
        var failure = result(TODAY, TODAY, NOW, FetchStatus.FAILED);
        when(source.fetchSessionDay(TODAY)).thenReturn(
                code -> "ABC".equals(code) ? success : failure, code -> failure);
        persister.syncOne("ABC", "美股");
        persister.syncOne("ABC", "台股");
        verifyNoInteractions(source);
        var first = persister.new UsBackgroundRound();
        first.syncSymbol("ABC");
        first.syncSymbol("XYZ");
        verify(source, times(1)).fetchSessionDay(TODAY);
        verify(snapshots).record("ABC", "美股", success, NOW);
        verify(snapshots).record("XYZ", "美股", failure, NOW);
        var second = persister.new UsBackgroundRound();
        second.syncSymbol("ABC");
        second.syncSymbol("XYZ");
        verify(source, times(2)).fetchSessionDay(TODAY);
        verify(snapshots).record("ABC", "美股", failure, NOW);
        verify(snapshots, times(2)).record("XYZ", "美股", failure, NOW);
    }

    @Test
    void skipVerifiedRangeOnlyAndNeverUseAnotherDatesEvidence() {
        var full = result(TODAY, TODAY.plusDays(45), NOW, FetchStatus.EMPTY_COMPLETE);
        when(client.fetchObservations("FULL", "美股", 10)).thenReturn(List.of(full));
        var round = persister.new UsBackgroundRound();
        round.syncSymbol("FULL");
        verifyNoInteractions(source);
        var invalid = result(TODAY.minusDays(1), TODAY.minusDays(1), NOW, FetchStatus.EMPTY_COMPLETE);
        when(source.fetchSessionDay(TODAY)).thenReturn(code -> invalid);
        round.syncSymbol("ABC");
        verify(snapshots, never()).record(anyString(), anyString(), eq(invalid), any());
        var tomorrow = TODAY.plusDays(1);
        var later = NOW.plusSeconds(86400);
        when(clock.instant()).thenReturn(later);
        var next = result(tomorrow, tomorrow, later, FetchStatus.EMPTY_COMPLETE);
        when(source.fetchSessionDay(tomorrow)).thenReturn(code -> next);
        round.syncSymbol("XYZ");
        verify(source).fetchSessionDay(TODAY);
        verify(source).fetchSessionDay(tomorrow);
        verify(snapshots).record("XYZ", "美股", next, later);
    }

    @Test
    void longRangeExceptionDoesNotHideTheSingleDayOrTheOriginalFailure() {
        var x = result(TODAY, TODAY, NOW, FetchStatus.EMPTY_COMPLETE);
        when(source.fetchSessionDay(TODAY)).thenReturn(code -> x);
        when(client.fetchObservations("ABC", "美股", 10)).thenThrow(new IllegalStateException("original"));
        var round = persister.new UsBackgroundRound();
        assertThatThrownBy(() -> round.syncSymbol("ABC")).hasMessage("original");
        round.syncSymbol("XYZ");
        verify(snapshots).record("ABC", "美股", x, NOW);
        verify(snapshots).record("XYZ", "美股", x, NOW);
        verify(source).fetchSessionDay(TODAY);
    }

    @Test
    void thrownFailureAndInvalidFutureObservationCannotCreateSuccess() {
        var round = persister.new UsBackgroundRound();
        when(source.fetchSessionDay(TODAY)).thenThrow(new IllegalStateException("transport"));
        assertThatThrownBy(() -> round.syncSymbol("ABC")).isInstanceOf(IllegalStateException.class);
        round.syncSymbol("XYZ");
        verify(source).fetchSessionDay(TODAY);
        var future = result(TODAY, TODAY, NOW.plusSeconds(10), FetchStatus.EMPTY_COMPLETE);
        doReturn((UsDividendDaySource.Day) code -> future).when(source).fetchSessionDay(TODAY);
        persister.new UsBackgroundRound().syncSymbol("ABC");
        verify(snapshots, never()).record(anyString(), anyString(), eq(future), any());
    }
}
