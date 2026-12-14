package com.steven.assets.service;

import com.steven.assets.model.CanonicalDividend;
import com.steven.assets.model.StockDividendHistory;
import com.steven.assets.repository.StockDividendHistoryRepository;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class UsCurrentSessionDividendEvidenceTest {
    private static final CanonicalDividend.Key KEY = new CanonicalDividend.Key("GOOGL", "美股");
    private static final LocalDate PRIOR = LocalDate.parse("2026-10-23");
    private static final LocalDate SESSION = PRIOR.plusDays(3);
    private static final Instant AT = Instant.parse("2026-10-26T13:45:00Z");
    private static final BigDecimal CASH = new BigDecimal("0.4084");
    private final StockDividendHistoryRepository history = mock(StockDividendHistoryRepository.class);
    private final CanonicalDividendRepository canonical = mock(CanonicalDividendRepository.class);
    private final UsCurrentSessionDividendEvidence source = new UsCurrentSessionDividendEvidence(canonical, history);
    private final UsCompletedPriceBasis.Snapshot basis = UsPriceBasisTestFixtures.snapshot(KEY.code(), PRIOR);

    @Test void requiresExplicitSessionCoverageAndBindsItToTheSameReceiptAndInstant() {
        var empty = receipt(1, SESSION, true, List.of(), AT);
        facts(receipt(1, PRIOR, true, List.of(), AT));
        assertThat(source.find(basis, SESSION, AT)).isEmpty();
        facts(receipt(1, SESSION, true, List.of(), AT.plusSeconds(1)));
        assertThat(source.find(basis, SESSION, AT)).isEmpty();
        facts(empty, receipt(2, SESSION, false, List.of(), AT));
        assertThat(source.find(basis, SESSION, AT)).isEmpty();
        facts(empty);
        var verified = source.find(basis, SESSION, AT).orElseThrow();
        assertThat(verified.cash()).isEmpty();
        assertThat(verified.snapshot()).isSameAs(basis);
        assertThat(verified.date()).isEqualTo(SESSION);
        assertThat(verified.cutoff()).isEqualTo(AT);
        verify(history, times(4)).findAdjustmentEvents(KEY.code(), KEY.market(), PRIOR.plusDays(1), SESSION);
    }

    @Test void projectedCashRequiresTheSameCanonicalAmountSourceAndSnapshot() {
        var component = new CanonicalDividend.Component("NASDAQ:div-1", 2026, SESSION, null,
                CASH, BigDecimal.ZERO, null, null, AT.minusSeconds(30));
        var covered = receipt(1, SESSION, true, List.of(component), AT);
        facts(covered);
        assertThat(source.find(basis, SESSION, AT)).isEmpty();
        for (var invalid : List.of(active(2, CASH).build(), active(1, new BigDecimal("0.408")).build(),
                active(1, CASH).source("NASDAQ.etf").build(),
                active(1, CASH).resolutionStatus("LEGACY").build(),
                active(1, CASH).exDividendDate(PRIOR).build(),
                active(1, CASH).exRightsDate(SESSION).build(),
                active(1, CASH).stockDividend(BigDecimal.ONE).build(),
                active(1, CASH).canonicalDate(PRIOR.plusDays(1)).build())) {
            projection(invalid);
            assertThat(source.find(basis, SESSION, AT)).isEmpty();
        }
        projection(active(1, CASH).build());
        assertThat(source.find(basis, SESSION, AT).orElseThrow().cash()).containsExactly(
                new UsCompletedPriceBasis.CashEvent(SESSION, CASH, "NASDAQ.stocks"));
        facts(covered, receipt(2, SESSION, true, List.of(), AT));
        assertThat(source.find(basis, SESSION, AT)).isEmpty();
    }

    @Test void unpublishedComponentCannotProveAbsenceAndNoReadIsAllowedForAnInvalidInterval() {
        assertThat(source.find(basis, PRIOR, AT)).isEmpty();
        assertThat(source.find(basis, SESSION, AT.minusSeconds(86400))).isEmpty();
        verifyNoInteractions(canonical, history);
        facts(new CanonicalDividend.Evidence(1, 1, "NASDAQ.stocks", 2, "NOMINAL_PER_EX_DATE", true,
                "EMPTY_COMPLETE", true, SESSION, SESSION, AT, AT, null, List.of()));
        assertThat(source.find(basis, SESSION, AT)).isEmpty();
        var future = new CanonicalDividend.Component("NASDAQ:div-1", 2026, SESSION, null,
                CASH, BigDecimal.ZERO, null, null, AT.plusSeconds(1));
        facts(receipt(1, SESSION, true, List.of(future), AT));
        assertThat(source.find(basis, SESSION, AT)).isEmpty();
    }

    private void facts(CanonicalDividend.Evidence... evidence) {
        when(canonical.load(KEY, AT)).thenReturn(new CanonicalDividend.Facts(KEY, List.of(evidence), List.of()));
    }

    private void projection(StockDividendHistory active) {
        when(history.findAdjustmentEvents(KEY.code(), KEY.market(), PRIOR.plusDays(1), SESSION))
                .thenReturn(List.of(active));
    }

    private static StockDividendHistory.StockDividendHistoryBuilder active(long snapshot, BigDecimal cash) {
        return StockDividendHistory.builder().id(10L).stockCode(KEY.code()).market(KEY.market())
                .canonicalDate(SESSION).exDividendDate(SESSION).cashDividend(cash).stockDividend(BigDecimal.ZERO)
                .resolutionStatus("RESOLVED").source("NASDAQ.stocks").sourceSnapshotId(snapshot);
    }

    private static CanonicalDividend.Evidence receipt(long id, LocalDate date, boolean complete,
                                                     List<CanonicalDividend.Component> rows, Instant at) {
        return new CanonicalDividend.Evidence(id, id, "NASDAQ.stocks", 2, "NOMINAL_PER_EX_DATE", true,
                complete ? rows.isEmpty() ? "EMPTY_COMPLETE" : "COMPLETE" : "PARTIAL", complete, date, date, at, at,
                "a".repeat(64), rows);
    }
}
