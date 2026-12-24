# [t698] 美股即時價多來源並行抓取

**對應 Requirements:** 174、175、199（美股即時行情與美股報告）
**前置任務:** t697
**Liquibase changeset:** 無

## 背景

美股盤中價目前每 2 分鐘抓一次，只有 Nasdaq 能提供成交價，Yahoo 只補今日開盤價。Nasdaq 失敗時該檔就沒有新報價。Redis 的 `redis/price-cache-monotonic-write.lua` 已會拒絕較舊的寫入。

2026-12-24 實測 CNBC 公開報價在開盤中的市場回傳精確到秒、含時區的 `last_time` 與 `curmktstatus=REG_MKT`。美股標的回傳 `realTime=true`，`source` 開頭為 `Last NASDAQ LS` 或 `Last NYSE Arca`。收盤後 `last_time` 只有日期。

## 要做什麼

- [x] 698.1 在 external-materials-service 的 `client` 套件新增 `UsLiveQuoteFetcher`，由 `PriceFetchClient.getStockPrice` 的美股分支呼叫。對每檔以 virtual thread 同時查詢下列三個來源。
  - `NASDAQ`：沿用 `UsNasdaqTransport.info` 與現有解析規則，stocks、etf 各最多查一次。
  - `CNBC`：`https://quote.cnbc.com/quote-html-webservice/restQuote/symbolType/symbol?symbols={代號}&requestMethod=itv&noform=1&partnerId=2&fund=1&exthrs=1&output=json`。使用 HTTP/1.1、禁止轉址、不帶憑證與 cookie、`User-Agent: SRPP/1.0`，逾時 8 秒，限制回應大小。只取 `FormattedQuoteResult.FormattedQuote` 唯一一筆且 `code=0`、`symbol` 相符、`currencyCode=USD`、`countryCode=US`、`realTime=true`、`curmktstatus=REG_MKT`、`source` 開頭為 `Last NASDAQ LS` 或 `Last NYSE Arca` 者。成交時間取 `last_time`，格式固定為 `uuuu-MM-dd'T'HH:mm:ss.SSSXX`，只有日期即拒絕。不使用 `ExtendedMktQuote`。
  - `YAHOO`：`https://query2.finance.yahoo.com/v8/finance/chart/{代號}?interval=1d&range=1d`，沿用 curl 子程序並加上 8 秒上限，不重試。核對 `meta.symbol`、`meta.currency=USD`，成交價取 `meta.regularMarketPrice`，時間取 `meta.regularMarketTime`。
- [x] 698.2 每個來源最多 8 個並行請求。每檔整體上限 12 秒（含等待名額），逾時的來源取消並略過，curl 子程序也要終止。呼叫端中斷時停止全部查詢、保留中斷旗標並回傳空值。單一來源的例外只記錄代號、來源與例外類別，不影響其他來源。
- [x] 698.3 每個來源各自通過相同條件：代號合法、價格為正、成交時間在紐約正常交易時段內（09:30 起，不含收盤時刻，含提早收盤日）、為交易日且與 `TradingDateResolver` 一致、不在未來且距今不超過 300 秒，且驗證當下也在該交易日的開盤時刻（含）至 `UsSessionTimes.scheduledClose`（不含）之間。三個來源結束或逾時後，以同一個最新時刻對各來源重驗交易時段與時效。不合格時回傳空值，Redis 原值與時間不變。測試涵蓋 16:00 一般收盤、13:00 提早收盤（13:01 收到 12:59 的 Yahoo 成交須拒絕），以及等待來源期間跨過收盤。
- [x] 698.4 選擇規則：`NASDAQ` 與 `CNBC` 取成交時間較新者，相同時取 `NASDAQ`。兩者都不合格才用 `YAHOO`。價格、成交時間、交易日與 `source` 必須來自同一筆，不得混搭。
  - 補充欄位只在同輪、同交易日的合格來源間補齊。昨收依序取 NASDAQ、YAHOO、CNBC。成交量與名稱亦同，因 CNBC 的成交量可能不是全市場數字。今日開盤價依序取 YAHOO、CNBC。買賣價只取 NASDAQ。最高與最低取各來源及採用價的最大與最小值。CNBC 的 0 視為缺值。Yahoo 的昨收取 `meta.chartPreviousClose`。
  - Yahoo 今日開盤價在其成交價不合格時仍可作補充，條件是代號、幣別正確且該日線日期等於採用的交易日。
  - 漲跌與漲跌幅由採用價與昨收計算。沒有昨收時留空，不補零。
