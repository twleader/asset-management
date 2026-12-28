# [t715] 同步公開資訊取證相容修正的 SRPP 規則包

**對應 Requirements:** Requirement 187（D-201 台股不可變完整報告計算包）
**前置任務:** t713
**Liquibase changeset:** 無

## 背景

2026 年 12 月 28 日 09:05 Claude 台股早報已實讀公開資訊並歸檔，但取證紀錄為 INPUT_UNVERIFIED。匯出時間有 9 位小數秒，Claude 環境的 Python 3.10 標準解析只收 3 或 6 位。同輪還漏填評分引用對照，且環境不能刪除暫存檔，清理時拋出 RecursionError。Codex 以相同原件核對通過。

SRPP 已在 scripts/public_info_evidence.py 與 scripts/daily_report_preflight.py 修正，規則包識別因此改變。資產端內嵌的規則包必須與 SRPP 相同，否則 9090 計算包以 409 拒絕。

## 要做什麼

- [x] 715.1 將 SRPP 凍結的 assumptions/policy_manifest.json 原始 bytes 同步到 backend/src/main/resources/srpp/decision/policy_manifest.json。規則包 SHA-256 為 b68d1be0685c3dfd66ec9be31efa70029ad64ff5c84052d1b5979ed52b05db5c，manifest 檔案 SHA-256 為 ab3638faabb215db3a2b2e264c97a8809f378950e61157976ee9221e099b09cf。model_inputs.json 與 Swagger 應原本就逐位元相同，不改寫。
- [x] 715.2 以 scripts/srpp-report-policy-register.rb 產生 backend/src/main/resources/srpp/report/d201-registration.sql，先寫暫存檔並確認非空再取代。維持 INSERT 與 ON CONFLICT DO NOTHING，不含 UPDATE 或 DELETE。
- [x] 715.3 以 scripts/generate-srpp-report-golden.py 與 scripts/generate-srpp-long-short-exit-golden.py 重產 backend/src/test/resources/srpp/report-same-input-golden.json 與 report-long-short-exit-golden.json。除規則包識別外，所有案例輸入、輸出與計算器雜湊須與 main 相同。
- [x] 715.4 以 SRPP 的 scripts/export_settings_runtime.py 同步 srpp-simulator/runtime，並以 --check 核對。只允許 assumptions/policy_manifest.json 與 runtime-manifest.json 改變。
- [x] 715.5 不改 Java、前端、模型、公式、政策文件、Swagger、API、資料表、排程或任何買賣條件。不改寫舊報告與已封存輪次，不補跑報告、不寄信、不交易。
- [x] 715.6 兩庫各自 feature commit、main no-ff merge、push 並讀回遠端後，從已合併 main 的 SQL 以單一交易登錄。登錄前後核對舊列全文不變，新列 policy_bundle_sha256、formula_version、policy_document、formula_manifest 四欄與產生器相同。再從乾淨 main 重建 business-services 與 srpp-simulator，核對健康狀態與 JAR 內規則檔。
- [x] 715.7 部署後做 9090 執行期驗收，不以靜態雜湊、健康檢查或日曆代替。先唯讀 GET /api/public/trading-calendar?year=<YYYY>，要求 HTTP 200 且 availability.tw.status 為 AVAILABLE，只以 days[].twTrading 為 true 判定目標交易日。僅在該交易日台北時間 09:05 <= now < 13:30，且新規則包的登錄列與 JAR 內規則檔都已唯讀核對後，才從 SRPP 主機以新 policyBundleSha256、現行 swaggerSha256、consumer（Claude 與 Codex 各一次）、tradingDate（當日台北日期）與當日已到時點的 reportSlot（09:05 或 12:00）GET /api/public/srpp/report-calculations，核對回應身分並保存原回應。非 200 時原樣保存錯誤，記為正式驗收未通過，不以健康檢查代替。時窗外、休市日或尚未到目標日記為 NOT_YET_EXECUTED。不得手動 POST observer、呼叫 producer、重跑報告、寄信或交易。

## 驗證

SRPP_FEATURE 為受控 SRPP worktree 的絕對路徑。從 cd 起的指令只在兩庫推送與資料庫登錄完成後執行，最後兩個 GET 只在 715.7 的時窗內執行。REPORT_SLOT 為 09:05 或 12:00。

```sh
export SRPP_FEATURE=/Users/steven/Project/SRPP/.claude/worktrees/public-evidence-py310-8166a3
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services srpp-simulator
docker compose -p asset-management up -d --no-deps --force-recreate business-services srpp-simulator
docker compose -p asset-management ps business-services srpp-simulator
curl -sS "http://127.0.0.1:9090/api/public/trading-calendar?year=$(TZ=Asia/Taipei date +%Y)" | python3 -c 'import json,sys,datetime as d; x=json.load(sys.stdin); t=str(d.datetime.now(d.timezone(d.timedelta(hours=8))).date()); print(x["availability"]["tw"]["status"], [r["twTrading"] for r in x["days"] if r["date"]==t])'
for CONSUMER in Claude Codex; do
  curl -sS -i -G http://127.0.0.1:9090/api/public/srpp/report-calculations \
    --data-urlencode "consumer=$CONSUMER" --data-urlencode "tradingDate=$(TZ=Asia/Taipei date +%F)" --data-urlencode "reportSlot=$REPORT_SLOT" \
    --data-urlencode "policyBundleSha256=b68d1be0685c3dfd66ec9be31efa70029ad64ff5c84052d1b5979ed52b05db5c" \
    --data-urlencode "swaggerSha256=2e20f36282c2fbb848801ae361fbdc282f301a6dae06927e9924c9c56748a8f4"
done
```

## 完成報告

715.1–715.7 已於 2026-12-28 完成。

- 提交：SRPP main 為 c964b35efa394a8fc0abc7b4c49b4e97e6d3df70，資產端發布用 main 為 541690b799961b36c32cea124379442544c7bea6，兩庫均以 no-ff 合併並讀回遠端。
- 登錄：12:38:04 以單一交易登錄，146 筆增為 147 筆，舊列全文不變，新列四欄與產生器相同。舊容器隨即以 409 POLICY_UNSUPPORTED 拒絕新規則包，屬部署前預期結果。
- 部署：12:41 從乾淨 main 重建 business-services 與 srpp-simulator，兩者 healthy。環境設定、掛載與前一容器相同，其他容器未重建。JAR 內規則檔、模型、Swagger、登錄 SQL 與模擬器身分檔逐位元相同。
- 啟動副作用：報告保留期清理依 Task 707 刪除 2026-12-11 的過期 base 589 筆，引用中的 14 筆均保留。API 錯誤紀錄依既有 30 天期限刪除 5 筆。DAX 日線落後，自動回補一次。沒有補跑匯出或備份。
- 9090：12:42 日曆為 AVAILABLE 且當日為台股交易日，Claude 與 Codex 的 12:00 計算包各查一次，均為 HTTP 200、FINAL，規則包與 Swagger 身分相符。12 個模組的狀態與部署前舊規則包相同。
- 實際資料對照：當日 Claude 09:05、Claude 12:00 與 Codex 12:00 的封存原件，在 Python 3.10.22 以舊程式核對均失敗，以新程式均通過。
- 尚待確認：新版尚未經正式日報自然執行。評分引用對照仍由 LLM 填寫，漏填時程式只提醒，不阻擋報告。
