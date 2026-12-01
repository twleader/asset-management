# [t645] SRPP D-238：資金池底線、D-218 免核准 wave、00865B 券商別子帳與高股息補足自行掌握來源

**對應 Requirements:** Requirements 187／193（日報計算包正式計算與規則身分）
**前置任務:** t644（BFF 台股 D-236 policy 雜湊綁定）
**Liquibase changeset:** 無

## 背景

2026-12-01 Steven 核准 SRPP D-238（SRPP `docs/DECISION_LOG.md` D-238；SRPP 分支 `claude/d218-wave-source-missing-af6a82`，候選 bundle 於凍結後確定；消費端修正另在 `codex/d238-consumer-release-20261202` 的 `2b0cca5`，屬發布前必驗依賴，見 645.5a）。起因：

- D-218 自 2026-11-14 要求的「正式核准 wave＋固定預算＋10%／30%／100% 分段」沒有任何來源能建立；9090 `stabilization()` 讀 `topup-state.stabilization.<code>`，該來源從未存在 → `STABILIZATION_STATE_UNAVAILABLE`。
- `topup-state` 整個來源不存在（`SrppReportExtraCaptureAdapter` 一律寫 `TOPUP_STATE_CANONICAL_SOURCE_UNAVAILABLE`）。DIVIDEND_TOPUP 迴圈因此在 `!sourceVerified||!pendingVerified` 一律 `TOPUP_CAPACITY_SOURCES_UNAVAILABLE`；BFF 對所有 ACTIONABLE 買腿要求 `SHARED_CURRENCY_CAPACITY` 引用 `topup-state` 且為 VERIFIED，所以高股息補足腿從未可能可執行。
- 00865B 子帳證據在 `DecisionInputCaptureAdapter` 寫死 `UNAVAILABLE/SUBACCOUNT_UNVERIFIED`（"missing-account-and-pending-source"），`SrppReportFubonOverlay` 也把 00865B pending 固定為 `SUBACCOUNT_UNVERIFIED`，兩條 00865B 債券腿永遠 0 張。

Steven 指示「任何股票價位合理都可以買，錢我會自己調度」，並逐項核准下列規則。

## 要做什麼

所有新行為只在 `model_inputs.execution_policy.self_managed_funding_d238.enabled == true` 時啟用；舊 bundle 逐位元不變。**不得**把 `topup-state` 偽造成 VERIFIED 來源；改為讓 D-238 路徑不再引用它。

