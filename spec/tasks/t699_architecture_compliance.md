# [t699] 全庫架構符規修正

**對應 Requirements:** Requirement 40（油價金價）、Requirement 9（儀表板）、Requirement 31／78（今日股市分析）、Requirement 225（投資報告歸檔）
**前置任務:** t698
**Liquibase changeset:** v1.181.0-investment-report-error-log.sql

## 背景

2026-12-25 依使用者要求對全庫做架構符規審查（Codex gpt-6.1-sol／high，基準 `76d2ed76`），逐項核實後確認下列違規：

- `CLAUDE.md`「依賴反轉」：外部系統須以介面隔離、實作放最外層。`MarketAnalysisService` 自建 JDK `HttpClient` 抓新聞原文，`MarketAnalysisOvernightEvidence` 直接操作 `StringRedisTemplate`，external-materials 的 `TxNightSessionPoller`、`TwTyphoonClosureService` 自建 `HttpClient`，`FundNavPoller`、`FundNavBackfillService`、`FundDividendPoller`、`FundDividendBackfillService`、`TwseIndexPoller` 直接依賴具體 fetch client。
- 內層不得依賴 Web 型別：`TradingRadarTechnicalBackfillService` 丟 `ResponseStatusException`，`ExcelImportService` 的方法參數是 `MultipartFile`。
- `structure.md` §2.2：DTO 為不可變 record。`DashboardSummaryDto`、`TwStockLookthroughDto`、`UsStockLookthroughDto` 是 Lombok `@Data` 可變類別，其中 `DashboardSummaryDto` 需先確認有無使用者。
- `structure.md` §3.2 第 5 條：前端只 render。`CommodityPriceView` 自算漲跌與區間統計，`DashboardView` 自算基金合計。
- gateway、BFF catalog、OpenAPI 的路由集合須相同。`OpenApiRouteCatalog` 為 29 組，gateway 為 30 組，缺 `POST /api/srpp/investment-reports`，因此該路由的 5xx 與 gateway 連線失敗不會被記錄。直接回傳的一般 4xx 依現行共用規則本來就不記錄。

除下列各項明列者外，行為、JSON 欄位、排程、逾時、TTL、日誌語意與錯誤降級一律不變。

## 要做什麼

- [x] 699.1 backend 新增 `service/port/ArticlePageFetchPort`，方法 `Optional<String> fetch(String url)` 回傳頁面 HTML。實作放 `integration/news/ArticlePageHttpAdapter`，保留現行 `User-Agent: Mozilla/5.0`、Accept、逾時、跟隨轉址、非 2xx 回空、UTF-8、例外記 debug 後回空。`MarketAnalysisService` 保留截斷長度與日期解析，移除全部 `java.net.http` 依賴。
- [x] 699.2 backend 新增 `service/port/OvernightEvidenceStorePort`，只含 `exists(key)`、`find(key)`、`putIfAbsent(key, json, ttl)`。實作放 `integration/marketdata/RedisOvernightEvidenceStoreAdapter`，沿用 `StringRedisTemplate` 與原 key、14 天 TTL、首次寫入優先。adapter 不吞例外，錯誤仍由 `MarketAnalysisOvernightEvidence` 原本的 catch 處理。該類別不再匯入 Redis 型別。
- [x] 699.3 `TradingRadarTechnicalBackfillService.requireAdmin` 改丟既有 `com.steven.assets.security.AdminRequiredException`，由 `GlobalExceptionHandler` 回 403，訊息仍為「管理者權限不足」。原本的例外沒有專屬 handler，會落入 `Exception` 兜底回 500，因此這是對外狀態碼的更正。補測試固定 HTTP 403 與 `detail`。
- [x] 699.4 `ExcelImportService.importExcel` 與 `importRealizedGainsFromFile` 的參數改為 `InputStream`，串流由呼叫端開啟並關閉。此類別目前沒有正式呼叫端，只有測試使用，不新增端點。不得改動解析與匯入規則。
- [x] 699.5 external-materials 新增窄 port 並由外層實作，中立結果 record 放 `model/marketdata`：
  - `service/port/TxNightReportSourcePort`，回傳期交所夜盤報表 HTML（非 200 回空）。`client/TxNightReportClient` 保留原 URL、4 秒連線與 8 秒請求逾時，`InterruptedException` 仍須保留中斷旗標。
  - `service/port/TyphoonNoticeSourcePort`，回傳 DGPA 公告 HTML。`client/TyphoonNoticeClient` 保留原 URL、UA、Accept、10 秒連線與 15 秒請求逾時、轉址規則，非 200 仍拋出 `DGPA HTTP <狀態碼>`。
  - `service/port/FundNavSourcePort`、`service/port/FundDividendSourcePort`、`service/port/TwseIndexSourcePort` 由既有 `FundNavFetchClient`、`FundDividendFetchClient`、`MacroDataFetchClient` 實作，`NavResult`、`DividendRow`、`DailyOhlc` 移為中立 record。五個使用端只注入 port。
