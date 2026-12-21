# [t690] 美股早盤預檢時效與逐檔原件

**對應 Requirements:** 174、175、199
**前置任務:** t664、t670、t681、t688
**Liquibase changeset:** 無

## 背景

12 月 21 日美股原報告凍結時，計算包及兩份資產最早仍有 26 秒，但 11 檔包內報價已超過 300 秒。技術驗證結果另存為 technical-verified.json，預檢誤報 15 檔皆無資料。研究摘要缺少逐檔原件和取得時間，無法核實。另查本輪凍結前保存的 Nasdaq 當日配息日曆，15 檔均為 NASDAQ_DAY_UNAVAILABLE_IOException。當日日曆仍走舊傳輸設定，實際能否恢復需待自然取證。

## 要做什麼

- [ ] 690.1 在 SRPP scripts/us_report_preflight.py 用原始來源時間顯示計算包、兩份資產及逐檔凍結行情最早到期與剩餘秒數，取得雙源後也核對原始本機及獨立成交。標出最早來源、已過期、未核實及未來時間，未齊不發出可用保證。保留舊三時鐘、逐檔問題、原起跑、既有截止與實際凍結基準。300 秒整仍在界內，禁止重查成功來源、回填或延長時效。
- [ ] 690.2 預檢可明確指定本輪按日曆核實的最近完成日，利用同輪技術原件、採用收據的時間和雜湊、完整有序代號與既有批次及序列驗證器重核，無須依賴另存輸出的檔名。拒絕不符資料。區分部分、不可用和完整，保留未指定時既有操作。不把摘要、未驗證價基或無效序列轉為交易依據。
- [ ] 690.3 增加 SRPP 逐檔公開來源保存工具，在原輪時間和截止內由標準輸入保存原文，記錄代號、HTTPS URL、實際取得時間與 SHA-256，依明示用途保存 issuer 或 research 收據。禁止覆寫原件、越界路徑、凍結後補記、自動宣稱已讀、網路請求與授權。更新 docs/US_REPORT_EVIDENCE.md 快速核對步驟。不降低 D-225、比價、時效、財報、交易與歸檔要求。
- [ ] 690.4 在 external-materials-service 的 NasdaqDividendCalendarClient 僅針對 fetchSessionDay 的原 HTTPS api.nasdaq.com/api/calendar/dividends?date=ISO日期 使用 UsNasdaqTransport.newClient() 的 HTTP/1.1、連線五秒、禁止轉址。GET 明訂 HTTP/1.1 與 20 秒請求逾時，User-Agent SRPP/1.0、Accept application/json, text/plain, */*、Accept-Language en-US,en;q=0.9、Accept-Encoding identity。不得送身分、授權、Cookie、Referer 或 Origin，不額外重試。保留 45 日請求與快取原樣。保留當日單次請求、最終網址比對、HTTP 200、紐約日期、完整性、逐項驗證及中斷旗標，錯誤不能作為無除息證明。維持原排程、無新增端點。測試使用離線替身，不觸發外部更新。
- [ ] 690.5 使用現有 generate-srpp-formula-v3.py 同步 zeroTargetHighZoneExit 的 NasdaqDividendCalendarClient.java 唯一來源指紋變更到 fixture、SrppFormulaCatalog 和 BFF 鏡像，核對其他來源及公式不變。以既有工具同步 backend 的 policy_manifest.json、d201-registration.sql 與兩套 report golden。正式政策文件、模型、公式計算、Swagger 及案例金融輸出不變。兩案依 srpp-policy-release 先 commit、no-ff merge、push 與核對，再新增登錄、立即以精確新雜湊從 SRPP 查詢美股計算 GET，最後只重建及重新建立 external-materials-service、business-services 及載入 V3 的 bff。核對設定、JAR、健康、9090 連線及精確查詢。拒絕與未就緒須保存，診斷不代表報告已採用。不得改排程、重跑正式報告、回填舊件、刷新來源、寄信或下單。

## 驗證

- [ ] 在 SRPP 執行 PYTHONPATH=scripts python3 -m unittest discover -s scripts -p 'test_us_*.py'。涵蓋來源早於整包到期、300 秒邊界、缺件、異日或收據不符、截止拒絕與原文保存，再用原輪檔案唯讀離線複核。
- [ ] 在資產端執行 python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check、ruby scripts/tests/srpp-report-policy-register-test.rb，在 backend 執行 mvn -Dtest='*Srpp*Test' test，external-materials-service 執行 mvn -Dtest='*Nasdaq*Test,*Dividend*Test' test，bff 執行 mvn -Dtest='*Srpp*Test' test。依上述順序在乾淨 main 執行 docker compose build external-materials-service business-services bff 及 docker compose up -d --no-deps --force-recreate external-materials-service business-services bff，核對部署且保留原報告狀態。
