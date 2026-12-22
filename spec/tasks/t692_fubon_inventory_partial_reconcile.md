# [t692] 富邦庫存單檔股數不一致時只保留該檔，其他檔照常更新

**對應 Requirements:** Requirement 90（富邦台股庫存同步）、Requirement 224（富邦確認出借部位）
**前置任務:** t544、t667
**Liquibase changeset:** 無

## 背景

富邦庫存同步每個交易日 09:05 至 13:35 共 10 輪，每輪讀取 `accounting.inventories` 與 `accounting.unrealized_gains_and_loses`，逐檔比對股數。現行 `PortfolioService.normalize` 只要有一檔不相等就拋出 `QUANTITY_MISMATCH`，`/internal/portfolio/read` 回 503，business 端整批不寫入。

2026-12-22 的 10 輪全部因 `QUANTITY_MISMATCH` 被拒，當日買進的 009826 停在 18,000 股。收盤後唯讀查詢兩支 API 均為 21,000 股。12-01 與 12-07 也各有 10 次庫存讀取 503，但當時日誌已不存在，無法確認原因碼。

12-22 究竟是哪一檔不一致已無法還原，因為日誌只記原因碼。同一次收盤後查詢另見 00719B 為 5,000 股，資料庫為 10,000 股，使用者已確認該檔於 12-22 出借 5 張，它造成當日不一致屬合理推論，並非日誌直接證實。

富邦官方帳務文件與已安裝的 2.2.9 SDK 沒有出借部位查詢。`SBL` 只是庫存列類別，實際回應也沒有借券列。出借股數仍由儀表板既有登錄人工確認，本任務不自行推定。

正確行為是一檔不一致只影響該檔，已核對一致的其他檔照常更新，並留下該檔代號。

## 要做什麼

**需求補充與驗收條件**　身為持有人，我希望富邦某一檔的兩份帳務股數暫時不一致時，其他已核對一致的持股仍更新到最新，未核對的那一檔維持原值並可查到代號。這項修訂只取代 Requirement 90 中「數量不守恆使整批 no-write」的部分。帳號、分公司、來源日期、代號、重複列、兩側集合不等、非現股、非買方、數值超界、單側為空、跨日等檢查仍使整批不寫入。

**設計補充**　不猜測哪一支 API 正確，也不改用單一來源。不一致的檔稱為保留檔。`/internal/portfolio/read` 回應新增 `unreconciledCodes`，為遞增排序且不重複的代號陣列，無保留檔時為空陣列。請求新增選填布林 `acceptUnreconciled`，只有明確為 true 才啟用保留模式並回傳此欄位，否則維持現行整批拒絕與原回應。這使舊版 business 不會收到它無法辨識的部分結果而誤刪保留檔，與兩服務的部署順序或其他 worktree 重建映像無關。委託結果路徑 `/internal/orders/read` 共用 `normalize`，其預設行為維持整批拒絕，回應也不得多出此欄位。

