package com.steven.assets.integration.fubon;

import com.steven.assets.model.AppUser;
import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.model.BrokerEntity;
import com.steven.assets.model.StockHolding;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.repository.FubonLentHoldingRepository;
import com.steven.assets.service.AssetSnapshotMutationLock;
import com.steven.assets.service.FubonLentHoldingConfirmation;
import com.steven.assets.service.SnapshotAggregateCalculator;
import com.steven.assets.service.UserAdminService;
import com.steven.assets.service.HoldingCostSnapshot;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Atomic replacement of the Fubon Taiwan stock scope; adapter I/O is completed before entry. */
@Service
public class FubonInventoryWriter {
    private static final String MARKET_TW = "台股";
    private static final String BROKER_CODE = "fubon";

    private final AssetSnapshotMutationLock mutationLock;
    private final AssetSnapshotRepository snapshotRepository;
    private final BrokerRepository brokerRepository;
    private final SnapshotAggregateCalculator aggregateCalculator;
    private final UserAdminService userAdminService;
    private final FubonSyncFreshness freshness;
    private final FubonLentHoldingRepository lentHoldings;
    private final Clock clock;
    @Autowired
    public FubonInventoryWriter(AssetSnapshotMutationLock mutationLock, AssetSnapshotRepository snapshotRepository,
            BrokerRepository brokerRepository, SnapshotAggregateCalculator aggregateCalculator,
            UserAdminService userAdminService, FubonSyncFreshness freshness, FubonLentHoldingRepository lentHoldings) {
        this(mutationLock, snapshotRepository, brokerRepository, aggregateCalculator,
                userAdminService, freshness, lentHoldings, Clock.system(FubonInventorySyncService.TW_ZONE));
    }

    FubonInventoryWriter(AssetSnapshotMutationLock mutationLock, AssetSnapshotRepository snapshotRepository,
            BrokerRepository brokerRepository, SnapshotAggregateCalculator aggregateCalculator,
            UserAdminService userAdminService, FubonSyncFreshness freshness, FubonLentHoldingRepository lentHoldings,
            Clock clock) {
        this.mutationLock = mutationLock;
        this.snapshotRepository = snapshotRepository;
        this.brokerRepository = brokerRepository;
        this.aggregateCalculator = aggregateCalculator;
        this.userAdminService = userAdminService;
        this.freshness = freshness;
        this.lentHoldings = lentHoldings;
        this.clock = clock;
    }

