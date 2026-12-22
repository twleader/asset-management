package com.steven.assets.bff.dashboard.dto;

import java.math.BigDecimal;

/** 出借登錄視窗的唯讀試算，不含任何可存檔資料。 */
public record LentSharesPreview(long combinedShares) {
    // 保留小數與 null，不可先轉成整數再驗證。
    public record Request(BigDecimal currentCashShares, BigDecimal lentShares, BigDecimal undeductedShares) {}
}