- [x] 692.1 `fubon-broker-service` 的 `PortfolioService.read` 接受保留模式參數，預設關閉，路由只在 `acceptUnreconciled` 為 JSON true 時開啟，非布林值依既有請求驗證拒絕。保留模式下，每檔先通過現有的身分、現股、買方與兩側股數格式檢查，之後若兩側股數不等，將代號加入 `unreconciledCodes`，不放入 `positions`。`normalize` 直接呼叫時仍拋 `QUANTITY_MISMATCH`。有保留檔而沒有任何正股數的一致檔時，仍拋 `QUANTITY_MISMATCH`。有保留檔時 `emptyConfirmed` 必為 false。
- [x] 692.2 `/internal/portfolio/read` 在保留模式有保留檔時回 200，並寫一筆 warning，內容只有原因碼 `QUANTITY_MISMATCH` 與保留檔代號。不得記錄股數、帳號、分公司或成本。
- [x] 692.3 `FubonDtos.PortfolioResponse` 新增 `unreconciledCodes`。`FubonHttpClient.readPortfolio` 固定送出 `acceptUnreconciled=true`。缺欄或 null 視為空清單。舊版轉接服務若拒絕新請求欄位，結果為讀取失敗且不寫入。`FubonInventorySyncService` 驗證代號格式、不重複、不與 `positions` 重疊、有保留檔時 `positions` 非空且 `emptyConfirmed` 為 false，兩者合計不超過 100。任一不符為 `RECONCILE_FAILED`，整批不寫入。只對 `positions` 查行情。
- [x] 692.4 `FubonInventoryWriter.replace` 接收保留檔代號，為必填參數，不留舊簽章。保留檔在富邦台股範圍內的既有列（含同代號多列）原樣保留，股數、成本、市值、配息、交易日期、排序與列識別均不變。保留檔沒有既有列時不新增。保留檔與 `positions` 重疊時拒絕並回滾。既非一致檔也非保留檔的舊列照舊刪除。保留檔的出借登錄不呼叫 `observeCashShares`，避免把未核對誤判為現股變動。總額以交易內最終持股重算，成本快取以提交後的全部持股發布。
- [x] 692.5 新增 `FubonOutcome.PARTIAL_SUCCESS`，reason 為 `SYNC_COMMITTED_WITH_HELD_POSITIONS`，用於有保留檔且已提交的批次。快取發布失敗仍優先回 `CACHE_UPDATE_FAILED`，乾跑仍回 `DRY_RUN`。`SyncResponse` 新增 `heldCodes`，無保留檔為空陣列。摘要日誌新增 `held=` 代號清單。`FubonHttpClient.readPortfolio` 收到有保留檔的成功回應時，以既有 `recordSynthetic` 記一筆 `FUBON_PORTFOLIO_READ` 錯誤，原因為 `QUANTITY_MISMATCH_HELD`，不含代號，使部分成功仍出現在 API 錯誤紀錄。
- [x] 692.6 不改排程、行情驗證、日曆、擁有者、鎖與交易邊界、資料庫結構、BFF、前端、9090 契約及 SRPP。不新增券商呼叫，不觸發交易。不以人工 SQL 補寫 009826 或其他持股，正式資料由下一個交易日的既有排程更新。
- [x] 692.7 測試使用合成資料。Python 涵蓋單檔不一致保留、其他檔照常、全部不一致拒絕、一致檔皆為零而有保留檔時拒絕、保留檔為 Margin 或 Sell 或集合不等時仍整批拒絕、`normalize` 直呼仍嚴格、未送或送 false 的請求在不一致時仍回 503、非布林值被拒、路由回應保留一致檔的 `positions[].shares` 而保留檔只有代號、warning 不含任何股數、帳號、分公司或成本。Java 涵蓋請求帶 `acceptUnreconciled=true`、缺欄相容、各項非法 `unreconciledCodes`、保留列逐欄不變、同代號多列保留、無舊列不新增、出借登錄不變、其他檔更新、總額含保留列、`PARTIAL_SUCCESS` 及快取失敗優先序，並在 `FubonSnapshotLockPostgresTest` 以真 PostgreSQL 驗證提交後重讀。

## 驗證

正式庫存只由既有排程寫入，部署後不得手動呼叫 `dryRun=false`。

```bash
bash scripts/spec-check.sh
PYTHONPATH=fubon-broker-service/src /Users/steven/.venvs/asset-management-fubon-tests/bin/pytest -q fubon-broker-service/tests
mvn -q -f backend/pom.xml -Dtest='Fubon*Test' test
docker compose -p asset-management build fubon-broker-service business-services
docker compose -p asset-management up -d --no-deps --force-recreate fubon-broker-service
docker inspect asset-fubon-broker-service --format '{{.State.Health.Status}}'
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker exec asset-bff wget -qO- http://127.0.0.1:8080/actuator/health
curl -fsS 'http://127.0.0.1:9090/api/public/market-index?market=TWSE&range=1m' | python3 -c 'import json,sys; json.load(sys.stdin)'
```

下一個交易日 09:05 後唯讀核對摘要日誌為 `SUCCESS` 或 `PARTIAL_SUCCESS`，且 009826 股數與富邦一致。

## 完成報告

- `PortfolioService.normalize` 預設仍整批拒絕。`/internal/portfolio/read` 收到 `acceptUnreconciled=true` 時才回 `unreconciledCodes`，委託結果路徑不受影響。
- `FubonInventoryWriter.replace` 對保留檔不改列、不刪列、不動出借登錄，其他檔照常替換並重算總額。結果碼 `PARTIAL_SUCCESS`，摘要日誌以 `held=` 列出代號，API 錯誤紀錄另記 `QUANTITY_MISMATCH_HELD`。
- 批次本身驗證失敗時代號未經驗證，`heldCodes` 為空。
- 富邦轉接服務測試 1,056 項通過。後端 `Fubon*Test` 668 項通過，含真 PostgreSQL 提交後重讀。規格第二輪與架構第一輪審查均通過。
- 正式庫存由下一個交易日的既有排程更新，未以人工 SQL 或手動同步補寫。
