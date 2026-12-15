# [t667] 富邦台股庫存股數異動時填寫交易日期

**對應 Requirements:** Requirement 90（富邦台股庫存同步）、Requirement 179（來源列手動儲存股數、成本與交易日期）
**前置任務:** t479、t544
**Liquibase changeset:** 無

## 背景

管理資產的台股券商明細已讀取 `transactionDate`。現有同步對唯一舊列一律沿用舊日期，新列留空，使新增持股、加碼、減碼後的交易日期缺漏或停在舊日。

## 要做什麼

**需求補充與驗收條件**　身為持有人，我希望富邦證券台股現股庫存同步後，只有新增或股數異動的持股列自動記下異動交易日，其他持股的日期保持原值。這項修訂取代 Requirement 90 的日期固定空白、Requirement 179 與 t544 同步一律保留舊交易日期的部分。手動儲存及清除日期的功能照舊。

**設計補充**　排程與手動正式同步共用 `FubonInventoryWriter.replace`。異動日採首次發現股數差異並成功寫入的批次 `queryDate`（LocalDate）。既有流程已驗證台北當日為台股交易日，兩份庫存帳務來源日期、行情交易日及最新快照日期均相符。庫存回應沒有逐筆成交日，跨日延遲同步僅能記錄發現異動的交易日。禁止另取系統日、交割日或推算歷史成交。使用既有可空的 `stock_holding.transaction_date`（date），管理表單重讀同一欄位。

- [x] 667.1 在既有交易取得 configured admin 最新快照悲觀鎖並刷新後，用取代前該快照同券商代碼 `fubon`、市場「台股」、同股票代號的現股股數合計和新股數做 BigDecimal 數值比較，忽略小數尾零。新增正持股或股數增加、減少且仍持有時，將日期設為該批交易日。即使新舊成本相同也套用。全數移除仍照舊刪列，不另建交易或零股數列。
- [x] 667.2 同股數的唯一舊列保留原日期（含手動日期或 null）。僅報價、市值、成本均價、總成本或配息變動、重複同步皆不得改日期。同代號多筆舊列合併且合計未變，日期一致才沿用，不一致維持原本的歧義處理，留空。不可混用不同券商、市場或出借登錄。維持單列識別、成本與市值、配息、排序、出借核對、快取及聚合規則。保留原有交易類型與匯率欄位清空行為。
- [x] 667.3 乾跑、休市、日曆未知、錯日、驗證未通過或資料庫交易失敗時不得寫入日期。日期與持股一同提交或回滾。資料庫提交後快取發布失敗（`CACHE_UPDATE_FAILED`）時，已提交的日期與股數維持不變。維持現有驗證、排程、唯讀券商權限、手動 PUT、API、UI、資料庫結構與交易帳本。不補寫過往快照，不新增券商呼叫，不觸發交易。
- [x] 667.4 擴充 writer 單元測試涵蓋新增、增減、跨券商及市場、舊列合併、股數精度與未異動保留。用獨立 Testcontainers PostgreSQL 測試提交後清除 persistence context 再讀日期、重跑、人工日期與回滾。回歸手動與排程同步既有閘門。

## 驗證

使用合成庫存測試，不改正式持股。部署前確認 Compose 專案與 main 部署設定一致，只重建 business-services，待健康後確認 BFF 及唯讀 GET 恢復。驗證執行中 JAR 包含新日期判斷，透過已登入的管理表單唯讀核對原有日期欄位或以執行映像內的實作搭配隔離範例驗證。不得人工製造正式庫存變化。

```bash
bash scripts/spec-check.sh
mvn -q -f backend/pom.xml -Dtest=FubonInventoryWriterTest,FubonSnapshotLockPostgresTest,FubonInventorySyncServiceTest,FubonInventorySyncSchedulerTest,FubonInventorySyncControllerTest,FubonConfiguredOwnerSnapshotPostgresTest,FubonSnapshotStockScopeOwnershipAdapterTest,FubonLentHoldingServiceTest,RedisHoldingCostCacheAdapterTest,AssetServiceTest,FubonInternalBoundaryTest,FubonNumericContractTest,FubonSyncOwnerPolicyTest test
docker compose -p asset-management build business-services
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker inspect asset-business-services --format '{{.State.Health.Status}}'
docker exec asset-bff wget -qO- http://127.0.0.1:8080/actuator/health
curl -fsS 'http://127.0.0.1:9090/api/public/market-index?market=TWSE&range=1m' | python3 -c 'import json,sys; json.load(sys.stdin)'
```

## 完成報告

- `FubonInventoryWriter` 在覆寫股數前比較同一代號的富邦台股現股合計，讓新增、加碼及減碼列記錄該批交易日。同股數保留原日期，僅均價或行情修正時也適用。既有空白日期沒有歷史回填。
- `FubonInventoryWriterTest` 的日期測試在舊版重現 5 項失敗。修正後連同 `FubonSnapshotLockPostgresTest`、`FubonConfiguredOwnerSnapshotPostgresTest` 等 13 類後端測試共 147 項通過。獨立 PostgreSQL 驗證儲存後重讀、手動日期、清空日期、跨日與金額溢位回滾，以及提交後快取失敗與再次同步。
- 另通過 90 項 BFF 和 37 項表單測試。以 Vue 原表單搭配模擬回應，確認同代號三個券商各自的交易日期與空白值在載入及儲存請求中保持獨立。
- 09:35 原排程成功後，僅重建並替換 business-services。已核對執行中映像、main 部署設定、健康狀態、BFF 及 9090 唯讀快照的交易日期欄位。從執行中 JAR 取出 writer 類別重跑上述三類合成測試，47 項全數通過。未觸發正式同步或製造持股異動。
