# [t729] 台股配息率還原股票分割，並更正兩筆快照的 0050 預估配息

**對應 Requirements:** Requirement 2（預估年配息）、Requirement 35（換日同步估值基準）
**前置任務:** 無
**Liquibase changeset:** 無

## 背景

`MarketDataFetchService.getFinMindFromDataset` 以近 3 個完整年度的每股現金配息平均，除以本庫最近收盤價。FinMind 的每股配息是配息當時的股數基準，收盤價則是現在的基準。分割前的配息沒有換算，配息率因此高估。

2027-01-01 查證 0050：本庫收盤價 2025-06-10 為 188.65，下一筆 2025-06-18 為 47.57，即 1 拆 4。FinMind 每股配息依除息日為 2023-01-30 2.6、2023-07-18 1.9、2024-01-17 3.0、2024-07-16 1.0、2025-01-17 2.7、2025-07-21 0.36、2026-01-22 1.0、2026-07-21 0.6。

- 現行算法以 2023 至 2025 年平均得 3.853333 元，除以 90.90 為 0.042391。
- 分割前的配息除以 4 後，三年合計為 1.125、1.0、1.035，平均 1.053333 元，配息率應為 0.011588。

owner 1 的快照 15（2026-12-31）與快照 37（2027-01-01）各有兩列 0050，市值 2,727,000 與 630,119，存檔配息率皆為 0.042391，預估配息合計 142,311，應為 38,902。使用者已同意更正這兩筆快照。

## 要做什麼

- [x] 729.1 `StockSourceQuery` 新增唯讀方法 `findDatedClosesSince(String stockCode, String market, LocalDate since)`，回傳 `List<StockMarketData.DatedClose>`，只取 `close_price > 0`，依 `trading_date` 升冪排列。
- [x] 729.2 新增同套件的純函式類 `DividendSplitAdjustment`（不依賴 Spring 與資料庫）：
  - 由升冪收盤價找出相鄰兩筆「前收 ÷ 後收」大於等於 2.0 或小於等於 0.5 的日期，視為股數基準改變，生效日為後一筆的交易日。門檻與 `DistributionAdjustedPriceService` 相同。
  - 換算因子：比值大於等於 2.0 時，取最接近的整數 n，若 `|比值 - n| / n` 不超過 0.10 就用 n。比值小於等於 0.5 時，對其倒數做同樣判斷並用 1/n。超過 0.10 時用觀察到的比值。
  - 某次配息的除息日早於生效日時，每股配息除以該因子。多次生效時累乘。除息日等於或晚於生效日者不換算。
  - 1:1 以上的大額股票股利也會造成同樣的價格跳空，股數同樣倍增，因此一併換算，不做排除。
- [x] 729.3 `getFinMindFromDataset` 在按年加總前，先逐筆套用 729.2。
  - 除息日：`TaiwanStockDividend` 取 `CashExDividendTradingDate`，空白或無法解析時退回 `date`。`TaiwanStockDividendResult` 取 `date`。兩者皆無法解析的列維持既有的略過規則。
  - 按年歸屬仍用 `date` 的年份，不改平均年數、排除當年度、分母與小數位數。
  - 收盤價自查詢起始日往前 14 天起取，只查一次資料庫，分母改用該序列最後一筆，與原 `findRecentClose` 的最近收盤價相同。序列為空時回空，不得以未換算的配息率充數。
  - 收盤價讀取失敗時，依既有 catch 記錄 log 並回空，沿用既有備援順序。
  - 當年度與查詢起始日以既有注入的 `clock` 換算為 `Asia/Taipei` 日期，讓測試不受系統年份影響。
- [x] 729.4 測試：
  - 為 729.2 的純函式新增單元測試：沒有跳空不換算、1 拆 4（188.65 → 47.57）、1 拆 7、1 拆 22、反向分割、比值 2.4 用觀察值、兩次分割累乘、除息日等於生效日不換算。
  - 為 729.3 新增 `MarketDataFetchService` 的單元測試，以假的傳輸與資料來源驗證：以背景所列 0050 配息與收盤價，時鐘固定 2026-12-31 得 0.011588，時鐘固定 2027-01-01 得 0.013330（2024 至 2026 年平均 1.211667 元）。沒有分割的代號結果與現行相同。`CashExDividendTradingDate` 在生效日前而 `date` 在生效日後時仍須換算。收盤價查詢失敗時不回 FinMind 結果。
  - 擴充既有 `StockSourceQueryDatedCloseTest` 驗證新查詢的條件與排序。
- [x] 729.5 不改 API 路徑、回應欄位、表結構、9090 契約與前端。`TWSE(3Y平均)` 與 `TWSE` 備援直接採用交易所公布的殖利率，美股與英股採用來源已還原的資料，皆不換算。技術指標的分割還原不變。
- [x] 729.6 部署後更正兩筆快照。以 owner 1 的身分在 business-services 容器內呼叫既有 `PATCH /api/snapshots/{id}/dividend-rates`，快照 15 與 37 各送 `{"0050": 0.011588}`。
  - 兩筆都用 2023 至 2025 年平均，與該快照其他列目前的年度口徑一致。快照 37 下次換日推進時，符合既有來源、新鮮度與估值條件的台股 FinMind 配息率，會依當時日期採用最近三個完整年度，其餘列沿用 Requirement 35 的缺漏降級規則。
  - 執行前後匯出兩筆快照主檔與全部持股列比對。只允許 0050 的 `dividend_rate`、`estimated_dividend` 與主檔 `estimated_annual_dividend` 及更新時間改變。若其他欄位改變，停止並回報。
  - 不重算其他快照，也不更正其他 owner 的資料。

## 驗證

```bash
bash scripts/spec-check.sh
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl external-materials-service -am -Dtest='DividendSplit*Test,MarketDataFetchService*Test,StockSourceQuery*Test' -Dsurefire.failIfNoSpecifiedTests=false test
```

重建並重新建立 `external-materials-service`，以唯讀 `GET /internal/dividend-rate?code=0050&market=台股` 確認 2027-01-01 起回 0.013330 左右（分母隨最近收盤價變動），另抽查 0056、2330 的結果與部署前相同。

`MarketDataService` 有一小時的記憶體快取，重建 `external-materials-service` 不會清除。external 恢復正常後須重新啟動 `business-services`，再經 BFF 容器唯讀呼叫 business 的既有配息率 API，確認 0050 也回新算法的結果。更正後兩筆快照的 `estimated_annual_dividend` 應為 468,895.98。

## 完成報告

2027-01-01 完成實作、部署與兩筆快照更正。

- 測試：`external-materials-service` 全套 1,168 個與 `common` 4 個全過。Codex 規格審查第 2 輪與架構審查第 1 輪皆為 PASS。
- `CashExDividendTradingDate` 與 `date` 都無法解析成日期的列不計入，因為無法判斷是否需要換算。
- 最近收盤價早於約四年前的代號改為回空並走備援，原本會採用舊價。
- 部署：由功能分支建置 `external-materials-service`，以 main 的設定重新建立容器，並重新啟動 `business-services`。兩者皆正常運作，external 啟動無 ERROR。
- 實機驗證：0050 配息率由 0.031757 變為 0.013330，business 配息率 API 回傳相同結果。0056、2330、00919 與部署前相同。
- 快照 15 與 37 各以既有端點更正，0050 預估配息合計由 142,311 變為 38,902，`estimated_annual_dividend` 由 572,304.98 變為 468,895.98。全部快照與持股逐欄比對，只有上述欄位改變，總資產不變。
