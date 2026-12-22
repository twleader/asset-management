package com.steven.assets.service;

import com.steven.assets.dto.AssetSnapshotDto;
import com.steven.assets.dto.FubonLentHoldingDto.AssetClassBasis;
import com.steven.assets.dto.FubonLentHoldingDto.Broker;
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
import com.steven.assets.service.FubonLentHoldingConfirmation.State;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class FubonLentHoldingService {
    private static final String MARKET = "台股";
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
        return project(snapshot, latest);
    }

    @Transactional
    public Holdings confirm(Long snapshotId, Confirmation request) {
        Long ownerId = requireOwner();
        String code = stockCode(request.stockCode());
        long brokerId = brokerId(request.brokerId());
        long lentShares = exactNonNegative(request.lentShares(), MAX_SHARES);
        long undeductedShares = request.undeductedShares() == null
                ? 0 : exactNonNegative(request.undeductedShares(), MAX_SHARES);
        if (undeductedShares > lentShares) {
            throw new IllegalArgumentException("尚未從現股扣除的股數不可大於出借股數");
        }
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
        BrokerEntity broker = brokers.findById(brokerId)
                .filter(row -> Boolean.TRUE.equals(row.getActive()))
                .orElseThrow(() -> new IllegalArgumentException("找不到指定的券商或券商已停用"));
        if (!stocks.existsByCodeAndMarket(code, MARKET)) {
            throw new IllegalArgumentException("找不到指定的台股代號");
        }
        Long currentCashShares = inventory(latest).getOrDefault(new Key(brokerId, code), 0L);
        if (currentCashShares == null || expectedCashShares != currentCashShares) {
            throw new Conflict(broker.getDisplayName() + "現股股數已變動或無法核對，請重新確認出借餘額");
        }
        if (undeductedShares > currentCashShares) {
            throw new IllegalArgumentException(
                    "尚未從現股扣除的股數不可大於" + broker.getDisplayName() + "現股股數");
        }

        FubonLentHolding holding = loans.findBySnapshotIdAndBrokerIdAndStockCode(snapshotId, brokerId, code)
                .orElseGet(() -> new FubonLentHolding(snapshotId, brokerId, code));
        // 以有效狀態比較。券商已扣除待扣股數時，讀取後原樣儲存不可改寫登錄。
        State state = FubonLentHoldingConfirmation.resolve(holding, currentCashShares);
        boolean alreadyConfirmed = holding.getRevision() > 0 && !state.requiresReconfirmation()
                && holding.getLentShares() == lentShares && state.undeductedShares() == undeductedShares;
        if (alreadyConfirmed && (holding.getRevision() == expectedRevision
                || holding.getRevision() - 1 == expectedRevision)) {
            return project(latest, true);
        }
        if (holding.getRevision() != expectedRevision) {
            throw new Conflict("出借餘額已更新，請重新載入後核對");
        }
        FubonLentHoldingConfirmation.confirm(
                holding, lentShares, currentCashShares, undeductedShares, Instant.now());
        loans.save(holding);
        return project(latest, true);
    }

    private Holdings project(AssetSnapshot snapshot, boolean latest) {
        List<BrokerEntity> allBrokers = brokers.findAllByOrderByDisplayNameAsc();
        List<Broker> activeBrokers = allBrokers.stream().filter(row -> Boolean.TRUE.equals(row.getActive()))
                .map(row -> new Broker(row.getId(), row.getDisplayName())).toList();
        Map<Long, String> brokerNames = new HashMap<>();
        allBrokers.forEach(row -> brokerNames.put(row.getId(), row.getDisplayName()));

        Map<Key, Long> cash = inventory(snapshot);
        var recorded = loans.findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(snapshot.getId());
        Set<String> codes = new HashSet<>();
        cash.keySet().forEach(key -> codes.add(key.stockCode()));
        recorded.forEach(row -> codes.add(row.getStockCode()));

        Map<String, Stock> master = new HashMap<>();
        if (!codes.isEmpty()) {
            stocks.findAllByCodeIn(codes).stream()
                    .filter(stock -> MARKET.equals(stock.getMarket()))
                    .forEach(stock -> master.put(stock.getCode(), stock));
        }
        List<CashPosition> cashPositions = cash.entrySet().stream()
                .map(row -> new CashPosition(row.getKey().brokerId(), brokerNames.get(row.getKey().brokerId()),
                        row.getKey().stockCode(), name(master.get(row.getKey().stockCode()), row.getKey().stockCode()),
                        row.getValue()))
                .toList();
        BigDecimal threshold = recorded.isEmpty() ? null : stockStyles.findByCode(AssetClassifier.INCOME)
                .map(StockStyle::getDividendThreshold).orElse(null);
        Map<Long, SettingsClassificationResolver.Context> contexts = new HashMap<>();
        List<Position> positions = recorded.stream()
                .map(row -> projectPosition(row, brokerNames.get(row.getBrokerId()),
                        cash.getOrDefault(new Key(row.getBrokerId(), row.getStockCode()), 0L),
                        master.get(row.getStockCode()),
                        contexts.computeIfAbsent(row.getBrokerId(),
                                brokerId -> classificationContext(snapshot, brokerId, threshold)),
                        snapshot.getSnapshotDate()))
                .toList();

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
        return new Holdings(snapshot.getId(), snapshot.getSnapshotDate(),
                latest && !activeBrokers.isEmpty(), activeBrokers, cashPositions, positions, basis, classifiedBasis);
    }

    private Position projectPosition(FubonLentHolding holding, String brokerName, Long currentCashShares, Stock stock,
                                     SettingsClassificationResolver.Context context, LocalDate snapshotDate) {
        String code = holding.getStockCode();
        String name = name(stock, code);
        State state = FubonLentHoldingConfirmation.resolve(holding, currentCashShares);
        long counted = state.countedLentShares();
        var classification = classifier.resolve(stock, code, MARKET, name, context);
        BigDecimal value = counted == 0 ? null : prices.findClosestPrice(code, MARKET, snapshotDate)
                .map(StockPriceHistory::getClosePrice)
                .filter(price -> price.signum() > 0)
                .map(price -> price.multiply(BigDecimal.valueOf(counted)).setScale(2, RoundingMode.HALF_UP))
                .orElse(null);
        return new Position(holding.getBrokerId(), brokerName, code, name, state.referenceCashShares(),
                currentCashShares, holding.getLentShares(), state.undeductedShares(), counted,
                holding.getRevision(), holding.getConfirmedAt(), value,
                classification.effectiveAssetClass(), classification.effectiveBondTerm(),
                classification.effectiveStockStyle(), state.requiresReconfirmation());
    }

    private static SettingsClassificationResolver.Context classificationContext(
            AssetSnapshot snapshot, Long brokerId, BigDecimal threshold) {
        Map<String, BigDecimal> yields = new HashMap<>();
        for (StockHolding holding : snapshot.getStocks()) {
            if (isBrokerHolding(holding) && brokerId.equals(holding.getBroker().getId())
                    && holding.getDividendRate() != null) {
                yields.putIfAbsent(MARKET + "|" + holding.getStockCode(), holding.getDividendRate());
            }
        }
        return new SettingsClassificationResolver.Context(yields, threshold);
    }

    private record Key(Long brokerId, String stockCode) {}

    /** 各券商台股現股。股數格式不明或超出範圍時為 null，不可當成零股。 */
    private static Map<Key, Long> inventory(AssetSnapshot snapshot) {
        Map<Key, BigDecimal> totals = new HashMap<>();
        Set<Key> malformed = new HashSet<>();
        for (StockHolding holding : snapshot.getStocks()) {
            if (!isBrokerHolding(holding)) continue;
            Key key = new Key(holding.getBroker().getId(), holding.getStockCode());
            BigDecimal shares = holding.getShares();
            if (shares == null || shares.signum() < 0 || shares.stripTrailingZeros().scale() > 0) {
                malformed.add(key);
                continue;
            }
            totals.merge(key, shares, BigDecimal::add);
        }
        Map<Key, Long> result = new TreeMap<>(Comparator.comparing(Key::stockCode).thenComparing(Key::brokerId));
        totals.forEach((key, shares) ->
                result.put(key, shares.compareTo(BigDecimal.valueOf(MAX_SHARES)) <= 0 ? shares.longValueExact() : null));
        malformed.forEach(key -> result.put(key, null));
        return result;
    }

    private static boolean isBrokerHolding(StockHolding holding) {
        return MARKET.equals(holding.getMarket())
                && holding.getBroker() != null && holding.getBroker().getId() != null;
    }

    private boolean isLatest(Long snapshotId, Long ownerId) {
        return snapshots.findFirstByOwnerUserIdOrderBySnapshotDateDesc(ownerId)
                .map(AssetSnapshot::getId).filter(snapshotId::equals).isPresent();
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

    private static long brokerId(BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.stripTrailingZeros().scale() > 0
                || value.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("請選擇有效的券商");
        }
        return value.longValueExact();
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
