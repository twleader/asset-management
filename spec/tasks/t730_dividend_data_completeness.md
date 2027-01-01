# [t730] 補齊台股股利的發放日、昨收價與殖利率，並讓富邦股利在休市日也更新

**對應 Requirements:** Requirement 94（股利歷史）、Requirement 131（富邦股利證據）與 Task 552（正典股利投影）的延伸
**前置任務:** 無
**Liquibase changeset:** 無

## 背景

2027-01-01 使用者比對 0056 的股利歷史與 Yahoo，發現本系統 2027-01-22 那筆只有除息日。實測結果：

- 富邦 `corporate_actions.dividends` 當天已有這筆，現金 1.72 元。系統最近一次成功查詢是 2026-12-31 13:30，當時還沒有，而富邦排程在休市日不查。
- 富邦沒有發放日。證交所「ETF 分配收益」`https://www.twse.com.tw/rwd/zh/ETF/etfDiv` 已有 0056 的發放日 2027-02-23，金額欄為 null。系統尚未串接。該站 robots.txt 允許此路徑。
- 2026-12-21 除息的 00713、00697B、00751B，FinMind 已有發放日 2027-01-11，但正典日期組選用證交所預告表，該表沒有發放日，所以畫面空白。
- 2026 年 98 筆有效台股現金配息只有 18 筆有昨收價，2025 年 94 筆全無。原因有二：
  1. `JdbcCanonicalDividendRepository.apply` 更新既有列時一律把 `yield_pct`、`previous_close`、`fill_days` 設為 NULL。FinMind 每天產生新快照編號，所以每天都清空一次，即使日期與金額沒變。
  2. `DividendCashEnrichmentService` 以 `isTradingDayCachedOnly` 判斷交易日，該快取只有當年度，重啟後也是空的。日曆未知時整檔略過，而投影無變更時不會再補算。

使用者已同意：金額沿用富邦且休市日也查、串接證交所 ETF 分配收益、日期與金額一致時可用其他來源補發放日、補齊昨收價與殖利率並在除息前以最近收盤價估算且標示「預估」。不抓 Yahoo 網頁。

## 要做什麼

- [x] 730.1 **富邦股利休市日也查。** `FubonDividendEvidenceSyncService` 的兩個 cron 改為每天：`0 0 9 * * *` 與 `0 30 13 * * *`（Asia/Taipei）。`sync` 改用既有 `FubonMarketRunGate.reasonForHistoricalRead(enabled, "DIVIDEND_SYNC_DISABLED")`，不再檢查交易日曆。功能旗標、設定就緒、單次執行、雷達交集、同日檢查、PARTIAL 與 `complete=false` 全部不變。手動端點 `POST /internal/dividend/fubon-sync` 因共用 `sync` 而同樣在休市日可用。

