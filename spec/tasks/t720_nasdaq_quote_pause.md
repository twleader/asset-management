# [t720] Nasdaq 連續失敗時暫停盤中即時報價請求

**對應 Requirements:** Requirement 174、175、199（美股即時行情與美股報告）
**前置任務:** t698
**Liquibase changeset:** 無

## 背景

`UsLiveQuoteFetcher` 盤中每分鐘對每檔美股查詢 Nasdaq、CNBC 與 Yahoo。2026-12-26 起 Nasdaq 接受連線但不回應請求，每檔等到整體上限 12 秒才取消，每小時約 900 次來源失敗。系統沒有任何暫停機制。正確行為是連續失敗後暫停，定時以單一請求試探，恢復後自動接回。

`UsNasdaqTransport.java` 與 `UsLiveQuoteFetcher.java` 的雜湊綁在 SRPP 公式目錄 V3（`scripts/generate-srpp-formula-v3.py`）。`srpp_policy_registry` 只能新增，改動這兩支檔會使現行規則包失效，所以必須在外層實作。

## 要做什麼

- [x] 720.1 在 `external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/` 新增 `NasdaqQuotePause.java`，為套件內可見的 `final class`，繼承 `java.net.http.HttpClient` 並持有被委派的 client 與 `java.time.Clock`。所有存取方法、`send` 與帶 push promise 的 `sendAsync` 直接委派。只有兩參數 `sendAsync` 在主機為 `api.nasdaq.com` 且路徑以 `/info` 結尾時套用暫停，其餘直接委派。
- [x] 720.2 狀態以同一把鎖保護：連續失敗數、目前暫停長度、可再試時刻、是否有試探進行中。連續失敗 5 次開始暫停 5 分鐘。期滿後同時只放行一個試探。試探失敗時暫停長度加倍、上限 60 分鐘。任何正常回應都清除暫停並歸零計數。暫停後才完成的舊請求若失敗則忽略。
- [x] 720.3 判定規則。HTTP 403、429 與 500 以上為失敗，其他 HTTP 狀態為正常回應。future 以 `IOException`（含 `HttpTimeoutException`，並拆開 `CompletionException`）結束為失敗。以 `CancellationException` 結束且自送出起達 8 秒為失敗，未達 8 秒為中性。其他例外為中性。中性結果不改變計數與暫停長度，但必須釋放試探名額。委派的 `sendAsync` 直接拋出例外時也必須釋放試探名額。
- [x] 720.4 回傳給呼叫端的必須是委派 client 的原始 future，確保 `UsNasdaqTransport` 的取消能中止實際請求。被暫停擋下時回傳以 `IllegalStateException("NASDAQ_QUOTE_PAUSED")` 完成的 future，不得呼叫委派 client。
- [x] 720.5 開始或延長暫停時記錄一次 WARN（含分鐘數），恢復時記錄一次 INFO。不記錄回應內容或例外訊息。
- [x] 720.6 在同一檔內加入巢狀 `@Configuration`，提供 `@Bean @Primary` 的 `UsNasdaqTransport`，內含以 `UsNasdaqTransport.newClient()` 與系統 UTC 時鐘建立的裝飾器。既有 `@Component` 保留。測試須以 Spring context 證明同時註冊兩者時，注入到的是帶裝飾器的 bean。
- [x] 720.7 不得修改 `UsNasdaqTransport.java`、`UsLiveQuoteFetcher.java`、`UsPriceBasisSources.java`、`NasdaqDividendCalendarClient.java` 與公式目錄產物。不得修改 User-Agent 或規避機器人防護。不改 API、資料表、排程、`backend`、`bff` 與 `frontend`。不得新增任何下單功能。
- [x] 720.8 新增 `NasdaqQuotePause` 的單元測試，使用可調時鐘與替身 client，不連網。涵蓋：第 5 次失敗才暫停、期間零委派、期滿只放行一個試探、試探失敗加倍至 60 分鐘上限、恢復後歸零且重新需要 5 次失敗、404 歸零、403／429／503 計入、8 秒前後取消的差別、中性試探釋放名額、舊請求晚到失敗不延長、晚到成功即恢復、`/historical` 與 CNBC 在暫停時照常委派且結果不影響狀態、取消會傳到委派的 future。另以真實 `UsNasdaqTransport` 與 `UsLiveQuoteFetcher` 驗證暫停中仍採用 CNBC 報價且不再呼叫 Nasdaq。

## 驗證

```bash
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl external-materials-service -am test -DextraArgLine=-Dnet.bytebuddy.experimental=true
python3 scripts/generate-srpp-formula-v3.py --srpp-root /Users/steven/Project/SRPP-main --check
docker compose -p asset-management build --no-cache external-materials-service
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service
docker logs --since 10m asset-external-materials-service 2>&1 | grep -E "Nasdaq.*(暫停|恢復)|報價來源失敗 [A-Z]+ NASDAQ"
```

盤中部署後若 Nasdaq 仍無回應，數分鐘內應出現一次暫停紀錄，其後 NASDAQ 失敗紀錄大幅減少，9090 `GET /api/quotes` 的美股報價仍持續更新。

## 完成報告

2026-12-29 完成。新增 `NasdaqQuotePause` 與 21 個測試，公式目錄綁定的來源檔未修改，V3 檢查維持 `e79938ae9b87`。external-materials-service 測試 1,142 個，零失敗、零錯誤、零略過。Codex 規格審查與架構審查都在第一輪 PASS。

23:31 盤中部署。部署前 10 分鐘有 150 筆 NASDAQ 失敗紀錄。部署後 23:31:58 暫停 5 分鐘，23:37:11 試探失敗後改為暫停 10 分鐘，23:32 至 23:40 只有試探造成的 1 筆失敗。盤中輪詢的 15 檔美股持續由 CNBC 更新，CNBC 與 Yahoo 沒有失敗紀錄。Nasdaq 尚未恢復，因此自動恢復只經測試驗證，未在實際環境發生。
