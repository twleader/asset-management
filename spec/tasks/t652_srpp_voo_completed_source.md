# [t652] 台股 D-222 採用經逐日核對的 VOO 完成日價基

**對應 Requirements:** Requirement 187（D-201 正式計算包）  
**前置任務:** t598、t649、t651  
**Liquibase changeset:** `v1.174.0-srpp-voo-completed-evidence.sql`（保留其他工作區的 v1.173.0）

## 背景

2026-12-04 完成日，歷史表 VOO 收盤列 `NASDAQ_REDIS_CLOSE` 為 670.155，Yahoo、Nasdaq 歷史與 FinMind 收盤為 669.37。外部服務先寫盤後 Redis 快照，18:00 ET 校正當日 15 檔全缺，故標記留下。正式表有 2026-05-25 休市列，最近 252 個交易日有 157 列的來源為 null，67 列標記 `NASDAQ_REDIS_CLOSE` 中 65 列的收盤不符三來源。Vanguard 現行正典資料已保存，但舊通用驗證路徑不能證明整個美股價格序列的現金除息價基。離線同日核對顯示最近 252 列 Yahoo、Nasdaq、FinMind 的美分 OHLC 一致；Nasdaq 交易量口徑不同。該 252 日區間有四筆正典現金配息。三路最近 320 個完成交易日（2025-08-28 至 2026-12-04）的美分 OHLC 亦全部相符，橫跨 67 個 ISO 週，含五筆正典現金股利。使用 320 根支援既有雷達至少 60 個完成週，D-222 仍只使用最後 252 根。

## 要做什麼

- [ ] 652.1 由 external-materials 背景資料捕捉只處理 VOO 從既有美股完成日校正入口生產收據，並在既有啟動自我修復補最新已完成日。依 America/New_York、既有可信交易日曆及保守盤後可用時點選擇 `D`，包含週末、休市及盤後資料尚未齊備的情況。單次抓取固定來源、無無界重試，精確 320 個有序 session，供既有雷達至少 60 個完成週及 D-222 最後 252 根各自使用。固定主序列使用 Yahoo 未含息 OHLCV，與 Nasdaq 歷史 OHLC 每個欄位以 `HALF_UP` 美分精確核對，再以 FinMind 同日同代號收盤驗末值。任何來源缺值、額外或缺交易日、異常 OHLC、原始列量不為正、重複、錯市場/幣別/代號、錯日期或價格資料相互矛盾時不得寫成 VERIFIED。一根 K 線不混用各來源資料，成交量採 Yahoo，Nasdaq 量只留原始收據。
- [ ] 652.2 Vanguard `VOO` ETF 產品 `0968`、CUSIP `922908363`、USD、同有效日期的發行商配息及 split profile 是唯一可採用金額來源。依發行商新鮮原文核查區間內所有事件，與既有 t598 正典行及來源快照身分、有效日期、正數金額逐一精確匹配。不得由單一陳舊快照推定後續無事件。Yahoo 逐日同一事件以小數三位 `HALF_UP` 佐證，不採其金額；不接受未解決的額外或缺漏、非現金行為或 split。價基因子仍為除息當日收盤價與正典現金，由既有 `DistributionAdjustedPriceService` 在受驗證 typed snapshot 上使用原公式，僅此路徑可以接受美股正現金。未還原的 OHLC 及量各自保留。
- [ ] 652.3 在同一筆 insert-only 收據保留 symbol、session、時鐘、schema 版本、各原始來源 URL/bytes/digest、正典快照身分與標準化 body 的 SHA-256。可重跑且同內容冪等，資料表不允許更新或刪除歷史。有新來源矛盾，保留失敗狀態，以最新同 session、同 cutoff 前收據判斷，不能回退可執行證據。維持 legacy `stock_price_history`、Redis、其他標的與其它報告使用者行為。讀取透過 business 內部 port，只能取得精確預期完成日及截止時間以前的同版證據，獨立核對 body、資料完整度與 DB 原文雜湊。
- [ ] 652.4 正式 TW VOO market source 凍結同一收據的完成日 `VERIFIED_CLOSE`、raw 及 adjusted K 線、股利欄和同一 owner/完成日/決策時點的雷達。雷達沿用既有引擎、規則、持倉與市場基準，已驗歷史資料透過 scoped overload 寫入既有內部 pipeline。優先重用經 review 的既有純計算部分，不觸發 GET 即時抓價、不借 legacy Redis 收盤或雷達。資料品質可逐 scope `PARTIAL/VERIFIED`，320 筆不得宣稱符合所有 550 日曆背景來源。D-222 保留原最後 252 根、匯率、原方向、其他兩檔與下游執行條件。如果雷達仍缺既有必要資料，保持其範圍未驗並明列原因。舊 FINAL 與公開 Swagger 保持可讀。
- [ ] 652.5 既有公式原始碼清單涵蓋驗證、擷取、還原、雷達資料綁定與外部證據生產程式。發布需同步 SRPP 文件和版號產物、DB schema、BFF mirror；先測 exact replay，再完成線上 exact readback 及實際自然排程驗收。

## 驗證

- 在各層測試錯日／身分／幣別、半日市與跨台北日期、缺列／重複／非交易日、Yahoo 三位佐證與 Vanguard 四位實際因子、split 阻擋、證據首次與重試／同日後續失敗、cutoff 時間越界、validated quote 與 legacy 價不同、雷達不借其他帳戶、收據 319 根與 320 根、配置仍只採末尾 252 根、既有雷達完成週足夠且能產生因子。此外以 2026-12-04 的封存三讀與 Vanguard 原文在隔離 DB 重播，確認所有該輪證據可以逐值重算。
- 部署後只接受實際背景生產的新資料。週末驗證 registry 和服務連線；台股報告合法時段獨立核對來源收據上的完成日、正式包驗證及其實際釋出範圍。不上報早於合法時窗的交易採用。
