# [t724] 年度收入明細匯出修正的跨專案發布

**對應 Requirements:** 187（不可變日報計算包）、208（設定及模擬）、210（退休規則同步）
**前置任務:** t722
**Liquibase changeset:** 無

## 背景

使用者要求合併、推送、發布及部署 SRPP 修正 b3020415d1f134f35acddc7b918859f878e8ceb6。D-222 沒有固定配置殖利率，舊年度明細讀取未定義變數。修正採逐檔同路徑收入，保留 D-242 決策。

## 要做什麼

- [ ] 724.1 核對 SRPP 既有修正與測試證據。以歷史資料驗證 CSV、各期稅前稅後金額、續存利息、期間與跨批次分位數，確認開關匯出不改變資產與存續。明確區分歷史測試與正式試算。
- [ ] 724.2 從 /Users/steven/Project/srpp-income-fix-20261231 的已驗證內容同步 backend/src/main/resources/srpp/decision/policy_manifest.json。確認 model_inputs.json、政策投影、V3 公式及 Swagger 原文不變。重產 report 下的 d201-registration.sql、兩份日報 golden 與 srpp-simulator/runtime。僅執行離線測試及建置，不在設定中心加入命令列報表，不變更交易權限。
- [ ] 724.3 獨立審查後推送既有 SRPP 功能提交和本庫功能提交，各自非快轉合併並推送 main，核對遠端內容。保留日報工作區既有修改。從已合併的 SQL 只新增正式登錄，核對完整雜湊、公式版本、政策文件與公式清單，其他歷史列不變。依使用者要求立即以精確雜湊唯讀診斷，保留失敗證據。從乾淨 main 及正式設定重建並重新建立 business-services、srpp-simulator，核對容器、JAR、模擬器原文及 SRPP 主機 9090 連線，再驗證業務 API。不得手動啟動 producer、重跑日報、寄信或交易。

## 驗證

以下於本庫功能工作區執行。正式服務驗收於兩庫推送及登錄後進行。
```sh
export SRPP_FEATURE=/Users/steven/Project/srpp-income-fix-20261231
bash scripts/spec-check.sh
cmp "$SRPP_FEATURE/assumptions/policy_manifest.json" backend/src/main/resources/srpp/decision/policy_manifest.json
cmp "$SRPP_FEATURE/assumptions/model_inputs.json" backend/src/main/resources/srpp/decision/model_inputs.json
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
```

## 完成報告

發布及驗收紀錄存於 SRPP 的 reports/annual-income-release-20261231/。
