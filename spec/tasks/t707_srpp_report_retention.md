# [t707] SRPP 報告計算表只保留 10 個交易日

**對應 Requirements:** Requirements 187、192、199，Task 707 修訂段落（三張 SRPP 報告計算表只保留最近 10 個交易日）
**前置任務:** t706
**Liquibase changeset:** v1.184.0-srpp-report-retention.sql

## 背景

台股 producer 在開市時段每分鐘依來源變動新增一筆 `srpp_report_calculation_base` 與兩筆 `srpp_report_calculation_package`，美股 producer 新增 `srpp_us_report_package`。三張表的 trigger 拒絕 UPDATE 與 DELETE，只增不減，2026-12-25 合計約 95 GB。使用者要求只保留 10 個交易日，並已確認刪除範圍。

不能只按日期刪，下列舊資料仍被現行計算讀取：

- `SrppStrategyAccountCapture.BASELINE`（2026-11-26）：每位使用者當日依 `captured_at, id` 排序的第一筆 base。
- `SrppTwBearHistory.OPEN`（2026-12-16）：每位使用者當日 `report_slot='09:05'` 依 `captured_at, id` 排序的前 10 筆 base。
- 核心部位賣出觀察狀態檔的 `items[].proof.calculationRunId`：`FileSrppReportConsumerState` 以 `hasProjectionSource` 確認 package 存在，缺少時該股票改列 `missingSymbols`。目前最舊的引用是 2026-11-05。
- `SrppReportReservationCapture` 追溯全部歷史報告的有效建議預留。2026-12-25 共 16,448 筆摘要，`reportRows` 全為空。

2026-12-25 唯讀試算的首次刪除量：base 10,543、package 21,086、美股 package 10,914。

## 要做什麼

- [x] 707.1 新增 `backend/src/main/resources/db/changelog/changes/v1.184.0-srpp-report-retention.sql`，登錄於 `db.changelog-master.yaml` 末尾。建立 `public.guard_srpp_report_retention()`（`CREATE OR REPLACE`，`splitStatements:false`）：
  - UPDATE 一律拋 `'% is immutable; UPDATE is not allowed'`，與現行訊息相同。
  - DELETE 時，`current_setting('srpp.report_purge', true)` 不是 `on` 就拋 `SRPP_REPORT_DELETE_REQUIRES_RETENTION`；資料日期不早於 `(transaction_timestamp() AT TIME ZONE 'Asia/Taipei')::date - 10` 就拋 `SRPP_REPORT_WITHIN_RETENTION`。美股表取 `OLD.session_date`，其餘取 `OLD.trading_date`，不得把整列轉成 JSON。
  - 以 `DROP TRIGGER IF EXISTS` 加 `CREATE TRIGGER` 讓 `trg_srpp_report_base_no_update`、`trg_srpp_report_package_no_update`、`trg_srpp_us_report_immutable` 改用新函式，名稱與 `BEFORE DELETE OR UPDATE ... FOR EACH ROW` 不變。
  - rollback 將三個 trigger 改回 `reject_srpp_immutable_update()`，再刪除新函式。
  - 不改 `reject_srpp_immutable_update()`，其他使用它的表不變。
