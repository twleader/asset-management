# [t706] Drive 備份改用 zstd 壓縮

**對應 Requirements:** Requirement 192，Task 706 修訂段落（Drive 備份縮小，內容不變）
**前置任務:** 無
**Liquibase changeset:** 無

## 背景

每份 Drive 備份約 460 MB，保留 13 份約 5.8 GB。使用者要求縮小並指定改用 zstd。

2026-12-25 以正式資料逐表實測（`pg_dump --format=custom`）：

| 資料 | `--compress=9`（gzip） | `--compress=zstd:level=9,long` |
|---|---|---|
| `srpp_context_evidence` | 199 MB | 5 MB |
| `srpp_context_package` | 129 MB | 8 MB |
| `fubon_intraday_candle` | 51 MB | 51 MB |
| 整份備份 | 約 460 MB | 約 104 MB（13 秒） |

前兩張表各列內容高度重複，重複距離超過 gzip 的 32 KB 視窗，`long` 開啟的長距離比對才壓得掉。等級 19 在這三張表只再省約 12 MB，單是 `fubon_intraday_candle` 就由 3 秒變成 115 秒，因此採等級 9。

## 要做什麼

- [x] 706.1 `backend/src/main/java/com/steven/assets/service/ProcessBackupDatabaseProcess.java` 新增 package-private 常數 `DUMP_COMPRESSION = "--compress=zstd:level=9,long"`，`dump()` 以它取代 `"--compress=9"`，參數位置不變。
- [x] 706.2 `ProcessBackupDatabaseProcessTest` 的完整參數斷言改為字面字串 `--compress=zstd:level=9,long`，不引用 production 常數。
- [x] 706.3 `BackupDatabaseSrppExclusionPostgresTest` 與 `BackupDatabaseUsSrppExclusionPostgresTest` 的 `dump()` 改用 `ProcessBackupDatabaseProcess.DUMP_COMPRESSION`，讓既有還原測試實際走新格式。前者另斷言 `pg_restore --list` 的輸出含 `Compression: zstd`。
- [x] 706.4 `BackupDatabaseSrppExclusionPostgresTest` 新增一案：以 `--compress=9` 產生的舊格式備份仍可用 `pg_restore --clean --if-exists` 還原，`app_user` 資料保留。
- [x] 706.5 部署 business-services，確認容器內 `pg_dump` 支援新參數。

不改：`--format=custom`、`--no-owner`、`--no-acl`、七個 `--exclude-table-data`、`pg_restore` 參數、時限、檔名、排程、保留代數、rclone、API、前端、資料庫 schema、`scripts/db-export.sh`。不重新壓縮或刪除既有備份。

## 驗證

```bash
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
$M -o -f pom.xml -pl common,backend -am test
```

部署後在 `asset-business-services` 內以相同參數唯讀試跑一次 `pg_dump`，輸出還原到一次性的 PostgreSQL 16 容器，在來源無寫入的時段比對未排除各表的筆數，七張排除資料的表應為空且 schema 存在，完成後刪除輸出與該容器。不呼叫備份、還原、同步或輪替 API；下一份排程備份的大小由 `backup_record.size_bytes` 確認。

## 完成報告

2026-12-25 完成 706.1–706.4，與計畫無偏差。

- 舊格式還原測試另在還原前刪除一筆 `app_user`，證明資料確實由備份還原。
- 正式資料驗證：以 business-services 容器的 `pg_dump` 加新參數唯讀匯出，103,105,246 bytes、14 秒。還原到一次性的 PostgreSQL 16 容器成功，17 秒。未排除的 128 張表筆數與正式資料庫全數相同，`srpp_context_package` 歷史內容的雜湊也相同。
- 完整測試 backend 4527，失敗 0、略過 10。
- 規格與架構審查皆第 1 輪通過，由 Codex gpt-6.1-sol／high 執行。

**部署（2026-12-25）**：merge `e8129217`，從 main 重建 business-services，容器與 bff 皆 healthy。運行中的 jar 含新參數，容器內 `pg_dump` 16.16 以新參數匯出成功。實際排程備份的大小待下一次備份產生後由 `backup_record.size_bytes` 確認。
