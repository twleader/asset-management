package com.steven.assets.service;

import com.steven.assets.dto.AssetSnapshotDto.SnapshotDetailResponse;
import com.steven.assets.dto.AssetSnapshotDto.StockResponse;
import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.repository.FubonLentHoldingRepository;
import com.steven.assets.service.StockPriceService.LiveAssetsResponse;
import com.steven.assets.service.StockPriceService.LiveStockItem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 最新資產與 SRPP 發布、讀取時的共同持有基準。所有讀取沿用呼叫者選定的快照與交易。
 * 靜態核對只需原始快照和已確認的出借資料，不取行情、不改券商現股或成本。
 */
@Service
@RequiredArgsConstructor
public class LatestAssetsSnapshotService {
    private static final String SYMBOL = "00865B";
    private static final String MARKET = "台股";
    private static final String BROKER = "fubon";
    private static final long MAX_SHARES = 9_999_999_999L;
    private static final Set<String> PRICED = Set.of(
            "TARGET_SESSION_PRICE", "PREVIOUS_SESSION_PRICE", "UNVERIFIED_SESSION_PRICE");

    private final AssetService assets;
    private final FubonLentHoldingRepository loans;
    private final BrokerRepository brokers;

    // 先經原服務驗證登入者確實持有這筆快照，再讀取附表。
    public SnapshotDetailResponse getSnapshotDetail(Long snapshotId) {
        return project(snapshotId, assets.getSnapshotDetail(snapshotId));
    }

    // 背景擷取及靜態複核均由 owner-scoped 查詢先選定快照。
    public SnapshotDetailResponse getSnapshotDetail(AssetSnapshot snapshot) {
        return project(snapshot.getId(), assets.getSnapshotDetail(snapshot));
    }

    private SnapshotDetailResponse project(Long snapshotId, SnapshotDetailResponse detail) {
        if (snapshotId == null || detail == null || !snapshotId.equals(detail.id())) throw mismatch();
        var broker = brokers.findByCode(BROKER).orElse(null);
        if (broker == null) {
            // 富邦券商身分不明時，只有完全沒有此標的登錄才可視為無出借。
            if (loans.findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(snapshotId).stream()
                    .anyMatch(loan -> SYMBOL.equals(loan.getStockCode()))) throw mismatch();
            return detail;
        }
        if (broker.getId() == null || !BROKER.equals(broker.getCode())) throw mismatch();
        var loan = loans.findBySnapshotIdAndBrokerIdAndStockCode(snapshotId, broker.getId(), SYMBOL).orElse(null);
        if (loan == null || loan.getLentShares() == 0) return detail;
        if (!snapshotId.equals(loan.getSnapshotId()) || !broker.getId().equals(loan.getBrokerId())
                || !SYMBOL.equals(loan.getStockCode()) || loan.getRevision() <= 0
                || loan.getConfirmedAt() == null || loan.getConfirmedAt().isAfter(Instant.now())
                || detail.stocks() == null) {
            throw mismatch();
        }
        var matches = detail.stocks().stream().filter(row -> SYMBOL.equals(row.stockCode())
                && MARKET.equals(row.market()) && broker.getId().equals(row.brokerId())).toList();
        var state = FubonLentHoldingConfirmation.resolve(loan, cashShares(matches));
        if (state.requiresReconfirmation()) throw mismatch();
        long cash = state.referenceCashShares();
        long lent = state.countedLentShares();
        if (lent == 0) return detail; // 出借仍全數含於現股，不可再加一次。
        if (matches.size() != 1) throw mismatch();
        var row = matches.getFirst();
        if (cash <= 0 || cash > MAX_SHARES || lent < 0 || lent > MAX_SHARES
                || detail.totalStockValue() == null || detail.totalAssets() == null
                || !"富邦證券".equals(row.brokerDisplayName()) || !row.brokerDisplayName().equals(broker.getDisplayName())
                || row.id() == null || detail.stocks().stream().filter(s -> row.id().equals(s.id())).count() != 1
                || row.cashShares() != null || row.lentShares() != null
                || row.currentValue() == null || row.currentValue().signum() <= 0) throw mismatch();

        BigDecimal shares = row.shares().add(BigDecimal.valueOf(lent));
        BigDecimal value = row.currentValue().multiply(shares).divide(row.shares(), 2, RoundingMode.HALF_UP);
        BigDecimal delta = value.subtract(row.currentValue());
        var combined = new StockResponse(row.id(), row.stockCode(), row.stockName(), row.market(), row.brokerId(),
                row.brokerDisplayName(), shares, row.investmentCost(), row.investmentCostTwd(), value,
                row.profit(), row.profitRate(), row.estimatedDividend(), row.dividendRate(), row.currency(),
                row.originalCurrencyValue(), row.transactionType(), row.transactionDate(), row.transactionExchangeRate(),
                row.displayOrder(), cash, lent);
        return new SnapshotDetailResponse(detail.id(), detail.snapshotDate(), detail.usdExchangeRate(),
                detail.totalDeposit(), detail.totalFundValue(), detail.totalFundCost(), detail.totalStockValue().add(delta),
                detail.totalStockCost(), detail.totalAssets().add(delta), detail.estimatedAnnualDividend(),
                detail.realizedGain(), detail.notes(), detail.deposits(), detail.funds(),
                detail.stocks().stream().map(s -> s == row ? combined : s).toList());
    }