- [x] 707.2 在 `com.steven.assets.service.srpp.report` 新增 port `SrppReportReferencedRuns`（`Optional<Set<UUID>> read()`，空值代表無法取得）與 `SrppReportRetentionStore`。檔案實作 `FileSrppReportReferencedRuns` 讀 `srpp.tw-core-watch-projection-dir` 下 `Codex`、`Claude` 的所有 `*.json`。設定為空、路徑非絕對、任一目錄不存在或為 symlink、目錄內沒有 JSON、JSON 超過 32,768 個、單檔超過 256 KiB 或為 symlink、內容無法解析、`items` 不是陣列、任一 item 缺合法 UUID 的 `proof.calculationRunId`，都回傳空值。`items` 為空陣列合法。副檔名不是 `.json` 的檔案略過。日誌不輸出檔案內容。
- [x] 707.3 在 `com.steven.assets.repository` 新增 `SrppReportRetentionRepository` 實作 `SrppReportRetentionStore`，以 `JdbcTemplate` 執行。每批在同一交易先 `set_config('srpp.report_purge','on',true)`，台股每批最多檢視 100 個 base 候選，以 `(trading_date, id)` 為游標往後取，合格者先刪其全部 package 再刪 base；美股每批最多 100 個 package，排除 `srpp_us_watch_transition` 已引用者。截止日為各自第 10 個最近的不同日期，沒有第 10 個日期時不刪。台股候選由 SQL 篩選：早於截止日、不是上述兩個基準日的保留列、沒有任何 package 在引用清單。每個候選帶回依 `published_at, id` 排序的第一個 package 的 `SourceIdentity` 與其預留摘要（`metadata_sha256`、`projection_version`、`projection_jcs`、`projection_checksum`，沒有時為空）。刪除前在同一交易執行 `LOCK TABLE srpp_report_calculation_package IN ACCESS EXCLUSIVE MODE NOWAIT`，讓清理與已開始的預留讀取互斥；取候選與驗證都在取鎖之前完成，縮短持鎖時間。取不到鎖（SQLSTATE 55P03）時整批回復，並以可辨識的例外或結果通知 service。service 只把摘要驗證通過且 `reportRows` 為空陣列的 base 交回刪除，其餘保留。基準日期取自 `SrppStrategyAccountCapture.BASELINE` 與 `SrppTwBearHistory.OPEN` 常數，由 service 傳入，不另寫一份日期。
- [x] 707.3a 在 `SrppReportReservationProjectionCache` 新增 package-private 靜態方法，輸入 `SrppReportReservationProjectionStore.SourceIdentity` 與上述摘要欄位，回傳「已驗證且沒有建議預留」。metadata hash 必須等於以相同欄位計算的 `key` 值，`key(ReservationRef)` 改為委派同一份計算，版本必須等於 `PROJECTION_VERSION`，其餘沿用 `validateStored`。不改既有方法的行為。
- [x] 707.4 新增 `SrppReportRetentionService`：`ApplicationReadyEvent` 後以 virtual thread 跑一輪，另有 `@Scheduled(cron = "${srpp.report-retention-cron:0 35 3 * * *}", zone = "Asia/Taipei")`。以 `AtomicBoolean` 防止重疊。每批用 `TransactionTemplate`，逾時 60 秒；台股候選數或美股刪除數小於批次上限即換下一市場；單輪最多 30 分鐘。台股取不到鎖時等待 1 秒後以相同游標重試，單輪累計最多 60 次，用盡就結束台股部分並記 warning，仍繼續美股。等待方式須可在測試中替換，不得真的睡眠。台股與美股各自捕捉例外並記 warning，互不影響。完成時記錄兩市場的刪除數，並在略過台股時記 warning。`application.yml` 加 `srpp.report-retention-cron: ${SRPP_REPORT_RETENTION_CRON:0 35 3 * * *}`。
- [x] 707.5 `SchedulePublicBffController.JOBS` 在「SRPP package 保留期清理」之後加入「SRPP 報告計算保留期清理」，服務與分類同該項，時間「啟動及每日 03:35」，cron `0 35 3 * * *`，時區 Asia/Taipei。同步類別註解與測試的數量：總數 84、業務服務 38。
- [x] 707.6 測試：
  - Testcontainers PostgreSQL，套用現行三張表的 changeset 與 v1.184.0：保留恰好 10 個日期；不足 10 個日期不刪；兩個基準日、被引用 package、含有效預留、無摘要的報告都保留；`reportRows` 為空但 checksum、metadata 或版本不合格者也保留，且不阻擋後續批次，且 base 與 package 成對；美股被 transition 引用者保留；預留摘要 cascade 刪除；多批可清完。
  - 並行：以另一連線開啟 READ COMMITTED 交易並讀過 `srpp_report_calculation_package`（等同美股預留讀取已取得 metadata），此時清理批次不刪任何資料且立即回報取不到鎖；該交易仍讀得到摘要與原文，結束後重試可完成刪除。
  - 資料庫防線：UPDATE 被拒；未設定 `srpp.report_purge` 的 DELETE 被拒；已設定但日期在 10 天內的 DELETE 被拒；rollback 後恢復全面拒絕。
  - `FileSrppReportReferencedRuns`：正常彙整兩個 consumer，以及 707.2 列出的各種無法取得情形。
  - service：引用清單無法取得時不呼叫台股清理但仍清美股；一個市場失敗不影響另一個；取不到鎖會重試，次數用盡後仍清美股；不重疊執行。
