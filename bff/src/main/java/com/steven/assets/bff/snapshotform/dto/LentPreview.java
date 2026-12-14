package com.steven.assets.bff.snapshotform.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 唯讀出借預覽。請求只含現股草稿，出借數量、市值由同一快照的登錄提供。 */
public record LentPreview(List<Map<String, Object>> positions, List<Map<String, Object>> standalone,
                          BigDecimal totalValue, BigDecimal twValue, int stockCount, List<String> warnings) {

    public record Request(String snapshotVersion, LocalDate snapshotDate, BigDecimal twCashValue,
                          BigDecimal twStockCount, List<Group> groups) {}

    public record Group(String stockCode, BigDecimal cashValue, List<BrokerRow> brokerRows) {}

    // 保留小數與 null，輸入未完成時不可強轉為整數後誤判與原始持股相同。
    public record BrokerRow(BigDecimal brokerId, BigDecimal shares) {}
}