    @Transactional
    public CommitResult replace(
            Long ownerUserId,
            Long expectedSnapshotId,
            LocalDate queryDate,
            List<PreparedPosition> positions,
            boolean emptyConfirmed,
            List<String> heldCodes) {
        // First DB operation in this transaction: owner-latest PESSIMISTIC_WRITE row lock.
        AssetSnapshot snapshot = mutationLock.lockLatestForFubonConfiguredOwner(ownerUserId)
                .orElseThrow(() -> new CommitRejected("NO_TODAY_SNAPSHOT"));
        freshness.refreshLockedSnapshot(snapshot);
        AppUser owner = userAdminService.configuredAdmin().orElse(null);
        if (owner != null) freshness.refreshOwner(owner);
        if (owner == null || ownerUserId == null || !ownerUserId.equals(owner.getId())
                || !owner.isActive() || !owner.isAdmin() || !ownerUserId.equals(snapshot.getOwnerUserId())) {
            throw new CommitRejected("NO_OWNER");
        }
        requireCurrentDate(queryDate);
        if (!snapshot.getId().equals(expectedSnapshotId) || !queryDate.equals(snapshot.getSnapshotDate())) {
            throw new CommitRejected("LATEST_SNAPSHOT_CHANGED");
        }
        if (emptyConfirmed != positions.isEmpty() || (emptyConfirmed && !heldCodes.isEmpty())) {
            throw new CommitRejected("EMPTY_SEMANTICS_MISMATCH");
        }
        BrokerEntity broker = brokerRepository.findByCode(BROKER_CODE)
                .orElseThrow(() -> new CommitRejected("BROKER_MISSING"));
        freshness.refreshBroker(broker);
        if (!BROKER_CODE.equals(broker.getCode()) || !Boolean.TRUE.equals(broker.getActive())) {
            throw new CommitRejected("BROKER_MISSING");
        }

        List<PreparedPosition> sorted = positions.stream()
                .peek(this::validatePrepared)
                .sorted(Comparator.comparing(PreparedPosition::stockCode))
                .toList();
        Map<String, Long> incomingShares = new HashMap<>();
        for (PreparedPosition position : sorted) {
            if (incomingShares.putIfAbsent(position.stockCode(), position.shares()) != null) {
                throw new CommitRejected("INVALID_PREPARED_POSITION");
            }
        }
        Set<String> held = Set.copyOf(heldCodes);
        if (!Collections.disjoint(held, incomingShares.keySet())) {
            throw new CommitRejected("HELD_POSITION_OVERLAP");
        }
        Map<String, List<StockHolding>> oldScope = new HashMap<>();
        for (StockHolding stock : snapshot.getStocks()) {
            if (isFubonTw(stock)) {
                oldScope.computeIfAbsent(stock.getStockCode(), ignored -> new ArrayList<>()).add(stock);
            }
        }
        int nextDisplayOrder = snapshot.getStocks().stream()
                .filter(stock -> MARKET_TW.equals(stock.getMarket()))
                .map(StockHolding::getDisplayOrder)
                .filter(order -> order != null)
                .max(Integer::compareTo)
                .orElse(-1) + 1;
        // Preserve the identity of a uniquely identified row, even when its source price/cost changes.
        // Removed symbols and ambiguous old duplicates still use the original full-replacement semantics.
        // Held symbols were not reconciled by the broker, so their rows stay exactly as they are.
        snapshot.getStocks().removeIf(stock -> isFubonTw(stock)
                && !held.contains(stock.getStockCode())
                && (!incomingShares.containsKey(stock.getStockCode()) || oldScope.get(stock.getStockCode()).size() != 1));
        for (PreparedPosition position : sorted) {
            BigDecimal shares = BigDecimal.valueOf(position.shares());
            // The verified broker inventory mean is the cost authority, independent of fill-history access.
            BigDecimal investmentCost = checkedMoney(position.costPrice().multiply(shares));
            BigDecimal currentValue = checkedMoney(position.actualPrice().multiply(shares));
            List<StockHolding> old = oldScope.getOrDefault(position.stockCode(), List.of());

            BigDecimal dividendRate = null;
            BigDecimal estimatedDividend = null;
            Integer displayOrder = null;
            LocalDate transactionDate = inventoryTransactionDate(old, shares, queryDate);
            if (old.size() == 1) {
                StockHolding previous = old.getFirst();
                displayOrder = previous.getDisplayOrder();
                if (isPositiveRate(previous.getDividendRate())) {
                    dividendRate = previous.getDividendRate();
                    estimatedDividend = currentValue.multiply(dividendRate)
                            .setScale(0, RoundingMode.HALF_UP);
                } else if (numericEquals(previous.getShares(), shares)
                        && numericEquals(previous.getCurrentValue(), currentValue)) {
                    estimatedDividend = previous.getEstimatedDividend();
                }
            }
            if (displayOrder == null) {
                Integer matchingOrder = snapshot.getStocks().stream()
                        .filter(stock -> MARKET_TW.equals(stock.getMarket()))
                        .filter(stock -> position.stockCode().equals(stock.getStockCode()))
                        .map(StockHolding::getDisplayOrder)
                        .filter(order -> order != null)
                        .findFirst()
                        .orElse(null);
                displayOrder = matchingOrder != null ? matchingOrder : nextDisplayOrder++;
            }

            StockHolding replacement = old.size() == 1 ? old.getFirst() : new StockHolding();
            replacement.setSnapshot(snapshot);
            replacement.setStockCode(position.stockCode());
            replacement.setMarket(MARKET_TW);
            replacement.setBroker(broker);
            replacement.setShares(shares);
            replacement.setInvestmentCost(investmentCost);
            replacement.setCurrentValue(currentValue);
            replacement.setEstimatedDividend(estimatedDividend);
            replacement.setDividendRate(dividendRate);
            replacement.setCurrency("TWD");
            replacement.setOriginalCurrencyValue(null);
            replacement.setTransactionType(null);
            replacement.setTransactionDate(transactionDate);
            replacement.setTransactionExchangeRate(null);
            replacement.setDisplayOrder(displayOrder);
            if (old.size() != 1) snapshot.getStocks().add(replacement);
        }

        lentHoldings.findBySnapshotIdAndBrokerIdOrderByStockCode(snapshot.getId(), broker.getId()).stream()
                .filter(holding -> !held.contains(holding.getStockCode()))
                .forEach(holding -> FubonLentHoldingConfirmation.observeCashShares(holding,
                        incomingShares.getOrDefault(holding.getStockCode(), 0L)));
        aggregateCalculator.recalculate(snapshot);
        snapshotRepository.saveAndFlush(snapshot);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) { requireCurrentDate(queryDate); }
            });
        }
        return new CommitResult(snapshot.getId(), sorted.size(), emptyConfirmed, HoldingCostSnapshot.capture(snapshot));
    }

    // Inventory identifies the trading day we observed a quantity change, not an individual fill.
    private static LocalDate inventoryTransactionDate(List<StockHolding> old, BigDecimal shares, LocalDate queryDate) {
        if (old.isEmpty()) return queryDate;
        BigDecimal previousShares = old.stream().map(StockHolding::getShares).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (previousShares.compareTo(shares) != 0) return queryDate;

        LocalDate previousDate = old.getFirst().getTransactionDate();
        return old.stream().allMatch(row -> Objects.equals(previousDate, row.getTransactionDate())) ? previousDate : null;
    }

    private void requireCurrentDate(LocalDate queryDate) {
        if (!LocalDate.now(clock.withZone(FubonInventorySyncService.TW_ZONE)).equals(queryDate)) {
            throw new CommitRejected("DATE_ROLLOVER");
        }
    }

    static BigDecimal checkedMoney(BigDecimal unrounded) {
        BigDecimal value = unrounded.setScale(2, RoundingMode.HALF_UP);
        if (value.precision() > 20) throw new CommitRejected("MONEY_PRECISION_EXCEEDED");
        return value;
    }

    private void validatePrepared(PreparedPosition position) {
        if (position == null || position.stockCode() == null || position.stockCode().isBlank()
                || position.stockName() == null || position.stockName().isBlank()
                || position.stockName().length() > 100
                || position.stockName().equalsIgnoreCase(position.stockCode())
                || position.shares() < 1 || position.shares() > ExactSharesDeserializer.MAX_SHARES
                || !validWireDecimal(position.costPrice())
                || !validWireDecimal(position.actualPrice())) {
            throw new CommitRejected("INVALID_PREPARED_POSITION");
        }
    }

    private boolean validWireDecimal(BigDecimal value) {
        return value != null && value.signum() > 0 && value.precision() <= 20
                && value.scale() >= 0 && value.scale() <= 10;
    }

    private boolean isFubonTw(StockHolding stock) {
        return MARKET_TW.equals(stock.getMarket())
                && stock.getBroker() != null
                && BROKER_CODE.equals(stock.getBroker().getCode());
    }

    private boolean isPositiveRate(BigDecimal value) {
        return value != null && value.signum() > 0 && value.precision() <= 10
                && value.scale() >= 0 && value.scale() <= 6;
    }

    private boolean numericEquals(BigDecimal left, BigDecimal right) {
        return left != null && right != null && left.compareTo(right) == 0;
    }

    public record PreparedPosition(
            String stockCode,
            long shares,
            BigDecimal costPrice,
            BigDecimal actualPrice,
            String stockName) {}

    public record CommitResult(Long snapshotId, int replaceCount, boolean emptyCleared, HoldingCostSnapshot costs) {
        public CommitResult(Long snapshotId, int replaceCount, boolean emptyCleared) {
            this(snapshotId, replaceCount, emptyCleared, null);
        }
    }

    public static class CommitRejected extends RuntimeException {
        private final String reason;

        CommitRejected(String reason) {
            super(reason);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }
}
