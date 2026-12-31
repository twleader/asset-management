# [t727] 每日換日同步最新快照的匯率、市值與配息率

**對應 Requirements:** Requirement 35（每日自動釘定最新快照日期為當日並重算資產）
**前置任務:** 無
**Liquibase changeset:** 無

## 背景

`SnapshotDateRollScheduler` 每日 00:05（Asia/Taipei）把每位 owner 最新一筆 `asset_snapshot` 的日期改成當日，但只以凍結值重算合計。2026-12-31 查證：owner 1 的 2026-12-31 快照匯率為 31.65（約 9 月水準），當日 USD 中價為 33.08。0050 配息率為 0.035078，目前值為 0.042391。使用者複製成 2027-01-01 快照後，美元存款、美股與預估配息因此和來源不同。

`usd_exchange_rate` 也是最新資產即時美股估值使用的匯率，所以過期匯率會影響平日的總資產。

不能只更新配息率。配息率等於年配息除以查詢當下股價，若乘上舊股價算出的 `current_value`，預估配息會錯。匯率、市值與配息率必須一起依近期行情更新。

## 要做什麼

- [x] 727.1 在 `backend/src/main/java/com/steven/assets/service/` 新增不可變 record `SnapshotRollMarketData(BigDecimal usdRate, Map<Key, BigDecimal> prices, Map<Key, BigDecimal> dividendRates)`，內含 `record Key(String market, String stockCode)` 與 `empty()`。建構時以 `Map.copyOf` 防禦複製。`usdRate` 可為 null，代表缺漏。
- [x] 727.2 新增 `SnapshotRollMarketDataResolver`（`@Service`），方法 `resolve(Set<Key> holdings, LocalDate today)`。不得標註 `@Transactional`（被呼叫的既有來源方法保留自身的唯讀交易，不得移除），不得拋出例外，各來源失敗各自降級為缺漏並記 log。匯率、價格、配息率都在 virtual thread 執行，從進入方法起共用同一個 120 秒截止時間，每次等待只用剩餘時間。到期即取消未完成者並返回已完成的值，不得等待未完成的工作結束（`ExecutorService.close()` 會等待，不可使用，須用 `shutdownNow()`）。價格查詢會間接觸發沒有 timeout 的交易日曆 HTTP 查詢，所以不可在呼叫端執行緒直接執行。時限以 package-private 建構子注入，供測試縮短。中斷時恢復 interrupt 旗標並回傳已取得的值。
  - 匯率：`ExchangeRateHistoryRepository.findClosestRate("USD", today)` 的 `getMidRate()`，須大於 0，且 `rateDate` 不早於 `today.minusDays(14)`。
  - 價格：`HistoricalDataService.getPricesOnDate(stocks, today)`，輸入為含 `code`、`market` 的 Map 清單。只採用 `price` 大於 0、`tradingDate` 不早於 `today.minusDays(14)` 且不晚於 today 的列。
  - 配息率：`MarketDataService.getDividendRate(stockCode, market)`，只採用大於 0 的值，setScale 6、HALF_UP。`source` 等於「預設值」或「TWSE(3Y平均)」時視為缺漏並記 log，因為前者是固定參考值，後者是歷年殖利率平均。`source` 以「FinMind」開頭時，其分母是 `stock_price_history` 該股最近一筆收盤價，來源不檢查日期。因此須以 `StockPriceHistoryRepository.findClosestPrice(stockCode, market, today)` 確認該筆 `tradingDate` 不早於 `today.minusDays(14)`，查無或過舊都視為缺漏並記 log。最多 4 個並行，逐檔完成即記入結果，逾時仍保留已完成的檔。
  - holdings 為空時仍查匯率，不查價格與配息率。
