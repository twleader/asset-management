# [t691] 在台股熊市分批觀察表列明低檔條件

**對應 Requirements:** Requirement 199（台股日報的觀察與資料缺口）
**前置任務:** t679、t688
**Liquibase changeset:** 無

## 背景

2026 年 12 月 22 日 Claude 台股午報中，五檔都只寫「未達兩項」。原程式只列符合的訊號，零項時看不到指標、實值或比較門檻。

## 要做什麼

- [ ] 691.1 在 SRPP scripts/tw_bear_review.py 及台股日報說明明訂兩軌早午報共用觀察表。列出五項至少兩項達標，沿用 K 值 ≤ 15、RSI5 ≤ 20、10 日乖離率 ≤ -8%、52 週位置 ≤ 15%（原始比例 ≤ 0.15）、9 日威廉指標 ≥ 80。00713、0056、00878、00919、0050 逐檔按同輪原始精度比較，顯示達標數、達標與未達各項的名稱及實際值。HTML 與純文字都能判讀，避免顯示精度使門檻兩側混淆。
- [ ] 691.2 維持同輪 FINAL、來源雜湊、時效與雷達核對。來源不可信不揭露實值，單項缺漏或無效時具名待核對，不給整檔達標數或結論。保留部位、雷達反向、大盤過期、配置限制與僅供觀察。禁止變更買賣條件、權限、模型、公式、行情、排程、API 及資料表。
- [ ] 691.3 用原工具重建 SRPP 執行契約及規則包。資產端同步 backend 的 policy_manifest.json、d201-registration.sql 與兩份 report golden，驗證其餘案例內容不變。兩案通過離線測試、建置與獨立審查後提交、no-ff 合併、推送並核對遠端。新增登錄並精確比對四欄。依使用者對每次規則包發布的明確要求，唯讀維護診斷另行執行，登錄後立即由 SRPP 主機帶完整 policyBundleSha256、swaggerSha256 查詢台股計算包，即使在驗收時窗外亦須保存並驗證原回應。這項特定指示只取代舊有流程對維護 GET 的時點限制。乾淨 main 只重建並重新建立 business-services，核對設定、健康、JAR、9090 連線並重新診斷。未就緒須記 API 驗證未過。正式驗收仍須先核對新版 registry 與 JAR、交易日曆確認當日台股交易、台北時間 09:05 ≤ 現在 < 13:30，並依同一組完整雜湊、完整必讀、同持有人直接資產及獨立驗證確認。時窗外正式驗收記 NOT_YET_EXECUTED。診斷不代表排程採用，禁止改寫舊報告、啟動 producer、補跑、寄信或交易。

## 驗證

以 0、1、2、5 項、門檻邊界、缺漏、來源失敗及雷達反向測試，兩軌 09:05、12:00 均驗 HTML 和純文字。離線比對已封存輸入。最後三項部署指令限完成合併、推送與登錄後執行。

```sh
S=/Users/steven/.codex/worktrees/tw-low-1222/SRPP
(cd "$S" && python3 -m unittest discover -s scripts -p 'test_tw_bear*.py')
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' package
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services
docker compose -p asset-management up -d --no-deps --force-recreate business-services
docker inspect asset-business-services --format '{{.State.Health.Status}}'
```

## 完成報告

實測結果及待驗證事項記錄於 SRPP 的 reports/tw-low-20261222/summary.md。
