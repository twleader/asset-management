package com.steven.assets.service;

import com.steven.assets.dto.AssetSnapshotDto;
import com.steven.assets.dto.FubonLentHoldingDto.AssetClassBasis;
import com.steven.assets.dto.FubonLentHoldingDto.CashPosition;
import com.steven.assets.dto.FubonLentHoldingDto.Confirmation;
import com.steven.assets.dto.FubonLentHoldingDto.Holdings;
import com.steven.assets.dto.FubonLentHoldingDto.Position;
import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.model.BrokerEntity;
import com.steven.assets.model.FubonLentHolding;
import com.steven.assets.model.Stock;
import com.steven.assets.model.StockHolding;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.model.StockStyle;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.repository.FubonLentHoldingRepository;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.repository.StockRepository;
import com.steven.assets.repository.StockStyleRepository;
import com.steven.assets.security.TenantGuard;
import com.steven.assets.security.UnauthenticatedException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class FubonLentHoldingService {
    private static final String MARKET = "台股";
    private static final String BROKER = "fubon";
    private static final long MAX_SHARES = 9_999_999_999L;
    private static final Pattern STOCK_CODE = Pattern.compile("[A-Z0-9]{1,20}");

    private final TenantGuard tenantGuard;
    private final AssetSnapshotRepository snapshots;
    private final AssetSnapshotMutationLock mutationLock;
    private final BrokerRepository brokers;
    private final StockRepository stocks;
    private final StockStyleRepository stockStyles;
    private final StockPriceHistoryRepository prices;
    private final FubonLentHoldingRepository loans;
    private final SettingsClassificationResolver classifier;
    private final AssetService assets;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Holdings read(Long snapshotId) {
        Long ownerId = requireOwner();
        AssetSnapshot snapshot = ownedSnapshot(snapshotId);
        boolean latest = isLatest(snapshotId, ownerId);
        return project(snapshot, brokerId(), latest);
    }

    @Transactional
    public Holdings confirm(Long snapshotId, Confirmation request) {
        Long ownerId = requireOwner();
        String code = stockCode(request.stockCode());
        long lentShares = exactNonNegative(request.lentShares(), MAX_SHARES);
        long expectedCashShares = exactNonNegative(request.expectedCashShares(), MAX_SHARES);
        long expectedRevision = exactNonNegative(request.expectedRevision(), Long.MAX_VALUE);

        AssetSnapshot latest = mutationLock.lockLatestForOwner(ownerId).orElse(null);
        if (latest == null || !snapshotId.equals(latest.getId())) {
            ownedSnapshot(snapshotId);
            throw new Conflict("只可登錄最新資產快照的出借餘額");
        }
        tenantGuard.assertOwned(latest.getOwnerUserId());
        if (!isLatest(snapshotId, ownerId)) {
            throw new Conflict("資產快照已更新，請重新載入後核對");
        }
        Long brokerId = brokerId();
        if (brokerId == null) {
            throw new Conflict("找不到富邦證券庫存基準");
        }
        if (!stocks.existsByCodeAndMarket(code, MARKET)) {
            throw new IllegalArgumentException("找不到指定的台股代號");
        }
        Long currentCashShares = inventory(latest, brokerId).getOrDefault(code, 0L);
        if (currentCashShares == null || expectedCashShares != currentCashShares) {
            throw new Conflict("富邦現股股數已變動或無法核對，請重新確認出借餘額");
        }

        FubonLentHolding holding = loans.findBySnapshotIdOrderByStockCode(snapshotId).stream()
                .filter(row -> code.equals(row.getStockCode()))
                .findFirst().orElseGet(() -> new FubonLentHolding(snapshotId, code));
        boolean alreadyConfirmed = holding.getRevision() > 0 && !holding.isRequiresReconfirmation()
                && holding.getLentShares() == lentShares && holding.getReferenceCashShares() == currentCashShares;
        if (alreadyConfirmed && (holding.getRevision() == expectedRevision
                || holding.getRevision() - 1 == expectedRevision)) {
            return project(latest, brokerId, true);
        }
        if (holding.getRevision() != expectedRevision) {
            throw new Conflict("出借餘額已更新，請重新載入後核對");
        }
        FubonLentHoldingConfirmation.confirm(holding, lentShares, currentCashShares, Instant.now());
        loans.save(holding);
        return project(latest, brokerId, true);
    }

    private Holdings project(AssetSnapshot snapshot, Long brokerId, boolean latest) {
        Map<String, Long> cash = inventory(snapshot, brokerId);
        var recorded = loans.findBySnapshotIdOrderByStockCode(snapshot.getId());
        Set<String> codes = new HashSet<>(cash.keySet());
        recorded.forEach(row -> codes.add(row.getStockCode()));

        Map<String, Stock> master = new HashMap<>();
        if (!codes.isEmpty()) {
            stocks.findAllByCodeIn(codes).stream()
                    .filter(stock -> MARKET.equals(stock.getMarket()))
                    .forEach(stock -> master.put(stock.getCode(), stock));
        }
        List<CashPosition> cashPositions = cash.entrySet().stream()
                .map(row -> new CashPosition(row.getKey(), name(master.get(row.getKey()), row.getKey()), row.getValue()))
                .toList();
        List<Position> positions = List.of();
        if (!recorded.isEmpty()) {
            var context = classificationContext(snapshot, brokerId);
            positions = recorded.stream()
                    .map(row -> projectPosition(row, cash, brokerId, master.get(row.getStockCode()),
                            context, snapshot.getSnapshotDate()))
                    .toList();
        }

        AssetClassBasis basis = null;
        List<AssetSnapshotDto.HoldingClassifiedResponse> classifiedBasis = null;
        if (positions.stream().anyMatch(position -> position.estimatedValue() != null)) {
            basis = assets.getAssetHistory(snapshot.getId()).stream()
                    .filter(row -> snapshot.getId().equals(row.id())
                            && snapshot.getSnapshotDate().equals(row.snapshotDate()))
                    .findFirst().map(AssetClassBasis::from).orElse(null);
            if (basis != null) {
                classifiedBasis = assets.getHoldingsClassified(snapshot.getId());
            }
        }
        return new Holdings(brokerId, snapshot.getId(), snapshot.getSnapshotDate(),
                latest && brokerId != null, cashPositions, positions, basis, classifiedBasis);
    }

    private Position projectPosition(FubonLentHolding holding, Map<String, Long> cash, Long brokerId, Stock stock,
                                     SettingsClassificationResolver.Context context, LocalDate snapshotDate) {
        String code = holding.getStockCode();
        String name = name(stock, code);
        Long currentCashShares = brokerId == null ? null : cash.getOrDefault(code, 0L);
        boolean requiresReconfirmation = holding.isRequiresReconfirmation() || currentCashShares == null
                || holding.getReferenceCashShares() != currentCashShares;
        long effectiveLentShares = requiresReconfirmation ? 0 : holding.getLentShares();
        var classification = classifier.resolve(stock, code, MARKET, name, context);
        BigDecimal value = effectiveLentShares == 0 ? null : prices.findClosestPrice(code, MARKET, snapshotDate)
                .map(StockPriceHistory::getClosePrice)
                .filter(price -> price.signum() > 0)
                .map(price -> price.multiply(BigDecimal.valueOf(effectiveLentShares)).setScale(2, RoundingMode.HALF_UP))
                .orElse(null);
        return new Position(code, name, holding.getReferenceCashShares(), currentCashShares, holding.getLentShares(),
                effectiveLentShares, holding.getRevision(), holding.getConfirmedAt(), value,
                classification.effectiveAssetClass(), classification.effectiveBondTerm(),
                classification.effectiveStockStyle(), requiresReconfirmation);
    }

    private SettingsClassificationResolver.Context classificationContext(AssetSnapshot snapshot, Long brokerId) {
        Map<String, BigDecimal> yields = new HashMap<>();
        for (StockHolding holding : snapshot.getStocks()) {
            if (brokerId != null && isBrokerHolding(holding, brokerId) && holding.getDividendRate() != null) {
                yields.putIfAbsent(MARKET + "|" + holding.getStockCode(), holding.getDividendRate());
            }
        }
        BigDecimal threshold = stockStyles.findByCode(AssetClassifier.INCOME)
                .map(StockStyle::getDividendThreshold).orElse(null);
        return new SettingsClassificationResolver.Context(yields, threshold);
    }

    private Map<String, Long> inventory(AssetSnapshot snapshot, Long brokerId) {
        if (brokerId == null) return Map.of();
        Map<String, BigDecimal> totals = new TreeMap<>();
        Set<String> malformed = new HashSet<>();
        for (StockHolding holding : snapshot.getStocks()) {
            if (!isBrokerHolding(holding, brokerId)) continue;
            String code = holding.getStockCode();
            BigDecimal shares = holding.getShares();
            if (shares == null || shares.signum() < 0 || shares.stripTrailingZeros().scale() > 0) {
                malformed.add(code);
                continue;
            }
            totals.merge(code, shares, BigDecimal::add);
        }
        Map<String, Long> result = new TreeMap<>();
        totals.forEach((code, shares) ->
                result.put(code, shares.compareTo(BigDecimal.valueOf(MAX_SHARES)) <= 0 ? shares.longValueExact() : null));
        malformed.forEach(code -> result.put(code, null));
        return result;
    }

    private static boolean isBrokerHolding(StockHolding holding, Long brokerId) {
        return MARKET.equals(holding.getMarket())
                && holding.getBroker() != null && Objects.equals(brokerId, holding.getBroker().getId());
    }

    private boolean isLatest(Long snapshotId, Long ownerId) {
        return snapshots.findFirstByOwnerUserIdOrderBySnapshotDateDesc(ownerId)
                .map(AssetSnapshot::getId).filter(snapshotId::equals).isPresent();
    }

    private Long brokerId() {
        return brokers.findByCode(BROKER).map(BrokerEntity::getId).orElse(null);
    }

    private AssetSnapshot ownedSnapshot(Long snapshotId) {
        AssetSnapshot snapshot = snapshots.findById(snapshotId)
                .orElseThrow(() -> new NoSuchElementException("找不到資產快照"));
        tenantGuard.assertOwned(snapshot.getOwnerUserId());
        return snapshot;
    }

    private Long requireOwner() {
        Long ownerId = tenantGuard.requireCurrentUserId();
        if (ownerId == null) throw new UnauthenticatedException();
        return ownerId;
    }

    private static String stockCode(String value) {
        if (value == null || !STOCK_CODE.matcher(value).matches()) {
            throw new IllegalArgumentException("請輸入有效的台股代號");
        }
        return value;
    }

    private static long exactNonNegative(BigDecimal number, long upperBound) {
        if (number != null && number.signum() >= 0 && number.compareTo(BigDecimal.valueOf(upperBound)) <= 0
                && number.stripTrailingZeros().scale() <= 0) {
            return number.longValueExact();
        }
        throw new IllegalArgumentException("股數及確認版本必須是有效的非負整數");
    }

    private static String name(Stock stock, String code) {
        return stock == null ? code : stock.getName();
    }

    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }
}