    /** 即時估值只沿用同一筆行情，整列重算後取差額，避免分兩次取整造成誤差。 */
    static LiveAssetsResponse projectLive(SnapshotDetailResponse detail, LiveAssetsResponse live) {
        var held = detail.stocks().stream().filter(row -> row.lentShares() != null).findFirst().orElse(null);
        if (held == null) return live;
        if (!detail.id().equals(live.snapshotId()) || detail.snapshotDate() == null
                || !detail.snapshotDate().toString().equals(live.snapshotDate())
                || live.stocks() == null || live.liveStockValue() == null || live.liveTotalAssets() == null) {
            throw mismatch();
        }
        var matches = live.stocks().stream().filter(row -> held.id().equals(row.holdingId())).toList();
        if (matches.size() != 1) throw mismatch();
        var row = matches.getFirst();
        if (!SYMBOL.equals(row.stockCode()) || !MARKET.equals(row.market()) || row.shares() == null
                || row.shares().compareTo(BigDecimal.valueOf(held.cashShares())) != 0
                || row.liveValue() == null || row.liveValue().signum() <= 0) throw mismatch();
        BigDecimal value;
        if (row.currentPrice() == null && "SNAPSHOT_VALUE".equals(row.valuationSource())) {
            if (row.liveValue().multiply(held.shares()).divide(row.shares(), 2, RoundingMode.HALF_UP)
                    .compareTo(held.currentValue()) != 0) throw mismatch();
            value = held.currentValue();
        } else if (row.currentPrice() != null && row.currentPrice().signum() > 0
                && row.valuationSource() != null && PRICED.contains(row.valuationSource())
                && row.currentPrice().multiply(row.shares()).setScale(0, RoundingMode.HALF_UP)
                        .compareTo(row.liveValue()) == 0) {
            value = row.currentPrice().multiply(held.shares()).setScale(0, RoundingMode.HALF_UP);
        } else {
            throw mismatch();
        }
        BigDecimal delta = value.subtract(row.liveValue());
        var combined = new LiveStockItem(row.stockCode(), row.stockName(), row.market(), held.shares(),
                row.currentPrice(), value, row.closed(), row.tradingDate(), row.previousClose(), row.priceChange(),
                row.changePercent(), row.quoteStatus(), row.holdingId(), row.source(), row.targetTradingDate(),
                row.valuationSource(), row.updatedAt());
        return new LiveAssetsResponse(live.snapshotId(), live.snapshotDate(), live.exchangeRate(), live.totalDeposit(),
                live.totalFundValue(), live.liveStockValue().add(delta), live.liveTotalAssets().add(delta),
                live.stocks().stream().map(s -> s == row ? combined : s).toList(), live.twMarketOpen(),
                live.usMarketOpen(), live.ukMarketOpen(), live.priceUpdatedAt());
    }

    /** 該券商現股合計，任一列不是合法整股時回 null，表示無法核對。 */
    private static Long cashShares(List<StockResponse> rows) {
        BigDecimal total = BigDecimal.ZERO;
        for (var row : rows) {
            BigDecimal shares = row.shares();
            if (shares == null || shares.signum() < 0 || shares.stripTrailingZeros().scale() > 0) return null;
            total = total.add(shares);
        }
        return total.compareTo(BigDecimal.valueOf(MAX_SHARES)) > 0 ? null : total.longValueExact();
    }

    private static IllegalStateException mismatch() {
        return new IllegalStateException("請重新核對富邦證券 00865B 現股、出借餘額與估值");
    }
}