- [x] 707.7 部署 business-services 與 bff。首輪清理完成後核對刪除數與保留項目，在非交易時段對三張表各執行一次 `VACUUM (FULL, ANALYZE)`，並重產 `db/schema.sql`。

不改 producer 頻率、報告內容與雜湊、GET API、OpenAPI、規則包來源清單內的檔案（含 `SrppReportRepository`、`SrppStrategyAccountCapture`、`SrppTwBearHistory`）、Drive 備份排除清單，也不改 SRPP 專案。

## 驗證

```bash
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
$M -o -f pom.xml -pl common,backend -am test
$M -o -f bff/pom.xml test
bash scripts/tests/schema-sql-drift-test.sh   # 部署並重產 db/schema.sql 後執行
```

部署後唯讀核對：

```sql
SELECT count(*), count(DISTINCT trading_date) FROM srpp_report_calculation_base;
SELECT count(*), count(DISTINCT session_date) FROM srpp_us_report_package;
SELECT trading_date, count(*) FROM srpp_report_calculation_package GROUP BY 1 ORDER BY 1;
SELECT relname, pg_size_pretty(pg_total_relation_size(oid)) FROM pg_class WHERE relname IN
 ('srpp_report_calculation_base','srpp_report_calculation_package','srpp_us_report_package');
```

狀態檔引用的每個 package 必須仍存在，2026-11-26 每位使用者的第一筆 base 必須仍存在。

## 完成報告

707.1–707.6 已完成並通過部署前驗收。707.7 於合併 `b302d7ea` 後完成。

- 測試：backend 全部測試類別通過，0 失敗。其中 `BackupDatabaseSrppExclusionPostgresTest` 第一次因暫時測試 DB 的 SSL 連線中斷而有 3 個 error，重跑通過。新增測試 40 個。bff 1,273 個，0 失敗、10 個略過。
- 規格審查第 3 輪 PASS。架構審查第 1 輪指出 port 引用 Repository 巢狀型別，改用 `SourceIdentity` 後第 2 輪 PASS。
- 2026-12-25 23:27 唯讀試算：將刪 package 21,086 筆、base 10,543 筆、美股 package 10,914 筆，保留 11,810／5,905／4,202 筆。
- 部署：2026-12-25 23:55 從 main 的映像重建 business-services 與 bff 容器，兩者 healthy，migration v1.184.0 套用成功，啟動後 0 ERROR。映像的 resources 與 main 逐檔一致。
- 首輪清理：23:56–23:58 完成，刪除 package 21,086 筆、base 10,543 筆、美股 package 10,914 筆，與試算相同。保留 11,810／5,905／4,202 筆。
- 保留核對：台股與美股各 10 個日期（2026-12-11～12-24），狀態檔引用的 14 個 package 全在，2026-11-26 每個 owner 的第一筆與 2026-12-16 開盤列都在，沒有找不到 base 的 package。
- 空間：三張表執行 `VACUUM (FULL, ANALYZE)` 共 116 秒。package 60 GB → 23 GB，base 29 GB → 11 GB，美股 6.2 GB → 1.5 GB，整個資料庫 97 GB → 38 GB。
- `db/schema.sql` 已重產，漂移檢查 PASS，135 張表。
