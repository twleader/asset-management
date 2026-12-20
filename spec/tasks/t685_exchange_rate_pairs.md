# [t685] 匯率查詢支援台幣、美元、日圓、韓圓、人民幣雙向歷史

**對應 Requirements:** Requirement 10（查詢）、36（導覽）、42（手動下載與既有排程）
**前置任務:** t306、t512
**Liquibase changeset:** v1.178.0-exchange-rate-precision.sql

## 背景

/exchange-rate 只查 USD/TWD。資料庫現有 exchange_rate_history 以 currency、rate_date 唯一，buy_rate、sell_rate 可空 numeric(10,4)。來源韓圓現金價有五位小數且即期為零，現行非美元歷史優先現金會使日圓及人民幣混入不同基礎。

## 要做什麼

- [x] 685.1 既有表兩個買賣欄以冪等 migration 擴為 numeric(11,5)，維持六位整數容量、可空、唯一鍵、既有值與憑證，同步 JPA，USD 四位數值與查證不變。只存每外幣一單位折合台幣的原始日價，無合成列。新增可空 quote_basis varchar(8)，僅許 SPOT、CASH 或 null，記錄外部來源實際欄位類別，舊列一律 null，不從幣別猜測。先讓 business 套用 migration 再部署寫入者。同一 migration 僅將 app_feature 的 code=/exchange-rate 且 display_name=台幣兌美元 改名「匯率查詢」，保留權限、排序和自訂名稱。同步 DataInitializer 新種子及排程列表的頁名、來源說明。
- [x] 685.2 external-materials-service 沿用 collectTrackedCurrencies，除 USD、基金非台幣外固定加 JPY、KRW、CNY，讓既有啟動補十年與收盤更新涵蓋各幣。JPY/CNY 用 FinMind TaiwanExchangeRate spot_buy/spot_sell，盤中沿既有台銀、兆豐即期。KRW 僅用同來源歷史 cash_buy/cash_sell 保留五位，跳過盤中即期及手動即期寫入，以資料日為準。新增三幣只收代碼相符、成對正值且買小於賣，保留 USD 含憑證、暫定中間價和其他基金幣原行為。收盤對新增三幣重取最近五天補缺，不新增排程。每次啟動後，三幣各自獨立強制重取近十年，不受已存最早日及其他股票補缺阻擋，失敗隔離。三幣各寫入路徑以同一 upsert 原子保存實際選用的來源欄位類別（即期 SPOT，現金 CASH）和買賣兩值，無依據的覆寫必清除來源類別。回補失敗或部分缺漏保留舊列，不替未確認資料補標。不得直連券商或交易。
- [x] 685.3 新增登入頁 /api/bff/exchange-rate/pair 對應 business /api/market-data/exchange-rate/pair，同尾碼及參數。必填 base、quote，僅限上述五個相異大寫 ISO 協定碼（含 TWD），不合法或區間倒置回 400，錯誤不得改回空成功。GET 另收 months=1/3/6/12/24/36/60/120（預設120），依台北今日往回該月數含首尾。GET /export 另收必填 start、end（ISO 日期含首尾），Excel 工作表、檔名含 BASE_QUOTE，表頭辨識牌價基礎及方向，日期與買賣中間價數值同查詢。POST /backfill 只對所選非 TWD 逐一委派既有強制十年回補，回 {counts:{幣碼:處理筆數}}，0 筆不得報成功新增。GET 純讀，沿用排程提供新資料。保留所有單幣 API、9090 與原排程。Controller 只轉送，service 計算，repository 取數，外呼僅在 external-materials。
- [x] 685.4 business 以現有多幣 repository 一次取區間，各幣只用同日非空正數買賣（買≤賣，等值只准 USD 暫定），TWD=1。新查詢、統計和下載僅納入 quote_basis 正確的 JPY/CNY（SPOT）及 KRW（CASH），null 或錯誤類別排除，美元維持原規則。B/Q 買價=B買/Q賣，賣價=B賣/Q買，中間價=(B買+B賣)/(Q買+Q賣)，BigDecimal 最後 HALF_UP 10 位，USD/TWD 原中間價維持 4 位。缺資料跳過日期，不補前值。傳回 {base,quote,basis,derived,rates:[{rateDate,buyRate,sellRate,midRate,spread}],stats:{max,maxDate,min,minDate,avg,range}}。basis 是含 KRW 的 CASH（韓圓現金，其他外幣即期）或 SPOT，derived 表示 quote 非 TWD。rates 日期升冪，spread=賣減買，統計取中間價，極值同價取最早日，avg 取十位，range=最高減最低，無資料 rates 空陣列且 stats 為 null。查詢及下載共用計算。
- [x] 685.5 App、router、ExchangeRateView 保留路徑，改名「匯率查詢」。兩個有標籤的下拉選單顯示台幣 TWD、美元 USD、日圓 JPY、韓圓 KRW、人民幣 CNY，預設 USD/TWD，避免同幣，可按鈕互換。明示 1 基準幣等於多少報價幣、牌價基礎、日期、買賣方向及換算僅供參考。沿原卡片與圖表風格，期間按鈕、統計、資料筆數、價差、縮放、提示、回補、手動 Excel 全隨選擇，極小匯率精度足夠。只經專屬 BFF 畫服務端結果，不在 Vue 換算。載入、空資料、失敗重試分開，避免舊資料、競態與空圖殘影，窄螢幕可用。既有排程卡明標固定 USD/TWD 含立即匯出，既有設定檔名不動。
- [x] 685.6 補測二十方向、日期交集、反向價差、無效及缺值、韓圓精度與來源、已有十年舊列仍強制校正且失敗不誤標、錯誤、區間查詢與 Excel 同值、回補、切換及排程相容。基金現值及配息即期買入公式不改，允許共用 JPY/CNY 原始資料校正反映於結果。ExchangeRateHistory.getFundValuationRate 對 KRW、未確認 SPOT 或無有效買價的 JPY/CNY 回 null，FundNavService 及 FundDividendService 無匯率走 Optional.empty()，不乘 null 或補零。測試上述兩消費者校正、缺值與原 USD/ZAR 相容。不改凍結快照、SRPP、公開 API 或觸發交易。