- [x] 730.2 **串接證交所 ETF 分配收益。** 全部位於 external-materials-service。
  - 新增 port `EtfDistributionSource`（`service/port`）與 client 實作 `TwseEtfDistributionClient`。一次執行只發一個 GET：`https://www.twse.com.tw/rwd/zh/ETF/etfDiv?startDate=<前一年0101>&endDate=<次年1231>&response=json`，User-Agent 為 `Mozilla/5.0`，連線逾時 10 秒、請求逾時 20 秒、回應上限 8 MiB。不帶 `stkNo`，不逐檔查詢。
  - 驗證：HTTP 200、`status` 為 `ok`、`fields` 依序以「證券代號」「證券簡稱」「除息交易日」「收益分配基準日」「收益分配發放日」「收益分配金額」開頭、`data` 為陣列。任一不符即整批失敗，不寫任何證據。
  - 列的日期格式為 `116年01月22日`（民國年）。除息日或發放日無法解析、發放日早於除息日、金額非正數也非空值時，只捨棄該代號的全部列並記 log，不影響其他代號。同代號同除息日有多列時，發放日與金額都相同就合併為一列，否則只捨棄該代號的該日期（實測 00900 的 2026-05-19 有兩列）。金額為 null 或空字串代表尚未公告，保留為 null。發放日空白的列略過。
  - 來源的日期參數不是嚴格依除息日過濾，因此只保留除息日在 `[前一年1月1日, 次年12月31日]` 內的列。
  - 新增 `EtfDistributionSyncService`：以 `StockSourceQuery.collectAllStockCodes` 取得台股代號，與回應取交集，逐檔呼叫既有 `DividendEvidencePort.record(code, "台股", result, capturedAt)`。沒有出現在回應中的代號不寫任何觀測。代號集合為空時不發 HTTP。
  - 證據固定為：provider `EXCHANGE_ETF_DISTRIBUTION`、狀態 `PARTIAL`、`normalizerVersion=2`、`amountBasis=NOMINAL_PER_EX_DATE`、`dateGroupsComplete=false`、scope 為上述兩端日期、`sourceAvailableAt=null`、sourceUrls 為實際 URL。事件的 `cashDividend` 為公告金額或 null，`stockDividend=null`，`exRightsDate=null`，元件身分為 `DividendNormalization.componentId("EXCHANGE_ETF_DISTRIBUTION", code, 除息日)`。provider 名稱不得包含 TWSE 或 TPEX，因為既有查詢以這兩個字樣判定最高權威。
  - 排程：每天 17:20（`0 20 17 * * *`，Asia/Taipei），並在 `ApplicationReadyEvent` 後以背景執行緒跑一次。排程、啟動與重入以單一 in-flight 旗標互斥。失敗只記 log，不重試。
  - 同步 `SchedulePublicBffController.JOBS`：新增一筆 EXTERNAL／股利「證交所 ETF 收益分配發放日同步」，總數由 84 改為 85，外部行情服務由 45 改為 46。富邦股利那筆改為「每天 09:00／13:30」與新 cron。`FubonApiInfoBffController` 中富邦股利的 cron 清單與說明同步更新。相關測試一併更新。

- [x] 730.3 **新來源只用於補發放日，不參與其他判斷。** backend 的下列位置必須排除 provider `EXCHANGE_ETF_DISTRIBUTION`：
  - `JdbcDividendCurrentStateRepository.findLatestComplete` 與 `findLatestHistorical`。
  - `JdbcDividendEventEvidenceRepository` 的兩個 snapshot 查詢，讓交易雷達的配息證據狀態、來源與時間不變。
  - `CanonicalDividendResolver` 的候選、不確定日期與 `incompleteDates` 計算。此來源不得自行產生任何日期列，也不得改變金額、品質狀態或撤回判斷。`rank` 對它維持 100。

- [x] 730.4 **發放日跨來源補充。** 在 `CanonicalDividendResolver` 內，正典日期組與金額仍由單一來源決定，只有現金發放日可由其他來源補充。這是「同一日期組不得跨來源拼接」規則的唯一例外。
  - 只適用台股，且選定結果的現金大於 0、未撤回、狀態為 `RESOLVED` 或 `FUTURE_PARTIAL`，並且選定日期組的所有正現金分項都沒有發放日。已有發放日或有多個發放日者不動。
  - 可用的補充來源：
    - (a) 同日其他已合格的候選日期組，其彙總現金與股票股利都與選定值相等，且彙總後有唯一的現金發放日。
    - (b) 最新一份 `EXCHANGE_ETF_DISTRIBUTION` 觀測中，除息日相同的事件，且金額為 null 或與選定現金相等。只看最新觀測，不回退舊觀測。最新的判定為 `observedAt`，相同時取觀測編號較大者，且觀測時間不得晚於決策時間。
  - 候選發放日早於除息日者捨棄。剩下的相異日期恰為一個時才採用。超過一個時維持空值，原因改為「各來源現金發放日不一致，未採用」。沒有候選時結果與現行逐值相同。
  - 採用時原因為「現金發放日依<來源 provider>補充」。未來事件在其後加上「；已公告配息估算，尚未證明未來期間或全年資料完整」。股票股利為正且股票發放日未知時，再加上「；股票發放日未提供」。多個來源給出同一日期時，來源取 `rank` 最小者，同 rank 依名稱排序，使輸出固定。
  - 補充必須在「既有撤回」與「保留舊資料確認」判斷之前完成，讓重跑投影能得到相同結果而不反覆更新。
  - `source`、`snapshotId`、`observationId` 維持選定來源。

