# [t693] 出借登錄支援各券商，並處理已借出但現股尚未扣除

**對應 Requirements:** Requirement 1（資產彙整）、Requirement 224（確認出借的部位列入總持有）
**前置任務:** t659、t665、t668、t682、t683、t692
**Liquibase changeset:** v1.180.0-lent-holding-broker.sql

## 背景

儀表板的出借登錄只支援富邦，但使用者也會經由元大、國泰等券商出借台股。

現行合計一律是現股加出借。券商現股尚未反映借出時會重複計算。實例為 00719B 原有富邦現股 10,000 股、借出 5,000 股，庫存同步前登錄出借後，合計顯示 15,000 股，正確是 10,000 股。使用者重複儲存也無法修正，因為畫面沒有表達此狀態的欄位。

## 要做什麼

**需求補充與驗收條件**　身為資產持有人，我要依券商登錄台股未還出借股數，並能標明該券商現股是否已扣除出借，讓各頁合計每股只算一次。本任務取代 Requirement 224、t659、t665、t683 中僅限富邦的登錄範圍，其餘核對、估值、成本與唯讀券商規則不變。

**設計補充**　沿用資料表 `fubon_lent_holding`、既有 Java 類別名稱及 `/api/snapshots/{id}/fubon-lent-holdings` 與同名 BFF 路徑，只擴充欄位，不改名，以縮小變更範圍。`fubon` 字樣自此只是歷史名稱。券商一律取自資料庫 `broker`，不得在程式寫死可登錄券商清單。

每筆登錄保存未還出借總數 `lent_shares`（L）、確認時的券商現股 `reference_cash_shares`（R），以及其中仍包含在現股內的 `undeducted_shares`（U，0 ≤ U ≤ min(L, R)）。目前該券商現股為 C。狀態由 `FubonLentHoldingConfirmation` 的單一純函式推得，所有後端讀取與寫入端共用，不得各自重寫：

| 依序判斷 | 狀態 | 有效基準 | 有效 U | 計入合計的出借 |
|---|---|---|---|---|
| 已標示待核對，或 C 無法核對 | 待核對 | R | U | 0 |
| C = R | 已核對（U > 0 時另為待扣除） | R | U | L − U |
| U > 0 且 C = R − U | 已核對 | C | 0 | L |
| 其他 | 待核對 | R | U | 0 |

該券商合計為 C 加計入合計的出借。例：現股 10,000、出借 5,000、U 5,000，合計 10,000；現股降為 5,000 後合計仍為 10,000。先前 3,000 股已扣、再出借 2,000 股未扣時，現股 7,000、L 5,000、U 2,000，合計 10,000。券商只扣除 U 的一部分時無法確定歸屬，列為待核對。

