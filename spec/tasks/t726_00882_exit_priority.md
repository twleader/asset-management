# [t726] 同步 00882 退出優先順序規則包

**對應 Requirements:** 187（不可變日報計算包）、208（設定及模擬）
**前置任務:** t725
**Liquibase changeset:** 無

## 背景

2026-12-31 早報 Claude 依 D-134 建議賣出 00882，Codex 依 D-236／D-227 續抱。使用者決定以 D-134 優先（SRPP D-243），並要求發布。

## 要做什麼

- [x] 726.1 從 /Users/steven/Project/SRPP/.claude/worktrees/claude-codex-suggestions-b933d9 的已驗證提交同步 `backend/src/main/resources/srpp/decision/policy_manifest.json`，以 `scripts/srpp-report-policy-register.rb` 重產 `backend/src/main/resources/srpp/report/d201-registration.sql`。
- [x] 726.2 重產 `backend/src/test/resources/srpp/` 的 `report-same-input-golden.json`、`report-long-short-exit-golden.json`，差異只能是規則包雜湊。以 `export_settings_runtime.py` 更新 `srpp-simulator/runtime`。不修改正式 Java、公式、`model_inputs.json`、政策投影、Swagger、資料表或排程。
- [x] 726.3 獨立審查後，兩庫功能分支各自非快轉合併並推送 main。從已合併的 SQL 只新增正式登錄，其他歷史列不變。重建 business-services 與 srpp-simulator，核對容器健康、JAR 與模擬器原文及 SRPP 主機 9090 連線。不得手動啟動 producer、重跑日報、寄信或交易。

## 驗證

```sh
export SRPP_FEATURE=/Users/steven/Project/SRPP/.claude/worktrees/claude-codex-suggestions-b933d9
bash scripts/spec-check.sh
cmp "$SRPP_FEATURE/assumptions/policy_manifest.json" backend/src/main/resources/srpp/decision/policy_manifest.json
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am test
```

## 完成報告

發布及驗收紀錄存於 SRPP 的 `reports/00882-priority-release-20261231/`。

2026-12-31：全部完成。規格審查第 2 輪與架構審查第 1 輪 PASS，後端完整測試 0 失敗。正式登錄僅新增一列，business-services 與 srpp-simulator 已重建且健康，JAR 與模擬器原文相符，9090 連線通過。日報時窗內的正式採用待下一個台股交易日驗收。
