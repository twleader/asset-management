# [t675] 台股早午盤共用取價規則與美股開盤補核完成日

**對應 Requirements:** 174、175 完成日技術，186、187、191 台股計算與投影，199 美股包
**前置任務:** t664、t670、t674
**Liquibase changeset:** 無

## 背景

12 月 16 日查見台股午盤 D-175 有獨立的 20、15 分鐘規則，使用者要求與早盤一致。美股 12 月 15 日完成日，台北早上 FinMind 或 Nasdaq 尚未發布，較晚三次則 Yahoo 最末列收盤與調整收盤皆空，13 檔數字錯誤，另有配息矛盾和短歷史。不能將不同次回應拼接為成功。

## 要做什麼

- [ ] 675.1 SRPP 模型與 Python 工具、Java DailyDecisionCalculator、SrppReportModuleCalculator、SrppZeroTargetHighZoneExitCalculator 和 SrppOrderPlanV2 的台股成交價皆採原早盤 D-175。09:05、12:00 等價，11:40 僅限既有舊決策 API 的午盤對應。取得與定稿都要求同日、非未來、LIVE、未收、來源有值、正價格、同列已確認 1–599 整張、正昨收且成交價不等昨收才免分鐘上限，沿用 EARLY_TRADED_PRICE_NO_AGE_LIMIT。股數須精確換整張，缺單位或非整張不給例外。其他情況維持一般取得 5 分、定稿 10 分，移除活動午盤分級。維持五檔、資金、部位、停損與風險等限制、各時段獨立取證、午盤比較僅展示。
- [ ] 675.2 在既有 external-materials PricePoller 的美股排程已核開市且持股／警示聯集非空時，以 MarketClock 紐約 [09:30,09:35) 每程序每交易日首次輪詢非同步請求一次 UsPriceBasisProducer。日期去重要抗並行與日期倒退，暖機、手動刷新和 GET 不新增呼叫。補缺不得拖延或阻斷即時價工作。原啟動及其他補缺點保留，單一在途、每次至多 32 檔，已驗跳過，日期固定為該交易日前一個確認交易日。缺日曆不猜。原 FinMind 與 Nasdaq 收盤、Yahoo 完整日線與正典事件均同一次查證，完整日期、金額精度、adjclose 比率及同日收盤完全沿用。Yahoo 最末交易日 close 或 adjclose 為 JSON null 時保留具名不可用原因，仍阻擋，不能轉成無配息或舊成功。部分資料、矛盾及其他格式錯誤保持拒絕。不新增排程、不改 cron、資料庫、Swagger、交易授權、投資門檻或已歸檔資料。
- [ ] 675.3 用原工具同步 SRPP authority、goldens、formula v3（涵蓋本次改動的計算與取證程式）、BFF 和 insert-only SQL。獨立審查與離線驗收後兩案 commit、no-ff merge、push、讀回，才登錄、以精確 hash 診斷台美業務 API，乾淨 main 部署後再核對 JAR、三個連線 GET 與業務 API。不啟動報告、不手動取數補庫或交易，正式採用待自然排程。

- [ ] 675.4 國泰複委託採新 TWD_OR_USD 模式，台美共用台幣，美股另可動用美元。更新 CathayUsFundingPlanning 與 BFF 驗證器判別及測試。既有雙幣原始上限和匯率由 SRPP 驗證後逐幣扣正式預留（本金加費用），按銀行現匯買入價折台幣加總，按賣出價以台幣換算美元加總。測台幣未重複、美元未遺漏、底線、缺匯率或占款、個別交割幣別、舊版及未知模式，候選不占款。維持交割路徑另驗及不自動換匯。

- [ ] 675.5 依 675.4 逐筆交割細節，兩個 D-186 計算處支持新政策的已核美元交割。沿用既有來源及契約，缺幣別、可靠金額、匯率、帳戶等證據不能轉可用。測足額、含費不足、僅美元不動台幣、舊版、未知／缺幣別與費用，獨立核對美股 PASS 的交割金額。

## 驗證

測兩時段等價、0／1／599／600／1000／1500、零股、昨收無效／相同、五及十分邊界、跨日與未來價格。測開盤前後、休市、DST、並行、重複 tick、已成功跳過、缺收盤或 adjclose、三方收盤衝突、缺日與完整資料。用已保存資料作離線驗證，補缺仍未回傳合格來源時不得宣稱恢復。

```bash
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
for module in backend bff external-materials-service; do /usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f "$module/pom.xml" test package || exit 1; done
cd /Users/steven/Project/asset-management-main || exit 1
docker compose -p asset-management build business-services bff external-materials-service
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service business-services bff
docker compose -p asset-management ps
```