- [ ] 645.1 **資金底線**：`stock_purchase_funding_policy_d150.twd_total_deposit_floor_twd` 由 SRPP 改為 3,050,000（80 萬緊急定存＋三年生活費 225 萬，按日通膨），`Policy.totalFloor()` 已由 `DecisionPolicyAuthority` 讀此鍵，計算器不需改公式；清查 Java 測試與 golden 內寫死 1,550,000 的斷言並改為讀 model 或更新。台幣定存 80 萬底線不變。熊市動用生活費例外（底線 155 萬）9090 不路由，維持現狀。
- [ ] 645.2 **00865B 子帳（D-238）**：`DecisionInputCaptureAdapter` 以同輪 `/api/assets/latest` snapshot 的 00865B 列依 `brokerDisplayName`（或 brokerId 對照）分帳：`self_managed_funding_d238.subaccount_00865B_broker_roles` 定義「國泰證券＝EMERGENCY、富邦證券＝STRATEGIC」。兩券商皆可對帳（live 與 snapshot 列 holdingId／shares 一致）時 `subaccounts` 來源 `VERIFIED/COMPLETE`，`emergencyValue`＝國泰列 liveValue 合計；某券商無該檔持股列時一律 UNAVAILABLE，不因 snapshot 完整而推定為 0。共用 `DecisionInputCaptureAdapter` 保留原 pending evidence（`UNAVAILABLE/SUBACCOUNT_UNVERIFIED`）；僅正式報告的 `SrppReportFubonOverlay` 與 D-238 三參數 `DailyDecisionCalculator.calculate` 產生 00865B 政策 PENDING 收據 `PASS/D238_SELF_MANAGED_PENDING`，其 `inputRefs` 恰 `{policy}`。非報告 evaluate 沿二參數計算器保留原 pending evidence 與引用，避免 PASS 收據引用 UNAVAILABLE 來源的契約回歸；`pending:00865B` 來源本身維持原 `UNAVAILABLE`，不得改寫為 VERIFIED。`position` 用 subaccounts 證據。國泰、富邦任一券商缺 00865B 列、任一列無法對帳，或其他券商持有 00865B，`subaccounts` 一律 `UNAVAILABLE`，兩條 00865B 腿 BLOCKED。
- [ ] 645.3 **DIVIDEND_TOPUP（四檔）**：D-238 下不讀 `topup-state`：執行帳戶固定 `國泰證券/HIGH_DIVIDEND_TOPUP`（EXECUTION_ACCOUNT PASS `D238_POLICY_ACCOUNT`）；STOP 以當輪目前比重≥`detailed_target_allocation_2027` 目標判定（≥ 則 BLOCK `TOPUP_TARGET_REACHED`，否則 PASS `D238_CURRENT_WEIGHT_BELOW_TARGET`）；REGIME 只有已驗證來源明示 `DEFENSIVE`／`REBALANCE_BEAR_WINDOW` 才 BLOCK，無來源 PASS `D238_NO_VERIFIED_DEFENSIVE_OR_BEAR`；PENDING 與 SCHEDULED_DCA 為 PASS `D238_SELF_MANAGED_PENDING`／`D238_SELF_MANAGED_DCA`（未成交掛單與未扣款定期定額由 Steven 自行扣除，報告提醒文字依 D-238）；補足迴圈的日／週張數不再扣 pending 張數，共用資金一律依 645.3a，不使用 `deployableCapacity`；TRADABILITY 無官方來源時比照 D-215 例外 `UNAVAILABLE/D144_OFFICIAL_SOURCE_UNAVAILABLE_BEST_LEVEL_LIMIT_ONLY`（限價收緊至賣一，數量不減）。成交帳（ledger）日／週張數、report-reservations、QUOTE、RADAR、STRATEGIC_PRICE、TIER、QUOTAS、FUNDING、DEPTH、ALLOCATION、CLASSIFICATION 原樣。D-238 補足腿所有收據 `inputRefs` 移除 `topup-state`；`SHARED_CURRENCY_CAPACITY` 依 645.3a。
- [ ] 645.3a **D-238 共用資金池（只限豁免腿）**：
  - **豁免腿恰為兩類**：DIVIDEND_TOPUP 模組 strategy=`DIVIDEND_TOPUP` 的四檔買腿；BOND_D130_D195 模組 symbol=`00865B` 的 `STRATEGIC_FUBON`、`EMERGENCY_CATHAY` 兩條買腿。其他所有買腿（含 00719B／00697B 債券腿、D-215、D-223、009826／VT、短線等）為**未豁免腿**：仍只用既有 `deployableCapacity`（需 topup-state pending 已驗證），pending 扣減、reason、`SHARED_CURRENCY_CAPACITY` refs `{assets, report-reservations, topup-state, policy}` 全部不變；topup-state 不存在時照舊 `UNAVAILABLE` 阻擋。
  - **豁免池初值（僅 TWD）**＝FUNDING_CAPACITY 已產出的 `pooledPostBuyHeadroom`（subject=TWD，D-152 全行合併買後剩餘額度，以 645.1 底線計）減去 Σ（`report-reservations` 中 `status=ACTIVE`、`action=BUY`、`currency=TWD` 列的 `amount+fees`，跨所有策略）。`report-reservations` 必須同 owner、同交易日、同 policy bundle hash（既有 `ownerSource` 判準），sourceVector `validation=VERIFIED`、`coverage=COMPLETE`、`rows` 為陣列、`reservationId` 不重複、金額與費用非負；USD 預留不扣 TWD 池。不讀 topup-state、不扣 pending 單或 DCA，也不把 topup-state 假設為 VERIFIED。
  - **依序扣減、不重複可用**：`sharedFunds()` 沿既有固定模組／腿順序處理；每條已通過 `SHARED_CURRENCY_CAPACITY` 的買腿（不論豁免與否）都以其 TWD 成本（`amount+fees`；VT 以 FX_CONVERSION `twdAmount+twdFee`）同時扣減剩餘豁免池與 `deployableCapacity[TWD]`（若非 null），同一筆支出不得在兩池重複可用。豁免腿成本 ≤ 剩餘豁免池 → `PASS/D238_POOLED_HEADROOM_LESS_REPORT_RESERVATIONS_AND_PRIOR_BUYS`；否則 `BLOCK/CURRENT_REPORT_SHARED_FUNDS_EXHAUSTED`，腿 BLOCKED 並歸零。
  - **fail closed**：`D152_POOLED:TWD` 非 PASS（`pooledPostBuyHeadroom` 為 null 或負數）時，豁免腿收據沿用其 status 與 reason（BLOCK 或 UNAVAILABLE）；`report-reservations` 任一條件不符 → `UNAVAILABLE/D238_REPORT_RESERVATIONS_UNAVAILABLE`。兩者皆使腿 BLOCKED、歸零並計入模組 missing，不回退到 `deployableCapacity`，也不把缺預留推定為 0。
  - **收據與模組 refs**：豁免腿 `SHARED_CURRENCY_CAPACITY` `inputRefs` 恰 `{assets, report-reservations, policy}`，三者 sourceVector 皆 VERIFIED 才可 PASS。`sharedFunds()` 只在處理未豁免買腿時才把 `topup-state` 補進模組根 `inputRefs`；D-238 下 DIVIDEND_TOPUP 模組不補，BOND 模組只在 00719B／00697B 有可執行買腿時補。
  - **不新增公開 fact**：豁免池由計算器以內部參數傳遞（同一次 `funding()` 的 `pooledPostBuyHeadroom[TWD]` 與 report-reservations 驗證結果），不新增 fact 名稱；`deployableCapacity`、`reservedFunds`、`reservedFees` 的語意與 null 條件不變。回應只新增上述兩個 reason 字串，Swagger 依 645.6 同步。
