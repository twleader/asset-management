package com.steven.assets.service;

import com.steven.assets.dto.FubonLentHoldingDto.Broker;
import com.steven.assets.dto.FubonLentHoldingDto.CashPosition;
import com.steven.assets.dto.FubonLentHoldingDto.Confirmation;
import com.steven.assets.dto.FubonLentHoldingDto.Position;
import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.model.BrokerEntity;
import com.steven.assets.model.FubonLentHolding;
import com.steven.assets.model.Stock;
import com.steven.assets.model.StockHolding;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.repository.FubonLentHoldingRepository;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.repository.StockRepository;
import com.steven.assets.repository.StockStyleRepository;
import com.steven.assets.security.TenantAccessException;
import com.steven.assets.security.TenantGuard;
import com.steven.assets.security.UnauthenticatedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FubonLentHoldingServiceTest {
    private static final long OWNER = 13L;
    private static final long SNAPSHOT_ID = 24L;
    private static final String CODE = "00912B";
    private static final String MARKET = "台股";
    private static final LocalDate DATE = LocalDate.of(2026, 2, 9);

    @Mock TenantGuard tenantGuard;
    @Mock AssetSnapshotRepository snapshots;
    @Mock AssetSnapshotMutationLock mutationLock;
    @Mock BrokerRepository brokers;
    @Mock StockRepository stocks;
    @Mock StockStyleRepository stockStyles;
    @Mock StockPriceHistoryRepository prices;
    @Mock FubonLentHoldingRepository loans;
    @Mock AssetService assets;

    private final BrokerEntity fubon = BrokerEntity.builder().id(5L).code("fubon").displayName("富邦證券").build();
    private final BrokerEntity otherBroker = BrokerEntity.builder().id(6L).code("other").displayName("測試乙證券").build();
    private final BrokerEntity inactiveBroker = BrokerEntity.builder().id(7L).code("closed")
            .displayName("測試丙證券").active(false).build();
    private final AssetSnapshot snapshot = AssetSnapshot.builder()
            .id(SNAPSHOT_ID).ownerUserId(OWNER).snapshotDate(DATE).build();
    private final List<FubonLentHolding> loanRows = new ArrayList<>();
    private FubonLentHoldingService service;

    @BeforeEach
    void setUp() {
        service = new FubonLentHoldingService(tenantGuard, snapshots, mutationLock, brokers, stocks, stockStyles,
                prices, loans, new SettingsClassificationResolver(new AssetClassifier(), snapshots, stockStyles), assets);
        lenient().when(tenantGuard.requireCurrentUserId()).thenReturn(OWNER);
        lenient().when(snapshots.findById(SNAPSHOT_ID)).thenReturn(Optional.of(snapshot));
        lenient().when(snapshots.findFirstByOwnerUserIdOrderBySnapshotDateDesc(OWNER)).thenReturn(Optional.of(snapshot));
        lenient().when(mutationLock.lockLatestForOwner(OWNER)).thenReturn(Optional.of(snapshot));
        lenient().when(loans.findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(SNAPSHOT_ID)).thenReturn(loanRows);
        lenient().when(loans.findBySnapshotIdAndBrokerIdAndStockCode(eq(SNAPSHOT_ID), any(), any()))
                .thenAnswer(call -> loanRows.stream().filter(row -> row.getBrokerId().equals(call.getArgument(1))
                        && row.getStockCode().equals(call.getArgument(2))).findFirst());
        lenient().when(loans.save(any())).thenAnswer(call -> {
            FubonLentHolding holding = call.getArgument(0);
            if (!loanRows.contains(holding)) loanRows.add(holding);
            return holding;
        });
        for (var broker : List.of(fubon, otherBroker, inactiveBroker)) {
            lenient().when(brokers.findById(broker.getId())).thenReturn(Optional.of(broker));
        }
        lenient().when(brokers.findAllByOrderByDisplayNameAsc())
                .thenReturn(List.of(fubon, inactiveBroker, otherBroker));
        lenient().when(stocks.findAllByCodeIn(Set.of(CODE))).thenReturn(List.of(Stock.builder()
                .code(CODE).market(MARKET).name("合成 1-3 年債券").build()));
        lenient().when(stocks.existsByCodeAndMarket(CODE, MARKET)).thenReturn(true);
    }

    @Test
    void readsExactFubonCashSharesAndClassifiesLoanAtSnapshotClose() {
        snapshot.getStocks().addAll(List.of(cash(fubon, MARKET, "1450"), cash(fubon, MARKET, "550"),
                cash(otherBroker, MARKET, "700"), cash(fubon, "美股", "1.5")));
        loan(3000, 2000);
        when(prices.findClosestPrice(CODE, MARKET, DATE)).thenReturn(Optional.of(StockPriceHistory.builder()
                .closePrice(new BigDecimal("34.125")).build()));

        var result = service.read(SNAPSHOT_ID);

        assertThat(result.brokers()).containsExactly(
                new Broker(5L, "富邦證券"), new Broker(6L, "測試乙證券"));
        assertThat(result.editable()).isTrue();
        assertThat(result.cashPositions()).containsExactly(
                new CashPosition(5L, "富邦證券", CODE, "合成 1-3 年債券", 2000L),
                new CashPosition(6L, "測試乙證券", CODE, "合成 1-3 年債券", 700L));
        assertThat(result.positions()).singleElement().satisfies(row -> {
            assertThat(row.brokerId()).isEqualTo(5L);
            assertThat(row.brokerName()).isEqualTo("富邦證券");
            assertThat(row.currentCashShares()).isEqualTo(2000);
            assertThat(row.undeductedShares()).isZero();
            assertThat(row.effectiveLentShares()).isEqualTo(3000);
            assertThat(row.estimatedValue()).isEqualByComparingTo("102375.00");
            assertThat(row.assetClass()).isEqualTo("BOND");
            assertThat(row.bondTerm()).isEqualTo("SHORT");
        });
    }

    @Test
    void preservesConfirmedQuantityWhenEntirePositionIsLentAndPriceIsMissing() {
        loan(3000, 0);
        when(prices.findClosestPrice(CODE, MARKET, DATE)).thenReturn(Optional.empty());

        assertThat(service.read(SNAPSHOT_ID).positions()).singleElement().satisfies(row -> {
            assertThat(row.currentCashShares()).isZero();
            assertThat(row.effectiveLentShares()).isEqualTo(3000);
            assertThat(row.estimatedValue()).isNull();
            assertThat(row.requiresReconfirmation()).isFalse();
        });
    }

    @Test
    void partialReturnWithoutMatchingConfirmationSuppressesEstimate() {
        loan(3000, 2000);
        snapshot.getStocks().add(cash(fubon, MARKET, "2500"));

        assertThat(service.read(SNAPSHOT_ID).positions()).singleElement().satisfies(row -> {
            assertThat(row.lentShares()).isEqualTo(3000);
            assertThat(row.effectiveLentShares()).isZero();
            assertThat(row.estimatedValue()).isNull();
            assertThat(row.requiresReconfirmation()).isTrue();
        });
        verifyNoInteractions(prices);
    }

    @Test
    void rememberedMismatchRequiresNewConfirmationEvenAfterSharesRevertAndCanBeCleared() {
        var recorded = loan(3000, 2000);
        FubonLentHoldingConfirmation.observeCashShares(recorded, 2500);
        FubonLentHoldingConfirmation.observeCashShares(recorded, 2000);
        snapshot.getStocks().add(cash(fubon, MARKET, "2000"));
        assertThat(service.read(SNAPSHOT_ID).positions().getFirst().requiresReconfirmation()).isTrue();
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, confirmation(3000, 2000, 1)))
                .isInstanceOf(FubonLentHoldingService.Conflict.class);
        var cleared = service.confirm(SNAPSHOT_ID, confirmation(0, 2000, 2)).positions().getFirst();
        assertThat(cleared.lentShares()).isZero();
        assertThat(cleared.effectiveLentShares()).isZero();
        assertThat(cleared.revision()).isEqualTo(3);
        assertThat(cleared.requiresReconfirmation()).isFalse();
    }

    @Test
    void repeatedConfirmationDoesNotPersistAgainAndCompetingRevisionFails() {
        snapshot.getStocks().add(cash(fubon, MARKET, "2000"));
        var supplied = confirmation(3000, 2000, 0);
        var first = service.confirm(SNAPSHOT_ID, supplied).positions().getFirst();
        var retry = service.confirm(SNAPSHOT_ID, supplied).positions().getFirst();
        assertThat(retry).isEqualTo(first);
        verify(loans).save(any());
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, confirmation(3001, 2000, 0)))
                .isInstanceOf(FubonLentHoldingService.Conflict.class);
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, confirmation(3000, 2100, 1)))
                .isInstanceOf(FubonLentHoldingService.Conflict.class);
    }

    @Test
    void malformedCashBasisAndNonIntegerInputCannotBeConfirmed() {
        snapshot.getStocks().add(cash(fubon, MARKET, "2000.5"));
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, confirmation(3000, 2000, 0)))
                .isInstanceOf(FubonLentHoldingService.Conflict.class);
        var fractional = new Confirmation(BigDecimal.valueOf(5), CODE,
                new BigDecimal("3000.5"), null, BigDecimal.ZERO, BigDecimal.ZERO);
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, fractional)).isInstanceOf(IllegalArgumentException.class);
        verify(loans, never()).save(any());
    }

    @Test
    void newestSnapshotIsRequiredAfterLockAndUnrelatedTenantCannotRead() {
        when(snapshots.findFirstByOwnerUserIdOrderBySnapshotDateDesc(OWNER))
                .thenReturn(Optional.of(AssetSnapshot.builder().id(SNAPSHOT_ID + 1).ownerUserId(OWNER).build()));
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, confirmation(3000, 0, 0)))
                .isInstanceOf(FubonLentHoldingService.Conflict.class);
        assertThat(service.read(SNAPSHOT_ID).editable()).isFalse();
        doThrow(new TenantAccessException()).when(tenantGuard).assertOwned(OWNER);
        assertThatThrownBy(() -> service.read(SNAPSHOT_ID)).isInstanceOf(TenantAccessException.class);
        verify(loans, never()).save(any());
    }

    @Test
    void contextFreeRequestsCannotReadOrConfirmPrivateHoldings() {
        when(tenantGuard.requireCurrentUserId()).thenReturn(null);
        assertThatThrownBy(() -> service.read(SNAPSHOT_ID)).isInstanceOf(UnauthenticatedException.class);
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, confirmation(3000, 0, 0)))
                .isInstanceOf(UnauthenticatedException.class);
        verifyNoInteractions(snapshots, loans, mutationLock);
    }

    @ParameterizedTest
    @CsvSource({
            // 現股, L, R, U, 待核對旗標 → 待核對, 有效基準, 有效 U, 計入出借
            "10000, 5000, 10000, 5000, false, false, 10000, 5000, 0",
            "5000,  5000, 10000, 5000, false, false, 5000,  0,    5000",
            "7000,  5000, 7000,  2000, false, false, 7000,  2000, 3000",
            "5000,  5000, 7000,  2000, false, false, 5000,  0,    5000",
            "6000,  5000, 7000,  2000, false, true,  7000,  2000, 0",
            "5000,  5000, 5000,  0,    false, false, 5000,  0,    5000",
            "0,     5000, 5000,  0,    false, true,  5000,  0,    0",
            "0,     5000, 5000,  5000, false, false, 0,     0,    5000",
            "10000, 5000, 10000, 5000, true,  true,  10000, 5000, 0",
            ",      5000, 10000, 5000, false, true,  10000, 5000, 0"})
    void stateTableDerivesEffectiveBasisAndCountedShares(Long cash, long lent, long reference, long undeducted,
            boolean flagged, boolean pending, long effectiveReference, long effectiveUndeducted, long counted) {
        var holding = new FubonLentHolding(SNAPSHOT_ID, 5L, CODE);
        holding.replaceConfirmation(lent, reference, undeducted, Instant.EPOCH, 1, flagged);
        assertThat(FubonLentHoldingConfirmation.resolve(holding, cash)).isEqualTo(
                new FubonLentHoldingConfirmation.State(pending, effectiveReference, effectiveUndeducted, counted));
    }

    @Test
    void otherBrokerDeductionIsReadAndResavedWithoutChangingStateOrRevision() {
        var held = cash(otherBroker, MARKET, "10000");
        snapshot.getStocks().add(held);
        priced("10");
        var pending = service.confirm(SNAPSHOT_ID, confirmation(6, 5000, 5000, 10000, 0)).positions().getFirst();
        assertThat(pending.effectiveLentShares()).isZero();
        assertThat(pending.estimatedValue()).isNull();
        assertThat(pending.undeductedShares()).isEqualTo(5000);
        assertThat(pending.requiresReconfirmation()).isFalse();

        held.setShares(new BigDecimal("5000"));
        var deducted = service.read(SNAPSHOT_ID).positions().getFirst();
        assertThat(deducted.referenceCashShares()).isEqualTo(5000);
        assertThat(deducted.undeductedShares()).isZero();
        assertThat(deducted.effectiveLentShares()).isEqualTo(5000);
        assertThat(deducted.estimatedValue()).isEqualByComparingTo("50000");

        var resave = confirmation(6, deducted.lentShares(), deducted.undeductedShares(), 5000, deducted.revision());
        assertThat(service.confirm(SNAPSHOT_ID, resave).positions()).containsExactly(deducted);
        assertThat(service.confirm(SNAPSHOT_ID, resave).positions()).containsExactly(deducted);
        verify(loans).save(any());
    }

    @Test
    void pendingRowIsReconfirmedWithIdenticalSharesAndSafelyRetried() {
        var held = cash(fubon, MARKET, "2000");
        snapshot.getStocks().add(held);
        var recorded = loan(3000, 2000);
        FubonLentHoldingConfirmation.observeCashShares(recorded, 2500);
        assertThat(service.read(SNAPSHOT_ID).positions().getFirst().requiresReconfirmation()).isTrue();

        var again = confirmation(3000, 2000, 2);
        var confirmed = service.confirm(SNAPSHOT_ID, again).positions().getFirst();
        assertThat(confirmed.requiresReconfirmation()).isFalse();
        assertThat(confirmed.revision()).isEqualTo(3);
        assertThat(service.confirm(SNAPSHOT_ID, again).positions()).containsExactly(confirmed);
        verify(loans).save(any());
    }

    @Test
    void partialDeductionIsPendingUntilReconfirmedAtCurrentCash() {
        snapshot.getStocks().add(cash(fubon, MARKET, "8000"));
        var recorded = new FubonLentHolding(SNAPSHOT_ID, 5L, CODE);
        FubonLentHoldingConfirmation.confirm(recorded, 5000, 10000, 5000, Instant.EPOCH);
        loanRows.add(recorded);
        var pending = service.read(SNAPSHOT_ID).positions().getFirst();
        assertThat(pending.requiresReconfirmation()).isTrue();
        assertThat(pending.effectiveLentShares()).isZero();
        assertThat(pending.referenceCashShares()).isEqualTo(10000);

        var confirmed = service.confirm(SNAPSHOT_ID, confirmation(5, 5000, 3000, 8000, 1)).positions().getFirst();
        assertThat(confirmed.requiresReconfirmation()).isFalse();
        assertThat(confirmed.effectiveLentShares()).isEqualTo(2000);
        assertThat(confirmed.referenceCashShares()).isEqualTo(8000);
        assertThat(confirmed.revision()).isEqualTo(2);
    }

    @Test
    void sameCodeAtThreeBrokersKeepsIndependentCashRevisionAndState() {
        inactiveBroker.setActive(true);
        snapshot.getStocks().addAll(List.of(cash(fubon, MARKET, "2000"), cash(otherBroker, MARKET, "700"),
                cash(inactiveBroker, MARKET, "90")));
        priced("10");
        service.confirm(SNAPSHOT_ID, confirmation(5, 1000, 0, 2000, 0));
        service.confirm(SNAPSHOT_ID, confirmation(6, 300, 200, 700, 0));
        service.confirm(SNAPSHOT_ID, confirmation(7, 90, 90, 90, 0));
        var result = service.confirm(SNAPSHOT_ID, confirmation(6, 300, 300, 700, 1));

        assertThat(result.positions()).extracting(Position::brokerId, Position::effectiveLentShares, Position::revision)
                .containsExactly(tuple(5L, 1000L, 1L), tuple(6L, 0L, 2L), tuple(7L, 0L, 1L));
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, confirmation(6, 300, 0, 2000, 2)))
                .isInstanceOf(FubonLentHoldingService.Conflict.class).hasMessageContaining("測試乙證券");
    }

    @Test
    void disabledBrokerKeepsItsRecordButCannotBeConfirmedAndNoActiveBrokerDisablesEditing() {
        snapshot.getStocks().add(cash(inactiveBroker, MARKET, "90"));
        var recorded = new FubonLentHolding(SNAPSHOT_ID, 7L, CODE);
        FubonLentHoldingConfirmation.confirm(recorded, 90, 90, 90, Instant.EPOCH);
        loanRows.add(recorded);
        var result = service.read(SNAPSHOT_ID);
        assertThat(result.brokers()).extracting(Broker::id).doesNotContain(7L);
        assertThat(result.positions()).singleElement().satisfies(row -> {
            assertThat(row.brokerName()).isEqualTo("測試丙證券");
            assertThat(row.requiresReconfirmation()).isFalse();
        });
        assertRejected(confirmation(7, 90, 90, 90, 1), "停用");
        assertRejected(confirmation(8, 90, 0, 0, 0), "找不到指定的券商");

        fubon.setActive(false);
        otherBroker.setActive(false);
        assertThat(service.read(SNAPSHOT_ID).editable()).isFalse();
    }

    @Test
    void invalidBrokerAndUndeductedSharesAreRejected() {
        snapshot.getStocks().add(cash(otherBroker, MARKET, "700"));
        assertRejected(confirmation(6, 300, 301, 700, 0), "不可大於出借股數");
        assertRejected(confirmation(6, 900, 701, 700, 0), "不可大於測試乙證券現股股數");
        assertRejected(confirmation(6, 300, -1, 700, 0), "非負整數");
        assertRejected(new Confirmation(null, CODE, BigDecimal.TEN, null, BigDecimal.ZERO, BigDecimal.ZERO), "券商");
        assertRejected(new Confirmation(new BigDecimal("6.5"), CODE, BigDecimal.TEN, null,
                BigDecimal.ZERO, BigDecimal.ZERO), "券商");
        assertRejected(new Confirmation(BigDecimal.valueOf(6), CODE, BigDecimal.TEN, new BigDecimal("0.5"),
                BigDecimal.valueOf(700), BigDecimal.ZERO), "非負整數");
        verify(loans, never()).save(any());
        // 缺欄視為 0，出借股數可超過現股。
        var accepted = service.confirm(SNAPSHOT_ID, new Confirmation(BigDecimal.valueOf(6), CODE,
                BigDecimal.valueOf(900), null, BigDecimal.valueOf(700), BigDecimal.ZERO));
        assertThat(accepted.positions().getFirst().effectiveLentShares()).isEqualTo(900);
    }

    private void assertRejected(Confirmation request, String message) {
        assertThatThrownBy(() -> service.confirm(SNAPSHOT_ID, request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);
    }

    private void priced(String price) {
        when(prices.findClosestPrice(CODE, MARKET, DATE)).thenReturn(Optional.of(StockPriceHistory.builder()
                .closePrice(new BigDecimal(price)).build()));
    }

    private FubonLentHolding loan(long shares, long referenceCash) {
        var record = new FubonLentHolding(SNAPSHOT_ID, 5L, CODE);
        FubonLentHoldingConfirmation.confirm(record, shares, referenceCash, 0, Instant.parse("2026-02-09T10:00:00Z"));
        loanRows.add(record);
        return record;
    }

    private static Confirmation confirmation(long lentShares, long expectedCashShares, long expectedRevision) {
        return confirmation(5, lentShares, 0, expectedCashShares, expectedRevision);
    }

    private static Confirmation confirmation(long brokerId, long lentShares, long undeductedShares,
                                             long expectedCashShares, long expectedRevision) {
        return new Confirmation(BigDecimal.valueOf(brokerId), CODE, BigDecimal.valueOf(lentShares),
                BigDecimal.valueOf(undeductedShares), BigDecimal.valueOf(expectedCashShares),
                BigDecimal.valueOf(expectedRevision));
    }

    private static StockHolding cash(BrokerEntity broker, String market, String shares) {
        return StockHolding.builder().stockCode(CODE).market(market).broker(broker).shares(new BigDecimal(shares)).build();
    }
}
