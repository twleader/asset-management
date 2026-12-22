# [t694] 富邦官方 SDK 由 2.2.9 升級至 2.5.0

**對應 Requirements:** Requirement 90（富邦台股庫存同步的 SDK 隔離與雜湊固定）、Requirement 116（富邦大盤推播）、Requirement 196（個股推播）
**前置任務:** t692
**Liquibase changeset:** 無

## 背景

2026-12-23 唯讀查詢帳務時，SDK 登入訊息表示 `Fugle_Py_API 2.2.9` 只支援至 2026/12/31，並建議升級至 2.5.0。逾期未升級，庫存、行情與推播可能中斷。富邦官方下載頁於 2026-12-23 查得的最新版為 2.5.0（2026/11/05 發布），支援 Python 3.8 至 3.13。該頁沒有刊載 2.5.0 的停止支援日。

官方版本遷移資訊在 2.3.0 至 2.5.0 之間唯一的不相容變更，是期貨帳務與期貨選擇權批次委託查無資料時改回傳成功與空清單，本系統沒有使用。2.5.0 要求 `fugle-marketdata>=2.8.0rc1,<2.9`，現行固定 2.5.0rc5 不符。

`SdkGateway.abort_index_connect` 直接使用 `fugle_marketdata.websocket.client` 的 `WebSocketClient`、`AuthenticationState` 與 `auth_status`，用來中止已退役連線中不會結束的 `connect()` 迴圈。這不是公開契約，換版必須以 2.8.0 原始碼重新核對。

## 要做什麼

不得新增、匯入、包裝或呼叫任何下單、改單、撤單、圈存、匯撥、轉帳或條件單方法。SDK 內含這類方法不代表可以使用。

- [x] 694.1 `fubon-broker-service/Dockerfile` 改用 `https://www.fbs.com.tw/TradeAPI_SDK/fubon_binary/fubon_neo-2.5.0-cp37-abi3-manylinux_2_17_x86_64.manylinux2014_x86_64.zip`，wheel 檔名檢查改為 `fubon_neo-2.5.0-*.whl`。zip SHA-256 為 `22dcc0633ed9c3c77346fa27630a6d75ba74ae30426b5bd90bc59d98d389fc01`，wheel SHA-256 為 `a3779adc30a73659923b33cdde20c3616ae9b4ce408282efac9a387e641800df`。維持先驗 zip、再驗唯一 wheel、最後 `pip check` 的順序。
- [x] 694.2 `requirements.txt` 的 `fugle-marketdata` 改為 `2.8.0`。它宣告的間接相依範圍與 2.5.0rc5 相同，其他固定版本不變。
- [x] 694.3 以 2.8.0 原始碼核對 `abort_index_connect` 使用的類別、狀態值與 `connect()` 迴圈，並更新註解中的版本。行為若改變，必須保留「已退役連線能結束、不影響現用連線」的既有保證。已核對：2.8.0 的 `websocket` 目錄與正式映像內的 2.5.0rc5 逐位元相同，中止邏輯不需修改。
- [x] 694.4 `app.py` 的 `_sdk_version` 備援值改為 2.5.0。`spec/requirements.md`、`spec/design.md` 描述現行固定版本的文字同步更新。以 2.2.9 記錄的歷史實測與已完成任務檔不改寫。
- [x] 694.5 新增 `fubon-broker-service/tests/test_sdk_pins.py`，檢查 Dockerfile 的網址、檔名檢查、兩個 SHA-256、`requirements.txt` 相依版本與 `_sdk_version` 備援值彼此一致，並以語法樹確認轉接服務原始碼沒有出現交易或資金異動的 SDK 方法名稱。測試映像須一併複製 Dockerfile，使該測試在容器內也會執行。
- [x] 694.6 只記錄出借部位的查證結論，不實作。2.5.0 沒有發現出借部位的唯讀查詢：官方帳務文件沒有列出，SDK 二進位的方法名稱也沒有出借類項目。`OrderType.SBL` 是庫存與委託的「借券」類別，不能當成出借部位。
- [x] 694.7 官網 zip 內 wheel 為 5,032,739 bytes，PyPI 同名 wheel 為 5,032,713 bytes，SHA-256 為 `eba2b632b0c963d806b77dc06b4996fd4478435a7f61cc4c2dbd0fb1daa0c4c6`。2026-12-23 經使用者同意下載後離線比對，結果如下。所有 Python 檔與 `METADATA` 逐位元相同，SBOM 只差序號與時間，建置工具為 maturin 1.14.1 與 1.15.0。原生模組大小、區段配置與動態字串表相同，差異約 2.8 萬 bytes，落在 `.rodata`、`.text`、`.rela.dyn`，可讀字串只差 OpenSSL 建置時間與編譯工具路徑。這些結果符合同一版本的兩次建置，但無法逐位元證明原生程式碼來源相同。採用富邦官網套件，不改用 PyPI。
- [x] 694.8 系統資訊頁的唯讀方法清單與其 Javadoc 仍標示 2.2.9 的盤點，不在本任務改動。

## 驗證

不得在台股交易日 09:00 至 13:40 重建正式轉接服務。升級前的正式映像保留為 `asset-management-fubon-broker-service:sdk-2.2.9`。

```bash
bash scripts/spec-check.sh
docker build --platform linux/amd64 --target test -t asset-fubon-t694-test fubon-broker-service
docker run --rm --network none --platform linux/amd64 -v "$PWD:/repo:ro" -w /repo/fubon-broker-service -e PYTHONPATH=/repo/fubon-broker-service/src asset-fubon-t694-test pytest -q -p no:cacheprovider
docker compose -p asset-management build --no-cache fubon-broker-service
docker compose -p asset-management up -d --no-deps --force-recreate fubon-broker-service
docker exec asset-fubon-broker-service /opt/fubon-venv/bin/pip check
docker inspect asset-fubon-broker-service --format '{{.State.Health.Status}}'
```

部署後以唯讀路徑核對庫存、未實現損益、銀行餘額、交割、個股行情、大盤推播與個股推播。推播須在交易時段看到 SDK 訂閱確認與心跳或成交事件，非交易時段只能記為尚未驗證。

回復方式：

```bash
docker tag asset-management-fubon-broker-service:sdk-2.2.9 asset-management-fubon-broker-service:latest
docker compose -p asset-management up -d --no-deps --no-build --force-recreate fubon-broker-service
```

## 完成報告

- 轉接服務已改用官網 2.5.0 與 `fugle-marketdata` 2.8.0，zip、wheel 雜湊與 `pip check` 均通過。程式邏輯未改，只更新版本備援值與註解。
- 容器內完整測試 1,065 項通過，含新增的版本固定與唯讀邊界測試。規格第二輪與架構第一輪審查均通過。
- 2026-12-23 凌晨換上 2.5.0 後，以唯讀方式和 2.2.9 比對。庫存與未實現損益各 19 檔逐欄相同，銀行餘額、交割、日 K 與 ETF 持股內容相同，SDK 不再印出停止支援訊息。
- 個股推播與大盤推播已在夜間以獨立容器確認登入、訂閱確認與心跳。交易時段的即時行情、庫存同步、成交推播與大盤點位尚待 2026-12-23 開盤後確認。
- 兩版都有的既有現象為 MACD 個別欄位 `SCHEMA_INVALID`，以及夜間委託查詢回 `ORDER_RESULTS_FAILED`，並非本次造成。
- 升級前映像保留為 `asset-management-fubon-broker-service:sdk-2.2.9`。
