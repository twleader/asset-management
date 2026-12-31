# [t722] 同步退休承接用途及滿 80 歲生活缺口提款順序

**對應 Requirements:** 187（不可變日報計算包）、208（設定及模擬）、210（退休規則同步）
**前置任務:** t718
**Liquibase changeset:** 無

## 背景

使用者決定以能支付到 90 歲並保留資產為重點。舊模型未指定 VT、SGOV 的承接類別，籌現時也未規定不配息組耗盡後才出售 VOO。資產端須隨同 SRPP 發布。

## 要做什麼

- [ ] 722.1 在 /Users/steven/Project/srpp-d242-20261231 檢查 2040-10-15 起 VT、SGOV 禁新增，VT 限合格美股牛市高檔，SGOV 限十年匯率第 70 百分位以上且扣點差有利，2050-10-15 不強賣。合格賣款供台灣上市高股息與債券 ETF，無指定比例、固定批次或單檔對應，未具體決定時不得模擬自動成交。生活費需賣一般部位時，自 2050-10-15 起先耗盡 009826 及富邦策略 00865B 的合計可售部位，再動用 VOO，其後延續其他資產規則。測試日期前後、部分與跨組缺口、費稅及國泰緊急 00865B 隔離。無遺產稅觸發。緊急定存及國泰各 80 萬元實質目標，保留事故醫療和最後一年無其他資金的例外。合格熊市國泰同窗口最多 40 萬元、保留緊急定存與非緊急債券占總資產至少 5%。
- [ ] 722.2 在 /Users/steven/Project/am-d242-722 同步 backend/src/main/resources/srpp/decision 的 model_inputs.json、policy_manifest.json。經既有工具產生 report 下的 d201-registration.sql 與必要政策投影、兩份報告 golden、srpp-simulator/runtime。核對正式來源與匯出檔一致、日報金融結果未改。不得修改當前權重、公式、資料表、排程、API 或交易權限。
- [ ] 722.3 經獨立審查、離線測試及建置，兩庫功能分支提交、非快轉合併、推送及比對遠端。原 SRPP 工作區保留未提交修改。從已合併 SQL 只新增登錄，精確比對 policy_bundle_sha256、formula_version、policy_document、formula_manifest，衝突停止，舊列不動。登錄後依使用者要求立即以新雜湊唯讀診斷，保留失敗證據。從乾淨 main 以正式設定只重建、重建容器並核對 business-services 及 srpp-simulator，核實健康、JAR 和 runtime 原文、設定與無關容器。由 SRPP 主機實測 9090 連線及新雜湊。窗外診斷不代表排程驗收。不得觸發 producer、產報、寄信或交易。

## 驗證

在資產端功能工作區執行以下命令，正式部署僅於合併推送和登錄之後執行。
```sh
export SRPP_FEATURE=/Users/steven/Project/srpp-d242-20261231
bash scripts/spec-check.sh
cmp "$SRPP_FEATURE/assumptions/policy_manifest.json" backend/src/main/resources/srpp/decision/policy_manifest.json
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
```

## 完成報告

發布收據存於 SRPP 的 reports/d242-20261231/，驗收結果由發布紀錄列示。
