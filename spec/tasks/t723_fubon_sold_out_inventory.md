# [t723] 富邦持股全數賣出當日，庫存同步不得整批停更

**對應 Requirements:** Requirement 90（富邦台股庫存同步）、Requirement 149（富邦原生列舉正規化）
**前置任務:** t692
**Liquibase changeset:** 無

## 背景

使用者於 2026-12-31 賣出 00882 共 1,000 股。賣股待收款 16,062 元已由交割款同步寫入，庫存仍留 1,000 股。

庫存同步在 09:05 至 11:35 的 6 輪成功，12:05 起的 4 輪都是 `ACCOUNTING_FAILED`。富邦轉接服務同時記錄 4 次 `IDENTITY_SET_MISMATCH`。交割款同步讀取另一支 API，13:45 照常成功，兩者因此不同步。

2026-12-31 收盤後唯讀查詢富邦兩支帳務 API：

| 來源 | 列數 | 00882 |
|---|---|---|
| `accounting.inventories` | 19 | 有，`lastday_qty=1000`、`sell_filled_qty=1000`、整股與零股 `today_qty` 皆為 0 |
| `accounting.unrealized_gains_and_loses` | 18 | 無此列 |

其餘 18 檔兩側都有。`PortfolioService.normalize` 要求兩側集合完全相等，故任何一檔全數賣出，都會使當日其後各輪整批退回，全部富邦台股停止更新。Task 692 只放寬兩側都有該檔但股數不同的情形，未涵蓋此案例。

## 要做什麼

**需求補充與驗收條件**　身為持有人，我希望某檔全數賣出後，下一輪庫存同步就移除該檔，其他持股照常更新。

**設計補充**　庫存明確為 0，未實現損益也沒有該檔，兩側對「沒有持股」的說法一致，不屬於資料衝突。此判斷同樣適用於 `/internal/portfolio/read` 與共用 `normalize` 的 `/internal/orders/read`，與 `acceptUnreconciled` 無關。

- [x] 723.1 `fubon-broker-service` 的 `PortfolioService.normalize` 在所有列通過既有來源日期、帳號、分公司、代號、類別驗證及重複檢查後，找出只存在於 inventories 的 identity。若類別為 `Stock`，且整股 `today_qty` 與 `odd.today_qty` 皆為明確整數 0，視為已出清，不進入 `positions` 或 `unreconciledCodes`，再比較其餘集合。
- [x] 723.2 拒絕原因依下列順序判定，先符合者為唯一原因碼，任一成立都整批拒絕：
  1. inventories 為明確空 list 而 unrealized 非空：`ONE_SIDED_EMPTY`。
  2. 任一列的來源身分驗證失敗或同側重複：沿用既有原因碼。這也適用於 unrealized 為空時的 inventories 各列。
  3. 只存在於 inventories 的 `Stock` 列缺零股欄或數量格式不合法：沿用既有 `NumericError` 原因碼。
  4. 排除已出清列後集合仍不相等：unrealized 為明確空 list 時為 `ONE_SIDED_EMPTY`，否則為 `IDENTITY_SET_MISMATCH`。包含數量非 0、單側非現股、只存在於 unrealized。
  5. 兩側都有的列維持既有判斷，非現股或非買方為 `UNSUPPORTED_POSITION_TYPE`，之後才是數量與成本檢查。
- [x] 723.3 inventories 非空而 unrealized 為明確空 list，且全部列都是已出清列時，回 `emptyConfirmed=true`、`positions=[]`、`reason=EMPTY_CONFIRMED`。已出清列與雙側零股列並存、且沒有其他持股時同樣為空庫存。已出清列與保留檔並存而沒有正股數一致檔時，維持 `QUANTITY_MISMATCH`。
- [x] 723.4 business 端不改。`FubonInventoryWriter.replace` 已會移除既不在 `positions` 也不在保留清單的舊列、對該檔出借登錄呼叫 `observeCashShares(0)`，並重算總額與成本快取，與雙側零股列走同一路徑。`FubonInventorySyncService` 要求 `emptyConfirmed` 與 `positions` 是否為空一致，723.3 的回應符合此條件。
- [x] 723.5 不改回應欄位、排程、行情驗證、資料庫結構、BFF、前端、9090 契約、交割款同步及 SRPP。不新增券商呼叫，不觸發交易。
- [x] 723.6 測試使用合成資料。涵蓋已出清列加其他持股、`acceptUnreconciled` 開與關、全部出清且 unrealized 為空、與雙側零股列並存、與保留檔並存，以及 723.2 每一順位的拒絕情形，其中 unrealized 為空時單列非 0 股須為 `ONE_SIDED_EMPTY`、單列缺 `odd` 須為 `MISSING_ODD_QUANTITY`，兩側都有的 Margin 列須為 `UNSUPPORTED_POSITION_TYPE`。`/internal/orders/read` 共用路徑須有一筆含已出清列的成功案例。
- [x] 723.7 修正 00882 現有資料。下一個排程要到下個交易日，使用者已要求修正，故部署後以既有手動入口 `POST /internal/brokers/fubon/inventory-sync` 先執行 `dryRun=true`，回 `DRY_RUN` 後才執行一次 `dryRun=false`。該入口寫入內容與排程相同，仍受日曆、當日報價與快照日期檢查。乾跑失敗或已跨日時不寫入，也不以人工 SQL 補寫，改由下一個交易日排程更新並如實回報。

## 驗證

```bash
bash scripts/spec-check.sh
PYTHONPATH=fubon-broker-service/src /Users/steven/.venvs/asset-management-fubon-tests/bin/pytest -q fubon-broker-service/tests
docker compose -p asset-management build fubon-broker-service
docker compose -p asset-management up -d --no-deps --force-recreate fubon-broker-service
docker inspect asset-fubon-broker-service --format '{{.State.Health.Status}}'
```

同步後唯讀核對：最新快照沒有富邦 00882，其餘 18 檔仍在，賣股待收款 16,062 元不變。

## 完成報告

- `PortfolioService.normalize` 先排除只存在於 inventories 的零股現股列，再比對兩側集合。拒絕原因依 723.2 的順序判定。business 端未改。
- 富邦轉接服務測試 1,103 項通過。規格第二輪與架構第一輪審查均通過。
- 2026-12-31 18:47 已重建並部署 `fubon-broker-service`，容器健康，設定與憑證掛載不變。
- 723.7 於 18:47 乾跑回 `ACCOUNTING_FAILED`，未寫入。當時富邦 inventories 回成功但為空 list，unrealized 仍有 18 檔，轉接服務正確以 `ONE_SIDED_EMPTY` 拒絕。18:50 富邦資料恢復，乾跑回 `DRY_RUN`、18 檔、無保留檔，隨後正式同步一次回 `SUCCESS`。核對最新快照已無 00882，其餘 18 檔股數與成本不變、市值更新為收盤價，賣股待收款仍為 16,062 元。