- [x] 727.3 `AssetService` 新增唯讀交易方法 `Optional<Set<SnapshotRollMarketData.Key>> findHoldingsDueForRoll(Long ownerId, LocalDate today)`：以 `findFirstByOwnerUserIdOrderBySnapshotDateDesc` 取最新一筆，日期早於 today 才回傳去重後的持股鍵值（可為空集合），否則回 `Optional.empty()`。
- [x] 727.4 `AssetService` 新增 `rollLatestSnapshotToTodayForOwner(Long, LocalDate, SnapshotRollMarketData)`，保留兩參數版本並委派 `empty()`。兩者皆為 `@Transactional`，第一個 DB 操作仍是 `lockLatestForOwner`。日期等於 today 時只處理到期在途款，不套用市場資料。日期早於 today 時依序執行：
  1. `setSnapshotDate(today)`。
  2. 原匯率大於 0 且 `usdRate` 有值時更新 `usd_exchange_rate`（scale 4、HALF_UP），並更新 `USD`、`TRANSIT_USD` 存款：`original_amount` 有值且 `amount` 不為 0 時，新 `amount` = |original_amount| × 新匯率，scale 0、HALF_UP，沿用原 `amount` 正負號；`original_amount` 為 null 時 `amount` × 新匯率 ÷ 原匯率，scale 0、HALF_UP；`amount` 為 null 或 0 時不動。TWD 與 TRANSIT_TWD 一律不動。
  3. 逐一更新股票。以 `stockScopeOwnershipPort.capture(new SnapshotUpdateTarget(id, ownerUserId, today))` 判定來源管理列，整筆只呼叫一次。
     - 來源管理列：`current_value` 不變，有新配息率就寫入。
     - 其他列有價格：台股新市值 = 股數 × 價格；美股、英股新市值 = 股數 × 價格 × 快照匯率，且快照匯率必須大於 0，否則視同缺價。結果 scale 0、HALF_UP。有新配息率就寫入，`estimated_dividend` = 新市值 × 新配息率，scale 0、HALF_UP。無新配息率、但原 `estimated_dividend` 大於 0 且新市值大於 0 時（不論原配息率是否有值），保持年配息的原幣金額：`estimated_dividend` = 原值 ×（美股、英股且第 2 步確實換匯時為新匯率 ÷ 原匯率，其他為 1），scale 2、HALF_UP；`dividend_rate` = 該值 ÷ 新市值，scale 6、HALF_UP。原 `estimated_dividend` 為 null 或 0 時，兩欄都不動。
     - 其他列缺價格：美股、英股在第 2 步確實換匯時，市值 × 新匯率 ÷ 原匯率，scale 2、HALF_UP；台股不動。配息率一律不更新。
     - 來源管理列寫入新配息率時，以及缺價列依匯率調整市值且原配息率大於 0 時，`estimated_dividend` = 市值 × 配息率，scale 0、HALF_UP。其餘未說明的情況保留原 `estimated_dividend`。
     - 不得修改股數、投資成本、`original_currency_value`、交易日期、交易日匯率與顯示順序。
  4. `TransitBankSettlement.settle`。
  5. `recalcTotals` 並儲存。log 記錄新舊匯率，以及更新市值與配息率的列數，不記錄金額。
