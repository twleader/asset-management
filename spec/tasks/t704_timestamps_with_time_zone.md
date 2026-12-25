# [t704] 時間點欄位改為含時區

**對應 Requirements:** 18、24、53、54（警示、寄信、時區基準、警示匯出）、225（架構符規）
**前置任務:** t703
**Liquibase changeset:** v1.182.0-timestamps-with-time-zone.sql

## 背景

資料庫有 62 個應用欄位是 `timestamp without time zone`，實際混用台北、UTC 與市場當地三種時鐘，只能靠文件判斷。使用者決定修正。此決定取代 Task 252「無時區欄位一律存台北牆鐘」的規則。

2026-12-25 以運行中資料庫核對：匯出排程的執行時間為台北，`fund_nav.fetched_at` 等為 UTC，美股觸發時間 09:35 對應同列建立時間 22:35，三組時鐘與寫入端程式一致。

## 要做什麼

- [x] 704.1 v1.182.0 把下列欄位改為 `timestamp with time zone`，以 `ALTER COLUMN ... TYPE timestamptz USING` 轉換，單一 changeset、單一交易。nullable 不變。有預設值者先 `DROP DEFAULT`，轉換後恢復原預設運算式（`now()` 或 `CURRENT_TIMESTAMP`）。欄位已是 `timestamptz` 時略過。不使用 UPDATE，因此不觸發不可變列的觸發器。
  - 台北時鐘，`USING col AT TIME ZONE 'Asia/Taipei'`：
    - `app_user`、`notification_recipient`、`trading_radar_notification_setting` 的 `created_at`、`updated_at`
    - `asset_transaction_export_schedule`、`commodity_export_schedule`、`exchange_rate_export_schedule`、`export_schedule_setting`、`index_export_schedule`、`realized_gain_export_schedule`、`trading_calendar_export_schedule` 的 `last_run_at`、`updated_at`、`gdrive_last_run_at`
    - `trading_radar_export_setting` 的 `last_run_at`、`updated_at`、`gdrive_last_run_at`、`blog_last_run_at`，`trading_radar_export_time.updated_at`
    - `stock_alert_export_setting` 的 `last_run_at`、`gdrive_last_run_at`、`created_at`、`updated_at`
    - `backup_record` 的 `modified_at`、`created_at`，`backup_setting.updated_at`
    - `blog_publish_credential` 的 `access_token_expires_at`、`connected_at`、`updated_at`
    - `broker_trade_report_import.created_at`、`broker_trade_report_receipt.created_at`
    - `market_analysis_setting.updated_at`、`stock_dividend_history.updated_at`
    - `stock_alert`、`stock_alert_group` 的 `created_at`、`updated_at`，`stock_alert_trigger.created_at`
  - UTC 時鐘，`USING col AT TIME ZONE 'UTC'`：`crawler_export_setting` 的 `updated_at`、`gdrive_last_run_at`，`crawler_schedule.updated_at`，`fubon_etf_holdings_snapshot` 的 `fetched_at`、`updated_at`，`fund_dividend_history.fetched_at`，`fund_nav.fetched_at`，`market_analysis_send_time.created_at`
  - 市場時鐘，依同列 `market` 選擇，美股 `America/New_York`、英股 `Europe/London`、其餘 `Asia/Taipei`：`stock_alert.last_triggered_at`、`stock_alert_group.last_triggered_at`、`stock_alert_trigger.triggered_at`
  - 實作前以寫入端程式逐欄複核上表。發現不符時停下回報，不自行改判。