- [x] 699.6 bff 的 `TwStockLookthroughDto`、`UsStockLookthroughDto` 改為外層與巢狀皆 record，聚合完成後一次建構，集合做防禦性複製。JSON 欄位名稱、null 與空集合、數值精度不變。`DashboardSummaryDto` 若仍有端點使用則同樣改 record，若無任何使用者則刪除。
- [x] 699.7 `GET /api/bff/commodity-price` 回應保留 `series`，另加 `summary`：
  - `summary.latest[code]`：`close`、`date`、`change`、`changePct`，以該序列最後兩筆計算。只有一筆或前收為 0 時，`changePct` 為 0。空序列不輸出該 code。
  - `summary.ranges[rangeKey][code]`：`latest`、`max`、`min`、`avg`、`changePct`，rangeKey 與 `CommodityPriceView` 既有 `rangeOptions` 完全相同，切點為今日減去該月數（含當日），無月數者為全部。空區間不輸出該 code。
  - 計算用 `BigDecimal`，不入庫。前端移除 `latest` 與 `statsRows` 的計算，只選取與格式化，顯示位數不變。盤中即時值不得混入 `summary`。
- [x] 699.8 `GET /api/bff/dashboard/panels/funds/{snapshotId}` 的 `data` 加 `fundSummary`：`totalValue`、`totalCost`、`totalDividend`、`profit`、`profitRate`（成本不大於 0 時為 0）。`DashboardView` 移除 `fundSummary` 的加總，改讀此欄位。
- [x] 699.9 `OpenApiRouteCatalog` 加入 `POST /api/srpp/investment-reports`，key `OPEN_SRPP_INVESTMENT_REPORTS`，名稱「SRPP 投資報告歸檔」。backend `ApiErrorLogOperationCatalog` 加同 key、同名稱、URL 相同、排序取目前 OPEN_API 最大值加 10。changeset `v1.181.0-investment-report-error-log.sql` 依 v1.179.0 的寫法插入種子並在既有列不一致時失敗，並註冊到 master。不改共用擷取規則。測試須證明該路由的 5xx 恰記錄一筆，Controller 直接回傳的 401／409 為零筆，且紀錄不含請求內文、報告正文或 token。
- [x] 699.10 `scripts/tests/api-error-log-operation-parity-test.rb` 增加比對：BFF catalog 的路由集合須等於兩份 OpenAPI 契約的 method/path 聯集，兩個方向都檢查。
- [x] 699.11 不改的項目，原因如下，須在完成報告列給使用者決定：
  - `SnapshotDetailView` 的合計是未存檔草稿的即時試算，`DashboardView` 股票合計隨 SSE 即時價更新，移到 BFF 會讓數字停止更新。
  - `TradingRadarService.get()` 讀 `RequestContextHolder`。該檔列於 SRPP 公式 V3 的來源指紋，修改須跨專案發布新規則包。
  - 累計轉單季公式在 backend 與 external-materials 各一份。兩者無共用 Maven 模組，需先決定新建模組或增列具名例外。
  - `ExcelImportService` 的 POI 解析與匯入規則仍在同一類別，其餘 external-materials service 仍有直接注入具體 client 者，`AppUser` 等時間戳仍為 `LocalDateTime`。
- [x] 699.12 不得改動 9090 路由、OpenAPI 契約、Swagger 文件、SRPP 規則包與任何列入公式 V3 指紋的檔案。不得新增任何券商寫入呼叫。
- [x] 699.13 修正基準版既有的 `HistoryDtoJsonCompatibilityTest` 三項失敗。Task 685 新增 `quote_basis` 並明定保留所有單幣 API，因此歷史匯率回應不含 `quoteBasis` 是正確行為。測試比照 `sourceCapture` 排除此欄位，並斷言回應沒有它。不改 DTO。

## 驗證

```bash
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
bash scripts/spec-check.sh
$M -o -f backend/pom.xml test -DextraArgLine=-Dnet.bytebuddy.experimental=true
$M -o -f bff/pom.xml test -DextraArgLine=-Dnet.bytebuddy.experimental=true
$M -o -f external-materials-service/pom.xml test -DextraArgLine=-Dnet.bytebuddy.experimental=true
(cd frontend && npm run build)
ruby scripts/tests/api-error-log-operation-parity-test.rb
grep -ran "java.net.http" backend/src/main/java/com/steven/assets/service/MarketAnalysisService.java   # 應無輸出
grep -ranE '^\s*@Data\b' bff/src/main/java                                                             # 應無輸出
```

重建 business-services、bff、external-materials-service、frontend 後，確認四個容器 healthy、油價金價頁的 KPI 與區間統計、儀表板基金合計與修改前相同。

## 完成報告

2026-12-25 完成 699.1–699.13。

**審查（Codex gpt-6.1-sol／high）**：全庫審查列出 8 組必須修。規格三輪（第 1 輪修正後，第 2、3 輪 PASS）。架構兩輪（第 1 輪 1 major、1 minor，修正後第 2 輪 PASS）。

**測試**：
- backend 全套 4505 個，當時只有 699.13 的 3 項失敗；修正測試後只重跑相關類別，全部通過，未再重跑全套。
- bff 1272 個、external-materials-service 1099 個，零失敗。前端測試與 build 通過。
- 路由一致性腳本雙向通過。`db/schema.sql` 與運行中 DB 一致（135 表，本次無 schema 變更）。

**部署驗收（merge 前，由 feature worktree 建置）**：
- business-services、external-materials-service、bff 皆 healthy；frontend 沒有設 healthcheck，以 HTTP／HTTPS 200 確認。
- 容器設定逐鍵與 main 展開設定相同，v1.181.0 種子已寫入。
- 以運行中 DB 的真實資料執行 BFF 計算類別（與容器內 class 雜湊相同），與修改前的前端公式比對：油價金價 117 項、18 份快照的基金合計 90 項，差異為 0。

**未驗證**：登入後的頁面畫面。驗收時瀏覽器沒有登入本系統，未代使用者登入。

**待使用者決定**：699.11 所列項目，本次未改。