- [ ] 645.4 **D-218 止穩**：D-238 下 `stabilization()` 不讀 wave；以 `SrppDividendStabilization.observe` 的 20 完成交易日觀察判定：`completed_no_new_low_sessions ≥ 2` 且當輪即時最低價不低於觀察低點 → D218_STABILIZATION `PASS`，values 恰一筆 `d218Stabilized`（BOOLEAN、EXACT、1、subject=symbol），refs `{market:台股:<code>, assets, policy, ledger, report-reservations, classifications}`；未滿兩日 → `BLOCK/WAIT_TWO_COMPLETED_SESSIONS`。facts：`d218Stabilized`、`d218AnchorLow`（觀察低點，配息調整後）照出；`d218UsedBudget`、`d218CumulativeFraction`、`d218BudgetCeiling` 不再產出（BFF FACT_NAMES 仍允許，非必要）；sizing 不再傳 `maximumDebitTwd`。
- [ ] 645.5 **驗證器同步**：BFF `SrppReportResponseValidator` 與後端 `SrppReportEnvelopeValidator`：D-238 bundle 時 DIVIDEND_TOPUP 腿 refs 不含 topup-state、D218_STABILIZATION 為單一 `d218Stabilized=1` 值且不再要求 `d218BudgetCeiling`、TRADABILITY 允許上述 D144 UNAVAILABLE 例外；00865B 腿 SUBACCOUNTS 引用 `subaccounts` 來源（VERIFIED）。00865B 兩腿 PENDING 收據 refs 為 `{policy}`、`SHARED_CURRENCY_CAPACITY` refs 為 `{assets, report-reservations, policy}`；未豁免腿維持原 refs 與 VERIFIED 要求。
- [ ] 645.5a **SRPP 消費端發布前必驗依賴（非已完成宣稱）**：SRPP worktree `/Users/steven/.codex/worktrees/d238-consumer-release/SRPP`、分支 `codex/d238-consumer-release-20261202`、commit `2b0cca5`（修正D238高股息消費端來源與可交易性契約）。發布前須在該 commit 上驗證：`verify_srpp_report_calculations.py` 對 D-238 DIVIDEND_TOPUP 腿接受 TRADABILITY `UNAVAILABLE/D144_OFFICIAL_SOURCE_UNAVAILABLE_BEST_LEVEL_LIMIT_ONLY`、refs 不含 topup-state、D218 單值收據；舊 bundle 與錯誤 reason 仍拒絕（`scripts/test_dividend_stabilization_consumer.py`）。`2b0cca5` 的債券分支仍要求 `SHARED_REFS`（含 topup-state）與 PENDING refs `pending:<symbol>`，**尚未**涵蓋 645.3a／645.5 的 00865B 例外——SRPP 須另行補上「D-238 下僅 00865B 兩腿」的 refs 例外與正反測試，並在同一 Task 504 發布鏈驗證後，00865B 正數腿才可發布；未補前 00865B 腿即使 9090 產出正數仍會被 SRPP 拒絕，不得宣稱 D-238 已整體完成。
- [ ] 645.6 Swagger 文字（DIVIDEND_TOPUP facts、D218 receipt、00865B subaccounts 描述）依 Task 504 鏈同步；golden、registry、`d201-registration.sql` 依 `/srpp-policy-release`。
- [ ] 645.7 測試：每項 D-238 行為一正一反（含：國泰／富邦各有列、某券商缺列、snapshot 不完整、其他券商持有 00865B、比重達標停買、DEFENSIVE 已驗證阻擋、無來源視為 NORMAL、未滿兩日等待、即時跌破觀察低點等待、舊 bundle 行為不變）；共用資金另須：①豁免腿經完整 `calculate()`→`sharedFunds()` 後仍為正數且 SHARED 收據 PASS、refs 恰三項；②豁免池僅夠一腿時，依正式 `calculateSharedBeforeCapacity()` 既有順序（BOND 模組先於 TOPUP 模組，不得重排夾具），先序 BOND_D130_D195 的 00865B 腿 PASS、後序 DIVIDEND_TOPUP 腿 `BLOCK/CURRENT_REPORT_SHARED_FUNDS_EXHAUSTED`，且扣減額＝先序 00865B 腿 amount+fees；③同輪未豁免買腿（如 00719B 或 D-215）在 topup-state 缺漏時仍 `UNAVAILABLE` 阻擋且 refs 仍含 topup-state；④report-reservations 缺漏／非 COMPLETE／owner 或 hash 不符時豁免腿 `UNAVAILABLE/D238_REPORT_RESERVATIONS_UNAVAILABLE`；⑤ACTIVE BUY TWD 預留被扣除、USD 預留不扣；⑥`D152_POOLED:TWD` BLOCK 時豁免腿沿用其 reason；BFF／後端驗證器對上述 refs 正反測試。全 backend／BFF 測試與基準比對。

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
