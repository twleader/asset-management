# [t669] 台美日報共用台幣預算並採用可核對的持股與完成日資料

**對應 Requirements:** Requirement 187、199（台股與美股日報計算包）
**前置任務:** t652、t654、t655、t664、t668
**Liquibase changeset:** 無

## 背景

兩邊都從台幣交割，現有國泰雙幣規劃會重複呈現美元資金。台股 0050 與 00881 低接已達條件卻因策略帳戶來源固定不可用、VOO 少最後一根日線而卡住。國泰 00865B 是可核對的緊急持股。交易歸屬與退出計畫要與現股分開核實。

## 要做什麼

- [ ] 669.1 新版 execution_policy.cathay_us_funding_planning 加 settlement_currency=TWD、report_candidates_are_reservations=false。保持舊包及對外封閉欄位雙幣視圖供對帳。新包唯一規劃上限為台幣已交割活定存減已知待付、原通膨調整後 D152 全行與定存底線及同輪有效正式買進預留含費，定存不足取零，應收不提前可用。US publisher 封存前查同 owner、紐約 sessionDate、台股兩時段之後的同日正式預留，置於既有 report-reservations，沿用原收據完整性驗證與 hash、fx 同源。查無有效證明時仍列預留前額度，預留後未知。兩市場使用同池，美元僅供查帳，美元報價買進換算採銀行賣出、賣出採銀行買入，缺有效匯率禁止推算，券商真實費匯要求不變。台股、美股均由 SRPP 重驗揭露，一般預算獨立於熊市條件，熊市分批按完成日 D202 及原帳本條件另核。只對新旗標包的 STRATEGIC_BUY_GATES D215、D226 台股 0050／00881 買方容量比照衛星，背景每分鐘候選不得自動成為永久正式預留。保留舊預留、正式決策、其他策略及已確認成交，不查未成交委託。兩條 00881 不可重複使用同一配置空間。
- [ ] 669.2 台股從同 owner 同快照含國泰證券正股數、台幣台股、唯一券商 ID、holdingId 與 live 股數一致的持倉建立報告用策略識別（CORE_D215、CORE_D226_BUY），可用國泰 00865B，不虛構券商實體帳號、不挪用緊急資金。衝突、缺證不得放行。按現有 D239 逐路驗證，topup-state 只供有實證的欄位。D223 依同 owner 自 2026-11-18 至截止日全期間 00881 買進真實成交、含費及有效預留核對 40 萬元上限，不因賣出重置。以交易精確 notes 標籤 [SRPP:D223_PLAN] 或 [SRPP:OTHER_ALLOCATION] 或主機受控唯讀檔作歸屬，未明、重複、衝突只擋換股。Compose 掛載策略資料目錄唯讀，環境 SRPP_STRATEGY_ATTRIBUTIONS_FILE 指向 /run/srpp/strategy/attributions.json，僅接受 schemaVersion=1、ownerUserId 正整數、planId=D223_00881_CASH_2881_EXIT_20261118、rows，逐筆 id 正整數、tradeDate ISO 日期、channel、shares、price、amount、fee 十進位字串、source、attribution 與成交逐值核對，留 hash。只用使用者明確確認的歸屬，個資不入版控，不修改成交。
- [ ] 669.3 既有 zero-target-exit-state 以同 owner 2026-11-26 首份不可變基準持倉，核對截止前同檔同市場同券商的後續成交增減與現有股數，留來源、基準日、批次可核程度。查詢有界、同日交易需消歧。缺原始資料、增減不合、保護份額、正式可賣及計畫未確認時只提供部分觀察，不將現有餘量當新基線或把筆數當批次，不偽造缺漏欄位。僅台股既有無偏移報價 updatedAt 依台北時區解析，時效及未來時間照驗。其他原閘門不改。
- [ ] 669.4 external-materials 於台北平日 08:40、11:40、13:15 以有界背景重取缺少的最近完成日 VOO 及 US 價基，沿用既有美東 18:00 截止、交易日曆、單工防重、最多 32 檔 US 範圍、原六來源 VOO、320 筆 Yahoo/Nasdaq、末日 FinMind、配息及 append-only 驗證。最新已成功跳過，失敗不得回用舊成功。同步 SchedulePublicBffController.JOBS。LatestAssetsService 共用估值於美股休市且同目標日時，若既有報價仍停在過期 LIVE 或啟動同步的同日 PREVIOUS_CLOSE，透過既有 repository 核實 stock_price_history 同市場、同代號、同目標完成日正值的原始收盤，保留可核來源與完成日時點，明示收盤。不得使用 Task664 技術指標收據做估值。Task664 既有用途始終先以 captured_at、sequence_id 取得截止時最新終態才檢查 VERIFIED，不得先篩選成功。無證維持既有真實狀態，避免重新貼標、跨日或改寫 Redis。GET 及 business 無供應商外呼。
- [ ] 669.5 更新兩專案 formula 來源及權威產物、回歸樣本、登錄 SQL。新規則包分別 commit、merge main、push 後依正式順序登錄，精確 hash 讀回，從乾淨 main 重建部署並再回讀。不得下單、修改歷史報告或手動啟動報告流程。

## 驗證

合成測試涵蓋共同預算、待付及美元隔離、預留有無與重複、帳戶與成交不合、明確排除其他買進、歷史基準、時區、收盤缺日與補齊、舊版及有效非零情境。使用既有 9090 資產及計算包驗證服務。

```bash
bash scripts/spec-check.sh
mvn -q -f backend/pom.xml test
mvn -q -f bff/pom.xml test
mvn -q -f external-materials-service/pom.xml test
docker compose -p asset-management build business-services bff external-materials-service
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service business-services bff
curl -fsS http://127.0.0.1:9090/api/assets/latest -o /dev/null
```

## 完成報告

已接入台幣預留、持股與交易歸屬、清零基準對帳及美股完成日補缺。休市持股採 NASDAQ_REDIS_CLOSE 時保留 CLOSE_FALLBACK，不作交易報價。支援缺證分路揭露，不推定未成交委託或已執行批次。正式部署、實際收據、測試及可用時窗結果以合併後發布紀錄為準。