- [x] 727.5 `SnapshotDateRollScheduler.rollAll` 逐 owner 先呼叫 `findHoldingsDueForRoll`。有值時先 `resolve` 再呼叫三參數版本；無值時呼叫兩參數版本，維持到期在途款結清。查詢與寫入都在既有的單一 owner 失敗隔離範圍內。cron、開機補跑與當日 guard 不變。更新 class 與方法 Javadoc 中「只用凍結 currentValue」的敘述。
- [x] 727.6 更新 `bff/src/main/java/com/steven/assets/bff/schedulelist/SchedulePublicBffController.java` 的「最新快照釘定當日」說明，補上推進日期時同步更新美元匯率、股票市值與配息率。cron 與筆數不變。
- [x] 727.7 測試：
  - 新增 `SnapshotRollMarketDataResolver` 的單元測試，涵蓋正常值、兩種不合格配息率來源、FinMind 分母收盤價過舊或查無（即使當日價格有效也不採用該配息率）、超過 14 天、非正值、單一來源拋例外、配息率逾時仍保留已完成值、價格查詢永不返回時在時限內返回且保留匯率與配息率、空持股。
  - 擴充 `AssetServiceTest`：美元存款與負值在途款換匯、缺原幣金額按比例換匯、美股與台股重算市值、有新價格但缺配息率時維持年配息金額並反推配息率（例：市值 100、配息率 5%、配息 5，新價格使市值為 200 時，配息仍為 5、配息率為 0.025）、原配息率為 null 或 0 的美股仍依匯率換算年配息（例：匯率 32 變 33 時，320 變 330）、富邦來源管理列只改配息率、缺價列不改配息率、缺匯率與原匯率為 null 時不換匯、空資料只推進日期、同日與未來日期不套用、成本與股數不變、合計正確。
  - 擴充 `SnapshotDateRollSchedulerTest`：需推進時先查詢再寫入，不需推進時不查詢，單一 owner 查詢失敗不影響其他 owner，resolver 回傳空資料時仍推進日期。
  - `TransitProcessingLifecyclePostgresTest` 既有案例維持通過。
- [x] 727.8 不回填歷史快照，不改 DB schema、公開 API、前端與基金估值，不新增任何券商寫入或交易路徑。

## 驗證

```bash
bash scripts/spec-check.sh
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='AssetServiceTest,SnapshotRoll*Test,SnapshotDateRollSchedulerTest,Transit*Test,FubonAccountingProjectionPostgresTest' -Dsurefire.failIfNoSpecifiedTests=false test
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f bff/pom.xml -Dtest='SchedulePublicBffControllerTest' test
```

部署時從 main worktree 以 `-p asset-management` 重建並重新建立 `business-services` 與 `bff`，確認容器 healthy、JAR 含新類別、排程列表 API 顯示新說明。正式換日結果於下一次 00:05 排程後唯讀核對：最新快照匯率等於當日或之前最近一筆 USD 中價。

## 完成報告

2026-12-31 完成實作與離線驗證。

- 新增 `SnapshotRollMarketData`、`SnapshotRollMarketDataResolver` 及其測試，修改 `AssetService`、`SnapshotDateRollScheduler`、排程列表說明與對應測試。
- 指定的 backend 測試 134 個全過，bff 排程列表測試 33 個全過。backend 全套 4,601 個無失敗、略過 10 個，略過者不在本次修改的測試類別內。
- Codex 規格審查三輪，第 3 輪的 FinMind 分母日期問題已修正，未送第 4 輪。架構審查第 1 輪 PASS，並核對了該修正。
- 規格未寫明的處理：快照沒有股票時不查來源歸屬，台股、美股、英股以外的市場視同缺價。
- 已知限制：配息率查詢逾時被中斷時，`MarketDataService` 會快取該次失敗 1 小時，期間畫面可能查不到該檔配息率。
- 合併前實機驗收（2026-12-31 23:18，Asia/Taipei）：由功能分支原始碼建置 `business-services` 與 `bff` 並重新建立容器，兩者 healthy、重啟 0 次，JAR 含新類別，啟動無 ERROR 或注入錯誤，開機補跑為 `rolled=0 skipped=3 failed=0`，9090 交易日曆 GET 回 200，環境變數與正式設定一致。
- 正式部署（2026-12-31 23:26，Asia/Taipei）：由 main `1d55364b` 重建 `business-services` 與 `bff`，兩者 healthy、重啟 0 次。
- 首次換日核對（2027-01-01 00:05，Asia/Taipei）：排程結果 `rolled=2 skipped=1 failed=0`。兩筆快照匯率更新為 33.0800，46 列市值與「股數 × 最近收盤價 × 匯率」逐列相符，存款、股票與總資產合計一致。股數、成本與基金市值未變動。00865B 查無配息率，僅更新市值。