- [x] 693.1 idempotent migration 為 `fubon_lent_holding` 新增 `broker_id bigint` 與 `undeducted_shares bigint NOT NULL DEFAULT 0`。既有列的 `broker_id` 回填為 `broker.code='fubon'` 的 id，找不到而仍有既有列時 migration 失敗，不得猜測。其後設為 NOT NULL、加上指向 `broker(id)` 的外鍵，主鍵改為 `(snapshot_id, broker_id, stock_code)`。另加 CHECK：`undeducted_shares` 不小於 0，且不大於 `lent_shares` 與 `reference_cash_shares`。不改既有列的股數、版本與確認時間。部署後重產 `db/schema.sql`。
- [x] 693.2 GET 回傳全部已啟用券商 `brokers`（id、顯示名稱），以及各券商各台股代號的現股。`cashPositions` 與 `positions` 每列帶 `brokerId`、`brokerName`，原頂層 `brokerId` 移除。`positions` 另帶 `undeductedShares`，`effectiveLentShares` 為上表計入合計的出借。`referenceCashShares` 與 `undeductedShares` 一律回傳有效值，不回傳與有效狀態不同的登錄原值。已停用券商的既有登錄仍要列出，但不可新增。至少有一個已啟用券商且為最新快照時 `editable` 為 true。
- [x] 693.3 PUT 的請求新增必填 `brokerId` 與整數 `undeductedShares`（缺欄視為 0），其值以送出時的現股為準。現股基準、版本、鎖定、owner、最新快照、代號、範圍與衝突回應沿用現行規則，並以該券商為範圍。券商不存在或已停用為 400。`undeductedShares` 小於 0、大於出借或大於該券商現股時為 400。相同值與安全重送以有效基準、有效 U 及出借股數比較，不以登錄原值比較。目前判定為已核對且內容相同時，不得改變有效狀態、合計或版本。判定為待核對的列，只要現股可核對、`expectedCashShares` 與最新版本相符，即使內容相同也視為重新確認。內容不同或重新確認時，以目前現股為 R、請求值為 U，清除待核對並遞增版本。因此其他券商手動扣除後，讀取再原樣儲存仍為 U = 0、合計不變。錯誤文字不得再寫死富邦，改用該券商顯示名稱。
- [x] 693.4 `FubonInventoryWriter` 只觀察富邦券商的登錄。符合上表第三列時，於同一交易把基準改為目前現股、`undeducted_shares` 改為 0、版本加一，不標示待核對，保留確認時間。現股仍等於基準時不變。其他變動照舊標示待核對。t692 保留檔照舊跳過。其他券商沒有自動同步，現股經資產管理手動存檔改變時由讀取端依上表推得狀態，不另寫入。
- [x] 693.5 `LatestAssetsSnapshotService` 的 00865B 富邦投影改以富邦 `broker_id` 查詢，沿用上表。只加計入合計的出借。該值為 0 且狀態已核對時原樣回傳現股列，不視為錯誤。現股比對採有效基準。`lentShares` 契約欄位填計入合計的出借，維持 `shares = cashShares + lentShares`。其他券商的出借不納入 `/api/assets/latest` 與 SRPP，9090 契約、OpenAPI、SRPP 規則與計算均不變。
- [x] 693.6 BFF `LentHoldings` 以券商加代號核對每筆登錄，現股、成本均價與配息只取該券商或現行規則所定範圍。同代號多券商出借時逐筆估值並各加一次，逐檔合計等於全部券商現股加全部已核對出借。估值、成本、配息、調整額、分類、歷史及表單補計一律以計入合計的出借計算，business 的 `estimatedValue` 也以此股數估值。計入值為 0 的已核對列不進入上述補計，也不產生警示，但要出現在儀表板出借清單。`combinedShares` 為該券商現股加計入值，`totalHeldShares` 為全券商現股加各券商計入值。快照只有計入值為 0 的已核對登錄時，各頁結果必須與沒有出借登錄完全相同，歷年資產不得出現 `lentWarning`。
- [x] 693.7 合併持股列時，同代號所有須補計的登錄都已核對且成本可知，才把該檔列改為總持有口徑，列上的出借股數（僅計入部分）與成本為各券商之和。只要有一筆不符，該檔列維持現股並沿用現行未合併註記，避免部分合併被誤認為完整。`totalHeldSharesByCode` 也只在該檔全部登錄可合併時提供。資產管理表單每代號仍只回一筆，`lentShares` 與市值為各券商計入值合計，原單一 `brokerId`、`brokerCashShares` 移除。
- [x] 693.12 資產管理表單的出借成本與合計衍生值改由 BFF 計算，取代前端的 `lentPart()` 算法（t683 遺留），前端只呈現結果。既有 `POST /api/bff/snapshot-form/lent-preview/{id}` 的不可變請求加上每筆 `BrokerRow.cost`、每檔 `Group.dividend`，以及台股現股合計 `twCashCost`、`twCashDividend`，皆為目前草稿值。核對現股列後，BFF 以與儀表板相同的共用算法逐券商計算出借成本（該券商成本×計入合計的出借÷該券商現股，兩位小數，HALF_UP，再加總）。每檔回傳含出借的 `heldShares`、`heldCost`、`heldAvgCost`、`heldProfit`、`heldProfitRate`、`heldDividend`，另回傳台股合計的成本、損益、報酬率與配息。已存摘要 `assetSummary.lending` 以同一計算器與已存現股列產生相同欄位。成本或市值不可知時該檔衍生值為 null，畫面沿用現行「出借未計入損益」，合計只含現股。修改股數、券商、成本或配息都要更新預覽，更新期間沿用現行更新中提示，舊回應不得蓋過新草稿。預覽欄位不得寫入存檔內容。
- [x] 693.8 儀表板區塊標題改為「出借部位」，表格增加券商欄，欄名改為「券商現股」「該券商合計持有」。列鍵為券商加代號。出借欄顯示未還總數 L。U 大於 0 的已核對列狀態顯示「其中 U 股尚未從現股扣除」。出借市值只含計入部分，計入值為 0 時顯示「已含於現股」，不得顯示缺價。
- [x] 693.9 登錄視窗改為先選券商再選台股代號，兩者在更新既有列時鎖定。出借股數標示為「未還出借總股數」。另提供「其中尚未從現股扣除」整數欄，預設 0，旁有「全部尚未扣除」按鈕，附說明「庫存仍包含已借出的股數時填寫，現股扣除後系統會自動改算」。下方即時顯示儲存後的現股、出借、尚未扣除及該券商合計（現股＋出借−尚未扣除）。尚未扣除不得大於出借或現股。合計由儀表板 BFF 的 `POST /api/bff/dashboard/snapshots/{id}/fubon-lent-holdings/preview` 計算，請求為 `currentCashShares`、`lentShares`、`undeductedShares`，回應為 `combinedShares`，與正式列共用同一算式。該路徑須登入，不呼叫 business、不讀寫資料，數值無效回 400，不列入 9090。輸入變動即清除舊合計並忽略舊回應，試算失敗不阻擋儲存。更新既有列時以 GET 的有效值帶入。新登錄富邦以外券商時註明現股以資產快照填寫為準。切換券商或代號時重設兩項股數與錯誤，409 後沿用現行重新核對流程並保留新欄位。版本與現股取自同一券商加代號的選項。
- [x] 693.10 不改交易紀錄、可賣股數、行情來源、排程、券商介面與 SRPP。不新增券商呼叫，不觸發交易。不在 migration 或 Git 放入真實持股。
- [x] 693.11 測試使用合成資料。後端涵蓋狀態表每一列、跨券商同代號隔離、三個以上券商、停用券商、PUT 驗證與重送、部分已扣部分未扣、只扣除一部分、其他券商手動扣除後讀取與原樣儲存及重送、現股偏離後回到基準再以原股數重新確認並重送、富邦同步自動轉換與保留檔、00865B 投影三種狀態，並以真 PostgreSQL 驗證舊表升級、回填、重跑、約束及找不到富邦時失敗。BFF 涵蓋兩券商同代號、部分待核對、只有待扣除時與無登錄結果一致、歷年資產、表單與預覽，以及多券商成本加總的取整邊界、成本未知、草稿成本變更，且已存摘要與未修改草稿的預覽一致。前端涵蓋券商選擇、尚未扣除的上下限與全部按鈕、合計預覽、切換重設、409 與待扣除顯示。原只有富邦登錄的結果維持不變。

