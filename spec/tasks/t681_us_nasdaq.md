# [t681] 修正美股盤中及完成日行情取得，分開必要缺口與補充提醒

**對應 Requirements:** 174、175、199（美股完成日價基、雷達及正式計算包）
**前置任務:** t664、t677、t680
**Liquibase changeset:** 無

## 背景

12 月 18 日第 364 號美股報告完成逐檔研究，15 檔本機報價都是前一日。Nasdaq 即時價逾時，完成日證據也出現傳輸錯誤。直接以具名 Java HTTP/1.1 用戶端讀公開股票、ETF 與歷史端點取得相符 JSON。原正式包在凍結時已超過 300 秒。不得改寫舊報告、降低價格或交易門檻。

## 要做什麼

- [ ] 681.1 只在 external-materials 的 PriceFetchClient 美股即時與 UsPriceBasisSources 的 NASDAQ 歷史分支共用固定 JSON GET。HTTPS api.nasdaq.com，info 由格式 [A-Z0-9][A-Z0-9.-]{0,19} 的單一代號與既有 stocks 或 etf 組成，historical 由既有 Request.url() 生成。固定 HTTP/1.1，User-Agent SRPP/1.0，Accept application/json, text/plain, */*，Accept-Language en-US,en;q=0.9，Accept-Encoding identity。不得帶 Referer、Origin、授權、Cookie 或跟隨轉址，連線最長五秒。沿用既有受限回應讀取，整體等候每次最多即時 20 秒、歷史 15 秒，取消未完請求。保留歷史同次逐次收據，僅未收到狀態的真實傳輸失敗可由既有 producer 同址多試一次，原查無資料換類別規則不變，HTTP 錯誤、截斷、無效內容、衝突及中斷不得當傳輸重試。不中斷其他供應商。FinMind、Yahoo、其他市場維持原契約。
- [ ] 681.2 即時維持 stocks／etf 原有次序及最多各一次，中斷即停並保留中斷旗標。非 200、內層 rCode 非整數 200、代號錯誤、無有效正價或錯日均不得寫入。要求 primaryData 的美東 lastTradeTimestamp 可驗證，保留原時區與既有交易日對帳，不能將舊成交換成收件時間。沿用原數值及來源，缺口不得用研究價替代。驗證現有盤中時段含夏冬令、錯日、未來及過期。不得改成透過公開 API 觸發抓價。正式收盤與調整仍需原三方驗證。
- [ ] 681.3 在 SRPP us_report_preflight 工作清單與美股執行說明區分必要及待判讀的缺口，暴露本機價格過期、時間差和正式包五分鐘期限，按逐檔實際來源時間核對凍結風險。晚到、過期、無獨立來源及未評估不能當完整。將不影響該策略的未用未來配息、非必要研究或指標、非實質風險的未核線索按 D-225 列提醒，不能只因補充缺口、沒有候選或已核實的拒絕而標整份未完成。不得自動認定研究都屬選填。保留每檔待查項目與必讀、截止、凍結、獨立驗證及人工判讀，不重查成功請求或回填時點，不放寬門檻。未授權買賣。兩軌日報、模擬、正反測試與既有封存離線重播，分開記錄可驗與不可驗的範圍。
- [ ] 681.4 由正式工具同步規則包、原政策文件、兩套 golden 與只新增的 SQL。模型、金融運算、Swagger、排程與權限不改。V3 的 zeroTargetHighZoneExit 已綁定 UsPriceBasisSources.java，補綁相依的 UsNasdaqTransport.java 與 PriceFetchClient.java，測試三者的來源異動能被偵測，以原工具同步 spec fixture、SrppFormulaCatalog 與 BFF 鏡像。盤中收盤判定委派既有純 JDK 的 UsSessionTimes.scheduledClose。兩個獨立建置共用同一原始碼，V3 產生器從後端逐位元複製同名、同套件的編譯輸入給 external-materials-service，列入來源指紋，唯讀檢查逐位元核對，不手改鏡像。驗證輸入漂移、中途缺檔與提早收盤邊界。只允許前述三份及 UsSessionTimes 鏡像共四份來源指紋變動，金融計算器、案例與計算結果須一致。獨立審查與建置後兩案提交、no-ff 合併、推送並讀回，正式登錄後立即用新雜湊診斷 9090 美股計算包。以乾淨 main 僅重建和 recreate external-materials-service、business-services 與含新版 V3 的 bff，核對執行中類別、規則檔案、健康及 9090，另查同雜湊。僅觀察既有背景排程，勿手動啟動 producer、重跑、寄信或交易。時窗外不得宣稱日報驗收通過。

## 驗證

部署限兩案落地和登錄完成後執行。

```sh
S=/Users/steven/.codex/worktrees/us-coverage-1218/SRPP
bash scripts/spec-check.sh
(cd "$S" && python3 -m unittest discover -s scripts -p test_us_report_preflight.py)
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f external-materials-service/pom.xml -Dtest='*Nasdaq*Test,*PriceFetch*Test,*UsPriceBasis*Test,*PricePoller*Test' package
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build external-materials-service business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service business-services bff
docker inspect asset-external-materials-service asset-business-services asset-bff --format '{{.State.Health.Status}}'
```

## 完成報告

本機發布及驗收紀錄存入 SRPP 的 reports/us-coverage-20261218/summary.md。
