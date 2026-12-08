# [t655] SRPP D-239：所有買賣腿不查詢、不扣除、不以未成交委託阻擋

**對應 Requirements:** Requirements 187／193（日報計算包正式計算與規則身分）
**前置任務:** t645（D-238 資金池與自行掌握來源）
**Liquibase changeset:** 無

## 背景

2026-12-08 Steven 核准 SRPP D-239（SRPP `docs/DECISION_LOG.md` D-239）：Steven 沒有授權系統查詢券商委託單，所以任何腿都不得把「未成交委託／未扣款定期定額」列為必驗來源、資金扣除、去重、批次、冷卻或阻擋條件。未成交委託由 Steven 自行扣除，報告只固定提醒。這把 D-238 原本只適用於高股息補足四檔與 00865B 的「自行掌握掛單」擴大到全部腿。

現在的錯誤行為（2026-12-08 09:05 Claude 早報實例）：

- `FUNDING_CAPACITY` 讀 `topup-state.pending`；該來源從未有 producer（`SrppReportExtraCaptureAdapter` 一律寫 `TOPUP_STATE_CANONICAL_SOURCE_UNAVAILABLE`），所以 `reservedFunds`／`reservedFees`／`deployableCapacity` 永遠 null，模組列 `OFFICIAL_ALL_CURRENCY_PENDING_ORDERS_UNAVAILABLE`。
- D-215／D-226 買腿（0050、00881）的 PENDING、DEDUPLICATION 與 `commitments()` 讀同一來源 → `D215_OFFICIAL_PENDING_UNAVAILABLE`。
- 未豁免買腿的 `SHARED_CURRENCY_CAPACITY` 依 `deployableCapacity`，因此一律 `OFFICIAL_SHARED_PENDING_OR_RESERVATION_SOURCE_UNAVAILABLE`。
- 2881 賣腿（D-226／D-235）、D-236 零目標退出、D-223 00881 預算、債券非 00865B 腿、短線帳本、美股戰術（`US_TACTICAL_PENDING`）同樣把委託單列為必驗或扣除項。
- 富邦報告覆蓋層 `SrppReportFubonOverlay` 以富邦觀測的當日委託列判定各檔 PENDING。

正確行為：新 bundle（旗標見下）下，上述各處都不讀委託單；PENDING 收據改為 policy 收據；資金只扣正式 `report-reservations`。除 655.7 短線帳本外，舊 bundle 逐位元不變。

## 要做什麼

**啟用條件（全部共用，唯一判定點 `SrppD239.enabled(model)`）：** `model_inputs.execution_policy.self_managed_funding_d238` 同時滿足 D-238 啟用條件（`enabled == true` 且 `d218_stage_budget_required == false`）且 `pending_orders_never_required_all_legs_d239 == true`。不符時除 655.7 短線帳本外的所有路徑維持現行行為。固定理由碼 `D239_PENDING_ORDERS_NOT_QUERIED`。**不得**把 `topup-state` 偽造成 VERIFIED。

