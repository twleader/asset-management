# [t662] 台股日報取數、完整讀取及歸檔修正的規則包發布

**對應 Requirements:** Requirement 187（唯讀不可變報告包與同持有人資產核對）、193（規則包發布）、225（投資報告歸檔）
**前置任務:** t629、t660
**Liquibase changeset:** 無

## 背景

2026-12-14 Codex 午報在庫存同步前取得直接資產，計算包在同步後才可讀，同一快照編號的靜態持股已不同，正式驗證拒絕。Claude 早報耗盡上下文，午報通過本機檢核後在禁止直連的環境無法歸檔。SRPP 修正用戶端首次查詢時間、規則包傳輸和 HTTPS 歸檔。資產端只同步發布身分，現行 API、排程、投資公式、交易權限與資料模型不變。

## 要做什麼

- [ ] 662.1 從 /Users/steven/.codex/worktrees/tw-report-fix-20261214/SRPP 通過 runtime、rules、Codex 與 Claude daily、model simulation 的同一版來源取出 manifest 與 model 原始 bytes。記錄 bundle、manifest、model、Swagger SHA-256，與既有 model 或 Swagger 不同即停止。首次資產 GET 避開庫存更新，保留直接 L0、完整靜態比對、D-207 owner、同輪截止與 503 重試上限。不得採用拒絕包、重取成功資產求通過或觸發刷新。權威條文無遺漏，驗證標記與階段包維持。歸檔只准原 loopback 或指定 Tailscale HTTPS 路由，禁止重新導向、停用 TLS 驗證、記錄 token 或報告全文，必須核實 runKey 與雙正文指紋。
- [ ] 662.2 以凍結來源逐位元同步 backend 的 srpp/decision/policy_manifest.json、model_inputs.json。用現有 generator 核對正式 policy document、產生 insert-only d201-registration.sql 以及 report-same-input 和 report-long-short-exit golden。公式、正式政策文件、計算器及所有金融輸出均不變。離線 gate、測試、建置和獨立審查通過後兩專案各自 feature commit、main no-ff merge、push、讀回兩個遠端 refs，核對合併後 bytes 與日報工作區。
- [ ] 662.3 只從 merged main 受追蹤 SQL 登錄新 hash。同值沿用，衝突停止。比對 policy_bundle_sha256、formula_version、policy_document、formula_manifest 全文及歷史列不變。從正式乾淨 main rebuild 並 recreate business-services，驗證容器、映像、健康、設定、掛載及執行 JAR 的 model、manifest、Swagger、正式文件與 SQL bytes。保留無關服務，確認 BFF 連線恢復。正式部署後從 SRPP 主機實測 9090 唯讀日曆、TWSE 和報價。正式 report-calculations 驗收必須已讀回新 hash registry 與 JAR，日曆確認台股交易日，台北 09:05 ≤ 現在 < 13:30，完成當輪必讀、同持有人直接 L0 及獨立驗證。缺一項即記正式驗收 NOT_YET_EXECUTED。不得重跑報告、手工觸發 producer、寄信或交易。

- [ ] 662.4 本次另遵使用者明示的持續發布指示，僅就維護診斷優先於 Task 504 對窗外 GET 的一般限制。每次登錄後立刻以新 hash 直接 GET 9090 report-calculations，部署後再檢查服務使用的版本。先讀 Swagger 目錄與對應路由，使用當日、實際時段、指定 consumer、相同持有人、精確 policy 與 Swagger hash，原樣保存及核實回應。即使在正式時窗外仍須執行此唯讀診斷，標示 DIAGNOSTIC_ONLY。503 CONTEXT_NOT_READY 表示已登錄但 API 驗收失敗，409 或其他錯誤具名記錄，不能以 health 或 registry 取代，也不藉此宣稱完成 662.3 的正式驗收。

## 驗證

前置測試和正式部署分段執行，最後兩個 Compose 動作僅限兩個 main 已推送且登錄核對完成後。

```sh
S=/Users/steven/.codex/worktrees/tw-report-fix-20261214/SRPP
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
docker compose -p asset-management build business-services
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker inspect -f '{{.State.Health.Status}}' asset-business-services
```

## 完成報告

實際識別、驗證與部署收據保存於 /Users/steven/Project/SRPP/reports/tw-report-fix-20261214/。自然排程讀取與歸檔依下一輪結果另行判定。
