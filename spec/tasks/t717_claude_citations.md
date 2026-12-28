# [t717] 同步 Claude 日報逐項引用補正的 SRPP 規則包

**對應 Requirements:** Requirement 187（同來源的不可變台股日報計算包）
**前置任務:** t716
**Liquibase changeset:** 無

## 背景

12 月 28 日 Claude 台股早午報都存有新聞原件，卻欠缺六項引用對照。原先的提醒無法保證補正。使用者要求在產報時強制補正，保留未來人工複核及評估資料。SRPP 取證程式列入規則包，兩端須同步識別。

## 要做什麼

- [x] 717.1 在 /Users/steven/Project/srpp-citations-20261229 以 7ce2b49 為基準驗證 SRPP。台股 Claude 核心 09:05、12:00 的組表、預檢、正式渲染均須檢查實讀快照、當輪與規則身分、六類明列引用、時間及輸入指紋。已評含零分需有有效新聞或同輪公開附件。缺件要具體退回，僅從當輪原件補正再驗，不能靠提醒放行。封存請求前核實最終正文唯一對上零缺口的評分版本。已成功送出不重送。驗證錯誤拒絕、補正可通過及舊報可讀，禁止更動評分、舊報告或授權。保留 Codex、獨立附錄、美股行為。重產 runtime contract 與 policy manifest，核對雙軌、模擬及規則，記錄 bundle、manifest、模型、Swagger 指紋。
- [x] 717.2 在 /Users/steven/Project/am-citations-717 從凍結的 SRPP 複製 assumptions/policy_manifest.json 至 backend/src/main/resources/srpp/decision/，重產 backend/src/main/resources/srpp/report/d201-registration.sql、backend/src/test/resources/srpp/ 下 report-same-input-golden.json 和 report-long-short-exit-golden.json。用 export_settings_runtime.py 同步 srpp-simulator/runtime，限其 assumptions/policy_manifest.json 及 runtime-manifest.json。SQL 只允許單筆 INSERT 與 ON CONFLICT (policy_bundle_sha256) DO NOTHING。同值按全文核對，不同值停止。檢查原金融測資除規則包識別外逐值相等，政策文件、公式、模型、Swagger、排程、資料表、Java 與 UI 不變。
- [x] 717.3 規格審查、架構查核和離線測試後，兩專案各功能分支提交、非快轉合併 main、推送及讀回。原 SRPP 工作目錄只快轉，保留未提交變更。來源漂移應停止並重驗。由合併版本執行登錄交易，逐字核對所有舊列與新增列的 policy_bundle_sha256、formula_version、policy_document、formula_manifest。正式登錄後及部署後分別由 SRPP 對 9090 的 GET /api/public/srpp/report-calculations 用當日台北日期、時段、新 policyBundleSha256、現有 swaggerSha256 和 Claude、Codex 逐軌查詢並保存結果，記錄身分與錯誤，503 不算通過。遵循使用者登錄後立即查詢指示，時窗外僅維護診斷，正式採用仍待交易日合法時窗內自然產報驗證。
- [x] 717.4 以乾淨的 /Users/steven/Project/asset-management-main、正式設定和原 Compose 專案只重建並重新建立 business-services 與 srpp-simulator。確認新映像、容器、掛載、設定、健康狀態與無關服務不變，核對 JAR 內模型、規則、SQL、Swagger 和模擬器執行檔案與合併版本逐位元相同。由 SRPP 依已讀 Swagger 唯讀驗證 9090 日曆、指數及報價。禁止手動啟動計算、重跑日報、調整排程、寄信、交易或訓練。

## 驗證

在資產端功能工作區，以已凍結的 SRPP 功能工作區執行。正式部署僅在上述發布條件成立後由發布者執行。

```sh
export SRPP_FEATURE=/Users/steven/Project/srpp-citations-20261229
bash scripts/spec-check.sh
cmp "$SRPP_FEATURE/assumptions/policy_manifest.json" backend/src/main/resources/srpp/decision/policy_manifest.json
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
```

## 完成報告

2026-12-29 台北時間完成程式發布與部署。SRPP 合併版本 c9f4a282，資產管理部署版本 46d5c43a。兩端功能分支與 main 已推送並讀回。SRPP 日報工作區快轉後原本五項未提交變更的內容維持原樣。

- SRPP 更新組表、預檢、渲染、公開取證與歸檔程式、測試、日報規格、腳本說明、變更紀錄及兩份清單。Python 3.10 與 3.14 各通過 245 項。兩個時段從合併版固定來源產生的範本都含六類空白引用。以 12 月 28 日隔離副本逐筆移除早報 17 筆及午報 12 筆引用，即使重算輸入指紋仍全部遭拒。補正後的離線測試資料可由 Gemma 核對。原件未修改，兩份 Claude 舊報維持補對參考狀態，未授權訓練。
- 規則包 184caf62f2c7d534518a2b276d694269aefac7d17c3dd77c11d0116be3ac4ced，manifest 檔案 be60f64a0abefd9781c5828cb61b5bfb03b844431885b9660d6e09a1947cdafe。資產端依 717.2 更新六檔。126 筆固定案例及登錄 SQL 僅更換規則包識別。SQL 測試 6 項共 264 次斷言通過。Maven 通過 300 項，缺 SRPP_INCIDENT_DIR 及 srpp.report.size-probe 略過兩項，無失敗。
- 04:34 登錄由 148 增至 149 筆，既有資料不變，新增四欄逐字一致。僅重建並重新建立業務服務與模擬器，兩者健康。設定、掛載及其他服務容器未變動，業務 JAR 五個檔案與模擬器 25 個檔案均符合合併版本。啟動未執行資料庫遷移，台美股報告清理數均為零。
- 04:34 登錄後與 04:35 部署後，Claude、Codex 精確查詢當日 09:05 計算包均回 HTTP 400 INVALID_REQUEST。SrppReportReadService 在時段開始前即拒絕。日曆、指數、報價均為 HTTP 200。維護查詢未驗收正式採用，仍待合法時段自然產報。未補跑、調整排程或送出報告。去識別紀錄位於 SRPP 的 reports/claude-citations-20261229/。
