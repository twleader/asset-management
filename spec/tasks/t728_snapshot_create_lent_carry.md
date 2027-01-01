# [t728] 新增快照沿用出借登錄，歷年各列加計自己的出借市值

**對應 Requirements:** Requirement 224（富邦台股出借中的部位列入總持有）
**前置任務:** 無
**Liquibase changeset:** v1.186.0-carry-lent-holding-to-latest-snapshot.sql

## 背景

出借登錄存在 `fubon_lent_holding`，主鍵為 `(snapshot_id, broker_id, stock_code)`。儀表板、管理資產頁、歷年資產最新列與 `GET /api/assets/latest` 都以最新快照的 id 讀取。

`AssetService.createSnapshot` 建立新快照時只寫入存款、基金與股票，沒有帶入出借登錄。新快照成為最新一筆後，出借部位就從所有畫面消失，總資產也少算。2026-12-31 換日只改既有快照的日期，id 不變，所以不受影響。

2027-01-01 查證：owner 1 的快照 15（2026-12-31）有 00865B、00719B 兩筆登錄，各出借 5,000 股。使用者新增快照 37（2027-01-01）後，快照 37 沒有任何登錄，兩檔的現股股數與快照 15 相同。

另外，歷年資產與儀表板趨勢只替最新一列加計出借。新增快照後，快照 15 不再是最新列，其台股市值也改為不含出借，使用者因此看到兩列都少算。只修復最新列會讓 2027-01-01 多出約 418,900 元的假增加金額（2026-12-31 收盤價 00865B 51.45、00719B 32.33，各 5,000 股）。

正確行為：有出借登錄的快照，無論是否為最新一列都要加計自己的出借市值。出借是持續中的事實，新增較新的快照不代表已還券，登錄必須沿用。

## 要做什麼

- [x] 728.1 `FubonLentHolding` 新增方法 `carryTo(Long snapshotId)`，回傳新物件：券商、代號、`lentShares`、`referenceCashShares`、`undeductedShares`、`confirmedAt`、`revision`、`requiresReconfirmation` 全部原樣複製，只換 `snapshotId`。不得把 `confirmedAt` 改成現在，因為使用者沒有重新確認。
- [x] 728.2 `AssetService` 注入 `FubonLentHoldingRepository`。`createSnapshot` 儲存新快照後，若鎖定的 `previousLatest` 不為 null，且新快照日期晚於 `previousLatest` 的日期，就以 `findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(previousLatest.getId())` 讀取登錄，將 `lentShares` 大於 0 的每筆以 `carryTo` 複製到新快照並儲存。複製與建立快照在同一交易，任一失敗就全部回復。
  - 新日期可晚於今天，仍須沿用。新增較舊日期的快照不沿用。
  - 不比對新快照的現股股數，也不寫入待核對旗標。是否補計仍由既有的 `FubonLentHoldingConfirmation.resolve` 在讀取時判定，不得修改該方法。其規則為：
    - 已存的 `requiresReconfirmation` 為 true 時一律待核對，股數變回基準也不恢復，須由使用者重新確認。
    - 現股等於確認基準時，補計 `lentShares - undeductedShares`。
    - `undeductedShares` 大於 0 且現股等於確認基準減 `undeductedShares` 時，視為券商已扣除，補計全部 `lentShares`。
    - 其他股數差異暫停補計。因為未寫入旗標，之後現股重新符合上述條件就會恢復。
  - 前一筆快照的登錄不得修改或刪除。
  - `createSnapshot` 第一個 DB 操作仍是 `lockLatestForOwner`。
- [x] 728.3 新增 `backend/src/main/resources/db/changelog/changes/v1.186.0-carry-lent-holding-to-latest-snapshot.sql` 並註冊於 `db.changelog-master.yaml` 末尾。內容為單一 `INSERT ... SELECT`：逐 owner 取日期最大的快照，若該快照沒有任何登錄，就從同 owner 日期次大的快照複製 `lent_shares > 0` 的列，欄位全部原樣保留，並加 `ON CONFLICT DO NOTHING`。次大的快照沒有登錄時不得再往前找。不得 UPDATE 或 DELETE，不得跨 owner。重複執行不得產生變動。
- [x] 728.4 測試：
  - 擴充 `AssetServiceTest`：較新日期會沿用並保留全部確認欄位、`lentShares` 為 0 的列不沿用、較舊日期不沿用、沒有前一筆快照時不查登錄。另驗證沿用後經 `resolve` 的結果：現股已扣除全部待扣股數時補計全部出借，`requiresReconfirmation` 為 true 時即使現股等於基準仍待核對。
  - 擴充 `TransitProcessingLifecyclePostgresTest` 或新增同型的 PostgreSQL 測試：以真實外鍵驗證新增較新快照後兩筆快照各有登錄、其他 owner 不受影響，並直接執行 728.3 的 SQL 檔兩次，確認只補最新且沒有登錄的快照、第二次零變動、次大快照沒有登錄時不往前找。
  - 直接以建構子建立 `AssetService` 的既有測試補上新參數。