- [ ] 655.1 **FUNDING_CAPACITY**：旗標下不讀 `topup-state.pending`、不產生 `OFFICIAL_ALL_CURRENCY_PENDING_ORDERS_UNAVAILABLE`。`reservedFunds`／`reservedFees`／`deployableCapacity` 只扣 `report-reservations` ACTIVE BUY（含 fees），公式其餘不變（已交割−待付款−預留−通膨指數化底線，下限 0；定存低於底線→0）。模組 refs 與 `CURRENCY_POOL` 收據 refs 恰 `{assets, report-reservations, policy}`；收據 reason：預留有效 `D239_ALL_PRIOR_BUY_RESERVATIONS_NO_PENDING_ORDERS_EXCLUDE_RECEIVABLES`，否則 `D239_REPORT_RESERVATION_SOURCE_UNKNOWN`（UNAVAILABLE）。模組 `scope` 識別字維持 `CURRENCY_POOL_ALL_STRATEGY_RESERVATIONS_PENDING_AND_PROTECTED_CAPACITY`（消費端對照表固定，不改字串）。
- [ ] 655.2 **共用資金（`sharedFunds`）**：`SelfManagedCapacity` 加 `d239` 布林，由 `selfManagedCapacity()` 依旗標設定。旗標下未豁免買腿的 `SHARED_CURRENCY_CAPACITY` refs 恰 `{assets, report-reservations, policy}`；容量來源不可用時 reason `D239_SHARED_RESERVATION_OR_DEPOSIT_SOURCE_UNAVAILABLE`，並加入 `SrppOrderPlanV2.REDECIDABLE`。D-238 豁免腿行為不變。
- [ ] 655.3 **D-215／D-226 買腿（`SrppReportMediumDipCalculator`）**：旗標下 PENDING 收據直接 `PASS/D239_PENDING_ORDERS_NOT_QUERIED`、refs 恰 `{policy}`；DEDUPLICATION 只查 `report-reservations` 同檔 ACTIVE BUY；`commitments()` 不加委託列；FUNDING／RESERVATIONS／DEDUPLICATION refs 恰 `{assets, policy, report-reservations, classifications, market:台股:<symbol>}`。EXECUTION_ACCOUNT、TRADABILITY、D223_PLAN_BUDGET 仍讀 `topup-state`（不屬委託單，另案處理）。公開 `refs(rule, code, d239)`。
- [ ] 655.4 **D-223 預算（`SrppNamedCashBuyBudget`、`SrppNamedCashRotation`）**：`budget_includes_pending_orders` 必須是布林。**D-239 優先**：實際是否讀委託 `includePending = !d239 && budget_includes_pending_orders`，D-239 判定由 `SrppReportMediumDipCalculator` 傳入 `evaluate(...,d239)`。`includePending=false` 時不讀 pending 來源、無 `PENDING:*` 帳目，`linkedOrderId` 一律忽略（該預留視同一般預留計入 committed）；D-239 未啟用且鍵為 true 時行為不變。測試涵蓋 D-239×預算鍵四種組合。
- [ ] 655.5 **2881 賣腿（`SrppNamedRadarSellCalculator`）與 D-236（`SrppZeroTargetHighZoneExitCalculator`、`SrppZeroTargetPortfolioFloor`）**：旗標下 `orders()` 回空陣列；PENDING 收據 `PASS/D239`、refs `{policy}`；`pendingSellShares=0`；`linkedOrderId` 一律忽略，預留股數算入 `unlinkedReservedSellShares`；組合底線的承諾不讀委託列。
- [ ] 655.6 **債券（`DailyDecisionCalculator.calculate(p,in,d238,d239)`）與富邦覆蓋層**：報告路徑傳入旗標；旗標下每檔 PENDING `PASS/D239`、refs `{policy}`（含 00865B，優先於 D-238 收據）。`SrppReportFubonOverlay` 旗標下不呼叫 `pendingFor`、不以 `activeCount` 改判，`pending:<code>` 來源標為未驗（不被任何收據引用）。舊 `POST /api/public/srpp/daily-decision/evaluate` 端點不變。
- [ ] 655.6a **停止富邦委託查詢（`FubonSrppSourceScheduler`）**：Steven 未授權查詢委託單。嵌入 bundle 啟用 D-239 時，排程 `observe()` 在任何行事曆、owner、設定、券商或 SDK 動作之前直接返回，不呼叫 observer（不會走到 `get_order_results`），也不寫入觀測。實作以注入 `DecisionPolicyAuthority` 判定；套件內建構子保留可注入的判定供測試。測試：判定為否時對所有協作者零互動；嵌入 bundle 判定為啟用。既有開關 `@FubonScheduleSwitched("srpp-order-source")` 不變。
- [ ] 655.7 **短線帳本（`SrppReportShortUsCalculator`，與 SRPP `short_term_sleeve.py`／`short_term_opportunities.py` 同步、無旗標；明確排除於「舊 bundle 逐位元不變」承諾之外）**：理由：Java 須與 SRPP Python 的 short-us golden 逐案一致，而 Python 端本身無 bundle 旗標；短線帳本為 SRPP 本機保存檔，舊 bundle 在 9090 已不再發布。預期改變的輸出：同一舊 bundle 帶有效未成交買／賣單時，`used_twd` 不再加委託預留、`occupied_symbols` 不再含僅有委託的代號、`pending_orders` 輸出 `[]`、持倉 `exit_status` 不再出現 `EXIT_PENDING`、不再有 `pending_exit_shares` 與 `SHORT_TERM_EXIT_PENDING_OR_BLOCKED` 賣單凍結（觸發中的出場仍凍結）。`pending_orders` 陣列可缺或為陣列，一律忽略；確認收據不再要求 `pending_orders_verified`；`used_twd`／`occupied_symbols` 只算已確認持倉；輸出 `pending_orders: []`；不再有 `EXIT_PENDING`、`pending_exit_shares` 與賣單凍結；容量 friction 不加委託預留。`usFull` 旗標下不讀 `evidence.pending`。
- [ ] 655.8 **美股戰術（`UsTacticalCalculator`）**：旗標下 `US_TACTICAL_PENDING` 不是必驗凍結來源：gate refs `{policy}` 直接 PASS，`checks` 該列 reason `D239_PENDING_ORDERS_NOT_QUERIED`；完整檢查所需正式來源數少一；`fullChecks` 不讀委託、不加 `pendingCompany`／`pendingTotal`。`sourceRefs`／`checks` 仍列全部八個來源（schema 不變）。
- [ ] 655.9 **驗證器**：後端 `SrppReportEnvelopeValidator`、BFF `SrppReportResponseValidator`、BFF `SrppZeroTargetExitValidator` 旗標下：非 DIVIDEND_TOPUP 的 PENDING 收據必須 `PASS/D239` 且 refs 恰 `{policy}`；所有 `SHARED_CURRENCY_CAPACITY` refs 不含 `topup-state`；D-215 FUNDING／RESERVATIONS／DEDUPLICATION refs 如 655.3；D-236 BFF 重算不讀委託、linked 預留視同一般預留。舊 bundle 維持原期望。
- [ ] 655.10 **Swagger**：`docs/openapi/docker-external-api.yaml` STRATEGIC_BUY_GATES 收據說明加 D-239 段，依 Task 504 鏈 render → identity sync → check。
- [ ] 655.11 **發布產物**：同步 SRPP 凍結 `model_inputs.json`／`policy_manifest.json`，重產 `d201-registration.sql`、report／long-short／short-us 等 golden，依 `/srpp-policy-release`。
- [ ] 655.12 **測試**（每項一正一反）：①旗標下 FUNDING `deployableCapacity` 不受委託影響且 refs 無 topup-state；②D-215 PENDING `PASS/D239`、refs `{policy}`；③D-223 false 時 linked 預留計入 committed、無 PENDING 帳目；④2881／D-236 `pendingSellShares=0`；⑤envelope／BFF 拒絕旗標下的舊 refs 或非 D239 PENDING；⑥舊 bundle 既有測試不變（短線帳本依 655.7 改為 D-239 預期，golden 重產）；全 backend／BFF 測試。

