package com.steven.assets.service;

import com.steven.assets.dto.FubonLentHoldingDto.Confirmation;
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
import static org.mockito.ArgumentMatchers.any;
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

    private final BrokerEntity fubon = BrokerEntity.builder().id(5L).code("fubon").build();
    private final BrokerEntity otherBroker = BrokerEntity.builder().id(6L).code("other").build();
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
        lenient().when(loans.findBySnapshotIdOrderByStockCode(SNAPSHOT_ID)).thenReturn(loanRows);
        lenient().when(brokers.findByCode("fubon")).thenReturn(Optional.of(fubon));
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

        assertThat(result.brokerId()).isEqualTo(fubon.getId());
        assertThat(result.editable()).isTrue();
        assertThat(result.cashPositions()).singleElement().satisfies(row ->
                assertThat(row.currentCashShares()).isEqualTo(2000));
        assertThat(result.positions()).singleElement().satisfies(row -> {
            assertThat(row.currentCashShares()).isEqualTo(2000);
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
        when(loans.save(any())).thenAnswer(call -> {
            FubonLentHolding holding = call.getArgument(0);
            loanRows.add(holding);
            return holding;
        });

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
        var fractional = new Confirmation(CODE, new BigDecimal("3000.5"), BigDecimal.ZERO, BigDecimal.ZERO);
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

    private FubonLentHolding loan(long shares, long referenceCash) {
        var record = new FubonLentHolding(SNAPSHOT_ID, CODE);
        FubonLentHoldingConfirmation.confirm(record, shares, referenceCash, Instant.parse("2026-02-09T10:00:00Z"));
        loanRows.add(record);
        return record;
    }

    private static Confirmation confirmation(long lentShares, long expectedCashShares, long expectedRevision) {
        return new Confirmation(CODE, BigDecimal.valueOf(lentShares),
                BigDecimal.valueOf(expectedCashShares), BigDecimal.valueOf(expectedRevision));
    }

    private static StockHolding cash(BrokerEntity broker, String market, String shares) {
        return StockHolding.builder().stockCode(CODE).market(market).broker(broker).shares(new BigDecimal(shares)).build();
    }
}