- [x] 730.5 **投影時保留仍有效的昨收價。** `JdbcCanonicalDividendRepository.apply` 更新既有列時，若該列原本的現金除息日、除權日、現金金額與股票金額都與新值相同（金額以 `compareTo` 比較），就保留 `yield_pct`、`previous_close`、`fill_days`。任一不同才清空。

- [x] 730.6 **修正補算昨收價。** `DividendCashEnrichmentService`：
  - 台股交易日判定改用年度假日表 `MarketDataService.getTwHolidays(year)`，可涵蓋過去年度。非空結果在此服務內快取 1 小時，空結果不快取並視為日曆未知。週末為休市。英股判定不變，美股仍直接略過。
  - 取得假日表可能呼叫 external-materials-service，必須在取得 advisory lock 之前完成。取得鎖之後重新讀取事件，鎖內不得發 HTTP。鎖內若遇到未預先載入的年度，視為日曆未知。
  - 某事件的日曆未知時只略過該事件，不影響其他事件。`completedAsOf` 無法判定時整檔略過，與現行相同。
  - 價格查詢區間改為 `[除息日−20天, 除息日]`，不再讀到最新日。
  - 前一交易日與除息日之間若存在任何價格列，代表日曆與價格矛盾，略過該事件。
  - 其餘規則不變：前一交易日與除息日當天都必須有收盤價、不覆寫不同的既有昨收價、填息天數只在當日填息時給 0。
  - `CanonicalDividendProjectionPoller` 每檔套用後，若該次沒有變更列數，也呼叫一次補算。實作為 `CanonicalDividendReconciliationService` 的公開方法，例外只記 log，不影響水位推進。有變更時沿用既有 commit 後補算，不重複執行。重啟後水位從 0 開始，因此會把所有既有缺值補一次。

- [x] 730.7 **除息前的預估昨收價與殖利率。** `DividendHistoryService` 為唯讀估算，不寫資料庫、不外呼：
  - 只適用台股、現金大於 0、`previousClose` 為空、除息日大於等於台北今天的列。
  - 基準為 `stock_price_history` 中交易日早於除息日且不晚於「最後可用日」的最近一筆正收盤價。台北時間 13:30 前，最後可用日為昨天，之後為今天。該筆交易日早於今天 14 天以上時不估算。同一次查詢每檔最多讀一次資料庫，沒有符合條件的列時不讀。
  - `MarketDataResults.DividendRow` 在最後新增 `estimatedPreviousClose`、`estimatedYieldPct`（4 位小數，HALF_UP）、`estimatedPriceDate`（ISO 日期）。`DividendAnnualSummary` 在最後新增 `estimatedYieldPct`（6 位小數，HALF_UP）。保留既有長度的相容建構式，production 呼叫端必須傳入新值。
  - 年度摘要只在既有 `yieldPct` 為空、年度現金已知，且該年有預估列時給 `estimatedYieldPct`，以年度現金除以除息日最晚的預估列之基準價。
  - 既有 `previousClose` 與 `yieldPct` 維持只放實際值，估算值不得寫入這兩欄。
  - 9090 公開回應由 BFF 重建，`CanonicalDividendTransport` 已忽略未知欄位，因此不外露新欄位。不得修改 `docs/openapi/**`、公開 DTO、gateway 或 Tailscale 設定。

- [x] 730.8 **前端顯示。** `StockAnalysisDialog.vue` 的「現金殖利率」與「除息日昨收價」在實際值為空且有預估值時顯示預估值，旁邊加「預估」小標籤，滑鼠提示為「以 <日期> 收盤價估算，除息後以實際昨收價為準」。年度列的殖利率同樣處理，提示為「以最近收盤價估算，除息後以實際昨收價為準」。前端不自行計算。

