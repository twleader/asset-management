package com.steven.assets.bff.snapshotform.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 唯讀出借預覽。請求只含現股草稿，出借數量、市值由同一快照的登錄提供。
 * positions 每列另含 heldShares、heldCost、heldAvgCost、heldProfit、heldProfitRate、heldDividend，
 * 成本或市值不可知時為 null，該檔出借不計入下列台股成本、損益與配息合計。
 */
public record LentPreview(List<Map<String, Object>> positions, List<Map<String, Object>> standalone,
                          BigDecimal totalValue, BigDecimal twValue, BigDecimal twCost, BigDecimal twProfit,
                          BigDecimal twProfitRate, BigDecimal twDividend, int stockCount, List<String> warnings) {

    public record Request(String snapshotVersion, LocalDate snapshotDate, BigDecimal twCashValue,
                          BigDecimal twCashCost, BigDecimal twCashDividend,
                          BigDecimal twStockCount, List<Group> groups) {}

    public record Group(String stockCode, BigDecimal cashValue, BigDecimal dividend, List<BrokerRow> brokerRows) {}

    // 保留小數與 null，輸入未完成時不可強轉為整數後誤判與原始持股相同。
    public record BrokerRow(BigDecimal brokerId, BigDecimal shares, BigDecimal cost) {}
}
