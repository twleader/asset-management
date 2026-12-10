package com.steven.assets.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class FubonLentHoldingDto {
    private FubonLentHoldingDto() {}

    public record Confirmation(
            String stockCode, BigDecimal lentShares, BigDecimal expectedCashShares, BigDecimal expectedRevision) {}

    public record Holdings(
            Long brokerId, Long snapshotId, LocalDate snapshotDate, boolean editable,
            List<CashPosition> cashPositions, List<Position> positions, AssetClassBasis assetClassBasis,
            List<AssetSnapshotDto.HoldingClassifiedResponse> classifiedHoldingsBasis) {}

    public record CashPosition(String stockCode, String stockName, Long currentCashShares) {}

    public record Position(
            String stockCode, String stockName, long referenceCashShares, Long currentCashShares,
            long lentShares, long effectiveLentShares, long revision, Instant confirmedAt, BigDecimal estimatedValue,
            String assetClass, String bondTerm, String stockStyle, boolean requiresReconfirmation) {}

    public record AssetClassBasis(
            BigDecimal cashValue, BigDecimal bondValue, BigDecimal stockValue,
            BigDecimal bondShortValue, BigDecimal bondMidValue, BigDecimal bondLongValue,
            BigDecimal growthValue, BigDecimal incomeValue, BigDecimal totalDeposit, BigDecimal totalTwdDeposit,
            BigDecimal totalUsdDeposit, BigDecimal totalFundValue, BigDecimal totalTwStockValue,
            BigDecimal totalUsStockValue, BigDecimal totalUkStockValue, BigDecimal totalStockValue,
            BigDecimal totalAssets) {
        public static AssetClassBasis from(AssetSnapshotDto.AssetHistoryResponse row) {
            return new AssetClassBasis(row.cashValue(), row.bondValue(), row.stockValue(),
                    row.bondShortValue(), row.bondMidValue(), row.bondLongValue(), row.growthValue(), row.incomeValue(),
                    row.totalDeposit(), row.totalTwdDeposit(), row.totalUsdDeposit(), row.totalFundValue(),
                    row.totalTwStockValue(), row.totalUsStockValue(), row.totalUkStockValue(),
                    row.totalStockValue(), row.totalAssets());
        }
    }
}
