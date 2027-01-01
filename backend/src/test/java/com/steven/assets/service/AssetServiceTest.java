package com.steven.assets.service;

import com.steven.assets.model.*;
import com.steven.assets.dto.AssetSnapshotDto;
import com.steven.assets.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * AssetService 單元測試
 * 覆蓋：總額計算邏輯、快照刪除、配息重算
 */
@ExtendWith(MockitoExtension.class)
class AssetServiceTest {

    @Mock AssetSnapshotRepository snapshotRepo;
    @Mock BankDepositRepository depositRepo;
    @Mock FundHoldingRepository fundRepo;
    @Mock StockHoldingRepository stockRepo;
    @Mock RealizedGainRepository gainRepo;
    @Mock ExchangeRateHistoryRepository rateHistRepo;
    @Mock MarketDataService marketDataService;
    @Mock BankRepository bankRepo;
    @Mock BrokerRepository brokerRepo;
    @Mock StockRepository stockMasterRepo;
    @Mock StockMasterService stockMasterService;
    @Mock TransitFundTypeRepository transitFundTypeRepo;
    @Mock FundNavService fundNavService;
    @Mock FundDividendService fundDividendService;
    @Mock AssetClassifier assetClassifier;
    @Mock StockStyleRepository stockStyleRepo;
    @Mock FundClassOverrideRepository fundClassOverrideRepo;
    @Mock com.steven.assets.security.TenantGuard tenantGuard;
    @Mock AssetSnapshotMutationLock snapshotMutationLock;
    @Mock SnapshotStockScopeOwnershipPort stockScopeOwnershipPort;
    @Mock FubonLentHoldingRepository lentHoldingRepo;
    @Spy SnapshotAggregateCalculator aggregateCalculator = new SnapshotAggregateCalculator();

    @InjectMocks AssetService service;

    private AssetSnapshot snapshot;

    @BeforeEach
    void setUp() {
        snapshot = new AssetSnapshot();
        snapshot.setId(1L);
        snapshot.setOwnerUserId(9L);
        snapshot.setSnapshotDate(LocalDate.of(2024, 1, 31));
        snapshot.setDeposits(new ArrayList<>());
        snapshot.setFunds(new ArrayList<>());
        snapshot.setStocks(new ArrayList<>());
    }

    // ---- deleteSnapshot ----

    @Test
    void deleteSnapshot_存在時先驗歸屬再刪除() {
        when(snapshotMutationLock.lockById(1L)).thenReturn(snapshot);

        service.deleteSnapshot(1L);

        verify(tenantGuard).assertOwned(snapshot.getOwnerUserId());
        verify(snapshotRepo).delete(snapshot);
    }

    @Test
    void deleteSnapshot_不存在時拋NoSuchElementException() {
        // findSnapshot 找不到即拋例外，不呼叫 delete
        when(snapshotMutationLock.lockById(99L))
                .thenThrow(new NoSuchElementException("找不到快照 ID: 99"));

        assertThatThrownBy(() -> service.deleteSnapshot(99L))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("找不到快照 ID");

        verify(snapshotRepo, never()).delete(any());
    }

    @Test
    void updateSnapshot_先鎖定並以最終日期擷取一次ownershipDecision() {
        LocalDate finalDate = LocalDate.of(2024, 2, 1);
        when(snapshotMutationLock.lockById(1L)).thenReturn(snapshot);
        when(stockScopeOwnershipPort.capture(any())).thenReturn(SnapshotStockScopeOwnership.payloadOwned());
        when(snapshotRepo.save(snapshot)).thenReturn(snapshot);

        service.updateSnapshot(1L, new com.steven.assets.dto.AssetSnapshotDto.CreateSnapshotRequest(
                finalDate, BigDecimal.ONE, "updated", List.of(), List.of(), List.of()));

        InOrder order = inOrder(snapshotMutationLock, tenantGuard, snapshotRepo, stockScopeOwnershipPort);
        order.verify(snapshotMutationLock).lockById(1L);
        order.verify(tenantGuard).assertOwned(9L);
        order.verify(snapshotRepo).existsBySnapshotDate(finalDate);
        ArgumentCaptor<SnapshotUpdateTarget> target = ArgumentCaptor.forClass(SnapshotUpdateTarget.class);
        order.verify(stockScopeOwnershipPort).capture(target.capture());
        assertThat(target.getValue()).isEqualTo(new SnapshotUpdateTarget(1L, 9L, finalDate));
    }

    @Test
    void updateSnapshot_preservesOnlyFubonOwnedTransitAndDropsEveryPayloadCollision() {
        Bank fubon = Bank.builder().id(7L).code("fubon").displayName("台北富邦銀行").build();
        Bank manualBank = Bank.builder().id(8L).code("manual").displayName("手動銀行").build();
        BankDeposit managed = BankDeposit.builder().snapshot(snapshot).bank(fubon).depositType("買股待付款")
                .currency("TRANSIT_TWD").amount(new BigDecimal("-1002")).notes("auto note")
                .source("FUBON_SYNC").build();
        snapshot.getDeposits().add(managed);
        when(snapshotMutationLock.lockById(1L)).thenReturn(snapshot);
        when(stockScopeOwnershipPort.capture(any())).thenReturn(SnapshotStockScopeOwnership.payloadOwned());
        when(bankRepo.findById(8L)).thenReturn(Optional.of(manualBank));
        when(snapshotRepo.save(snapshot)).thenReturn(snapshot);

        service.updateSnapshot(1L, new com.steven.assets.dto.AssetSnapshotDto.CreateSnapshotRequest(
                snapshot.getSnapshotDate(), BigDecimal.ONE, "updated", List.of(
                // Currency deliberately differs: collision identity is bank id + type only.
                new com.steven.assets.dto.AssetSnapshotDto.DepositRequest(7L, "買股待付款", BigDecimal.ONE,
                        null, "USD", null, "malicious overwrite"),
                new com.steven.assets.dto.AssetSnapshotDto.DepositRequest(8L, "活存", new BigDecimal("20"),
                        null, "TWD", null, "manual")), List.of(), List.of()));

        assertThat(snapshot.getDeposits()).hasSize(2);
        assertThat(snapshot.getDeposits().getFirst()).isSameAs(managed);
        assertThat(managed.getAmount()).isEqualByComparingTo("-1002");
        assertThat(managed.getNotes()).isEqualTo("auto note");
        assertThat(managed.getSource()).isEqualTo("FUBON_SYNC");
        assertThat(snapshot.getDeposits().get(1).getSource()).isEqualTo("MANUAL");
        verify(bankRepo, never()).findById(7L);
    }

    @Test
    void depositResponse_projectsOnlyManualOrAutoUpdateMode() {
        Bank bank = Bank.builder().id(7L).code("fubon").displayName("台北富邦銀行").build();
        snapshot.getDeposits().add(BankDeposit.builder().snapshot(snapshot).bank(bank).depositType("買股待付款")
                .currency("TRANSIT_TWD").amount(new BigDecimal("-1")).source("FUBON_SYNC").build());
        snapshot.getDeposits().add(BankDeposit.builder().snapshot(snapshot).bank(bank).depositType("活存")
                .currency("TWD").amount(new BigDecimal("1")).source("MANUAL").build());
        when(snapshotRepo.findById(1L)).thenReturn(Optional.of(snapshot));

        var detail = service.getSnapshotDetail(1L);

        assertThat(detail.deposits()).extracting(com.steven.assets.dto.AssetSnapshotDto.DepositResponse::updateMode)
                .containsExactly("AUTO", "MANUAL");
    }

