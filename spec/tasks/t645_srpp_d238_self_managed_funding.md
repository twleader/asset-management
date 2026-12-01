# [t645] SRPP D-238：資金池底線、D-218 免核准 wave、00865B 券商別子帳與高股息補足自行掌握來源

**對應 Requirements:** Requirements 187／193（日報計算包正式計算與規則身分）
**前置任務:** t644（BFF 台股 D-236 policy 雜湊綁定）
**Liquibase changeset:** 無

## 背景

2026-12-01 Steven 核准 SRPP D-238（SRPP `docs/DECISION_LOG.md` D-238；SRPP 分支 `claude/d218-wave-source-missing-af6a82`，候選 bundle 於凍結後確定）。起因：

- D-218 自 2026-11-14 要求的「正式核准 wave＋固定預算＋10%／30%／100% 分段」沒有任何來源能建立；9090 `stabilization()` 讀 `topup-state.stabilization.<code>`，該來源從未存在 → `STABILIZATION_STATE_UNAVAILABLE`。
- `topup-state` 整個來源不存在（`SrppReportExtraCaptureAdapter` 一律寫 `TOPUP_STATE_CANONICAL_SOURCE_UNAVAILABLE`）。DIVIDEND_TOPUP 迴圈因此在 `!sourceVerified||!pendingVerified` 一律 `TOPUP_CAPACITY_SOURCES_UNAVAILABLE`；BFF 對所有 ACTIONABLE 買腿要求 `SHARED_CURRENCY_CAPACITY` 引用 `topup-state` 且為 VERIFIED，所以高股息補足腿從未可能可執行。
- 00865B 子帳證據在 `DecisionInputCaptureAdapter` 寫死 `UNAVAILABLE/SUBACCOUNT_UNVERIFIED`（"missing-account-and-pending-source"），`SrppReportFubonOverlay` 也把 00865B pending 固定為 `SUBACCOUNT_UNVERIFIED`，兩條 00865B 債券腿永遠 0 張。

Steven 指示「任何股票價位合理都可以買，錢我會自己調度」，並逐項核准下列規則。

## 要做什麼

所有新行為只在 `model_inputs.execution_policy.self_managed_funding_d238.enabled == true` 時啟用；舊 bundle 逐位元不變。**不得**把 `topup-state` 偽造成 VERIFIED 來源；改為讓 D-238 路徑不再引用它。

