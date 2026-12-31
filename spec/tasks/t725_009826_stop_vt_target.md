# [t725] 同步 009826 停止新買與 VT 目標 3.5%

**對應 Requirements:** 187（不可變日報計算包）、208（設定及模擬）、210（退休規則同步）
**前置任務:** t623、t722、t724
**Liquibase changeset:** 無

## 背景

使用者 2026-12-28 決定停止新買 009826 並將 VT 目標調升為 3.5%。規則當時只提交在 SRPP 分支，2026-12-31 早報仍依舊規則給出 009826 一張容量。使用者已要求合併並發布。

## 要做什麼

- [x] 725.1 從 /Users/steven/Project/SRPP/.claude/worktrees/claude-codex-suggestions-b933d9 的已驗證提交，同步 `backend/src/main/resources/srpp/decision/` 的 `model_inputs.json`、`policy_manifest.json` 原始內容。用既有工具重產 `backend/src/main/resources/srpp/report/` 的 `d201-policy-document.json`、`d201-registration.sql`。
- [x] 725.2 `execution_policy.py` 原文已變，先以 `generate-srpp-formula-v3.py` 重產三份 V3 來源身分產物：`spec/fixtures/srpp_formula_manifest_v3.json`、`backend/src/main/java/com/steven/assets/srpp/SrppFormulaCatalog.java` 的生成區段、`bff/src/main/resources/srpp/formula_manifest_v3.json`，再產生登錄 SQL。公式版本與計算邏輯不變，只更新來源雜湊。用既有產生器更新受影響的測試比對資料，並以 `export_settings_runtime.py` 更新 `srpp-simulator/runtime`。金融輸出的差異只能來自 009826 目標與窗口、VT 目標及由其推得的股票前瞻實質輸入。
- [x] 725.3 修正綁定舊目標或舊窗口的測試。驗證內嵌規則在 2026-12-28 仍依節奏計算，2026-12-29 起 009826 為 0 張且原因含 `BUILD_WINDOW_CLOSED`，VT 停買比重為 0.035。除 725.2 的自動生成區段外，不修改正式 Java 計算程式、公式邏輯、Swagger、資料表、排程或交易權限。
- [x] 725.4 獨立審查後，兩庫功能分支各自非快轉合併並推送 main。從已合併的 SQL 只新增正式登錄，核對完整雜湊、公式版本、政策文件與公式清單，其他歷史列不變。從乾淨 main 及正式設定重建 business-services、bff 與 srpp-simulator，核對容器健康、兩份 JAR 與模擬器原文、BFF 與 business 的 V3 公式清單一致、`GET /api/public/srpp/calculation-context` 與 `GET /api/public/srpp/calculations` 不因公式身分被 BFF 拒絕（無合法時窗時如實記錄）及 SRPP 主機 9090 連線。不得手動啟動 producer、重跑日報、寄信或交易。

## 驗證

以下於本庫功能工作區執行。正式服務驗收於兩庫推送及登錄後進行。
```sh
export SRPP_FEATURE=/Users/steven/Project/SRPP/.claude/worktrees/claude-codex-suggestions-b933d9
bash scripts/spec-check.sh
cmp "$SRPP_FEATURE/assumptions/policy_manifest.json" backend/src/main/resources/srpp/decision/policy_manifest.json
cmp "$SRPP_FEATURE/assumptions/model_inputs.json" backend/src/main/resources/srpp/decision/model_inputs.json
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend,bff -am -Dtest='*Srpp*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
```

## 完成報告

發布及驗收紀錄存於 SRPP 的 `reports/009826-stop-release-20261231/`。

2026-12-31：全部完成。spec 審查第 2 輪、架構審查第 1 輪皆 PASS。後端 4576 項、BFF 1275 項測試 0 失敗，比對資料、V3 清單、權威檢查與 runtime 匯出檢查均通過。正式登錄僅新增一列，business-services、bff、srpp-simulator 已重建且健康，JAR 與模擬器原文相符，9090 連線通過。收盤後初始化計算包以新規則查詢，兩軌皆為 FINAL，009826 為 0 張且原因含 BUILD_WINDOW_CLOSED；日報時窗內的正式計算包，以及 calculation-context 與 calculations 的成功回應（目前為 CONTEXT_NOT_READY），待下一個台股交易日驗收。