- [x] 704.2 `com.steven.assets.model` 的 `LocalDateTime` 欄位全部改為 `Instant`，已是 `Instant` 者不變。寫入端改用 `Instant.now()`，取得當下以外的時刻時以明確時區換算。JPQL 參數與 repository 簽章同步。
- [x] 704.3 對外輸出逐字不變。DTO、匯出 JSON、Excel、Email 與日誌中原為台北牆鐘字串者，在邊界以 `Asia/Taipei` 轉回 `LocalDateTime` 並沿用原格式。警示觸發時間以該市場時區轉回。轉換方法集中於 `MarketZones`，不各自實作。前端與 BFF 不改。
- [x] 704.4 警示邏輯改以時刻比較，規則不變：24 小時冷卻、近 2 個交易日的新鮮度以該市場當地日界換算、補發窗為該市場當日 00:00 起至次日 00:00 前、匯出視窗仍用 `createdAt` 與台北日界、30 天清理仍用建立時間。非交易時段的觸發時間仍為最後交易日該市場收盤時刻。
- [x] 704.5 匯出排程的「今日是否已執行」與先後比較（`notOlder`）結果不變。備份檔的 `modifiedAt` 仍取 rclone 時間的同一時刻。Blog 權杖到期判斷不變。
- [x] 704.6 直接以 SQL 存取這些欄位的程式同步：`JdbcTradingRadarListBatchRepository`、`JdbcCanonicalDividendRepository`（目前以字串讀取 `updated_at`，須確認它不參與雜湊或比對，若參與則維持原字串值）、`JdbcDividendCurrentStateRepository`，以及 external-materials-service 的 `FundNavSourceQuery`、`CrawlerExportPathQuery`。後兩者改綁 `OffsetDateTime`（UTC）。SQL `NOW()` 寫入 `timestamptz` 不需改。
- [x] 704.7 測試涵蓋：以 Testcontainers 的 PostgreSQL 套用 v1.182.0，三種時鐘各至少一列，夏令與冬令的紐約時間都要有，含 null 值，核對轉換後的時刻、nullable 與預設值，並確認重跑為無作用。DTO 與匯出 JSON 的時間字串與修改前相同。架構測試斷言 `model` 套件沒有 `LocalDateTime` 欄位。
- [x] 704.8 更新 `spec/design.md` 的欄位表與「系統時區基準」段落，以及 `spec/steering/tech.md` 對應敘述，使現況描述一致。JVM 時區仍為 `Asia/Taipei`。
- [x] 704.9 重產 `db/schema.sql`。合併前在隔離的 PostgreSQL 容器以目前結構套用 v1.182.0 後產生，部署後以漂移檢查確認與運行中資料庫一致。
- [x] 704.10 合併前以正式資料庫的唯讀 `pg_dump` 還原到隔離容器試跑轉換，比對每張表列數，以及每個欄位轉換前後依所屬時鐘換算的時刻，差異須為 0。隔離容器不連接任何應用服務，完成後移除該容器。
- [x] 704.11 部署前先以既有備份功能的最近一份備份或唯讀 `pg_dump` 保留可還原的資料。順序為停止 external-materials-service、更新 business-services 並等待 healthy、啟動新版 external-materials-service。避開整點與各匯出排程執行分鐘。
- [x] 704.12 舊格式備份不得走線上還原。`pg_restore --clean` 會把欄位換回舊型別，而其他服務仍在寫入，UTC 時刻會被當成台北時間，之後再轉換就差 8 小時。
  - 線上還原在建立自救點與下載之前，比較備份檔的 `modifiedAt` 與 v1.182.0 在 `databasechangelog` 的執行時刻。備份較早或時刻無法確認時拒絕，回既有的 4xx 錯誤格式，訊息說明須改用離線還原，資料庫不變。較新的備份行為不變。
  - `spec/design.md` 備份還原段寫明離線步驟：停止 external-materials-service、bff、fubon-broker-service 與 business-services，以主機的 `pg_restore` 還原，啟動新版 business-services 完成轉換並核對欄位型別，最後啟動其他服務。
  - 測試涵蓋舊備份被拒且未呼叫 `pg_restore`、新備份照常還原，以及「舊結構資料 → 轉換 → 新寫入端寫入」後時刻正確。

## 驗證

```bash
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -f pom.xml -pl backend,external-materials-service -am test
grep -rna "LocalDateTime" backend/src/main/java/com/steven/assets/model   # 應無輸出
bash scripts/tests/schema-sql-drift-test.sh
docker exec asset-postgres sh -c 'psql -U $POSTGRES_USER -d $POSTGRES_DB -Atc "select count(*) from information_schema.columns where table_schema='"'"'public'"'"' and data_type='"'"'timestamp without time zone'"'"' and table_name not like '"'"'databasechange%'"'"'"'   # 應為 0
```

部署前後各取一次匯出設定、警示列表與備份列表的回應，時間字串須相同（期間有新執行者除外）。

## 完成報告

2026-12-25 完成 704.1–704.10 與 704.12，部署結果見文末。

- 以正式資料的唯讀副本在隔離 PostgreSQL 16.14 試跑：62 欄轉換前後的列數與時刻雜湊全部相同，其中 58 欄有資料。重跑沒有作用。
- `db/schema.sql` 只有 62 行型別改變。
- `StockDividendHistory` 會直接序列化進 SRPP 輸入，該欄以轉換器維持原本的台北時間字串。`JdbcCanonicalDividendRepository` 的 `updated_at` 進入計畫雜湊，SQL 轉回相同文字。
- 離線還原舊備份後，轉換時刻會變成當次啟動時間，先前所有備份都只能離線還原。

**部署（2026-12-25 22:01，美股耶誕休市）**：先以唯讀 `pg_dump` 備份，再依序停止 external-materials-service、更新 business-services、啟動新版 external-materials-service 與 bff。正式資料庫 62 欄轉換前後的列數與時刻雜湊全部相同，`schema-sql-drift-test.sh` 通過。28 個唯讀端點路徑以兩個身分比對部署前後回應，除觀察清單的即時價外完全相同。三個服務啟動後沒有 ERROR。