## 驗證

先做服務測試與前端建置。核對 main 設定和掛載及既有 Compose 專案，逐一重建驗收，等上游健康並核對 BFF 復原後再換下一服務。依 pg_dump 重產 schema 並查漂移。驗證實際供應頁、二十組資料與下載。

```bash
mvn -q -f backend/pom.xml -Dtest='*ExchangeRate*' test
mvn -q -f bff/pom.xml -Dtest='*ExchangeRate*' test
mvn -q -f external-materials-service/pom.xml -Dtest='*ExchangeRate*' test
(cd frontend && npm ci && npm test && npm run build)
docker compose -p asset-management build business-services external-materials-service bff frontend
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service
docker compose -p asset-management up -d --no-deps --force-recreate bff
docker compose -p asset-management up -d --no-deps --force-recreate frontend
bash scripts/tests/schema-sql-drift-test.sh
bash scripts/spec-check.sh
curl -fsS http://localhost/exchange-rate
```

## 完成報告

2026-12-20 驗收完成。

- 更新 ExchangeRateView、前端 API、App、router 與選單名稱，保留原網址與預設 USD/TWD。新增專屬 BFF 轉送、ExchangeRatePairController、DTO 與 Service，查詢及手動 Excel 共享同日資料。既有自動匯出與立即匯出仍為 USD/TWD。
- 完成 v1.178.0、ExchangeRateHistory、DataInitializer、基金估值與配息防護，重產 db/schema.sql。135 張表與執行中 PostgreSQL 的 pg_dump 一致。資料來源服務更新匯率抓取、盤中檢查、啟動回補及批次寫入，盤中與歷史共用 FxRateQuote。沒有新增排程。
- 相關服務測試通過 238 件（business 140、BFF 50、external 48），前端 281 件通過，正式建置成功。原有前端套件稽核及大型分包警告保留，未更動相依版本。規格機械檢查 BLOCK 0、CHECK 0。
- 依序重建並驗收四個服務。兩次啟動校正均取得 JPY、KRW、CNY 各 2,480 筆，逐筆比對來源共 7,440 筆，最新共同日期為 2026-12-18。獨立重算二十方向共 49,690 筆，日期、買賣、中間價、價差及區間統計均符合。下載二十本完整 Excel，逐列核對日期與四個數值欄全數一致。原 9090 美元端點可用。
- 已登入瀏覽器實測預設十年、KRW/USD、互換、單月走勢與匯出區間。驗收後增補圖表下緣空間、提高極小匯率顯示精度，並將歷史與盤中來源的共用資料移入中立模型。重建相關服務後複驗通過。功能範圍與原規格相同。