## 驗證

```bash
bash scripts/spec-check.sh
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='Fubon*Test,LatestAssetsLentHoldingTest,D238SubaccountsTest,DecisionInputCaptureAdapterTest' test
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f bff/pom.xml test
npm --prefix frontend ci
npm --prefix frontend test
npm --prefix frontend run build
docker compose -p asset-management build business-services bff frontend
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker compose -p asset-management up -d --no-deps --force-recreate bff
docker compose -p asset-management up -d --no-deps --force-recreate frontend
bash scripts/tests/schema-sql-drift-test.sh
```

business 與 BFF 的出借回應同時改版，三個服務須在同一次部署完成。出借登錄 migration 的 PostgreSQL 整合測試為 `FubonLentHoldingBrokerMigrationPostgresTest`，已由上方 `Fubon*Test` 涵蓋。部署後依使用者授權，經既有登錄功能把 00719B 富邦列的尚未扣除股數設為全部出借股數（僅限現股仍為借出前股數時），讀回儀表板、資產管理與歷年資產核對合計。

## 完成報告

- 693.1～693.12 已完成。登錄視窗合計依架構審查改由 BFF 試算端點計算，已回填 693.9。
- 規格審查三輪、架構審查三輪，問題均已修正。
- 測試：backend 指定測試、bff 全套、frontend 測試與 build 皆通過。backend 全套有 3 項失敗，皆在 `HistoryDtoJsonCompatibilityTest`，以本任務前的程式單獨執行同樣失敗，未處理。`InvestmentReportSecurityTest` 在開發期間失敗過一次，其後重跑皆通過，原因未明。
- 2026-12-23 同時部署 business-services、bff、frontend。migration 執行成功，既有登錄逐欄不變，`db/schema.sql` 已由運行中資料庫重產並通過 drift 測試。
- 依使用者授權，以既有登錄 API 設定 00719B 富邦列的尚未扣除股數，讀回後計入合計的出借為 0。
- 尚未驗證：登入後的實際畫面，以及富邦排程同步在新主鍵下的首次執行。
