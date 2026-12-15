package com.steven.assets.bff.snapshotform.dto;

import java.math.BigDecimal;
import java.util.Map;

/** 已存快照摘要。cashValues 僅含現股，lending 和各市場小計已含可認列的出借。 */
public record AssetSummary(String basis, BigDecimal totalAssets, BigDecimal totalDeposit, BigDecimal totalFundValue,
                           BigDecimal twStockValue, BigDecimal usStockValue, BigDecimal ukStockValue,
                           Map<String, BigDecimal> cashValues, LentPreview lending) {}