- [x] 728.5 BFF `bff/src/main/java/com/steven/assets/bff/common/LatestLentHistory.java` 改名為 `LentHistory`（測試類同步改名），改為逐列處理。呼叫端為 `AssetHistoryService.history()` 與 `DashboardPanelService.trend()`。
  - 讀取：對每列呼叫既有 `SnapshotReads.lentHoldings(client, id)`，沒有有效部位時該列不做其他讀取；有部位才讀 `/api/snapshots/{id}`，再用 `LentHoldings.historyValues(row, loans, detail)`。最多 4 列並行，結果保持原列順序。所有列共用一個既有的五秒時限（`optionalBudget`），從開始讀取起算，不是每列各五秒，因為趨勢面板的整體時限只有二十秒。到期時保留已完成的列、取消其餘讀取，並在未完成或尚未開始的有效 id 列標 `lentWarning`、維持原值。401／403／404 原樣傳遞，其他錯誤只在該列標 `lentWarning`。缺 id 的最新列標 `lentWarning`，缺 id 的舊列略過。
  - `editable` 必須為 true 的檢查只用於最新列。舊快照的 `editable` 固定為 false，不得因此標警示或略過。
  - 套用：有 `lentValue` 的列以回傳值取代原值，並重算該列 `investmentRate`。該列或其前一列有 `lentValue` 時，以兩列最終的 `totalAssets` 重算該列 `increase` 與 `increaseRate`，沒有前列時兩者為 null，前列總額為零時 `increaseRate` 為 null。其他列的既有值不得變動。
  - 最新列沒有 `lentValue` 時，在舊列都套用完成後才執行 `LiveAssetsOverlay.applyToLatest`。最新列有 `lentValue` 時不再套即時覆蓋，也不得把即時總額與出借快照估值相加。
  - 任一列讀取失敗時，趨勢面板加入既有的 `LENT_HOLDINGS_UNAVAILABLE` 警示，同一警示最多一次。
- [x] 728.6 BFF 測試：改名後的共用元件測試與 `AssetHistoryServiceTest` 涵蓋兩列都有出借且增加金額不含假增減、只有舊列有出借時最新列的增加金額以含出借的前列計算、舊列 `editable` 為 false 仍加計、舊列讀取失敗只標該列、沒有登錄的列原值不變、超過 16 列且部分來源永不回應時仍在共用時限內返回並保留已完成列與列序、401／403／404 原樣傳遞。`DashboardTrendLentTest` 涵蓋趨勢面板同值與單一警示。
- [x] 728.7 `frontend/src/views/AssetHistoryView.vue` 已逐列顯示 `lentValue` 與 `lentWarning`，不需修改。檢查 `frontend/src/views/DashboardView.vue` 趨勢圖的出借說明，若只判斷最新列，改為依選取列的 `lentValue`／`lentWarning` 顯示。
- [x] 728.8 不改 API 路徑、business 回應格式、表結構、資料庫存檔的快照總額與 9090 契約，不新增任何券商寫入或交易路徑。

## 驗證

```bash
bash scripts/spec-check.sh
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='AssetServiceTest,*Lent*Test,TransitProcessingLifecyclePostgresTest,RedisHoldingCostCacheAdapterTest,PortfolioAdviceServiceCurrentAllocationTest' -Dsurefire.failIfNoSpecifiedTests=false test
```

```bash
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f bff/pom.xml -Dtest='*Lent*Test,AssetHistory*Test,Dashboard*Test' test
```

部署時從 main worktree 以 `-p asset-management` 重建並重新建立 `business-services` 與 `bff`，有改前端時也重建 `frontend`。唯讀確認快照 37 有兩筆登錄、快照 15 的兩筆不變，歷年資產的 2026-12-31 與 2027-01-01 兩列台股都加計出借市值。依 `db/schema.sql` 檔頭指令重產該檔，並確認漂移檢查回 0：

```bash
bash scripts/tests/schema-sql-drift-test.sh
```

## 完成報告

2027-01-01 完成實作、部署與驗收。

- 實作依規格完成。`LentHistory` 由最新列往舊列讀取，避免舊列卡住時占滿並行名額而影響最新列，套用順序不變。
- 指定測試 backend 115 個、bff 158 個全過。bff 全套 1,288 個無失敗、略過 10 個。前端 286 個全過，`vite build` 成功。
- backend 全套 4,607 個中有 1 個失敗、略過 10 個。失敗的是 `FubonInventorySyncSchedulerTest` 中寫死 2027 年日期的案例，在未修改的 `51aa96ff` 上同樣失敗，與本任務無關，未在此修正。
- Codex 規格審查第 2 輪 PASS，架構審查第 1 輪 PASS。
- 合併前部署（13:42，Asia/Taipei）：由功能分支建置 `business-services`、`bff`、`frontend`，並以 main 的設定重新建立容器，皆正常運作，啟動無 ERROR。
- 正式資料唯讀核對：快照 37 補上兩筆登錄，快照 15 的兩筆不變。以部署的 BFF 程式讀取正式資料，2026-12-31 台股為 10,825,980.10、2027-01-01 為 10,825,980.00，各含出借 418,900，兩列增減為 -0.10，更早各列沒有變動。
- 資料表結構未變，`db/schema.sql` 漂移檢查通過，不需重產。
- 瀏覽器登入工作階段已失效，未以登入畫面核對。
