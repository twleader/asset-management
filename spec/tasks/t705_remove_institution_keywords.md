# [t705] 移除銀行與券商設定的關鍵字欄位

> **狀態：** 已完成
> **相依：** t702
> **對應需求：** Requirement 11，Task 705 修訂段落

## 背景

`bank.keywords` 與 `broker.keywords` 只供 Excel 匯入比對機構名稱。匯入服務已於 Task 702 刪除，欄位與設定頁上的「Excel 關鍵字」沒有使用端。使用者要求刪除。

兩個欄位為 `varchar(200)`、允許 null。2026-12-25 正式資料共 8 家銀行、4 家券商，內容全等於 `DataInitializer` 的預設值。

## 要做什麼

- [x] 705.1 新增 `backend/src/main/resources/db/changelog/changes/v1.183.0-drop-institution-keywords.sql` 並登錄於 `db.changelog-master.yaml` 末尾。以 `ALTER TABLE public.<表> DROP COLUMN IF EXISTS keywords` 移除兩欄。rollback 先以 `ADD COLUMN IF NOT EXISTS keywords character varying(200)` 加回，再依 `code` 寫入下表內容。
- [x] 705.2 `Bank`、`BrokerEntity` 移除 `keywords`。`InstitutionDto` 的 `BankResponse`、`CreateBankRequest`、`UpdateBankRequest`、`BrokerResponse`、`CreateBrokerRequest`、`UpdateBrokerRequest` 移除 `keywords`。`InstitutionService` 與 `DataInitializer.seedBanks`、`seedBrokers` 同步修改，種子的代碼與名稱不變。
- [x] 705.3 `BankSettingsView.vue` 與 `BrokerSettingsView.vue` 移除關鍵字欄、表單項、`splitKeywords`、送出的 `keywords` 與只供它使用的樣式。顯示名稱欄改用 `min-width`，讓表格仍填滿寬度。
- [x] 705.4 測試：以 Testcontainers 的 PostgreSQL 驗證 changeset 移除兩欄、保留其他資料、可重跑，rollback 後內容與下表相同。另驗證新增與更新銀行、券商仍可用，回應 JSON 沒有 `keywords`，且請求帶有舊的 `keywords` 時不會失敗。
- [x] 705.5 `db/schema.sql` 移除兩欄的定義，部署後以 `scripts/tests/schema-sql-drift-test.sh` 確認一致。
- [x] 705.6 部署 business-services 與 frontend。

rollback 內容：

| 表 | code | keywords |
|---|---|---|
| bank | fubon | 富邦,北富,Fubon |
| bank | cathay | 國泰,Cathay |
| bank | taishin | 台新,Richart,Taishin |
| bank | huanan | 華南,Hua Nan |
| bank | line | Line,LINE |
| bank | yuanta | 元大,Yuanta |
| bank | sinopac | 永豐,SinoPac |
| bank | dbs | 星展,DBS |
| broker | fubon | 富邦 |
| broker | cathay | 國泰 |
| broker | yuanta | 元大,Yuanta |
| broker | huanan | 華南 |

不改 `code`、`display_name`、`active`、外鍵與其他設定頁。BFF 為透傳，不需修改。`Bank`、`BrokerEntity`、`InstitutionService` 不在公式 V3 來源清單，不需換發規則包。

## 驗證

```bash
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
$M -o -f pom.xml -pl common,backend -am test
(cd frontend && npm run build)
grep -rna "keywords" backend/src/main/java/com/steven/assets/{model,dto,config} backend/src/main/java/com/steven/assets/service/InstitutionService.java frontend/src/views/BankSettingsView.vue frontend/src/views/BrokerSettingsView.vue   # 應無輸出
bash scripts/tests/schema-sql-drift-test.sh   # 部署後執行
```

## 完成報告

2026-12-25 完成 705.1–705.5。

- 新增 `InstitutionKeywordsMigrationPostgresTest`（3 案，含實際執行 rollback 並逐列比對 12 列）與 `InstitutionControllerWebMvcTest`（4 案）。
- 完整測試 common 4、backend 4526，失敗 0。前端 build 通過。
- 規格與架構審查皆第 1 輪通過，由 Codex gpt-6.1-sol／high 執行。

**部署（2026-12-25 22:26）**：merge `b2de8a5c`。正式資料庫兩欄已移除，8 家銀行與 4 家券商的代碼、名稱、啟用狀態雜湊與部署前相同，`schema-sql-drift-test.sh` 通過，設定 API 回應沒有 `keywords`。登入後的設定頁畫面未在瀏覽器驗證。
