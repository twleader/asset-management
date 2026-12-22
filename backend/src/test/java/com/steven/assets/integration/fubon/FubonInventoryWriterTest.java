package com.steven.assets.integration.fubon;

import com.steven.assets.model.AppUser;
import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.model.BrokerEntity;
import com.steven.assets.model.FubonLentHolding;
import com.steven.assets.model.StockHolding;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.repository.FubonLentHoldingRepository;
import com.steven.assets.service.AssetSnapshotMutationLock;
import com.steven.assets.service.FubonLentHoldingConfirmation;
import com.steven.assets.service.HoldingCostSnapshot;
import com.steven.assets.service.SnapshotAggregateCalculator;
import com.steven.assets.service.UserAdminService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FubonInventoryWriterTest {
    @Mock AssetSnapshotMutationLock mutationLock;
    @Mock AssetSnapshotRepository snapshotRepository;
    @Mock BrokerRepository brokerRepository;
    @Mock UserAdminService userAdminService;
    @Mock FubonSyncFreshness freshness;
    @Mock FubonLentHoldingRepository lentHoldings;

    private final SnapshotAggregateCalculator calculator = new SnapshotAggregateCalculator();
    private FubonInventoryWriter writer;
    private AssetSnapshot snapshot;
    private BrokerEntity fubon;
    private BrokerEntity other;

    @BeforeEach
    void setUp() {
        writer = new FubonInventoryWriter(
                mutationLock, snapshotRepository, brokerRepository, calculator, userAdminService, freshness, lentHoldings,
                Clock.fixed(Instant.parse("2026-08-21T02:00:00Z"), ZoneOffset.UTC));
        fubon = BrokerEntity.builder().id(1L).code("fubon").displayName("富邦證券").active(true).build();
        other = BrokerEntity.builder().id(2L).code("cathay").displayName("國泰證券").active(true).build();
        snapshot = AssetSnapshot.builder()
                .id(7L).ownerUserId(9L).snapshotDate(LocalDate.of(2026, 8, 21))
                .deposits(new ArrayList<>()).funds(new ArrayList<>()).stocks(new ArrayList<>())
                .build();
        when(mutationLock.lockLatestForFubonConfiguredOwner(9L)).thenReturn(Optional.of(snapshot));
        lenient().when(userAdminService.configuredAdmin()).thenReturn(Optional.of(AppUser.builder()
                .id(9L).role(AppUser.ROLE_ADMIN).status(AppUser.STATUS_ACTIVE).build()));
        lenient().when(brokerRepository.findByCode("fubon")).thenReturn(Optional.of(fubon));
        lenient().when(snapshotRepository.saveAndFlush(snapshot)).thenAnswer(call -> {
            long id = 100;
            for (StockHolding holding : snapshot.getStocks()) if (holding.getId() == null) holding.setId(id++);
            return snapshot;
        });
    }

    @Test
    void successfulInventoryChangesFlagLentPositionAndReversionDoesNotReactivateIt() {
        var holding = new FubonLentHolding(7L, 1L, "00912B");
        FubonLentHoldingConfirmation.confirm(holding, 3000, 2000, 0, Instant.parse("2026-08-21T02:00:00Z"));
        when(lentHoldings.findBySnapshotIdAndBrokerIdOrderByStockCode(7L, 1L)).thenReturn(List.of(holding));
        var partialReturn = new FubonInventoryWriter.PreparedPosition(
                "00912B", 2500, new BigDecimal("32"), new BigDecimal("34"), "合成債券");
        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(partialReturn), false, List.of());

        var reverted = new FubonInventoryWriter.PreparedPosition(
                "00912B", 2000, new BigDecimal("32"), new BigDecimal("34"), "合成債券");
        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(reverted), false, List.of());

        assertThat(holding.isRequiresReconfirmation()).isTrue();
        assertThat(holding.getRevision()).isEqualTo(2);
        assertThat(holding.getLentShares()).isEqualTo(3000);
        assertThat(holding.getReferenceCashShares()).isEqualTo(2000);
    }

    @Test
    void increasedSharesSetTradeDateAndRecalculateDividendAndTotals() {
        StockHolding preserved = holding("0050", other, "100", "50", null, null, 4);
        StockHolding oldFubon = holding("2330", fubon, "37.04", "20", "99", "0.05", 2);
        snapshot.getStocks().addAll(List.of(preserved, oldFubon));

        FubonInventoryWriter.CommitResult result = writer.replace(9L, 7L, snapshot.getSnapshotDate(),
                List.of(new FubonInventoryWriter.PreparedPosition(
                        "2330", 3, new BigDecimal("12.345"), new BigDecimal("20"), "台積電")), false, List.of());

        assertThat(result.snapshotId()).isEqualTo(7L);
        assertThat(result.replaceCount()).isEqualTo(1);
        assertThat(snapshot.getStocks()).hasSize(2).contains(preserved);
        StockHolding mapped = snapshot.getStocks().stream()
                .filter(row -> "2330".equals(row.getStockCode())).findFirst().orElseThrow();
        assertThat(mapped.getShares()).isEqualByComparingTo("3");
        assertThat(mapped.getInvestmentCost()).isEqualByComparingTo("37.04");
        assertThat(mapped.getCurrentValue()).isEqualByComparingTo("60.00");
        assertThat(mapped.getDividendRate()).isEqualByComparingTo("0.05");
        assertThat(mapped.getEstimatedDividend()).isEqualByComparingTo("3");
        assertThat(mapped.getOriginalCurrencyValue()).isNull();
        assertThat(mapped.getTransactionType()).isNull();
        assertThat(mapped.getTransactionDate()).isEqualTo(snapshot.getSnapshotDate());
        assertThat(mapped.getTransactionExchangeRate()).isNull();
        assertThat(mapped.getDisplayOrder()).isEqualTo(2);
        assertThat(mapped.getCurrency()).isEqualTo("TWD");
        assertThat(snapshot.getTotalStockValue()).isEqualByComparingTo("160.00");
        assertThat(snapshot.getTotalAssets()).isEqualByComparingTo("160.00");
        assertThat(snapshot.getEstimatedAnnualDividend()).isEqualByComparingTo("3");
        verify(snapshotRepository).saveAndFlush(snapshot);
    }

    @Test
    void onlyChangedFubonTaiwanSharesAdvanceTheDateWithinOneBatch() {
        LocalDate originalDate = snapshot.getSnapshotDate().minusDays(1);
        StockHolding reduced = holding("0056", fubon, "90", "60", null, null, 1);
        reduced.setShares(new BigDecimal("3.00000"));
        StockHolding unchanged = holding("2330", fubon, "10", "10", null, null, 2);
        unchanged.setShares(new BigDecimal("1.00000"));
        StockHolding otherBroker = holding("2330", other, "10", "10", null, null, 2);
        StockHolding otherMarket = holding("2330", fubon, "10", "10", null, null, 3);
        otherMarket.setMarket("美股");
        snapshot.getStocks().addAll(List.of(reduced, unchanged, otherBroker, otherMarket));
        snapshot.getStocks().forEach(row -> row.setTransactionDate(originalDate));

        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(
                new FubonInventoryWriter.PreparedPosition("0056", 2, new BigDecimal("30"), new BigDecimal("45"), "元大高股息"),
                new FubonInventoryWriter.PreparedPosition("2330", 1, BigDecimal.TEN, new BigDecimal("15"), "台積電")), false, List.of());

        assertThat(snapshot.getStocks()).containsExactlyInAnyOrder(reduced, unchanged, otherBroker, otherMarket);
        assertThat(reduced.getTransactionDate()).isEqualTo(snapshot.getSnapshotDate());
        assertThat(unchanged.getTransactionDate()).isEqualTo(originalDate);
        assertThat(otherBroker.getTransactionDate()).isEqualTo(originalDate);
        assertThat(otherMarket.getTransactionDate()).isEqualTo(originalDate);
    }

    @ParameterizedTest
    @CsvSource({
            "2, 2026-08-20, 2026-08-20",
            "2, 2026-08-19, ",
            "2, , ",
            "3, 2026-08-20, 2026-08-21"
    })
    void mergedRowsCompareTotalSharesAndOnlyKeepAnUnambiguousDate(
            long incomingShares, LocalDate secondDate, LocalDate expectedDate) {
        StockHolding first = holding("2330", fubon, "20", "10", null, null, 1);
        first.setTransactionDate(LocalDate.of(2026, 8, 20));
        StockHolding second = holding("2330", fubon, "20", "10", null, null, 1);
        second.setTransactionDate(secondDate);
        snapshot.getStocks().addAll(List.of(first, second));

        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(new FubonInventoryWriter.PreparedPosition(
                "2330", incomingShares, BigDecimal.TEN, new BigDecimal("20"), "台積電")), false, List.of());

        assertThat(snapshot.getStocks()).singleElement()
                .extracting(StockHolding::getTransactionDate).isEqualTo(expectedDate);
    }

    @Test
    void explicitEmptyProofClearsOnlyFubonTwScope() {
        StockHolding preserved = holding("AAPL", fubon, "100", "80", null, null, 0);
        preserved.setMarket("美股");
        snapshot.getStocks().addAll(List.of(
                preserved,
                holding("2330", fubon, "100", "90", null, null, 1)));

        FubonInventoryWriter.CommitResult result = writer.replace(
                9L, 7L, snapshot.getSnapshotDate(), List.of(), true, List.of());

        assertThat(result.emptyCleared()).isTrue();
        assertThat(snapshot.getStocks()).containsExactly(preserved);
        verify(snapshotRepository).saveAndFlush(snapshot);
    }

    @Test
    void changedPositionDoesNotCarryManualDividendAndDuplicateOldRowsAreAmbiguous() {
        snapshot.getStocks().addAll(List.of(
                holding("2330", fubon, "100", "90", "8", null, 1),
                holding("2330", fubon, "100", "90", "9", "0.04", 1)));

        writer.replace(9L, 7L, snapshot.getSnapshotDate(),
                List.of(new FubonInventoryWriter.PreparedPosition(
                        "2330", 2, new BigDecimal("50"), new BigDecimal("60"), "台積電")), false, List.of());

        StockHolding mapped = snapshot.getStocks().getFirst();
        assertThat(mapped.getDividendRate()).isNull();
        assertThat(mapped.getEstimatedDividend()).isNull();
        assertThat(mapped.getDisplayOrder()).isNotNull();
    }

    @Test
    void firstInventoryRowUsesSourceCostAndCurrentValueOverflowRollsBackBeforeSave() {
        writer.replace(9L, 7L, snapshot.getSnapshotDate(),
                List.of(new FubonInventoryWriter.PreparedPosition(
                        "2330", 1, new BigDecimal("999999999999999999.99"), BigDecimal.ONE, "台積電")), false, List.of());
        assertThat(snapshot.getStocks().getFirst().getInvestmentCost())
                .isEqualByComparingTo("999999999999999999.99");
        assertThat(snapshot.getStocks().getFirst().getTransactionDate()).isEqualTo(snapshot.getSnapshotDate());

        snapshot.getStocks().clear();
        assertThatThrownBy(() -> writer.replace(9L, 7L, snapshot.getSnapshotDate(),
                List.of(new FubonInventoryWriter.PreparedPosition(
                        "2330", 9_999_999_999L, BigDecimal.ONE, new BigDecimal("1000000000"), "台積電")), false, List.of()))
                .isInstanceOf(FubonInventoryWriter.CommitRejected.class)
                .hasMessage("MONEY_PRECISION_EXCEEDED");
        verify(snapshotRepository).saveAndFlush(snapshot);
    }

    @Test
    void repeatedInventoryAndUnchangedQuantityMeanCorrectionReplaceRatherThanAccumulateCost() {
        var first = new FubonInventoryWriter.PreparedPosition("009826", 2000, new BigDecimal("10.06"), new BigDecimal("10.03"), "貝萊德世界股票");
        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(first), false, List.of());
        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(first), false, List.of());
        assertThat(snapshot.getStocks().getFirst().getInvestmentCost()).isEqualByComparingTo("20120");
        snapshot.getStocks().getFirst().setTransactionDate(LocalDate.of(2026, 8, 20));
        var corrected = new FubonInventoryWriter.PreparedPosition("009826", 2000, new BigDecimal("10.0612345"), new BigDecimal("10.03"), "貝萊德世界股票");
        var committed = writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(corrected), false, List.of());
        assertThat(snapshot.getStocks().getFirst().getInvestmentCost()).isEqualByComparingTo("20122.47");
        assertThat(snapshot.getStocks().getFirst().getTransactionDate()).isEqualTo(LocalDate.of(2026, 8, 20));
        assertThat(snapshot.getTotalStockCost()).isEqualByComparingTo("20122");
        assertThat(committed.costs().entries().getFirst().investmentCost()).isEqualByComparingTo("20122.47");
        snapshot.getStocks().getFirst().setInvestmentCost(BigDecimal.ONE);
        assertThat(committed.costs().entries().getFirst().investmentCost()).isEqualByComparingTo("20122.47");
    }

    @Test
    void legalOperandsWhoseCostProductOverflowsAreRejectedBeforePersistence() {
        assertThatThrownBy(() -> writer.replace(9L, 7L, snapshot.getSnapshotDate(),
                List.of(new FubonInventoryWriter.PreparedPosition("2330", 9_999_999_999L,
                        new BigDecimal("1000000000"), BigDecimal.ONE, "台積電")), false, List.of()))
                .isInstanceOf(FubonInventoryWriter.CommitRejected.class).hasMessage("MONEY_PRECISION_EXCEEDED");
        verify(snapshotRepository, never()).saveAndFlush(snapshot);
    }

    @Test
    void latestSnapshotAndBrokerAreRecheckedUnderLock() {
        assertThatThrownBy(() -> writer.replace(9L, 8L, snapshot.getSnapshotDate(), List.of(), true, List.of()))
                .isInstanceOf(FubonInventoryWriter.CommitRejected.class)
                .hasMessage("LATEST_SNAPSHOT_CHANGED");
        verify(snapshotRepository, never()).saveAndFlush(snapshot);
    }

    @Test
    void heldRowsStayUntouchedWhileReconciledRowsUpdateAndRemovedRowsDisappear() {
        StockHolding held = holding("00719B", fubon, "300", "290", "7", "0.04", 3);
        held.setId(501L);
        held.setShares(new BigDecimal("10000"));
        held.setTransactionType("買");
        held.setTransactionDate(LocalDate.of(2026, 7, 1));
        held.setTransactionExchangeRate(new BigDecimal("31.2"));
        held.setOriginalCurrencyValue(new BigDecimal("11"));
        StockHolding heldTwin = holding("00719B", fubon, "30", "29", null, null, 3);
        heldTwin.setId(502L);
        StockHolding updated = holding("2330", fubon, "10", "10", null, null, 1);
        StockHolding removed = holding("1101", fubon, "50", "50", null, null, 2);
        snapshot.getStocks().addAll(List.of(held, heldTwin, updated, removed));

        var result = writer.replace(9L, 7L, snapshot.getSnapshotDate(),
                List.of(new FubonInventoryWriter.PreparedPosition(
                        "2330", 3, BigDecimal.TEN, new BigDecimal("20"), "台積電")), false, List.of("00719B", "009826"));

        // 009826 is held but had no row, so nothing is created for it.
        assertThat(snapshot.getStocks()).containsExactly(held, heldTwin, updated);
        assertThat(held.getId()).isEqualTo(501L);
        assertThat(held.getBroker()).isSameAs(fubon);
        assertThat(held.getShares()).isEqualByComparingTo("10000");
        assertThat(held.getInvestmentCost()).isEqualByComparingTo("290");
        assertThat(held.getCurrentValue()).isEqualByComparingTo("300");
        assertThat(held.getEstimatedDividend()).isEqualByComparingTo("7");
        assertThat(held.getDividendRate()).isEqualByComparingTo("0.04");
        assertThat(held.getCurrency()).isEqualTo("TWD");
        assertThat(held.getOriginalCurrencyValue()).isEqualByComparingTo("11");
        assertThat(held.getTransactionType()).isEqualTo("買");
        assertThat(held.getTransactionDate()).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(held.getTransactionExchangeRate()).isEqualByComparingTo("31.2");
        assertThat(held.getDisplayOrder()).isEqualTo(3);
        assertThat(heldTwin.getId()).isEqualTo(502L);
        assertThat(heldTwin.getShares()).isEqualByComparingTo("1");
        assertThat(heldTwin.getCurrentValue()).isEqualByComparingTo("30");
        assertThat(updated.getShares()).isEqualByComparingTo("3");
        assertThat(snapshot.getTotalStockValue()).isEqualByComparingTo("390");
        assertThat(snapshot.getTotalStockCost()).isEqualByComparingTo("349");
        assertThat(result.replaceCount()).isEqualTo(1);
        assertThat(result.costs().entries()).extracting(HoldingCostSnapshot.Entry::stockCode)
                .containsExactly("00719B", "00719B", "2330");
    }

    @Test
    void heldLentPositionIsNotObservedWhileOthersStillAre() {
        var heldLoan = new FubonLentHolding(7L, 1L, "00719B");
        FubonLentHoldingConfirmation.confirm(heldLoan, 5000, 10000, 5000, Instant.parse("2026-08-21T02:00:00Z"));
        var otherLoan = new FubonLentHolding(7L, 1L, "2330");
        FubonLentHoldingConfirmation.confirm(otherLoan, 1000, 2, 0, Instant.parse("2026-08-21T02:00:00Z"));
        when(lentHoldings.findBySnapshotIdAndBrokerIdOrderByStockCode(7L, 1L)).thenReturn(List.of(heldLoan, otherLoan));

        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(new FubonInventoryWriter.PreparedPosition(
                "2330", 3, BigDecimal.TEN, new BigDecimal("20"), "台積電")), false, List.of("00719B"));

        assertThat(heldLoan.isRequiresReconfirmation()).isFalse();
        assertThat(heldLoan.getRevision()).isEqualTo(1);
        assertThat(otherLoan.isRequiresReconfirmation()).isTrue();
    }

    @Test
    void fullDeductionRebasesLoanWithoutReconfirmationWhileUnchangedAndPartialDeductionDoNot() {
        var confirmedAt = Instant.parse("2026-08-21T02:00:00Z");
        var deducted = new FubonLentHolding(7L, 1L, "00912B");
        FubonLentHoldingConfirmation.confirm(deducted, 5000, 7000, 2000, confirmedAt);
        var unchanged = new FubonLentHolding(7L, 1L, "0050");
        FubonLentHoldingConfirmation.confirm(unchanged, 5000, 10000, 5000, confirmedAt);
        var partial = new FubonLentHolding(7L, 1L, "2330");
        FubonLentHoldingConfirmation.confirm(partial, 5000, 10000, 5000, confirmedAt);
        var fullyRemoved = new FubonLentHolding(7L, 1L, "2454");
        FubonLentHoldingConfirmation.confirm(fullyRemoved, 300, 300, 300, confirmedAt);
        when(lentHoldings.findBySnapshotIdAndBrokerIdOrderByStockCode(7L, 1L))
                .thenReturn(List.of(deducted, unchanged, partial, fullyRemoved));

        writer.replace(9L, 7L, snapshot.getSnapshotDate(), List.of(
                position("00912B", 5000), position("0050", 10000), position("2330", 8000)), false, List.of());

        assertLoan(deducted, 5000, 0, 2, false);
        assertThat(deducted.getLentShares()).isEqualTo(5000);
        assertThat(deducted.getConfirmedAt()).isEqualTo(confirmedAt);
        assertLoan(unchanged, 10000, 5000, 1, false);
        assertLoan(partial, 10000, 5000, 2, true);
        assertLoan(fullyRemoved, 0, 0, 2, false);
        verify(lentHoldings, never()).findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(7L);
    }

    private static FubonInventoryWriter.PreparedPosition position(String code, long shares) {
        return new FubonInventoryWriter.PreparedPosition(code, shares, BigDecimal.TEN, new BigDecimal("20"), "合成標的");
    }

    private static void assertLoan(FubonLentHolding loan, long reference, long undeducted, long revision, boolean pending) {
        assertThat(loan.getReferenceCashShares()).isEqualTo(reference);
        assertThat(loan.getUndeductedShares()).isEqualTo(undeducted);
        assertThat(loan.getRevision()).isEqualTo(revision);
        assertThat(loan.isRequiresReconfirmation()).isEqualTo(pending);
    }

    @Test
    void heldCodesThatOverlapPositionsOrAnEmptyProofAreRejectedBeforeMutation() {
        StockHolding previous = holding("2330", fubon, "100", "90", null, null, 1);
        snapshot.getStocks().add(previous);
        assertThatThrownBy(() -> writer.replace(9L, 7L, snapshot.getSnapshotDate(),
                List.of(new FubonInventoryWriter.PreparedPosition(
                        "2330", 3, BigDecimal.TEN, new BigDecimal("20"), "台積電")), false, List.of("2330")))
                .isInstanceOf(FubonInventoryWriter.CommitRejected.class).hasMessage("HELD_POSITION_OVERLAP");
        assertThatThrownBy(() -> writer.replace(
                9L, 7L, snapshot.getSnapshotDate(), List.of(), true, List.of("2330")))
                .isInstanceOf(FubonInventoryWriter.CommitRejected.class).hasMessage("EMPTY_SEMANTICS_MISMATCH");
        assertThat(snapshot.getStocks()).containsExactly(previous);
        assertThat(previous.getShares()).isEqualByComparingTo("1");
        verify(snapshotRepository, never()).saveAndFlush(snapshot);
    }

    private StockHolding holding(
            String code,
            BrokerEntity broker,
            String current,
            String cost,
            String estimated,
            String rate,
            Integer order) {
        return StockHolding.builder()
                .snapshot(snapshot).stockCode(code).market("台股").broker(broker).shares(BigDecimal.ONE)
                .investmentCost(new BigDecimal(cost)).currentValue(new BigDecimal(current))
                .estimatedDividend(estimated == null ? null : new BigDecimal(estimated))
                .dividendRate(rate == null ? null : new BigDecimal(rate))
                .currency("TWD").displayOrder(order).build();
    }

    @Test void identicalRefreshPreservesPersistedRowAndPriceUpdateStillRecalculatesTheSameIdentity() {
        StockHolding previous=holding("2330",fubon,"100","90",null,"0.05",1);previous.setId(91001L);snapshot.getStocks().add(previous);
        var original=new FubonInventoryWriter.PreparedPosition("2330",1,new BigDecimal("90"),new BigDecimal("100"),"台積電");
        writer.replace(9L,7L,snapshot.getSnapshotDate(),List.of(original),false, List.of());
        writer.replace(9L,7L,snapshot.getSnapshotDate(),List.of(original),false, List.of());
        assertThat(snapshot.getStocks()).containsExactly(previous);assertThat(snapshot.getStocks().getFirst()).isSameAs(previous);assertThat(previous.getId()).isEqualTo(91001L);
        writer.replace(9L,7L,snapshot.getSnapshotDate(),List.of(new FubonInventoryWriter.PreparedPosition("2330",1,new BigDecimal("90"),new BigDecimal("120"),"台積電")),false, List.of());
        assertThat(previous.getTransactionDate()).isNull();
        assertThat(snapshot.getStocks().getFirst()).isSameAs(previous);assertThat(previous.getId()).isEqualTo(91001L);assertThat(previous.getCurrentValue()).isEqualByComparingTo("120");assertThat(previous.getEstimatedDividend()).isEqualByComparingTo("6");assertThat(snapshot.getTotalAssets()).isEqualByComparingTo("120");
    }
    @Test void duplicateIncomingIdentityIsRejectedBeforeMutatingOrPersistingTheCurrentScope() {
        StockHolding previous=holding("2330",fubon,"100","90",null,null,1);previous.setId(91001L);snapshot.getStocks().add(previous);
        var position=new FubonInventoryWriter.PreparedPosition("2330",1,new BigDecimal("90"),new BigDecimal("100"),"台積電");
        assertThatThrownBy(()->writer.replace(9L,7L,snapshot.getSnapshotDate(),List.of(position,position),false, List.of())).isInstanceOf(FubonInventoryWriter.CommitRejected.class).hasMessage("INVALID_PREPARED_POSITION");
        assertThat(snapshot.getStocks()).containsExactly(previous);verify(snapshotRepository,never()).saveAndFlush(snapshot);
    }
}