    @Test
    void createSnapshot_explicitlyMarksEveryUserDepositManual() {
        LocalDate date = LocalDate.of(2026, 8, 21);
        Bank bank = Bank.builder().id(8L).code("manual").displayName("手動銀行").build();
        when(snapshotRepo.existsBySnapshotDate(date)).thenReturn(false);
        when(tenantGuard.requireCurrentUserId()).thenReturn(9L);
        when(bankRepo.findById(8L)).thenReturn(Optional.of(bank));
        when(snapshotRepo.save(any(AssetSnapshot.class))).thenAnswer(call -> call.getArgument(0));

        service.createSnapshot(new com.steven.assets.dto.AssetSnapshotDto.CreateSnapshotRequest(
                date, BigDecimal.ONE, null, List.of(new com.steven.assets.dto.AssetSnapshotDto.DepositRequest(
                8L, "活存", new BigDecimal("20"), null, "TWD", null, "manual")), List.of(), List.of()));

        ArgumentCaptor<AssetSnapshot> captured = ArgumentCaptor.forClass(AssetSnapshot.class);
        verify(snapshotRepo).save(captured.capture());
        assertThat(captured.getValue().getDeposits()).singleElement()
                .extracting(BankDeposit::getSource).isEqualTo("MANUAL");
    }

    @Test
    void updateTransitSupplementsOnlyExactLegacyAutoAndProtectsAllOtherFields() {
        LocalDate date = LocalDate.now(java.time.ZoneId.of("Asia/Taipei")).plusDays(3);
        BankDeposit auto = autoDeposit(10L, null);
        prepareUpdate();
        service.updateSnapshot(1L, request(List.of(depositRequest(auto, date, "TRANSIT_TWD"))));
        assertThat(snapshot.getDeposits()).containsExactly(auto);
        assertThat(auto.getProcessingDate()).isEqualTo(date);
        assertThat(auto.getAmount()).isEqualByComparingTo("-1002");
        assertThat(auto.getNotes()).isEqualTo("source note");
        assertThat(auto.getSource()).isEqualTo("FUBON_SYNC");
    }

    @Test
    void updateTransitDoesNotModifyExistingDateOrLegacyWithoutExactIdAndCurrency() {
        LocalDate date = LocalDate.of(2035, 1, 1);
        BankDeposit first = autoDeposit(10L, date);
        BankDeposit legacy = autoDeposit(11L, null);
        prepareUpdate();
        service.updateSnapshot(1L, request(List.of(
                depositRequest(first, date.plusDays(1), "TRANSIT_TWD"),
                depositRequest(legacy, date, "USD"),
                new AssetSnapshotDto.DepositRequest(7L, "買股待付款", BigDecimal.ONE, null,
                        "TRANSIT_TWD", null, "legacy client", null, date))));
        assertThat(snapshot.getDeposits()).containsExactly(first, legacy);
        assertThat(first.getProcessingDate()).isEqualTo(date);
        assertThat(legacy.getProcessingDate()).isNull();
        service.updateSnapshot(1L, request(List.of(depositRequest(first, null, "TRANSIT_TWD"))));
        assertThat(first.getProcessingDate()).isEqualTo(date);
    }

    @Test
    void updateTransitAutoIdCannotBeClonedWithChangedBankOrType() {
        BankDeposit auto = autoDeposit(10L, null);
        prepareUpdate();
        service.updateSnapshot(1L, request(List.of(new AssetSnapshotDto.DepositRequest(99L, "活存",
                BigDecimal.ONE, null, "TWD", null, "overwrite", auto.getId(), LocalDate.of(2035, 1, 1)))));
        assertThat(snapshot.getDeposits()).containsExactly(auto);
        assertThat(auto.getProcessingDate()).isNull();
        verifyNoInteractions(bankRepo);
    }

    @Test
    void updateTransitDueAutoCannotBeRecreatedFromSamePayloadAndRecalculatesTotals() {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Taipei"));
        snapshot.setSnapshotDate(today);
        BankDeposit due = autoDeposit(10L, null);
        BankDeposit future = autoDeposit(11L, today.plusDays(1));
        Bank bank = due.getBank();
        when(bankRepo.findById(7L)).thenReturn(Optional.of(bank));
        var cash = new AssetSnapshotDto.DepositRequest(7L, "證券戶", new BigDecimal("2000"),
                null, "TWD", new BigDecimal("1.5"), "cash");
        prepareUpdate();
        when(snapshotRepo.findFirstByOwnerUserIdOrderBySnapshotDateDesc(9L)).thenReturn(Optional.of(snapshot));
        service.updateSnapshot(1L, request(List.of(depositRequest(due, today, "TRANSIT_TWD"),
                depositRequest(future, null, "TRANSIT_TWD"), cash)));
        assertThat(snapshot.getDeposits()).hasSize(2);
        assertThat(snapshot.getDeposits().getFirst()).isSameAs(future);
        assertThat(snapshot.getDeposits().get(1).getAmount()).isEqualByComparingTo("998");
        assertThat(snapshot.getTotalDeposit()).isEqualByComparingTo("-4");
        assertThat(snapshot.getTotalAssets()).isEqualByComparingTo("-4");
        assertThat(snapshot.getEstimatedAnnualDividend()).isEqualByComparingTo("15");
    }

