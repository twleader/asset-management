# [t647] SRPP 日報預留摘要跨重啟重用

**對應 Requirements:** Requirement 187（不可變日報計算包與完整預留證據）  
**前置任務:** t629  
**Liquibase changeset:** v1.172.0-srpp-report-reservation-projection.sql

## 背景

12 月 3 日 13:02:13 重啟後，主要帳戶須重新驗證 3,616 個不同歷史基底。啟動事件持有產包 monitor 時，每分鐘產包只能等待。同一 hash 的 Codex 與 Claude 12:00 包持續回 `503 CONTEXT_NOT_READY`，至 13:12:28 才自然落庫並通過雙軌驗證。現行機制將完整驗證後的摘要放在程序記憶體，重啟會清掉這批已驗證結果。當天三帳戶共有 7,437 個歷史基底。新增 PostgreSQL 衍生快取，沿用已驗摘要並保留原始包、所有金融閘門與完整驗證回退。

## 要做什麼

- [ ] 647.1 新增可獨立移除重建的 PostgreSQL 投影表。每個來源 package ID 至多一列（PK 並以 FK 連至 immutable report package），包含 owner ID、既有完整 ReservationRef metadata SHA-256、投影格式版本、canonical 投影原文、SHA-256 checksum。Checksum 綁 owner、package ID、metadata SHA、版本及原文；值限制為 64 KiB UTF-8，摘要僅包 `bondCandidates` 與 `reportRows` 兩個陣列。以原來源 PostgreSQL 為同一信任邊界，此 checksum 用於檢出資料損壞，不能取代來源原始驗證。
- [ ] 647.2 原 metadata cursor 的 WHERE、ORDER BY、DISTINCT、跨週跨 policy 全域選取與週內 bond 子範圍維持。只能重用此次 cursor 選定的同 owner、同 package、同完整 metadata 與同投影格式的持久值；優先程序內快取，記憶體未命中時才核對持久值。Canonical／checksum／格式／範圍／大小不符、讀取錯誤或缺值均回既有 `reservationBody(ref)` 與完整 envelope、內容 SHA、輸入 SHA、metadata、腿合法性驗證。原始 body 缺漏、衝突、無效一律保留原 fail-closed 行為，不能從另一脈絡、ledger 或空陣列補造數字。
- [ ] 647.3 只有既有原始包與投影驗證通過後才可透過與來源 identity 匹配的 SQL 讓摘要入場。相同有效摘要重試冪等；由原 body 重驗後可更新同一來源的損壞或舊格式摘要，禁止靠未驗輸入覆寫。每次操作至多讀寫一筆摘要且使用獨立 JDBC connection 的 autocommit，不使用會加入 producer 主交易的 transaction-aware connection，完成或錯誤立即釋放。禁止整輪原始包進記憶體；持久層 SQL 故障不能讓主產包交易進入 aborted，仍用原 body 路徑，重試不得影響原不可變資料。單次持久摘要讀寫 caller 端等待最多 3 秒，包含 JDBC pool checkout、SQL 執行與連線 I/O，statement timeout 另限 2 秒。全程序只有 1 個並行 worker、無佇列；拒收或逾時立即進入故障回退，逾時取消工作，丟棄遲到的讀取結果。遲到的寫入只允許來自已完整驗證、與同一精確來源綁定的冪等投影。同 owner 該次掃描首次持久層 I/O 故障後停用該層直到掃描結束，其餘來源沿用原路徑。既有每 owner、全域 bytes／鍵的記憶體 admission、快取不可變、完整全範圍成功才 prune 邊界保留。持久層的增量成長以每來源一列、有界 bytes 與 FK 管理，未新增對 immutable 來源的刪除或依日期裁切。
- [ ] 647.4 衍生表由原背景 producer 正常讀寫，保持 SRPP API、原 hash、Swagger bytes、公式、交易閘門、排程、來源取得、immutable report package 與 GET 純讀。只記錄命中／miss／原 body 讀取／持久錯誤的計數，不記財務明細。實際測 PostgreSQL：冷程序先驗原文、重建程序持久命中不讀原文、跨 owner 與 metadata／version 不符拒用、損毀和 cache 故障切回原路徑、連線池卡住或讀寫逾時仍在 3 秒內回退且後續不重試該次掃描、壞原始包整輪拒絕，以及輸出一致。
- [ ] 647.5 保留受 V3 公式身分綁定的 `SrppReportProducerScheduler.java` 完整 bytes。新增獨立且排序在既有 producer listener 前的 `ApplicationReadyEvent` listener，每程序當次啟動至多一輪，每 scope 至多一次。只在台北當日 14:00 後且現有 cache-only 日曆確認台股交易日、registry 的現行 policy 與 authority／Swagger 相符時，使用既有 ACTIVE 且有快照的 owner 來源、台北當日 12:00 與現行 calculator 綁定精確 scope，取得既有 owner/date 鎖，確認 Codex 與 Claude 均已有包後，僅以現有 `readReportSource` 暖同 owner 的歷史摘要。單 owner 失敗具名記錄後繼續，其他時段或不符前置條件交回既有 listener。不新增 cron、刷新來源、手動產包或呼叫 publisher。一般 DB 備份以既有 `ProcessBackupDatabaseProcess` 將衍生表 data 列入 package 既有排除清單，schema 保留以便還原後自然重建。
- [ ] 647.6 用原背景程序自然補齊已有歷史資料，無外部來源刷新或人工作業觸發 producer。實際重建並重新部署 business-services，再在持久摘要已存在時重啟或重建一次，記第一次補齊的計數及第二次新程序的 durable hit/full-body-load 數量。紀錄重啟時間、healthy 時間、雙軌第一個 HTTP 200 FINAL 時間、run ID、直接同 owner L0 與 verifier。主要帳戶於現有資料規模下，在 healthy 後 120 秒內成功為驗收目標；同一次測試須有冷程序持久命中且原始讀取僅限新增／未保存／異常 ref。若原午報合法驗收窗已過，區分既有午報包診斷讀回與自然新產包，記待下一個合法窗口的項目。14:00 後雙軌已存在時背景會略過相同 scope，不可取既有包 200 冒充重啟暖機，須另有實際新程序的 hit telemetry 或隔離的等價行為驗收。

## 驗證

```bash
bash scripts/spec-check.sh
mvn -q -f backend/pom.xml -Dtest=SrppReportReservationCachePostgresTest,SrppReportReservationCacheTest,SrppReportReservationCaptureTest,SrppReportProducerSchedulerTest,SrppReportReadServiceTest test
git diff --check
bash scripts/tests/schema-sql-drift-test.sh
```

從正式 SRPP 主機用原 hash 與 Swagger SHA 讀同日 12:00 latest，分別核對 Codex 和 Claude 的 HTTP／內容身分與獨立 verifier。記錄服務與交易日曆的實際狀態。部署須核對 PostgreSQL migration、容器健康與其他服務 ID，並依 schema 檔案既有流程重產 `db/schema.sql`、確認 drift check 結果。

## 完成報告

待測試、獨立規格與架構審查、部署及實機重啟驗收後填寫。
