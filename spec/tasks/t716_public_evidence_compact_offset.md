# [t716] 同步日報取證程式支援緊湊時區的 SRPP 規則包

**對應 Requirements:** Requirement 187（D-201 唯讀、同來源的不可變台股日報計算包）
**前置任務:** t715
**Liquibase changeset:** 無

## 背景

2026-12-28 的 Codex 早報及午報以 `+0800` 記錄開始時間。SRPP 版本 c964b35 的公開資訊驗證程式要求時區含冒號，驗證兩份已歸檔報告時回傳 TIMESTAMP_INVALID。修復由 SRPP 將明示的正負 HHMM 正規化為正負 HH:MM，缺時區或格式無效仍須拒絕。舊報告沿用原有時間、引用、評分與規則身分。

SRPP 將取證程式與測試納入規則包。依既有身分比對，資產服務及模擬器要同步新規則包，否則後續報告可能被拒絕。需求及介面不變。

## 要做什麼

- [x] 716.1 以 `/Users/steven/Project/srpp-compact-20261228` 凍結且已通過雙軌與模型檢查的版本為準。確認相較 SRPP c964b35 只有 scripts/public_info_evidence.py、scripts/test_public_info_evidence.py 及衍生的 assumptions/daily_runtime_contract.json、assumptions/policy_manifest.json 有異動。分開記錄規則包識別及檔案 SHA-256。若來源或 main 在驗收過程改變，停止發布並重新核對。
- [x] 716.2 同步原始 manifest 位元組到 backend/src/main/resources/srpp/decision/policy_manifest.json。重產 backend/src/main/resources/srpp/report/d201-registration.sql，限單筆 INSERT 及 ON CONFLICT (policy_bundle_sha256) DO NOTHING。用現有工具重產 backend/src/test/resources/srpp/ 下的 report-same-input-golden.json、report-long-short-exit-golden.json，確認除規則包識別外，所有案例、計算器雜湊及結果相同。
- [x] 716.3 以 SRPP 的 export_settings_runtime.py 同步 srpp-simulator/runtime，只允許 assumptions/policy_manifest.json、runtime-manifest.json 變動。檢查業務服務與模擬器的完整產物及 SQL 產生器測試。既有模型、公式、政策文件、Swagger、API、交易門檻、排程、Java、前端與資料表維持原樣。
- [x] 716.4 兩專案離線驗收後各在功能分支提交，以非快轉方式合併並推送，讀回遠端。由發布者取已合併的 SQL 在單一交易中僅新增規則包，保留全部舊列。逐字核對 policy_bundle_sha256、formula_version、policy_document、formula_manifest。同一雜湊已存在但內容不同時停止。使用乾淨的資產端 main 及正式設定只重建並重新建立 business-services、srpp-simulator，核對健康狀態、JAR 內規則、模型、Swagger、SQL 和模擬器產物與合併版本逐位元相同。
- [x] 716.5 發布者先依本機 Swagger 契約讀完適用路由，部署後從 SRPP 主機唯讀驗證日曆。必須 HTTP 200、availability.tw.status 為 AVAILABLE 且當日唯一的 days[].twTrading 為 true。僅在台北時間 09:05 至 13:30 前，確認新登錄與 JAR 且符合前置讀取條件後，用新規則及 Swagger 身分對 Claude、Codex 各查當時段一次。逐份核實 HTTP 200、FINAL 與身分，保留錯誤及未執行狀態，不能以日曆或健康狀態代替。禁止回填缺失的引用、修改歷史報告與收據、重跑日報、觸發爬蟲或背景計算、寄信、交易或訓練。

## 驗證

在資產端功能工作區執行下列離線驗收，確認已取得本輪凍結的 SRPP 來源。

```sh
export SRPP_FEATURE=/Users/steven/Project/srpp-compact-20261228
bash scripts/spec-check.sh
cmp "$SRPP_FEATURE/assumptions/policy_manifest.json" backend/src/main/resources/srpp/decision/policy_manifest.json
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
```

下列命令僅供發布者在兩庫推送、登錄及設定比對後使用。先完成 716.4 的容器與檔案查驗，再執行 716.5。各段未通過時不得接續。

```sh
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services srpp-simulator
docker compose -p asset-management up -d --no-deps --force-recreate business-services srpp-simulator
docker compose -p asset-management ps business-services srpp-simulator
```

```sh
cd /Users/steven/Project/SRPP
export TZ=Asia/Taipei
curl -fsS "http://127.0.0.1:9090/api/public/trading-calendar?year=$(date +%Y)" | python3 -c 'import json,sys,datetime as d; x=json.load(sys.stdin); print(x["availability"]["tw"]["status"], [r["twTrading"] for r in x["days"] if r["date"]==str(d.date.today())])'
```

僅在 716.5 的全部前置條件成立後查證當前時段計算包。

```sh
BUNDLE=$(python3 -c 'import json; print(json.load(open("assumptions/policy_manifest.json"))["POLICY_BUNDLE_SHA256"])')
SWAGGER=$(shasum -a 256 'docs/9090 Port API Swagger.md' | cut -d' ' -f1)
for CONSUMER in Claude Codex; do
  NOW=$(date +%H%M)
  [ "$NOW" -ge 0905 ] && [ "$NOW" -lt 1330 ] || break
  if [ "$NOW" -lt 1200 ]; then SLOT=09:05; else SLOT=12:00; fi
  curl -sS -i -G http://127.0.0.1:9090/api/public/srpp/report-calculations \
    --data-urlencode "consumer=$CONSUMER" --data-urlencode "tradingDate=$(date +%F)" \
    --data-urlencode "reportSlot=$SLOT" --data-urlencode "policyBundleSha256=$BUNDLE" \
    --data-urlencode "swaggerSha256=$SWAGGER"
done
```

## 完成報告

2026-12-28 台北時間完成。SRPP 合併版本 7ce2b491，資產端部署版本 24791302。雙方 main 與功能分支均已推送並讀回。
- 新規則包 b1eb017159b738f9b7e9c5969ca6308d963125be1bcfa07ba68d7087393b583c，manifest 檔案 af599a1c50e9c28c10657f9b130446d50cf4932f79d1b5084a5a6eaf6f5eb012。SRPP 80 項測試通過。資產端 126 個案例僅規則包識別更動，SQL 產生器 6 項測試通過，Maven 300 項通過。另 2 項未提供私有事故目錄或未啟用容量測試，依設定跳過。
- 13:09 登錄由 147 增至 148 筆，原列完整不變，四欄逐字核符。僅重建並重新建立業務服務與模擬器，掛載、設定與其他容器不變。容器設定的健康檢查均通過，JAR 及模擬器內容與合併版本相符。額外探測業務端未設定為健康檢查的 /actuator/health 回 500，未採用此端點作為驗收依據。
- 9090 在登錄後、部署前兩軌均回 409 POLICY_UNSUPPORTED。部署後第一輪均回可重試的 503 CONTEXT_NOT_READY。等背景自然發布後於 13:11 另行複驗，兩軌 12:00 包均為 200 FINAL，身分、模型、規則及 Swagger 相符，無交易授權。連線驗收只證明版本可讀，部分模組仍有缺件。
- 本次僅維護驗收。當日原日報未重跑，兩份 Codex 歸檔恢復驗證，兩份 Claude 仍因欠缺引用綁定而排除。待後續正式日報自然執行觀察。去識別收據存於 SRPP 的 reports/gemma-evidence-20261228/daily-audit/1300-125830/。
