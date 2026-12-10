# [t659] 富邦出借股數列入儀表板持有與市值

**對應 Requirements:** Requirement 224（富邦台股出借中的部位列入總持有）
**前置任務:** t352
**Liquibase changeset:** v1.175.0-fubon-lent-holdings.sql

## 背景

富邦的 Python Neo 帳務介面未公開出借方餘額。股票出借後，券商現股餘額可以小於持有人的經濟部位。此任務讓持有人登錄已確認的未還部位，供儀表板估值。

## 要做什麼

- [x] 659.1 以 idempotent Liquibase migration 建立 `fubon_lent_holding`。欄位 `snapshot_id bigint NOT NULL` 外鍵指向 `asset_snapshot(id)` 並隨快照刪除、`stock_code varchar(20) NOT NULL` 為台股代號、`lent_shares bigint NOT NULL` 與 `reference_cash_shares bigint NOT NULL` 為 0 至 9,999,999,999、`confirmed_at timestamptz NOT NULL`、`revision bigint NOT NULL` 為正數、`requires_reconfirmation boolean NOT NULL DEFAULT false`，複合主鍵 `(snapshot_id, stock_code)`。零為已確認清零，保留版本避免過時操作復活餘額。成功的富邦現股同步在同一快照 row lock 下，當該檔現股和確認基準不同時將 requires_reconfirmation 轉為 true 並遞增 revision。同步只更新這個核對狀態，保留使用者確認事實。股數回到舊基準時不得清除該狀態，只有新的持有人確認可以清除。
- [x] 659.2 業務端提供 authenticated tenant 的 GET 與 PUT `/api/snapshots/{id}/fubon-lent-holdings`，儀表板前端經同名 BFF `/api/bff/dashboard/snapshots/{id}/fubon-lent-holdings`。PUT 傳 `stockCode, lentShares, expectedCashShares, expectedRevision`，初次請求版本為 0。現股基準只讀同快照富邦台股同代號的全部有效現股，加總缺列為 0。要求最新快照和已知台股代號。先鎖快照再讀出借紀錄，重驗 owner、最新快照及兩個 expected 值。相同值的安全 retry 可返回現行紀錄。過期快照或任一前提不同為 409；PUT 鎖定及核對時若 requires_reconfirmation 為 true，保留版本檢查，成功儲存可清除該旗標，輸入錯誤為 400，跨 owner 走既有 404／403 策略。所有券商操作維持既有唯讀行為，無新外部資料呼叫。
- [x] 659.3 GET 返回逐檔代號、名稱、確認時現股、目前現股、已登錄出借股數、版本、確認時間、有效補計股數、快照估值及分類/期別。當現股基準吻合且未標為待核對時採認正的出借股數，與原庫存無關且只加一次。現股股數變動時保留紀錄、有效補計為零並標示待核對，包含全數／部分還券。尚未確認的差量不做推論。用既有正的快照收盤價，不讀外部行情；同標的兩種部位沿用同一分類規則與 override。無可用行情要顯示估值待確認並使用 null。
- [x] 659.4 儀表板明示現股、出借與合計，讓使用者可新增、修正及清零，顯示現股變動與價格無法取得。儀表板股票持股、市值、資產總計與資產配置的債券或股票桶要由 BFF 加上同一筆估值，既有 live overlay 不得抹去補計。每個用到補計的回應，BFF 逐檔比對實際用於該回應的現股及估值來源與出借投影的當下富邦現股股數，資料不足或不一致時不得相加，標示待核對。歷史或趨勢來源沒有可比對的逐券商股數時，沿用原序列並單獨顯示出借補計，禁止以不同讀取批次相加。合計估值單獨展示，原現股的股數、平均成本、損益及報酬率維持同一原始基礎；出借部位無成本與損益資料，合計平均成本、損益與報酬率應顯示未提供，不得把新增的市值併入任何既有損益公式。已選歷史快照可讀、不可寫。交易紀錄、可賣股數、富邦 SDK DTO、9090、SRPP 計算與舊快照無紀錄時的行為不變。
- [x] 659.5 部署驗收後，依私有操作紀錄補登使用者確認的未還餘額。須先核對 owner、最新快照、代號及同券商現股基準，持倉基準若變更則暫停這筆入帳。以發布版本讀回出借、現股、合計及估值。任何真實使用者交易與部位不得寫進 Git 或 migration。

## 驗證

執行 backend、BFF 與 frontend 既有相關測試，另以回歸案例驗證合成案例的 2,000 股現股加 3,000 股出借、其他券商另有 700 股、不重複入帳、部分還券、全還、整個部位已出借、還券後現股數先變再變回、GET 與同步交錯、現股與合計損益含交易的顯示口徑、重試、錯 owner、兩個競爭更新、未知價格與無出借紀錄的舊快照。重建生產服務後查 readback 的持股和分類總值。重產 `db/schema.sql` 並執行 `bash scripts/tests/schema-sql-drift-test.sh`。

```bash
mvn -q -f backend/pom.xml -Dtest=FubonLentHoldingServiceTest,FubonLentHoldingControllerTest,FubonInventoryWriterTest,FubonSnapshotLockPostgresTest,FubonConfiguredOwnerSnapshotPostgresTest test
mvn -q -f bff/pom.xml test
npm --prefix frontend test
npm --prefix frontend run build
docker compose -p asset-management build business-services bff frontend
# 依 run-stack 指引逐一重建，business-services healthy 後才驗 BFF 恢復。
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker compose -p asset-management up -d --no-deps --force-recreate bff frontend
bash scripts/tests/schema-sql-drift-test.sh
```

## 完成報告

- 規格及架構獨立複審均通過。後端焦點測試及 API 狀態測試通過，BFF 全套 1,114 項中 10 項跳過、無失敗，前端 226 項加 11 項 Dashboard 專項測試通過，三服務映像均成功建置。
- 正式服務已重建，Liquibase 變更集已執行，schema 逐位元查驗通過。依使用者已確認的私有餘額，以已登入儀表板登錄並回讀確認。富邦現股、出借與全券商合計分別展示，債券市值補計已核對。既有 9090 查詢回應 JSON，出借路由僅開放登入後的 Dashboard。
