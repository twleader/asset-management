# [t708] 同步 SRPP 確定退休日與未完成資產配置期限

**對應 Requirements:** 187（台股不可變計算包）、199（美股計算包）、208（SRPP 設定與情境）
**前置任務:** t585、t697
**Liquibase changeset:** 無

## 背景

Steven 於 2026-12-25 確定 2028-06-30 退休，原則上退休前完成配置，尚未完成的部分可續至 2028-12-31。原模型以 2027-06-30 退休、最晚至 2028-06-30 過渡。既有台美股業務計算與設定服務沿用原介面。本任務補充上述需求與設計的日期驗收條件。

## 要做什麼

- [ ] 708.1 作為規劃者，我要在 SRPP、設定中心及台美日報採用同一組日期。以 ISO 西元日期 2028-06-30 為正式退休日、薪資及退休前配置快照截止日。2028-07-01 至 2028-12-31 含首尾共六個月，僅未完成配置續辦。不得假設成交、重置生活費、延薪或再自動展延。保留其他風險、金額、配比及個股檢查點。原有比較情境只供分析。
- [ ] 708.2 SRPP 同步薪資現金流、退休日期、換股、退休後適用條件、過渡帳、模擬與產物檢核。新模型在 execution_policy_overrides.rotation_equity_floor_d141 明列 pre_retirement_end 和 active_end。後端換股與零目標出售、BFF 驗證、SRPP 驗證均使用同一版模型，至退休日一般換股股票比重底線為 40%，過渡期依既有完整換股子集證據判斷，已完成用 50%，未完成仍用 40%，缺證依原規降級。2029-01-01 起回復一般 50%。保留舊版沒有這兩欄時原本的日期行為，新版缺一欄或無效時不得放行。不得因日曆日期而免交易條件。
- [ ] 708.3 對未補足的 VT 及 009826，延長原建倉窗口終點至 2028-12-31，保留起點、節奏、日週月上限及各項限制，連動既有 009826 擷取與驗證。VOO 原獨立節奏不變，暫代新建截止跟隨配置期限。更新 Java、Python 及跨語言回歸資料，舊包保持不可變。設定模擬服務用 SRPP 既有匯出器同步，設定目錄基準值、薪資 mirror、嵌入模型及 manifest 依原始位元驗證。
- [ ] 708.4 依原工具重建 runtime、manifest、V3 公式來源指紋、兩端權威產物、正式政策文件、受影響 golden 與 insert-only 登錄 SQL。禁止更動舊 registry、Swagger、資料庫結構、排程、舊報告、券商與通知。離線審查、測試與建置後，兩案各自 feature commit、no-ff 合併與推送，核實遠端，才正式登錄並核對四欄。依 Steven 的維護要求登錄後立即使用精確新 hash 與 Swagger hash 唯讀 GET 台美計算包並留存原件。乾淨 main 重建並重新建立 business-services、bff、srpp-simulator，驗健康、設定、執行資源、模擬目錄與 9090 後再讀。未就緒記為驗收未過。維護 GET 即使時窗外也執行，不能替代合法交易日與時窗內的日報核對，禁止手動啟動 producer、補跑報告、寄信或交易。

## 驗證

以新舊模型測試退休當日、過渡首末日、次日、完成與缺證分流，核對薪資終月、建倉截止及未完成殘額。下列最後三行限兩案正式推送與登錄後執行。執行時使用指定乾淨 main 的正式設定，不啟動另一套服務。

```sh
S=/Users/steven/.codex/worktrees/retire2028-1225/SRPP
export SRPP_RELEASE_WORKTREE="$S"
bash scripts/spec-check.sh
(cd "$S" && python3 scripts/policy_bundle.py rules && python3 scripts/daily_runtime_contract.py check)
python3 "$S/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -pl backend,bff -am -Dtest='*Srpp*Test,DecisionPolicyAuthorityTest' -Dsurefire.failIfNoSpecifiedTests=false package
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services bff srpp-simulator
docker compose -p asset-management up -d --no-deps --force-recreate srpp-simulator business-services bff
docker inspect asset-business-services asset-bff asset-srpp-simulator --format '{{.State.Health.Status}}'
```

## 完成報告

實測結果和發布證據存於 SRPP 的 reports/retire2028-20261225/。