    @Test
    void updateTransitRejectsUnknownOrDuplicateIdsBeforeAnyMutation() {
        BankDeposit auto = autoDeposit(10L, null);
        when(snapshotMutationLock.lockById(1L)).thenReturn(snapshot);
        var valid = depositRequest(auto, LocalDate.of(2035, 1, 1), "TRANSIT_TWD");
        var stale = new AssetSnapshotDto.DepositRequest(7L, "買股待付款", BigDecimal.ONE, null,
                "TRANSIT_TWD", null, null, 999L, null);
        for (List<AssetSnapshotDto.DepositRequest> requests : List.of(List.of(valid, stale), List.of(valid, valid))) {
            assertThatThrownBy(() -> service.updateSnapshot(1L, request(requests)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("重新載入");
            assertThat(snapshot.getDeposits()).containsExactly(auto);
            assertThat(auto.getProcessingDate()).isNull();
            assertThat(snapshot.getNotes()).isNull();
        }
        verifyNoInteractions(stockScopeOwnershipPort, snapshotRepo, bankRepo, aggregateCalculator);
    }

    @Test
    void createTransitRejectsCopiedIdsAndClearsDueRowsOnlyOnNewLatest() {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Taipei"));
        when(tenantGuard.requireCurrentUserId()).thenReturn(9L);
        Bank bank = Bank.builder().id(7L).code("manual").build();
        when(bankRepo.findById(7L)).thenReturn(Optional.of(bank));
        var due = new AssetSnapshotDto.DepositRequest(7L, "賣股待收款", BigDecimal.TEN,
                null, "TRANSIT_TWD", null, null, null, today);
        var normal = new AssetSnapshotDto.DepositRequest(7L, "證券戶", BigDecimal.ONE,
                null, "TWD", null, null, null, today);
        when(snapshotRepo.save(any())).thenAnswer(call -> call.getArgument(0));
        var result = service.createSnapshot(new AssetSnapshotDto.CreateSnapshotRequest(
                today, BigDecimal.ONE, null, List.of(due, normal), List.of(), List.of()));
        assertThat(result.totalDeposit()).isEqualByComparingTo("11");
        ArgumentCaptor<AssetSnapshot> captured = ArgumentCaptor.forClass(AssetSnapshot.class);
        verify(snapshotRepo).save(captured.capture());
        assertThat(captured.getValue().getDeposits()).singleElement().satisfies(row -> {
            assertThat(row.getProcessingDate()).isNull();
            assertThat(row.getAmount()).isEqualByComparingTo("11");
        });
        assertThatThrownBy(() -> service.createSnapshot(new AssetSnapshotDto.CreateSnapshotRequest(
                today, BigDecimal.ONE, null, List.of(new AssetSnapshotDto.DepositRequest(null, "活存",
                BigDecimal.ONE, null, "TWD", null, null, 10L, null)), List.of(), List.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void manualTransitDateCanBeClearedOnUpdate() {
        BankDeposit manual = BankDeposit.builder().id(21L).snapshot(snapshot).currency("TRANSIT_USD")
                .depositType("賣股待收款").amount(BigDecimal.TEN).processingDate(LocalDate.of(2035, 1, 1)).build();
        snapshot.getDeposits().add(manual);
        prepareUpdate();
        service.updateSnapshot(1L, request(List.of(new AssetSnapshotDto.DepositRequest(null, "賣股待收款",
                BigDecimal.TEN, null, "TRANSIT_USD", null, null, manual.getId(), null))));
        assertThat(snapshot.getDeposits()).singleElement().extracting(BankDeposit::getProcessingDate).isNull();
    }

    @Test
    void fullPutProtectsManagedSettlementTargetsOmissionExactIdAndBankTypeCollision() {
        for (List<String> target : List.of(List.of("TWD", "活存"), List.of("USD", "美元活存"),
                List.of("TWD", "證券戶"), List.of("USD", "證券戶"))) {
            String currency = target.getFirst();
            snapshot.getDeposits().clear();
            BankDeposit managed = BankDeposit.builder().id(40L).snapshot(snapshot)
                    .bank(Bank.builder().id(7L).build()).currency(currency)
                    .depositType(target.get(1))
                    .amount(new BigDecimal("100")).originalAmount(BigDecimal.TEN)
                    .source("OTHER_SYNC").notes("source").annualInterestRate(BigDecimal.ONE).build();
            snapshot.getDeposits().add(managed);
            prepareUpdate();
            service.updateSnapshot(1L, request(List.of()));
            service.updateSnapshot(1L, request(List.of(new AssetSnapshotDto.DepositRequest(8L, "renamed",
                    BigDecimal.ONE, null, "TWD", null, "overwrite", 40L, null))));
            service.updateSnapshot(1L, request(List.of(new AssetSnapshotDto.DepositRequest(7L,
                    managed.getDepositType(), BigDecimal.ONE, null, "OTHER", null, "overwrite"))));
            assertThat(snapshot.getDeposits()).singleElement().isSameAs(managed);
            assertThat(managed.getAmount()).isEqualByComparingTo("100");
            assertThat(managed.getSource()).isEqualTo("OTHER_SYNC");
            assertThat(managed.getNotes()).isEqualTo("source");
            assertThat(managed.getAnnualInterestRate()).isEqualByComparingTo("1");
            assertThat(managed.getCurrency()).isEqualTo(currency);
            assertThat(managed.getOriginalAmount()).isEqualByComparingTo("10");
        }
        verifyNoInteractions(bankRepo);
    }

    @Test
    void fullPutKeepsExistingManualOppositeCurrencySecuritiesSiblingWhileRejectingNewCollisions() {
        Bank bank = Bank.builder().id(7L).build();
        for (String managedCurrency : List.of("TWD", "USD")) {
            String manualCurrency = "TWD".equals(managedCurrency) ? "USD" : "TWD";
            BankDeposit managed = BankDeposit.builder().id(40L).snapshot(snapshot).bank(bank)
                    .depositType("證券戶").currency(managedCurrency).amount(new BigDecimal("100"))
                    .originalAmount(BigDecimal.TEN).source("FUBON_SYNC").notes("source")
                    .annualInterestRate(BigDecimal.ONE).build();
            BankDeposit manual = BankDeposit.builder().id(41L).snapshot(snapshot).bank(bank)
                    .depositType("證券戶").currency(manualCurrency).amount(new BigDecimal("50"))
                    .originalAmount(new BigDecimal("50")).source("TWD".equals(managedCurrency) ? null : "MANUAL")
                    .build();
            snapshot.getDeposits().clear();
            snapshot.getDeposits().addAll(List.of(managed, manual));
            prepareUpdate();
            when(bankRepo.findById(7L)).thenReturn(Optional.of(bank));
            service.updateSnapshot(1L, request(List.of(
                    new AssetSnapshotDto.DepositRequest(7L, "證券戶", new BigDecimal("200"),
                            new BigDecimal("200"), manualCurrency, null, "manual update", 41L, null),
                    // 來源列的 exact id 即使假裝成手動幣別也不能穿越保護。
                    new AssetSnapshotDto.DepositRequest(7L, "證券戶", BigDecimal.ONE,
                            BigDecimal.ONE, manualCurrency, null, "overwrite", 40L, null),
                    new AssetSnapshotDto.DepositRequest(7L, "證券戶", BigDecimal.ONE,
                            BigDecimal.ONE, manualCurrency, null, "new collision"))));
            assertThat(snapshot.getDeposits()).hasSize(2);
            assertThat(snapshot.getDeposits().getFirst()).isSameAs(managed);
            assertThat(managed.getCurrency()).isEqualTo(managedCurrency);
            assertThat(managed.getAmount()).isEqualByComparingTo("100");
            assertThat(managed.getOriginalAmount()).isEqualByComparingTo("10");
            assertThat(managed.getSource()).isEqualTo("FUBON_SYNC");
            assertThat(managed.getNotes()).isEqualTo("source");
            assertThat(managed.getAnnualInterestRate()).isEqualByComparingTo("1");
            BankDeposit updated = snapshot.getDeposits().get(1);
            assertThat(updated.getCurrency()).isEqualTo(manualCurrency);
            assertThat(updated.getAmount()).isEqualByComparingTo("200");
            assertThat(updated.getSource()).isEqualTo("MANUAL");
            assertThat(updated.getNotes()).isEqualTo("manual update");
        }
    }

    @Test
    void fullPutManualSiblingExceptionRejectsCurrencyBankTypeChangesAndAnyProtectedCurrency() {
        Bank bank = Bank.builder().id(7L).build();
        for (String attack : List.of("currency", "bank", "type", "protected-currency")) {
            BankDeposit managed = BankDeposit.builder().id(40L).snapshot(snapshot).bank(bank)
                    .depositType("證券戶").currency("TWD").amount(new BigDecimal("100"))
                    .source("FUBON_SYNC").build();
            BankDeposit manual = BankDeposit.builder().id(41L).snapshot(snapshot).bank(bank)
                    .depositType("type".equals(attack) ? "美元活存" : "證券戶").currency("USD")
                    .amount(new BigDecimal("50")).originalAmount(new BigDecimal("50")).source("MANUAL").build();
            snapshot.getDeposits().clear();
            snapshot.getDeposits().addAll(List.of(managed, manual));
            if ("bank".equals(attack) || "protected-currency".equals(attack)) {
                snapshot.getDeposits().add(BankDeposit.builder().id(42L).snapshot(snapshot)
                        .bank("bank".equals(attack) ? Bank.builder().id(8L).build() : bank)
                        .depositType("證券戶").currency("USD").amount(new BigDecimal("300"))
                        .originalAmount(new BigDecimal("300")).source("FUBON_SYNC").build());
            }
            prepareUpdate();
            service.updateSnapshot(1L, request(List.of(new AssetSnapshotDto.DepositRequest(
                    "bank".equals(attack) ? 8L : 7L, "證券戶", BigDecimal.ONE, BigDecimal.ONE,
                    "currency".equals(attack) ? "TWD" : "USD", null, "overwrite", 41L, null))));
            assertThat(snapshot.getDeposits()).hasSize(
                    "bank".equals(attack) || "protected-currency".equals(attack) ? 2 : 1);
            assertThat(snapshot.getDeposits()).allMatch(d -> "FUBON_SYNC".equals(d.getSource()));
            assertThat(managed.getAmount()).isEqualByComparingTo("100");
        }
        verifyNoInteractions(bankRepo);
    }

    @Test
    void manualTransitOmittedFromPutIsCancelledWithoutAdjustingCash() {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Taipei"));
        snapshot.setSnapshotDate(today);
        Bank bank = Bank.builder().id(7L).build();
        snapshot.getDeposits().add(BankDeposit.builder().id(41L).snapshot(snapshot).bank(bank)
                .currency("TRANSIT_TWD").depositType("其他款項").amount(BigDecimal.TEN)
                .processingDate(today).build());
        when(bankRepo.findById(7L)).thenReturn(Optional.of(bank));
        when(snapshotRepo.findFirstByOwnerUserIdOrderBySnapshotDateDesc(9L)).thenReturn(Optional.of(snapshot));
        prepareUpdate();
        service.updateSnapshot(1L, request(List.of(new AssetSnapshotDto.DepositRequest(7L,
                "活存", new BigDecimal("100"), null, "TWD", null, null))));
        assertThat(snapshot.getDeposits()).singleElement().satisfies(row ->
                assertThat(row.getAmount()).isEqualByComparingTo("100"));
    }

    private void prepareUpdate() {
        when(snapshotMutationLock.lockById(1L)).thenReturn(snapshot);
        when(stockScopeOwnershipPort.capture(any())).thenReturn(SnapshotStockScopeOwnership.payloadOwned());
        when(snapshotRepo.save(snapshot)).thenReturn(snapshot);
    }

    private BankDeposit autoDeposit(Long id, LocalDate processingDate) {
        BankDeposit auto = BankDeposit.builder().id(id).snapshot(snapshot)
                .bank(Bank.builder().id(7L).code("fubon").build()).depositType("買股待付款")
                .currency("TRANSIT_TWD").amount(new BigDecimal("-1002")).source("FUBON_SYNC")
                .processingDate(processingDate).notes("source note").build();
        snapshot.getDeposits().add(auto);
        return auto;
    }

    private AssetSnapshotDto.DepositRequest depositRequest(BankDeposit deposit, LocalDate date, String currency) {
        return new AssetSnapshotDto.DepositRequest(deposit.getBank().getId(), deposit.getDepositType(),
                BigDecimal.ONE, null, currency, BigDecimal.TEN, "malicious edit", deposit.getId(), date);
    }

    private AssetSnapshotDto.CreateSnapshotRequest request(List<AssetSnapshotDto.DepositRequest> deposits) {
        return new AssetSnapshotDto.CreateSnapshotRequest(snapshot.getSnapshotDate(), BigDecimal.ONE,
                "updated", deposits, List.of(), List.of());
    }

    @Test
    void createSnapshotTaiwanPayloadNeverWritesTheStockMaster() {
        LocalDate date = LocalDate.of(2026, 8, 21);
        when(snapshotRepo.existsBySnapshotDate(date)).thenReturn(false);
        when(tenantGuard.requireCurrentUserId()).thenReturn(9L);
        when(snapshotRepo.save(any(AssetSnapshot.class))).thenAnswer(call -> call.getArgument(0));

        service.createSnapshot(new com.steven.assets.dto.AssetSnapshotDto.CreateSnapshotRequest(
                date, BigDecimal.ONE, null, List.of(), List.of(), List.of(
                new com.steven.assets.dto.AssetSnapshotDto.StockRequest("00850", "USER SUPPLIED WRONG NAME", "台股", null,
                        BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, null, null, "TWD", null, null, null, null))));

        verify(stockMasterService, never()).upsert(anyString(), anyString(), anyString());
    }

    // ---- 出借登錄沿用（Task 728） ----

    @Test
    void createNewerSnapshotCarriesOnlyOutstandingLoansWithTheirConfirmation() {
        FubonLentHolding pending = lentHolding("TST1", 300, 500, 200, true);
        FubonLentHolding returned = lentHolding("TST2", 0, 500, 0, false);
        when(lentHoldingRepo.findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(1L)).thenReturn(List.of(pending, returned));

        createSnapshotAfterLatest(snapshot.getSnapshotDate().plusDays(1));

        ArgumentCaptor<FubonLentHolding> carried = ArgumentCaptor.forClass(FubonLentHolding.class);
        verify(lentHoldingRepo).save(carried.capture());
        assertThat(carried.getValue()).isNotSameAs(pending).usingRecursiveComparison()
                .ignoringFields("snapshotId").isEqualTo(pending);
        assertThat(carried.getValue().getSnapshotId()).isEqualTo(2L);
        assertThat(pending.getSnapshotId()).isEqualTo(1L);
        // 待核對的登錄即使現股等於基準也不自動恢復。
        assertThat(FubonLentHoldingConfirmation.resolve(carried.getValue(), 500L))
                .isEqualTo(new FubonLentHoldingConfirmation.State(true, 500, 200, 0));
    }

    @Test
    void carriedLoanCountsInFullOnceTheBrokerHasDeductedTheShares() {
        FubonLentHolding carried = lentHolding("TST1", 300, 500, 200, false).carryTo(2L);
        assertThat(FubonLentHoldingConfirmation.resolve(carried, 500L).countedLentShares()).isEqualTo(100);
        assertThat(FubonLentHoldingConfirmation.resolve(carried, 300L))
                .isEqualTo(new FubonLentHoldingConfirmation.State(false, 300, 0, 300));
        assertThat(FubonLentHoldingConfirmation.resolve(carried, 400L).requiresReconfirmation()).isTrue();
    }

    @Test
    void olderOrFirstSnapshotDoesNotReadLoans() {
        createSnapshotAfterLatest(snapshot.getSnapshotDate().minusDays(1));
        when(snapshotMutationLock.lockLatestForOwner(9L)).thenReturn(Optional.empty());
        service.createSnapshot(emptyRequest(snapshot.getSnapshotDate().plusDays(1)));
        verifyNoInteractions(lentHoldingRepo);
    }

    private void createSnapshotAfterLatest(LocalDate date) {
        when(tenantGuard.requireCurrentUserId()).thenReturn(9L);
        when(snapshotMutationLock.lockLatestForOwner(9L)).thenReturn(Optional.of(snapshot));
        when(snapshotRepo.save(any(AssetSnapshot.class))).thenAnswer(call -> {
            AssetSnapshot created = call.getArgument(0);
            created.setId(2L);
            return created;
        });
        service.createSnapshot(emptyRequest(date));
    }

    private static AssetSnapshotDto.CreateSnapshotRequest emptyRequest(LocalDate date) {
        return new AssetSnapshotDto.CreateSnapshotRequest(date, BigDecimal.ONE, null, List.of(), List.of(), List.of());
    }

    private static FubonLentHolding lentHolding(String code, long lent, long cash, long undeducted, boolean pending) {
        FubonLentHolding holding = new FubonLentHolding(1L, 41L, code);
        holding.replaceConfirmation(lent, cash, undeducted, java.time.Instant.parse("2024-01-15T02:00:00Z"), 4, pending);
        return holding;
    }

    // ---- recalcAllDividends ----

    @Test
    void recalcAllDividends_有配息率且有現值時重算() {
        StockHolding stock = new StockHolding();
        stock.setDividendRate(new BigDecimal("0.05"));
        stock.setCurrentValue(new BigDecimal("100000"));
        stock.setEstimatedDividend(BigDecimal.ZERO);
        snapshot.getStocks().add(stock);

        when(snapshotMutationLock.lockAllInIdOrder()).thenReturn(List.of(snapshot));
        when(snapshotRepo.save(any())).thenReturn(snapshot);

        int updated = service.recalcAllDividends();

        assertThat(updated).isEqualTo(1);
        assertThat(stock.getEstimatedDividend()).isEqualByComparingTo("5000");
    }

    @Test
    void recalcAllDividends_無配息率時跳過() {
        StockHolding stock = new StockHolding();
        stock.setDividendRate(null);
        stock.setCurrentValue(new BigDecimal("100000"));
        snapshot.getStocks().add(stock);
        snapshot.setEstimatedAnnualDividend(BigDecimal.ZERO);

        when(snapshotMutationLock.lockAllInIdOrder()).thenReturn(List.of(snapshot));

        int updated = service.recalcAllDividends();

        assertThat(updated).isEqualTo(0);
        verify(snapshotRepo, never()).save(any());
    }

    @Test
    void recalcAllDividends_現值為零時跳過() {
        StockHolding stock = new StockHolding();
        stock.setDividendRate(new BigDecimal("0.05"));
        stock.setCurrentValue(BigDecimal.ZERO);
        snapshot.getStocks().add(stock);
        snapshot.setEstimatedAnnualDividend(BigDecimal.ZERO);

        when(snapshotMutationLock.lockAllInIdOrder()).thenReturn(List.of(snapshot));

        int updated = service.recalcAllDividends();

        assertThat(updated).isEqualTo(0);
    }

    // ---- getAssetHistory ----

    @Test
    void getAssetHistory_空列表回傳空() {
        when(snapshotRepo.findAllByOrderBySnapshotDateAsc()).thenReturn(List.of());

        var result = service.getAssetHistory();

        assertThat(result).isEmpty();
    }

    @Test
    void getAssetHistory_單筆快照increase為null() {
        snapshot.setTotalAssets(new BigDecimal("5000000"));
        snapshot.setEstimatedAnnualDividend(new BigDecimal("50000"));

        when(snapshotRepo.findAllByOrderBySnapshotDateAsc()).thenReturn(List.of(snapshot));

        var result = service.getAssetHistory();

        assertThat(result).hasSize(1);
        assertThat(result.get(0).increase()).isNull();   // 第一筆無前期比較
        assertThat(result.get(0).increaseRate()).isNull();
        assertThat(result.get(0).estimatedAnnualDividend())
                .isEqualByComparingTo("50000");
    }

    @Test
    void getAssetHistory_兩筆快照計算增幅() {
        AssetSnapshot snap1 = new AssetSnapshot();
        snap1.setId(1L);
        snap1.setSnapshotDate(LocalDate.of(2023, 1, 1));
        snap1.setTotalAssets(new BigDecimal("4000000"));
        snap1.setStocks(new ArrayList<>());

        AssetSnapshot snap2 = new AssetSnapshot();
        snap2.setId(2L);
        snap2.setSnapshotDate(LocalDate.of(2024, 1, 1));
        snap2.setTotalAssets(new BigDecimal("5000000"));
        snap2.setStocks(new ArrayList<>());

        when(snapshotRepo.findAllByOrderBySnapshotDateAsc()).thenReturn(List.of(snap1, snap2));

        var result = service.getAssetHistory();

        assertThat(result.get(1).increase()).isEqualByComparingTo("1000000");
        assertThat(result.get(1).increaseRate()).isEqualByComparingTo("0.250000");
    }

    @Test
    void getAssetHistory_optionalIdAbsentPreservesCompleteHistory() {
        AssetSnapshot older = historySnapshot(1L, LocalDate.of(2023, 1, 1), "4000");
        AssetSnapshot newer = historySnapshot(2L, LocalDate.of(2024, 1, 1), "5000");
        when(snapshotRepo.findAllByOrderBySnapshotDateAsc()).thenReturn(List.of(older, newer));

        var result = service.getAssetHistory(null);

        assertThat(result).extracting(AssetSnapshotDto.AssetHistoryResponse::id).containsExactly(1L, 2L);
        assertThat(result.getLast().increase()).isEqualByComparingTo("1000");
        verify(snapshotRepo).findAllByOrderBySnapshotDateAsc();
        verifyNoMoreInteractions(snapshotRepo);
        verifyNoInteractions(tenantGuard);
    }

    @Test
    void getAssetHistory_selectedRowMatchesFullHistoryWithoutReadingAllRoots() {
        AssetSnapshot older = historySnapshot(1L, LocalDate.of(2023, 12, 31), "4000");
        AssetSnapshot previous = historySnapshot(2L, LocalDate.of(2024, 1, 31), "5000");
        AssetSnapshot selected = historySnapshot(3L, LocalDate.of(2024, 2, 29), "5950");
        AssetSnapshot future = historySnapshot(4L, LocalDate.of(2024, 3, 31), "6500");
        selected.setTotalDeposit(new BigDecimal("1450"));
        selected.setTotalStockValue(new BigDecimal("3500"));
        selected.setTotalFundValue(new BigDecimal("1000"));
        selected.setEstimatedAnnualDividend(new BigDecimal("180"));
        selected.getDeposits().addAll(List.of(
                BankDeposit.builder().currency("TWD").amount(new BigDecimal("1000")).build(),
                BankDeposit.builder().currency("USD").amount(new BigDecimal("400")).build(),
                BankDeposit.builder().currency("TRANSIT_TWD").amount(new BigDecimal("100")).build(),
                BankDeposit.builder().currency("TRANSIT_USD").amount(new BigDecimal("-50")).build()));
        selected.getStocks().addAll(List.of(
                StockHolding.builder().stockCode("0050").market("台股").currentValue(new BigDecimal("1000")).build(),
                StockHolding.builder().stockCode("TLT").market("美股").currentValue(new BigDecimal("2000")).build(),
                StockHolding.builder().stockCode("CSPX.L").market("英股").currentValue(new BigDecimal("500")).build()));
        selected.getFunds().addAll(List.of(
                FundHolding.builder().fundName("全球債券").currentValue(new BigDecimal("600")).build(),
                FundHolding.builder().fundName("全球入息").currentValue(new BigDecimal("400")).build()));
        when(stockMasterRepo.findAll()).thenReturn(List.of(
                Stock.builder().code("0050").market("台股").name("台灣50")
                        .stockStyle(AssetClassifier.INCOME).build(),
                Stock.builder().code("TLT").market("美股").name("20年公債").build()));
        when(fundClassOverrideRepo.findAll()).thenReturn(List.of(
                FundClassOverride.builder().fundName("全球入息").assetClass(AssetClassifier.STOCK)
                        .stockStyle(AssetClassifier.INCOME).build()));
        when(assetClassifier.classifyStock(any(), any(), any())).thenCallRealMethod();
        when(assetClassifier.classifyStockByRule(any(), any())).thenCallRealMethod();
        when(assetClassifier.classifyStockStyle(any(), any(), any(), any(), any())).thenCallRealMethod();
        when(assetClassifier.classifyBondTerm(any(), any(), any(), any())).thenCallRealMethod();
        when(assetClassifier.classifyFund(any(), any())).thenCallRealMethod();
        when(gainRepo.findDistinctYears()).thenReturn(List.of(2024));
        when(gainRepo.findByYearOrderByTradeDateAsc(2024)).thenReturn(List.of(
                RealizedGain.builder().currency("TWD").proceeds(new BigDecimal("500"))
                        .investmentCost(new BigDecimal("300")).build()));
        when(snapshotRepo.findAllByOrderBySnapshotDateAsc()).thenReturn(List.of(older, previous, selected, future));
        var full = service.getAssetHistory();
        clearInvocations(snapshotRepo);

        when(snapshotRepo.findById(3L)).thenReturn(Optional.of(selected));
        when(snapshotRepo.findHistoryWindow(9L, 3L, selected.getSnapshotDate()))
                .thenReturn(List.of(previous, selected));
        var bounded = service.getAssetHistory(3L);

        assertThat(bounded).extracting(AssetSnapshotDto.AssetHistoryResponse::id).containsExactly(2L, 3L);
        assertThat(bounded.getLast()).isEqualTo(full.get(2));
        assertThat(bounded.getLast().increase()).isEqualByComparingTo("950");
        assertThat(bounded.getLast().cashValue()).isEqualByComparingTo("1450");
        assertThat(bounded.getLast().bondValue()).isEqualByComparingTo("2600");
        assertThat(bounded.getLast().growthValue()).isEqualByComparingTo("500");
        assertThat(bounded.getLast().incomeValue()).isEqualByComparingTo("1400");
        assertThat(bounded.getLast().realizedGain()).isEqualByComparingTo("200");
        assertThat(full.get(1).increase()).isNotNull();
        assertThat(bounded.getFirst().increase()).isNull();
        assertThat(bounded.getFirst().increaseRate()).isNull();
        InOrder order = inOrder(snapshotRepo, tenantGuard);
        order.verify(snapshotRepo).findById(3L);
        order.verify(tenantGuard).assertOwned(9L);
        order.verify(snapshotRepo).findHistoryWindow(9L, 3L, selected.getSnapshotDate());
        verify(snapshotRepo, never()).findAllByOrderBySnapshotDateAsc();
        verifyNoMoreInteractions(snapshotRepo);
    }

    @Test
    void getAssetHistory_firstSnapshotHasNoPreviousComparison() {
        snapshot.setTotalAssets(new BigDecimal("5000"));
        when(snapshotRepo.findById(1L)).thenReturn(Optional.of(snapshot));
        when(snapshotRepo.findHistoryWindow(9L, 1L, snapshot.getSnapshotDate())).thenReturn(List.of(snapshot));

        var result = service.getAssetHistory(1L);

        assertThat(result).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(1L);
            assertThat(row.totalAssets()).isEqualByComparingTo("5000");
            assertThat(row.increase()).isNull();
            assertThat(row.increaseRate()).isNull();
        });
        verify(snapshotRepo, never()).findAllByOrderBySnapshotDateAsc();
        verify(snapshotRepo, never()).findLatest();
    }

    @Test
    void getAssetHistory_missingIdFailsBeforeHistoryOrClassificationQueries() {
        when(snapshotRepo.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getAssetHistory(99L))
                .isInstanceOf(NoSuchElementException.class).hasMessageContaining("99");

        verify(snapshotRepo).findById(99L);
        verifyNoMoreInteractions(snapshotRepo);
        verifyNoInteractions(tenantGuard, gainRepo, stockMasterRepo, fundClassOverrideRepo, stockStyleRepo);
    }

    @Test
    void getAssetHistory_otherOwnerFailsBeforeHistoryOrClassificationQueries() {
        snapshot.setOwnerUserId(88L);
        when(snapshotRepo.findById(1L)).thenReturn(Optional.of(snapshot));
        doThrow(new com.steven.assets.security.TenantAccessException()).when(tenantGuard).assertOwned(88L);

        assertThatThrownBy(() -> service.getAssetHistory(1L))
                .isInstanceOf(com.steven.assets.security.TenantAccessException.class);

        verify(snapshotRepo).findById(1L);
        verify(tenantGuard).assertOwned(88L);
        verifyNoMoreInteractions(snapshotRepo);
        verifyNoInteractions(gainRepo, stockMasterRepo, fundClassOverrideRepo, stockStyleRepo);
    }

    private static AssetSnapshot historySnapshot(Long id, LocalDate date, String total) {
        return AssetSnapshot.builder().id(id).ownerUserId(9L).snapshotDate(date)
                .totalAssets(new BigDecimal(total)).build();
    }

    // ---- rollLatestSnapshotToTodayForOwner (Requirement 35 / Task 174) ----

    @Test
    void roll_最新快照為過去日期_釘成當日並save回true() {
        LocalDate today = LocalDate.of(2026, 7, 12);
        snapshot.setSnapshotDate(LocalDate.of(2026, 7, 10));
        when(snapshotMutationLock.lockLatestForOwner(1L))
                .thenReturn(Optional.of(snapshot));
        when(snapshotRepo.save(any())).thenReturn(snapshot);

        boolean rolled = service.rollLatestSnapshotToTodayForOwner(1L, today);

        assertThat(rolled).isTrue();
        assertThat(snapshot.getSnapshotDate()).isEqualTo(today);
        verify(snapshotRepo).save(snapshot);
    }

    @Test
    void roll_最新快照已是當日_skip不save() {
        LocalDate today = LocalDate.of(2026, 7, 12);
        snapshot.setSnapshotDate(today);
        when(snapshotMutationLock.lockLatestForOwner(1L))
                .thenReturn(Optional.of(snapshot));

        boolean rolled = service.rollLatestSnapshotToTodayForOwner(1L, today);

        assertThat(rolled).isFalse();
        assertThat(snapshot.getSnapshotDate()).isEqualTo(today);
        verify(snapshotRepo, never()).save(any());
    }

    @Test
    void roll_最新快照為未來日期_skip不往回搬() {
        LocalDate today = LocalDate.of(2026, 7, 12);
        LocalDate future = today.plusDays(1);
        snapshot.setSnapshotDate(future);
        when(snapshotMutationLock.lockLatestForOwner(1L))
                .thenReturn(Optional.of(snapshot));

        boolean rolled = service.rollLatestSnapshotToTodayForOwner(1L, today);

        assertThat(rolled).isFalse();
        assertThat(snapshot.getSnapshotDate()).isEqualTo(future);
        verify(snapshotRepo, never()).save(any());
    }

    @Test
    void roll_owner無快照_回false() {
        LocalDate today = LocalDate.of(2026, 7, 12);
        when(snapshotMutationLock.lockLatestForOwner(99L))
                .thenReturn(Optional.empty());

        boolean rolled = service.rollLatestSnapshotToTodayForOwner(99L, today);

        assertThat(rolled).isFalse();
        verify(snapshotRepo, never()).save(any());
    }

    // ---- 換日同步估值基準 (Requirement 35 / Task 727) ----

    private static final LocalDate ROLL_DAY = LocalDate.of(2026, 12, 31);

    @Test
    void roll_美元存款與在途款依新匯率換算且台幣不動() {
        prepareRoll("32");
        BankDeposit usd = rollDeposit("USD", "3200", "100");
        BankDeposit payable = rollDeposit("TRANSIT_USD", "-640", "20");
        BankDeposit signedPayable = rollDeposit("TRANSIT_USD", "-320", "-10");
        BankDeposit noOriginal = rollDeposit("USD", "1600", null);
        BankDeposit zero = rollDeposit("USD", "0", "5");
        BankDeposit twd = rollDeposit("TWD", "1000", null);
        BankDeposit transitTwd = rollDeposit("TRANSIT_TWD", "-50", null);

        assertThat(roll("33.08", Map.of(), Map.of())).isTrue();

        assertThat(snapshot.getUsdExchangeRate()).isEqualTo(new BigDecimal("33.0800"));
        assertThat(usd.getAmount()).isEqualTo(new BigDecimal("3308"));
        assertThat(payable.getAmount()).isEqualTo(new BigDecimal("-662"));
        assertThat(signedPayable.getAmount()).isEqualTo(new BigDecimal("-331"));
        assertThat(noOriginal.getAmount()).isEqualTo(new BigDecimal("1654"));
        assertThat(zero.getAmount()).isEqualByComparingTo("0");
        assertThat(twd.getAmount()).isEqualByComparingTo("1000");
        assertThat(transitTwd.getAmount()).isEqualByComparingTo("-50");
        assertThat(usd.getOriginalAmount()).isEqualByComparingTo("100");
        assertThat(payable.getOriginalAmount()).isEqualByComparingTo("20");
        assertThat(snapshot.getTotalDeposit()).isEqualByComparingTo("4919");
    }

    @Test
    void roll_到期美元在途款以新匯率結清() {
        prepareRoll("32");
        Bank bank = Bank.builder().id(7L).code("fubon").build();
        BankDeposit target = rollDeposit("USD", "3200", "100");
        target.setBank(bank);
        target.setDepositType("美元活存");
        BankDeposit due = rollDeposit("TRANSIT_USD", "-640", "20");
        due.setBank(bank);
        due.setDepositType("在途");
        due.setProcessingDate(ROLL_DAY);

        roll("33", Map.of(), Map.of());

        assertThat(snapshot.getDeposits()).hasSize(1);
        assertThat(target.getOriginalAmount()).isEqualByComparingTo("80");
        assertThat(target.getAmount()).isEqualByComparingTo("2640");
        assertThat(snapshot.getTotalDeposit()).isEqualByComparingTo("2640");
    }

    @Test
    void roll_依價格重算台股美股英股市值且不動成本與股數() {
        prepareRoll("32");
        rollDeposit("TWD", "100", null);
        StockHolding tw = rollStock("台股", "0050", "10", "1000", "0.035078", "35");
        StockHolding us = rollStock("美股", "VOO", "2", "3200", "0.01", "32");
        us.setCurrency("USD");
        us.setTransactionDate(LocalDate.of(2025, 1, 2));
        us.setTransactionExchangeRate(new BigDecimal("30"));
        us.setOriginalCurrencyValue(new BigDecimal("100"));
        us.setDisplayOrder(3);
        StockHolding uk = rollStock("英股", "VWRA", "1", "3200", null, null);

        roll("33", Map.of(key(tw), new BigDecimal("200"), key(us), new BigDecimal("60"),
                        key(uk), new BigDecimal("110")),
                Map.of(key(tw), new BigDecimal("0.042391"), key(us), new BigDecimal("0.02")));

        assertStock(tw, "2000", "0.042391", "85");
        assertStock(us, "3960", "0.02", "79");
        assertStock(uk, "3630", null, null);
        assertThat(List.of(tw, us, uk)).allSatisfy(st ->
                assertThat(st.getInvestmentCost()).isEqualByComparingTo("50"));
        assertThat(us.getShares()).isEqualByComparingTo("2");
        assertThat(us.getTransactionDate()).isEqualTo(LocalDate.of(2025, 1, 2));
        assertThat(us.getTransactionExchangeRate()).isEqualByComparingTo("30");
        assertThat(us.getOriginalCurrencyValue()).isEqualByComparingTo("100");
        assertThat(us.getDisplayOrder()).isEqualTo(3);
        assertThat(snapshot.getTotalStockValue()).isEqualByComparingTo("9590");
        assertThat(snapshot.getTotalStockCost()).isEqualByComparingTo("1600");
        assertThat(snapshot.getEstimatedAnnualDividend()).isEqualByComparingTo("164");
        assertThat(snapshot.getTotalAssets()).isEqualByComparingTo("9690");
        verify(stockScopeOwnershipPort, times(1)).capture(new SnapshotUpdateTarget(1L, 9L, ROLL_DAY));
    }

    @Test
    void roll_有新價格但缺配息率時維持年配息並反推配息率() {
        prepareRoll("32");
        StockHolding tw = rollStock("台股", "0050", "1", "100", "0.05", "5");
        StockHolding nullRate = rollStock("美股", "A", "1", "3200", null, "320");
        StockHolding zeroRate = rollStock("美股", "B", "1", "3200", "0", "320");
        StockHolding noDividend = rollStock("美股", "C", "1", "3200", "0.01", "0");

        roll("33", Map.of(key(tw), new BigDecimal("200"), key(nullRate), new BigDecimal("100"),
                key(zeroRate), new BigDecimal("100"), key(noDividend), new BigDecimal("100")), Map.of());

        assertStock(tw, "200", "0.025", "5");
        assertStock(nullRate, "3300", "0.1", "330");
        assertStock(zeroRate, "3300", "0.1", "330");
        assertStock(noDividend, "3300", "0.01", "0");
    }

    @Test
    void roll_富邦來源管理列只改配息率() {
        prepareRoll("32");
        when(stockScopeOwnershipPort.capture(any())).thenReturn(SnapshotStockScopeOwnership.sourceOwnsFubonTw());
        StockHolding managed = rollStock("台股", "0050", "10", "1000", "0.03", "30");
        managed.setBroker(BrokerEntity.builder().code("fubon").build());
        StockHolding managedNoRate = rollStock("台股", "0056", "10", "1000", "0.03", "30");
        managedNoRate.setBroker(managed.getBroker());

        roll("33", Map.of(key(managed), new BigDecimal("200"), key(managedNoRate), new BigDecimal("200")),
                Map.of(key(managed), new BigDecimal("0.04")));

        assertStock(managed, "1000", "0.04", "40");
        assertStock(managedNoRate, "1000", "0.03", "30");
    }

    @Test
    void roll_缺價列只隨匯率調整市值且不改配息率() {
        prepareRoll("32");
        StockHolding tw = rollStock("台股", "0050", "10", "1000", "0.03", "30");
        StockHolding us = rollStock("美股", "VOO", "1", "3201", "0.01", "32");
        StockHolding usNoRate = rollStock("美股", "BND", "1", "3200", null, "7");

        roll("33", Map.of(), Map.of(key(tw), new BigDecimal("0.04"), key(us), new BigDecimal("0.02")));

        assertStock(tw, "1000", "0.03", "30");
        assertStock(us, "3301.03", "0.01", "33");
        assertStock(usNoRate, "3300", null, "7");
    }

    @Test
    void roll_缺新匯率時沿用原匯率計算美股市值() {
        prepareRoll("32");
        BankDeposit usd = rollDeposit("USD", "3200", "100");
        StockHolding priced = rollStock("美股", "VOO", "1", "3200", "0.01", "32");
        StockHolding unpriced = rollStock("美股", "BND", "1", "3200", "0.01", "32");

        roll(null, Map.of(key(priced), new BigDecimal("200")), Map.of());

        assertThat(snapshot.getUsdExchangeRate()).isEqualByComparingTo("32");
        assertThat(usd.getAmount()).isEqualByComparingTo("3200");
        assertStock(priced, "6400", "0.005", "32");
        assertStock(unpriced, "3200", "0.01", "32");
    }

    @Test
    void roll_原匯率為null時不換匯且美股視同缺價() {
        prepareRoll(null);
        BankDeposit usd = rollDeposit("USD", "3200", "100");
        StockHolding us = rollStock("美股", "VOO", "1", "3200", "0.01", "32");
        StockHolding tw = rollStock("台股", "0050", "10", "1000", "0.03", "30");

        roll("33", Map.of(key(us), new BigDecimal("200"), key(tw), new BigDecimal("200")),
                Map.of(key(us), new BigDecimal("0.02"), key(tw), new BigDecimal("0.04")));

        assertThat(snapshot.getUsdExchangeRate()).isNull();
        assertThat(usd.getAmount()).isEqualByComparingTo("3200");
        assertStock(us, "3200", "0.01", "32");
        assertStock(tw, "2000", "0.04", "80");
    }

    @Test
    void roll_空資料只推進日期() {
        prepareRoll("32");
        BankDeposit usd = rollDeposit("USD", "3200", "100");
        StockHolding us = rollStock("美股", "VOO", "1", "3200", "0.01", "32");

        assertThat(service.rollLatestSnapshotToTodayForOwner(9L, ROLL_DAY)).isTrue();

        assertThat(snapshot.getSnapshotDate()).isEqualTo(ROLL_DAY);
        assertThat(snapshot.getUsdExchangeRate()).isEqualByComparingTo("32");
        assertThat(usd.getAmount()).isEqualByComparingTo("3200");
        assertStock(us, "3200", "0.01", "32");
    }

    @Test
    void roll_同日與未來日期不套用市場資料() {
        for (LocalDate date : List.of(ROLL_DAY, ROLL_DAY.plusDays(1))) {
            snapshot.getStocks().clear();
            snapshot.setSnapshotDate(date);
            snapshot.setUsdExchangeRate(new BigDecimal("32"));
            when(snapshotMutationLock.lockLatestForOwner(9L)).thenReturn(Optional.of(snapshot));
            StockHolding us = rollStock("美股", "VOO", "1", "3200", "0.01", "32");

            assertThat(roll("33", Map.of(key(us), new BigDecimal("200")),
                    Map.of(key(us), new BigDecimal("0.02")))).isFalse();

            assertThat(snapshot.getSnapshotDate()).isEqualTo(date);
            assertThat(snapshot.getUsdExchangeRate()).isEqualByComparingTo("32");
            assertStock(us, "3200", "0.01", "32");
        }
        verify(snapshotRepo, never()).save(any());
        verifyNoInteractions(stockScopeOwnershipPort);
    }

    @Test
    void findHoldingsDueForRoll_只在日期早於當日時回傳去重持股() {
        snapshot.setSnapshotDate(ROLL_DAY.minusDays(1));
        when(snapshotRepo.findFirstByOwnerUserIdOrderBySnapshotDateDesc(9L)).thenReturn(Optional.of(snapshot));
        assertThat(service.findHoldingsDueForRoll(9L, ROLL_DAY)).contains(Set.of());

        rollStock("台股", "0050", "1", "1", null, null);
        rollStock("台股", "0050", "2", "2", null, null);
        assertThat(service.findHoldingsDueForRoll(9L, ROLL_DAY))
                .contains(Set.of(new SnapshotRollMarketData.Key("台股", "0050")));

        snapshot.setSnapshotDate(ROLL_DAY);
        assertThat(service.findHoldingsDueForRoll(9L, ROLL_DAY)).isEmpty();
        snapshot.setSnapshotDate(ROLL_DAY.plusDays(1));
        assertThat(service.findHoldingsDueForRoll(9L, ROLL_DAY)).isEmpty();
        when(snapshotRepo.findFirstByOwnerUserIdOrderBySnapshotDateDesc(9L)).thenReturn(Optional.empty());
        assertThat(service.findHoldingsDueForRoll(9L, ROLL_DAY)).isEmpty();
    }

    private void prepareRoll(String usdRate) {
        snapshot.setSnapshotDate(ROLL_DAY.minusDays(1));
        snapshot.setUsdExchangeRate(usdRate == null ? null : new BigDecimal(usdRate));
        when(snapshotMutationLock.lockLatestForOwner(9L)).thenReturn(Optional.of(snapshot));
        lenient().when(stockScopeOwnershipPort.capture(any())).thenReturn(SnapshotStockScopeOwnership.payloadOwned());
    }

    private boolean roll(String usdRate, Map<SnapshotRollMarketData.Key, BigDecimal> prices,
                         Map<SnapshotRollMarketData.Key, BigDecimal> dividendRates) {
        return service.rollLatestSnapshotToTodayForOwner(9L, ROLL_DAY, new SnapshotRollMarketData(
                usdRate == null ? null : new BigDecimal(usdRate), prices, dividendRates));
    }

    private BankDeposit rollDeposit(String currency, String amount, String original) {
        BankDeposit deposit = BankDeposit.builder().snapshot(snapshot).depositType("活存").currency(currency)
                .amount(new BigDecimal(amount)).originalAmount(original == null ? null : new BigDecimal(original)).build();
        snapshot.getDeposits().add(deposit);
        return deposit;
    }

    private StockHolding rollStock(String market, String code, String shares, String value,
                                   String dividendRate, String estimatedDividend) {
        StockHolding stock = StockHolding.builder().snapshot(snapshot).market(market).stockCode(code)
                .shares(new BigDecimal(shares)).investmentCost(new BigDecimal("50")).currentValue(new BigDecimal(value))
                .dividendRate(dividendRate == null ? null : new BigDecimal(dividendRate))
                .estimatedDividend(estimatedDividend == null ? null : new BigDecimal(estimatedDividend)).build();
        snapshot.getStocks().add(stock);
        return stock;
    }

    private static SnapshotRollMarketData.Key key(StockHolding stock) {
        return new SnapshotRollMarketData.Key(stock.getMarket(), stock.getStockCode());
    }

    private static void assertStock(StockHolding stock, String value, String dividendRate, String estimatedDividend) {
        assertThat(stock.getCurrentValue()).isEqualByComparingTo(value);
        if (dividendRate == null) assertThat(stock.getDividendRate()).isNull();
        else assertThat(stock.getDividendRate()).isEqualByComparingTo(dividendRate);
        if (estimatedDividend == null) assertThat(stock.getEstimatedDividend()).isNull();
        else assertThat(stock.getEstimatedDividend()).isEqualByComparingTo(estimatedDividend);
    }

    @Test void fullStaticDetailUsesAStableOrderAcrossDifferentCollectionLoadingOrders() {
        BankDeposit d1=BankDeposit.builder().id(1L).amount(BigDecimal.ZERO).build(),d2=BankDeposit.builder().id(2L).amount(BigDecimal.ZERO).build();
        FundHolding f1=FundHolding.builder().id(3L).currentValue(BigDecimal.ZERO).build(),f2=FundHolding.builder().id(4L).currentValue(BigDecimal.ZERO).build();
        StockHolding a=StockHolding.builder().id(5L).stockCode("0050").market("台股").displayOrder(1).build(),b=StockHolding.builder().id(6L).stockCode("00881").market("台股").displayOrder(1).build(),c=StockHolding.builder().id(7L).stockCode("00919").market("台股").displayOrder(null).build();
        snapshot.getDeposits().addAll(List.of(d2,d1));snapshot.getFunds().addAll(List.of(f2,f1));snapshot.getStocks().addAll(List.of(c,b,a));
        var first=service.getSnapshotDetail(snapshot);
        java.util.Collections.reverse(snapshot.getDeposits());java.util.Collections.reverse(snapshot.getFunds());java.util.Collections.reverse(snapshot.getStocks());
        var again=service.getSnapshotDetail(snapshot);
        assertThat(again).isEqualTo(first);assertThat(first.deposits()).extracting(AssetSnapshotDto.DepositResponse::id).containsExactly(1L,2L);assertThat(first.funds()).extracting(AssetSnapshotDto.FundResponse::id).containsExactly(3L,4L);assertThat(first.stocks()).extracting(AssetSnapshotDto.StockResponse::id).containsExactly(5L,6L,7L);
    }
}
