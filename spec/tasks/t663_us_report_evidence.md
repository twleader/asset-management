# [t663] 美股日報逐檔證據驗證及規則包同步

**對應 Requirements:** Requirement 174、175（完成日摘要與逐日序列）、193（發布與登錄）、199（美股唯讀計算包）
**前置任務:** t472、t473、t542、t662
**Liquibase changeset:** 無

## 背景

2026-12-14 美股報告已歸檔但未完成。正式計算包通過，另一路完成日摘要為 3 筆完整、1 筆部分、11 筆不可用。消費端不認得資產端回傳的配息價基缺口，拒收整批。逐檔呼叫另曾誤將 HTTP 參數 bars 作為 Python 函式關鍵字。權威閱讀、逐檔研究和獨立行情證據也有缺口。資產端處理本次規則包發布，無新增資料來源、金融公式、API、權限或排程。

## 要做什麼

- [ ] 663.1 凍結 /Users/steven/.codex/worktrees/us-report-1214-fix/SRPP 經 runtime、rules、daily Codex／Claude、simulation model 檢查的版本。消費端只接受美股既有有序缺口 DIVIDEND_HISTORY_UNVERIFIED、US_DIVIDEND_PRICE_BASIS_UNVERIFIED 搭配 UNAVAILABLE、價基 UNAVAILABLE、空套用事件、null 指標與來源雜湊，序列另須零列、null 額外指標。未知原因、錯日、錯碼、矛盾數據仍拒絕。批次與按需逐檔分開記錄資料可用性，研究資料不能代替正式價基、解除已驗阻擋或取代必讀。覆蓋缺口與有效無候選分列，缺證據保持具名。舊報告不重跑、不更動。
- [ ] 663.2 記錄 bundle、manifest 檔案、model、Swagger 的 SHA-256。以同一來源逐位元同步 backend 的 srpp/decision/policy_manifest.json、model_inputs.json。以既有工具核對正式文件、產生 insert-only d201-registration.sql 與兩份 golden。model、Swagger、正式政策文件、公式、計算器與所有金融輸出不變。完成 authority、離線測試、建置及獨立審查。兩專案 feature commit、main no-ff merge、push 並讀回兩個 refs，核實 main 及日報工作區內容，同步時保留未提交工作。
- [ ] 663.3 核對已合併主線的受追蹤 SQL，僅新增或沿用同值 registry row，衝突停止。逐值比對 policy_bundle_sha256、formula_version、policy_document、formula_manifest，保留歷史列。登錄後立即從 SRPP 主機以實際 NY sessionDate、US_OPEN_0945、market=US、Codex、指定持有人與同組新 hash 純讀 9090 us-report-calculations，留原回應。由正式乾淨 main 重建及 recreate business-services，核對映像、健康、設定、掛載、執行 JAR 的 manifest、model、Swagger、正式文件和 SQL 位元組，保留無關服務。部署後重驗上述 GET 及日曆、台股指數、報價。503 CONTEXT_NOT_READY 或 409 等具名記錄為 API 未驗收，不以健康或 registry 成功替代。窗外診斷只標 DIAGNOSTIC_ONLY，正式採用須等自然排程通過日曆、時窗、同持有人直接 L0、完整必讀及獨立驗證。不得手動啟動 producer、刷新、寄信或交易。

## 驗證

最後兩個 Compose 動作限於兩個 main 均已推送及登錄後。

```sh
S=/Users/steven/.codex/worktrees/us-report-1214-fix/SRPP
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
python3 scripts/generate-srpp-report-golden.py --srpp-root "$S" --check
python3 scripts/generate-srpp-long-short-exit-golden.py --srpp-root "$S" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
ruby scripts/tests/srpp-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest=DecisionPolicyAuthorityTest,SrppReportModuleCalculatorTest,SrppSettingsAuthorityValuesTest,SrppPolicyRegistryServiceTest,SrppReportReadServiceTest test
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -DskipTests package
git diff --check
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build --no-cache business-services
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker inspect -f '{{.State.Health.Status}}' asset-business-services
```

## 完成報告

本次驗證與部署結果留存於 /Users/steven/.codex/release-receipts/us-20261214-fix/。下一次自然排程採用及逐檔研究缺口另外查證。
