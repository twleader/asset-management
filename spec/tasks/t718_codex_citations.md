# [t718] 同步 Codex 台股早午報逐項引用、附件及評分版本的 SRPP 規則包

**對應 Requirements:** Requirement 187（D-201 依相同規則身分提供不可變的台股日報計算包）
**前置任務:** t717
**Liquibase changeset:** 無

## 背景

台股早報缺少美台通膨來源的當輪附件，午報曾在暫存目錄執行，歸檔時無法對應正式實讀與評分檔。Codex 過去只有提醒與另行檢查。這次在 SRPP 使缺件可補正且未通過不得交付。列管的產報程式及手冊會改變規則包身分，資產端需同步既有規則與登錄產物。沿用現有 API 和資料模型。

## 要做什麼

- [x] 718.1 在 /Users/steven/Project/srpp-codex-citations-20261229 以 d196d63 為基準，核對 Codex 09:05 及 12:00 的固定來源與當輪目錄。組表、預檢、正式渲染強制六類對照及輸入指紋，零分的已評項也要有來源。外部公開原件須逐類留下可驗的出處、時間及內容指紋，實讀美台通膨兩來源必須分別有原件。缺件須由產報者在本輪用實讀證據補齊、重算並複驗。無法驗證即停止送出，不可猜填、改分或事後補抓。發布前驗證最終正文唯一對應完整評分版本，結果不明或已送出的本機失敗不得重送。驗證兩時段錯誤拒絕、補正後成功、舊報及 Claude 相容。不重跑歷史報告、不授權訓練。重產 daily_runtime_contract 及 policy_manifest 並核對雙軌、模擬、規則和完整來源指紋。
- [x] 718.2 在 /Users/steven/Project/am-codex-citations-718 同步凍結的 assumptions/policy_manifest.json 至 backend/src/main/resources/srpp/decision/。由既有產生器更新 backend/src/main/resources/srpp/report/d201-registration.sql、backend/src/test/resources/srpp/report-same-input-golden.json 及 report-long-short-exit-golden.json，匯出 srpp-simulator/runtime 的 assumptions/policy_manifest.json 與 runtime-manifest.json。檢查 SQL 僅單筆 INSERT 並 ON CONFLICT (policy_bundle_sha256) DO NOTHING。除規則包識別及相應檔案指紋外，金融案例結果、公式、模型、政策文件、Swagger、排程、Java、UI 及資料表不變。
- [x] 718.3 通過規格審查、架構檢查、離線建置與測試後，兩庫功能分支提交、非快轉合併 main、推送並讀回。原 SRPP 日報工作區只快轉，保留未提交工作。逐位元核對合併來源，漂移則停止。依 Task 504 順序由已合併版本執行登錄交易，驗證舊列未變及新列 policy_bundle_sha256、formula_version、policy_document 和 formula_manifest 全文。同值沿用，衝突停止。
- [x] 718.4 登錄後才從乾淨 /Users/steven/Project/asset-management-main 依正式設定原專案重建及重新建立 business-services 和 srpp-simulator。驗證新映像、健康、實際 JAR 的模型、規則包、SQL、Swagger、政策及模擬器執行檔案和合併版一致，其他容器與設定不變。從 SRPP 依 Swagger 唯讀驗證 9090 日曆、指數及報價。正式計算包採用須在合法時窗由自然產報另驗。禁止手動啟動計算、產報、寄信、下單或訓練。

## 驗證

在資產端功能工作區使用核定的 SRPP 來源。兩端發布前皆只做離線驗證及建置。

```sh
export SRPP_FEATURE=/Users/steven/Project/srpp-codex-citations-20261229
bash scripts/spec-check.sh
cmp "$SRPP_FEATURE/assumptions/policy_manifest.json" backend/src/main/resources/srpp/decision/policy_manifest.json
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
```

## 完成報告

2026-12-29，台北時間。SRPP 的 66152471 和資產管理的 3aae46f2 都完成非快轉合併、推送及遠端核對。日報工作區只做快轉，原有五份未提交差異逐位元不變。早、午盤的設定與提示詞皆維持原值。

- 規則包 `cf5aecca0757e86e5a54cb4abeeabc0a3b8684307265aacc81d0bf560402dae3`。規則清單 `a10753e01b12ba214f2c529f1765a993d492917a2a6d5477500bce1e3f5bc7ce`。兩軌及模擬各通過 303 個列管檔案。兩個時段以合併版做隔離啟動測試，各有六項引用欄位。
- 規格及架構審查均通過。Python 3.10 與 3.14 各 261 項通過。抽掉 24 筆引用、任一通膨附件、替換正文或破壞評分版本都受阻。補齊的兩個模擬時段皆由 Gemma 查核通過。另測美股預檢，3.14 的 23 項全過，3.10 有 8 項失敗，與原基底相同。
- 126 份案例計算結果未變。Ruby 6 項與 264 個斷言通過。Maven 300 項通過，私有事件回放與容量探測因未設測試參數而略過。正式登錄由 149 筆增至 150 筆，舊列未變，新列四欄全文與正式 SQL 相符。
- 從乾淨的合併版重新建置及建立兩個指定服務，健康檢查通過。JAR 內五份檔案和模擬器 25 份檔案與來源相符，設定、掛載及其餘八個容器未變。從 SRPP 呼叫 9090 的三個唯讀端點均回 200，核對日曆 365 日、指數 21 筆、報價 23 筆。
- 部署時已收盤。正式計算與排程採用為 `NOT_YET_EXECUTED`，由下一次合法時段的自然產報另驗。既有歸檔與缺件狀態不變，未啟動訓練、交易或寄送。私有驗收紀錄存於 SRPP 的 `reports/codex-citations-20261229/`。
