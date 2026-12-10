# [t658] 修正富邦個股基本資料欄位驗證

**對應 Requirements:** Requirement 135（富邦個股基本資料由 Python 正規化後交給 Java 驗證）
**前置任務:** t408
**Liquibase changeset:** 無

## 背景

2026-12-10 13:49（台北時間）的 API 日誌 42322129、42322130 均由 Java 在收到個股基本資料後拋出 `SCHEMA_INVALID`。堆疊指向 `stockBasic` 的 `industry` 解析與 `[A-Z]{3}` 格式檢查。富邦的 ticker `industry` 是產業字串代碼，`securityType` 是證券別字串代碼。現有 Python adapter 依 v1 契約輸出這兩欄，但 Java 誤用只適用於 `currency` 的格式檢查。

## 要做什麼

- [x] 658.1 在 Java `FubonMarketJson.stockBasic` 使 `industry`／`securityType` 通過現有 nullable bounded text 驗證，最大長度各為 100／64。保留字串型別、去除前後空白、非空白、不含控制字元和長度限制。僅 `currency` 使用三個 ASCII 大寫字母格式。
- [x] 658.2 保留 v1 欄位集、身分、精度、日期、parser 拒收與 API error log 行為。保留內容雜湊演算法、既有排程及儲存路徑。修正侷限於 external-materials-service，無 DB、富邦 SDK、Python adapter 或對外 API 契約變動。
- [x] 658.3 測試以 adapter 的 v1 形狀送合法代碼、兩欄 null、合法幣別，驗 Java 保留兩個代碼且成功時無錯誤紀錄。個別 malformed optional 欄位應繼續拒收並記錄一次；包含 JSON number、空白、控制字元、超長與錯誤幣別。

## 驗證

```bash
mvn -q -f external-materials-service/pom.xml -Dtest=FubonScheduledMarketClientApiErrorLogTest,FubonScheduledMarketClientTest test
docker compose -p asset-management build external-materials-service
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service
curl -fsS http://127.0.0.1:9090/api/quotes | python3 -c 'import json,sys; assert isinstance(json.load(sys.stdin),list)'
```

部署後檢查容器 healthy，透過既有 token-protected ticker 查詢或用部署 JAR 的同一 Java client/parser 重放合法 v1 回應。富邦回傳跨日資料時保留 `STALE_QUERY`；同日來源尚不可用時記錄即時驗證限制，以部署產物的重放及獨立 9090 健康探測驗收。

## 完成報告

- `FubonMarketJson.stockBasic` 修正兩個欄位的幣別驗證旗標。既有 client 的回歸測試新增合法代碼、null 與十個拒收案例。
- 舊版部署 JAR 可重現 `STOCK_BASIC_SCHEMA_INVALID`。修正後四個指定測試類共 48 項通過，規格機械查核與獨立規格／架構審查均通過。
- 合併前已重建並重新建立 `external-materials-service`。容器 healthy，9090 `/api/quotes` 回傳 JSON 陣列，部署 JAR 回放確認接受 `industry=24`、`securityType=01`、`currency=TWD`。凌晨唯讀查詢回傳 `STALE_QUERY`，因此同日新鮮資料的完整驗證仍待富邦提供該交易日回應。
