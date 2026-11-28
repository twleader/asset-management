# [t642] D-237規則包條件包預設主工作自讀的規則包配套發布

**對應 Requirements:** Requirements 187／193（不可變日報計算包與正式規則身分）
**前置任務:** t641
**Liquibase changeset:** 無

## 背景

D-233（2026-11-21）只規定六個標`delegable_to_agent`的條件包（usd_fx、deep_drawdown、voo_bridge、high_dividend_stabilization、cash_rotation、correction_bear）「可以」交由最多2個代理讀包評估，沒有規定何時委派，兩軌每輪自行決定。使用者2026-11-28核准D-237：預設由主工作自讀；只有同輪已觸發至少2個可委派條件包、該包凍結candidates.json至少5檔不重複標的、且代理實際啟動時間減本輪原始started_at嚴格小於25分鐘三項同時成立才可委派，委派時於timing.json.packs_read該項記delegation_basis。D-233其餘界線、D-176、第35分鐘截止與3個並行槽不變。

## 要做什麼

- [ ] 642.1 源端唯一feature `/Users/steven/Project/SRPP/.claude/worktrees/srpp-claude-trading-day-check-4bd010`（分支`claude/srpp-claude-trading-day-check-4bd010`）只改規則文字與索引：DECISION_LOG新增D-237、CHANGELOG、DAILY_TRADING_AUTOMATION §2A表格／第4點／D-233摘要、SHARED_RULES，以及`assumptions/rule_packs.json.agent_contract.delegation_policy`（隨RULE_PACK_INDEX帶出），並補`test_verify_pack_agent_result.py`斷言。不改model_inputs、投資數值、門檻、資格、時限、計算器或Swagger；政策v2.78.0、模型v3.25.0不變。源端測試結果由SRPP實作者提供。
- [ ] 642.2 等源端最後凍結（bundle `bf5db33ff6f152786b8c2cac48ff2fe999755666f1be4e3ad6a38ee74b17ca46`）與rules/runtime/Codex/Claude/model檢查後才copy精確manifest bytes。model、Swagger、formal policy、formula與calculator來源hash完全不變；只更新bundle metadata，原generator產insert-only SQL與report/exit golden。各case金融expected全文相同，其他未改golden原bytes相同；若出現非metadata變化即停止查證。
- [ ] 642.3 重新跑authority gate與其測試、formula與兩golden checks、兩Ruby registration generator測試、backend authority/module/settings/registry測試與offline package；不沿用前輪收據。必要gate失敗即停止依賴動作。
- [ ] 642.4 最終spec內容定稿後以Codex CLI做spec與arch審查並記錄gate。兩repo feature commit、main no-ff merge、push與remote refs精確讀回後，從merged main受追蹤SQL正式insert-only登錄，四欄全文比對並驗歷史rows未變；不UPDATE/DELETE舊row。
- [ ] 642.5 使用正式main設定只rebuild/recreate必要business-services，健康、新image/container、環境鍵數與實際掛載相等（以本輪實際值為準，不輸出秘密）、無關容器保留、JAR model/manifest/Swagger/SQL全文相同逐一存證。host 9090三項維護GET由主控按Swagger執行；正式日報採用為NOT_YET_EXECUTED，不建草稿、寄信、交易、POST或手動觸發producer。

## 驗證

以下都是本輪重新執行的資產端驗收；源端規則文字與測試由SRPP實作者提供，不能由資產端hash PASS取代。正式Git/SQL/部署由release operator在兩repo落地後執行，準備階段不改正式容器。

```sh
bash scripts/spec-check.sh
python3 -B scripts/generate-srpp-formula-v3.py --srpp-root /Users/steven/Project/SRPP/.claude/worktrees/srpp-claude-trading-day-check-4bd010 --check
python3 -B scripts/check-srpp-report-authority.py --srpp-root /Users/steven/Project/SRPP/.claude/worktrees/srpp-claude-trading-day-check-4bd010 --check
python3 -B scripts/generate-srpp-report-golden.py --srpp-root /Users/steven/Project/SRPP/.claude/worktrees/srpp-claude-trading-day-check-4bd010 --check
python3 -B scripts/generate-srpp-long-short-exit-golden.py --srpp-root /Users/steven/Project/SRPP/.claude/worktrees/srpp-claude-trading-day-check-4bd010 --check
ruby scripts/tests/srpp-report-policy-register-test.rb
ruby scripts/tests/srpp-policy-register-test.rb
SRPP_RELEASE_WORKTREE=/Users/steven/Project/SRPP/.claude/worktrees/srpp-claude-trading-day-check-4bd010 python3 -B scripts/tests/check-srpp-report-authority-test.py
mvn -q -f backend/pom.xml -Dtest=DecisionPolicyAuthorityTest,SrppReportModuleCalculatorTest,SrppSettingsAuthorityValuesTest,SrppPolicyRegistryServiceTest test
mvn -q -f backend/pom.xml -DskipTests package
git diff --check
```

## 完成報告

本輪external receipts：`/Users/steven/Project/SRPP/reports/d237-pack-delegation-release-20261128/`。完成狀態、實際hash/refs/registry/container/9090與限制記此處；最後spec gate後不為回填狀態改本檔。維護發布不代表正式日報已採用；D-237只是委派時機規則，不證明代理或主工作實際讀包。
