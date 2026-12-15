# [t671] 美股日報逐檔核實凍結行情時間

**對應 Requirements:** Requirement 199（美股逐檔報價時間）
**前置任務:** t670
**Liquibase changeset:** 無

## 背景

2026 年 12 月 15 日美股包的行情 updatedAt 使用 PriceCacheWriter 輸出的九位小數秒台北本地格式。一般時區解析器拒收，導致原本可核實的報價被判定缺漏。維護診斷不檢查該時效。

## 要做什麼

- [ ] 671.1 SRPP 僅限美股包 market.symbols 中代號與外層一致、market 美股、source NASDAQ、quoteStatus LIVE、closed 為 false 且完全符合既有寫入格式的本地 updatedAt 使用 Asia/Taipei。明示時區保留原規則。拒收其他不明格式、身分、錯交易日、非盤中、未來或超過五分鐘的本地報價，僅影響相應項目。不得更改通用時間解析或原始回應、數值與任何阻擋。驗證歷史同輪重播，不回填。
- [ ] 671.2 由既有工具同步正式 V3 受控來源與新 bundle 及其鏡像、兩份 golden、insert-only SQL。模型、Swagger、金融結果及資產端邏輯不變。兩案驗證、commit、no-ff merge、push 並核對遠端，精確登錄與立即 9090 美股讀回，乾淨 main 重建及 recreate business-services、bff 後核對 JAR、連線及相同 hash 讀回。不得啟動報告、手動更新行情、交易或寄信。

## 驗證

於本輪工作區執行。正式部署僅限兩案落地與登錄驗證後。

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/us-report-1215-fix/SRPP --check
python3 scripts/tests/srpp-formula-v3-test.py
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*UsReport*Test,DecisionPolicyAuthorityTest' test
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate business-services bff
```

## 完成報告

本輪驗證與自然採用分開記錄於發布收據。
