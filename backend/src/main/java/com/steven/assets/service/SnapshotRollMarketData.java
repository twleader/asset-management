package com.steven.assets.service;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 每日換日套用到最新快照的市場資料（Task 727），於快照交易與列鎖之外取得。
 *
 * @param usdRate       USD 中價；null 代表缺漏
 * @param prices        各持股原幣價格；缺漏者不在 map 內
 * @param dividendRates 各持股配息率；缺漏者不在 map 內
 */
public record SnapshotRollMarketData(
        BigDecimal usdRate, Map<Key, BigDecimal> prices, Map<Key, BigDecimal> dividendRates) {

    public SnapshotRollMarketData {
        prices = Map.copyOf(prices);
        dividendRates = Map.copyOf(dividendRates);
    }

    public static SnapshotRollMarketData empty() {
        return new SnapshotRollMarketData(null, Map.of(), Map.of());
    }

    public record Key(String market, String stockCode) {}
}