- [ ] 645.1 **資金底線**：`stock_purchase_funding_policy_d150.twd_total_deposit_floor_twd` 由 SRPP 改為 3,050,000（80 萬緊急定存＋三年生活費 225 萬，按日通膨），`Policy.totalFloor()` 已由 `DecisionPolicyAuthority` 讀此鍵，計算器不需改公式；清查 Java 測試與 golden 內寫死 1,550,000 的斷言並改為讀 model 或更新。台幣定存 80 萬底線不變。熊市動用生活費例外（底線 155 萬）9090 不路由，維持現狀。
- [ ] 645.2 **00865B 子帳（D-238）**：`DecisionInputCaptureAdapter` 以同輪 `/api/assets/latest` snapshot 的 00865B 列依 `brokerDisplayName`（或 brokerId 對照）分帳：`self_managed_funding_d238.subaccount_00865B_broker_roles` 定義「國泰證券＝EMERGENCY、富邦證券＝STRATEGIC」。兩券商皆可對帳（live 與 snapshot 列 holdingId／shares 一致）時 `subaccounts` 來源 `VERIFIED/COMPLETE`，`emergencyValue`＝國泰列 liveValue 合計；某券商無列時不推定為 0——該子帳視為 0 只在 snapshot 本身完整（L0 已通過、券商帳戶列在資產來源存在）時成立，否則 UNAVAILABLE。00865B 的 `pending` 改為 `PASS/D238_SELF_MANAGED_PENDING`（含 Fubon overlay 那一行），`position` 用 subaccounts 證據。未知其他券商持有 00865B → UNAVAILABLE。
- [ ] 645.3 **DIVIDEND_TOPUP（四檔）**：D-238 下不讀 `topup-state`：執行帳戶固定 `國泰證券/HIGH_DIVIDEND_TOPUP`（EXECUTION_ACCOUNT PASS `D238_POLICY_ACCOUNT`）；STOP 以當輪目前比重≥`detailed_target_allocation_2027` 目標判定（≥ 則 BLOCK `TOPUP_TARGET_REACHED`，否則 PASS `D238_CURRENT_WEIGHT_BELOW_TARGET`）；REGIME 只有已驗證來源明示 `DEFENSIVE`／`REBALANCE_BEAR_WINDOW` 才 BLOCK，無來源 PASS `D238_NO_VERIFIED_DEFENSIVE_OR_BEAR`；PENDING 與 SCHEDULED_DCA 為 PASS `D238_SELF_MANAGED_PENDING`／`D238_SELF_MANAGED_DCA`，pending／DCA 張數與金額以 0 計入容量；TRADABILITY 無官方來源時比照 D-215 例外 `UNAVAILABLE/D144_OFFICIAL_SOURCE_UNAVAILABLE_BEST_LEVEL_LIMIT_ONLY`（限價收緊至賣一，數量不減）。成交帳（ledger）日／週張數、report-reservations、QUOTE、RADAR、STRATEGIC_PRICE、TIER、QUOTAS、FUNDING、DEPTH、ALLOCATION、CLASSIFICATION 原樣。D-238 腿所有收據 `inputRefs` 移除 `topup-state`；`SHARED_CURRENCY_CAPACITY` 對 D-238 補足腿 refs 為 `{assets, report-reservations, policy}`。其他策略的 SHARED_CURRENCY_CAPACITY 與 topup-state 引用不變。
- [ ] 645.4 **D-218 止穩**：D-238 下 `stabilization()` 不讀 wave；以 `SrppDividendStabilization.observe` 的 20 完成交易日觀察判定：`completed_no_new_low_sessions ≥ 2` 且當輪即時最低價不低於觀察低點 → D218_STABILIZATION `PASS`，values 恰一筆 `d218Stabilized`（BOOLEAN、EXACT、1、subject=symbol），refs `{market:台股:<code>, assets, policy, ledger, report-reservations, classifications}`；未滿兩日 → `BLOCK/WAIT_TWO_COMPLETED_SESSIONS`。facts：`d218Stabilized`、`d218AnchorLow`（觀察低點，配息調整後）照出；`d218UsedBudget`、`d218CumulativeFraction`、`d218BudgetCeiling` 不再產出（BFF FACT_NAMES 仍允許，非必要）；sizing 不再傳 `maximumDebitTwd`。
- [ ] 645.5 **驗證器同步**：BFF `SrppReportResponseValidator` 與後端 `SrppReportEnvelopeValidator`：D-238 bundle 時 DIVIDEND_TOPUP 腿 refs 不含 topup-state、D218_STABILIZATION 為單一 `d218Stabilized=1` 值且不再要求 `d218BudgetCeiling`、TRADABILITY 允許上述 D144 UNAVAILABLE 例外；00865B 腿 SUBACCOUNTS 引用 `subaccounts` 來源（VERIFIED）。SRPP 端 `verify_srpp_report_calculations.py`／`report_evidence_guard.py` 已在 SRPP 分支按同契約修改（`d238_enabled`）。
- [ ] 645.6 Swagger 文字（DIVIDEND_TOPUP facts、D218 receipt、00865B subaccounts 描述）依 Task 504 鏈同步；golden、registry、`d201-registration.sql` 依 `/srpp-policy-release`。
- [ ] 645.7 測試：每項 D-238 行為一正一反（含：國泰／富邦各有列、某券商缺列、snapshot 不完整、其他券商持有 00865B、比重達標停買、DEFENSIVE 已驗證阻擋、無來源視為 NORMAL、未滿兩日等待、即時跌破觀察低點等待、舊 bundle 行為不變）；全 backend／BFF 測試與基準比對。

## 驗證

```sh
bash scripts/spec-check.sh
/usr/local/apache-maven/current/bin/mvn -q -f backend/pom.xml test
/usr/local/apache-maven/current/bin/mvn -q -f bff/pom.xml test
python3 scripts/check-srpp-report-authority.py --srpp-root <SRPP D-238 worktree> --check
python3 scripts/generate-srpp-report-golden.py --srpp-root <SRPP D-238 worktree> --check
git diff --check
```

## 完成報告

- SRPP 規則包與 9090 登錄必須同批發布（Task 504 鏈）；在 9090 未登錄新 bundle 前不得推進 SRPP live checkout，否則 report-calculations 409。
- 部署須避開 09:05／12:00 日報（含 13:30 讀取期限）、11:46–11:55 與 21:35、22:25–22:32 匯出，以及 22:35–23:45 美股窗口。
