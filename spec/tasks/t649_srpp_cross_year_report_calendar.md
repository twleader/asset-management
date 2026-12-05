# [t649] SRPP 台股報告跨年度日曆及 D-215 價格窗口

**對應 Requirements:** Requirement 187（不可變台股報告與可重播來源）
**前置任務:** t489、t647
**Liquibase changeset:** 無

## 背景

2026-12-04 午報的 0050 與 00881 凍結序列從 2025-12-31 起就無法判斷交易日，只有當年 222 筆已確認交易日，D-222 因此無法取得既有 252 筆證據。既有正式包以 cache-only 查詢日曆，當年度的排程預熱未涵蓋跨年回溯。同輪 D-215 台股使用近 52 週比較，實作卻要求上游整份兩年資料均可信，且把已確認休市日的列也算入資格檢查。

## 要做什麼

- [ ] 649.1 既有台股 daily-context producer 在背景行程的日曆預熱階段，同樣使用 Asia/Taipei 日期，為台股 report source 既有 550 個曆日回溯範圍涵蓋的歷史年度預熱。使用既有年度來源、短 TTL 與只在剩餘期限內重取規則。以同一常數維持報告日曆掃描及預熱範圍，保留當年度行為。歷史快取最多保留本窗口需要的既往年度，使用獨立供報告來源擷取的 cache-only lookup。Task 453 的既有通用已固定讀回仍維持往年 UNKNOWN，且與一般歷史查詢既有 request-scoped overlay 不混用。
- [ ] 649.2 沿用來源目前的 TWSE 優先及完整 DGPA 暫行回應契約。年度回應為空或來源錯誤時，不將未知年平日猜為開市，不覆蓋已有的有效年度。快取到期後 cache-only 回未知，繼續判定確定週末為休市。正式 report capture 與公開 GET 不新增 I/O、觸發 producer 或 refresh。D-222 要求的 252 筆、配息、各腿與共用資金閘門不變。
- [ ] 649.3 台股 D-215 價基採已驗凍結交易日序列。以最後已完成交易日為止，逐一核對 52 曆週視窗內所有已確認交易日及不晚於起點的最近已確認交易日邊界。所需列缺值、重複、未驗、日期覆蓋未確認或出現報告日及未來列均拒絕。只在凍結年度日曆已證明休市時排除期內非交易日列。邊界以外的更早列不參與判定。D-215 門檻、價基、市場、其他交易閘與美股路徑不變。發布生成 formula manifest 鏡像，以新政策 hash 封存應用，不修改歷史登錄或不可變包。
- [ ] 649.4 驗證跨至前一／前兩年度、已知休市、無來源、仍有期限的快取、過期拒絕以及 cache-only 無 HTTP。檢查生產路徑透過自然背景預熱，保留舊不可變報告。只有合法下一輪輸入能驗明三檔排名與正式採用。

- [ ] 649.5 BFF 從建置內嵌的 V3 公式 mirror 解析出完整 digest。現行 D-238 已有 8 個 dividendStabilization 來源，但舊 BFF 寫死正好 4 個，導致同版摘要驗證器初始化失敗。仍驗 version／schema、最初必要的 4 個 repo-relative path 都在，且每個 value 均為 64 位小寫十六進位 SHA-256。接納生成器擴充的來源，其 digest 也須納入。對外回應仍以 quote/source digest 等原契約驗證且只能採與受信任 mirror 相符的 V3 digest。Python 生成器測試核對實際精確來源集合，而非固定舊筆數。

## 驗證

```bash
mvn -q -f backend/pom.xml -Dtest=MarketDataServiceTwHolidayWarmTest,MarketDataServiceTwHolidayProxyTest,SrppDailyContextProducerSchedulerTest,SrppReportExtraCaptureAdapterTest,SrppReportMediumDipCalculatorTest test
mvn -q -f bff/pom.xml -Dtest=PublicSrppUsReportControllerTest,SrppUsReportResponseValidatorTest,SrppDailyContextResponseValidatorTest test
python3 scripts/tests/srpp-formula-v3-test.py
bash scripts/spec-check.sh
git diff --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_RELEASE_ROOT" --check
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_RELEASE_ROOT" --check
```

將 SRPP_RELEASE_ROOT 指向本輪已凍結的 SRPP checkout。從乾淨的資產管理 main 重建並重新建立 business-services 和 bff。以同版規則包登錄、JAR 與 9090 回應核對已部署的身分。自然台股時窗內，確認封存包的兩檔台股回溯已跨年度及 D-215 僅採合法窗口。週末及盤後只記唯讀維護結果。

## 完成報告

依本輪 Git、部署、自然日曆預熱與正式報告驗收結果填列。
