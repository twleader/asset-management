# [t703] 行情服務的業務流程改依賴來源介面

**對應 Requirements:** 9、31、225（外部行情與架構符規）
**前置任務:** t702
**Liquibase changeset:** 無

## 背景

external-materials-service 的 `service` 與 `controller` 仍有約 30 個檔案直接引用 `client` 套件的具體類別或其內嵌資料型別，`MarketDataFetchService` 還自行建立 `HttpClient` 與 curl 子程序。

## 要做什麼

- [x] 703.1 `com.steven.assets.externalmaterials` 之下的 `service`、`controller`、`config`、`model` 不得引用 `client` 套件，也不得使用 `java.net.http`、`ProcessBuilder`、`HttpURLConnection`。新增架構測試逐檔掃描主程式原始碼，涵蓋 import 與完整類別名稱兩種寫法。唯一例外是組裝入口 `com.steven.assets.fubonhistoricalbackfill.FubonHistoricalBackfillApplication`，它不在上述套件內。
- [x] 703.2 每個來源依使用端需要定義窄介面於 `service/port`，由原 client 實作。使用端涵蓋：`ClosePersister`、`CommodityPricePoller`、`DividendPersister`、`EtfNavPoller`、`ExchangeRatePoller`、`ExistingTwLiveQuoteProvider`、`FubonTwLiveQuoteProvider`、`HistoricalBackfillService`、`IntradaySessionQueryService`、`IntradayTickRefresher`、`KrStockPoller`、`NewsPoller`、`StockFundamentalPoller`、`UsValuationDerivationScheduler`、`InternalPriceController`、`TreasuryYieldController`，以及架構測試找出的其餘檔案。既有 port 能滿足時沿用，不重複新增。
- [x] 703.3 使用端用到的資料型別（例如 `PriceFetchClient.HistoricalBar`、`IntradayBar`、`TickBar`、`KrIntradayQuote`、`TwOfficialCloseClient.OfficialClose`、`EtfNavFetchClient.EtfNav`、`NewsRow`、`FxSpotQuote`、`FxSourceEvidence`）移到 `model` 套件，欄位、順序、JSON 名稱與雜湊計算結果不變。只移純資料與純計算，帶有設定注入、檔案讀取或權杖存取的類別不得移入 `model`。
  - `FubonMarketConfigState` 與 `FubonSharedTokenReader` 留在 `client`。`FubonHistoricalBackfillRunner` 改依賴既有的 `FubonMarketAccess.unavailableReason()`。`ApiErrorLogDiagnosticRenderer` 的權杖遮蔽與 `FubonScheduledMarketTokenFilter` 的權杖比對各依賴 `service/port` 的窄介面，由 `client` 實作。權杖不得寫入日誌、例外訊息或回應，比對方式與開關語意不變。
- [x] 703.4 `KrIntradayFetchClient`、`MarketSnapshotFetchClient`、`MaCrossSnapshotClient` 位於 `service` 且只做組合運算，留在原套件，改依賴介面。直接對外連線者移到 `client`。`ProcessGdriveUploader` 移到 `client`，介面 `GdriveUploader` 移到 `service/port`。
- [x] 703.5 `MarketDataFetchService` 的 HTTP 與 curl 呼叫抽成 `MarketDataTransportPort`，實作 `MarketDataHttpTransport` 置於 `client`。網址、標頭、逾時、短 User-Agent、crumb 流程、重試次數、快取期限與錯誤降級逐項不變。
- [x] 703.6 `TreasuryYieldController` 改委派 service，不直接持有來源。內部端點路徑、參數與回應不變。
- [x] 703.7 不改排程、Redis key 與 TTL、SQL、資料選擇規則、日誌層級語意與富邦唯讀邊界。不新增外部呼叫。Spring 注入在每個介面只有一個實作，有多個實作者以 `@Qualifier` 明確指定。
- [x] 703.8 `HistoricalBackfillService`、`ClosePersister`、`DividendPersister`、`PriceFetchClient` 等列於公式 V3 來源清單。從已綁定檔案移出的型別，新檔案加入同一清單。V3 於所有任務完成後統一產生一次。

不在本次範圍：`service` 套件內以 `JdbcTemplate` 或 `StringRedisTemplate` 實作的持久化類別維持原位。

## 驗證

```bash
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -f pom.xml -pl external-materials-service -am test
grep -rnaE 'externalmaterials\.client\.|java\.net\.http|ProcessBuilder' external-materials-service/src/main/java/com/steven/assets/externalmaterials/{service,controller,config,model}   # 應無程式碼引用
```

部署後確認服務 healthy、啟動日誌無 bean 錯誤、9090 的 `/api/quotes`、`/api/public/market-index`、`/api/public/commodity-prices`、`/api/public/exchange-rate/usd-twd` 回傳非空資料。不呼叫會觸發外部抓取的重新掃描端點。

## 完成報告

2026-12-25 完成 703.1–703.8。

- 新增 20 個 port。兩個匯率來源共用 `BankFxSpotSourcePort`，以 `@Qualifier` 指定。
- `ExternalSourceArchitectureTest` 檢查引用方向，`ExternalSourceWiringTest` 檢查每個注入點對到唯一元件，`MarketDataHttpTransportTest` 逐項比對標頭、逾時、權杖與 curl 參數。
- V3 來源清單新增 11 筆，沒有移除。