- [x] 698.5 寫入沿用 `PriceCacheWriter.write` 與 `redis/price-cache-monotonic-write.lua`，兩者不改。新增測試證明較新的 CNBC 成交寫入後，較舊的 Nasdaq 或 Yahoo 成交回傳 `REJECTED_STALE` 且 Redis 內容不變。
- [x] 698.6 `PricePoller.scheduledUsIntradayUpdate` 的 cron 改為 `0 * 9-16 * * MON-FRI`（America/New_York）。同步 bff `SchedulePublicBffController` 的美股個股排程說明與 cron、`StockAlertView.vue` 的美股頻率文字、`spec/steering/tech.md` 的美股列、相關註解與測試。英股維持每 2 分鐘。
- [x] 698.7 `UsTacticalPlanEvidence.compare` 的主要行情來源改為接受 `NASDAQ` 與 `CNBC`，`primaryFeedIds` 寫入實際來源。`UsTacticalEvidenceCapture` 封存的 `US_QUOTE_CROSSCHECK` 來源描述依同一來源寫為 `NASDAQ_AND_CBOE_PRICE_AND_VOLUME_REVIEW` 或 `CNBC_AND_CBOE_PRICE_AND_VOLUME_REVIEW`，既有證據不回寫。`YAHOO` 與其他來源仍回傳 null。時效、時間差與 Cboe 條件不變。
- [x] 698.8 `scripts/generate-srpp-formula-v3.py` 的來源清單加入 `UsLiveQuoteFetcher.java`，位置接在 `PriceFetchClient.java` 之後，重新產生 V3 的三份檔案。
- [x] 698.9 SRPP 端 `scripts/us_quote_pair.py`、`scripts/us_report_preflight.py`、`scripts/verify_srpp_us_report_calculations.py` 同步。無時區的寫入格式接受三個來源名稱，仍要求美股、LIVE、未收盤與代號相符。只有 `NASDAQ` 與 `CNBC` 可與 Cboe 比對並標記 `VERIFIED`。更新 `docs/US_REPORT_EVIDENCE.md`，再重建執行契約與規則包。
- [x] 698.10 資產端同步 `policy_manifest.json`、`d201-registration.sql`、`report-same-input-golden.json` 與 `report-long-short-exit-golden.json`。
- [x] 698.11 不變的範圍：9090 路由、回應欄位、OpenAPI 與 Swagger，資料庫結構，`NASDAQ_REDIS_CLOSE` 標籤，完成日三方價基，投資規則。不得呼叫任何券商下單功能，不得規避網站的機器人驗證，Cboe 不由資產端抓取。
- [ ] 698.12 測試與獨立審查通過後，兩專案各自 commit、no-ff 合併、推送。先以新增方式登錄規則包，再從乾淨 main 重建 external-materials-service、business-services、bff 與 frontend，並確認警示頁顯示美股每分鐘、英股每 2 分鐘。

## 驗證

```sh
S=/Users/steven/Project/SRPP/.claude/worktrees/great-brattain-b50067
export SRPP_RELEASE_WORKTREE="$S"
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
bash scripts/spec-check.sh
$M -o -f external-materials-service/pom.xml package
$M -o -f backend/pom.xml -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest,UsReport*Test,UsTactical*Test' package
$M -o -f bff/pom.xml package
(cd frontend && npm run build)
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
(cd "$S/scripts" && python3 test_us_quote_pair.py && python3 test_us_report_preflight.py && python3 test_verify_srpp_us_report_calculations.py)
```

開盤後以 `curl -s 'http://127.0.0.1:9090/api/quotes?market=美股'`（市場名稱須 URL 編碼）連續讀取，確認同一代號的 `updatedAt` 只增不減，`source` 為三者之一。