## 不在範圍

- `topup-state` 其餘欄位（`executionAccounts`、`namedCashRotation`、`rotationExit.2881`、`sellablePositions`、`tradability`）與 `zero-target-exit-state` 的 producer 缺口：不屬委託單，另開任務。
- 舊 `POST /api/public/srpp/daily-decision/evaluate` 端點、`CathayUsFundingPlanning` 規劃收據文字、`SrppDividendStabilization`（D-238 下已不呼叫的舊 wave 路徑）。

## 驗證

```sh
bash scripts/spec-check.sh
/usr/local/apache-maven/current/bin/mvn -q -f backend/pom.xml test
/usr/local/apache-maven/current/bin/mvn -q -f bff/pom.xml test
python3 scripts/check-srpp-report-authority.py --srpp-root <SRPP worktree> --check
python3 scripts/generate-srpp-report-golden.py --srpp-root <SRPP worktree> --check
git diff --check
```

## 完成報告

- SRPP 同批：D-239 決策、`pending_orders_never_required_all_legs_d239: true`、`budget_includes_pending_orders: false`、消費端 verifier（`verify_srpp_report_calculations.py`、`verify_srpp_us_report_calculations.py`、`zero_target_high_zone_exit.py`、`named_radar_buy.py`）與 Python 計算器同步。
- 部署避開 09:05／12:00 日報（含 13:30）、11:46–11:55、21:35、22:25–22:32 匯出與 22:35–23:45 美股窗。