- [x] 730.9 **測試。**
  - external：client 正常解析、金額 null、壞列只捨棄該代號、同日重複列、欄位名稱改變與非 200 整批失敗。sync 只寫交集、代號為空不發 HTTP、失敗不寫證據。富邦股利在休市日會執行，旗標關閉仍不執行。
  - backend：`CanonicalDividendResolverTest` 覆蓋 FinMind 補證交所、ETF 來源補富邦未來事件、金額不同不補、日期矛盾不補、只有 ETF 來源時不產生日期、美股不補、重跑結果相同。投影保留與清空昨收價各一例（PostgreSQL 整合測試）。補算涵蓋過去年度、日曆未知、日曆與價格矛盾。預估涵蓋 13:30 前後、14 天上限、已有實際值不估算、年度摘要。`JdbcDividendEventEvidenceRepository` 排除新來源。
  - bff：排程清單筆數與內容。公開 quotes 的股利 JSON 不含新欄位。

## 驗證

```bash
bash scripts/spec-check.sh
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend,external-materials-service -am test -DextraArgLine=-Dnet.bytebuddy.experimental=true
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f bff/pom.xml test -DextraArgLine=-Dnet.bytebuddy.experimental=true
ruby scripts/render-9090-openapi-docs.rb --check
```

重建並 recreate `external-materials-service`、`business-services`、`bff`、`frontend`。

資料準備（會向富邦取數並追加證據）：呼叫既有手動端點 `POST /internal/dividend/fubon-sync?dryRun=false` 一次。ETF 分配收益由服務啟動後自動取得。

之後以唯讀方式確認：

- 0056 的 2027-01-22 顯示現金 1.72、發放日 2027-02-23，以及預估昨收價與殖利率。
- 00713、00697B、00751B 的 2026-12-21 顯示發放日 2027-01-11。
- 2017 年後有價格資料的台股現金配息，昨收價缺值數量大幅下降，並列出剩餘缺值的原因。

## 完成報告

**完成日：** 2027-01-01

- **審查：** Codex 規格審查與架構審查都在第 1 輪通過，各有 1 個 Minor，均已修正。`estimatedPriceDate` 依架構審查改為 `LocalDate`，JSON 仍為 ISO 日期。
- **測試：** backend 4631、external 1183、bff 1290，0 失敗；backend 與 bff 各略過 10 個。改日期型別後重跑股利與行情相關 271 個測試，全數通過。
- **實作決定：** 代號在區間內有合格列但沒有可採用的發放日時，仍寫一筆沒有事件的 PARTIAL 觀測，避免繼續採用來源已撤下的發放日。「14 天以上不估算」包含剛好 14 天。
- **實機結果（四個服務重建後）：**
  - 證交所 ETF 分配收益首次同步保存 12 檔，0 失敗。富邦股利在元旦休市日手動同步 22 檔，0 失敗。
  - 0056 的 2027-01-22：現金 1.72、發放日 2027-02-23、預估昨收價 45.46（2026-12-31 收盤）、預估殖利率 3.7835%。
  - 00713、00697B、00751B 的 2026-12-21：發放日 2027-01-11。
  - 已除息的台股現金配息共 679 筆。有昨收價者由 18 筆增為 647 筆，且與庫內前一交易日收盤價全部相符。2026 年有發放日者由 84 筆增為 97 筆。
  - 9090 `GET /api/quotes/one` 回應不含預估欄位。
- **剩餘缺值：**
  - 2016 年 23 筆無昨收價，庫內價格自 2017-01-03 起。
  - 2017 年後 9 筆無昨收價，因庫內缺除息日或前一交易日的收盤價：6239、2404、3034、2891、2357（2026 年），2002（2024 年），2891（2023 年），00859B（2020 年），00695B（2019 年）。
  - 2330 的 2026-12-10 尚無來源提供金額相符的發放日。
- **未驗證：** 前端「預估」標籤的實際畫面。網站需 Google 登入，只確認編譯、前端測試與部署產物含新文案。
