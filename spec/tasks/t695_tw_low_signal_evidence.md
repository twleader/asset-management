# [t695] 逐檔說明台股低檔訊號待核對的項目與原因

**對應 Requirements:** Requirement 199（台股日報的觀察與資料缺口）
**前置任務:** t691
**Liquibase changeset:** 無

## 背景

2026 年 12 月 23 日 Codex 台股午報的 0056 封存報價和雷達引用行情在時間及價位上均有差異。逐檔核對失敗時，觀察表只寫「低檔訊號待核對」，看不出受影響的指標與原因。

## 要做什麼

- [ ] 695.1 在 SRPP scripts/tw_bear_review.py 的熊市分批觀察表補上逐檔說明。00713、0056、00878、00919、0050 任一檔的行情或雷達整體未通過檢核，列明 K 值、RSI5、10 日乖離率、52 週位置與 9 日威廉指標皆待核對及原因。限已核實且可比對的同檔資料，區分 quote.updatedAt 與 radar.stock.priceUpdatedAt 的行情時間不一致、quote.price 與 radar.stock.price 的價位不一致，兩者皆異時同時列明。無法可靠判別時顯示來源未通過核對，不帶入原始內容、例外、未核實讀值、達標判斷、達標數或尚差項數。
- [ ] 695.2 維持同輪 FINAL、持有人、個股及交易日綁定、來源狀態與雜湊、時效和雷達檢核。來源可信時保留個別指標缺漏或無效的具名提示、五項完整時的實值與達標分組及至少兩項門檻。保留部位、配置限制、雷達反向、大盤過期及僅供觀察。不得修改交易條件、權限、模型、公式、行情、排程、API 或資料表。
- [ ] 695.3 已合併的 729eb2a1 更新 LatestAssetsSnapshotService.java，原 V3 指紋與實際來源不符。用 scripts/generate-srpp-formula-v3.py 同步 spec/fixtures/srpp_formula_manifest_v3.json、SrppFormulaCatalog 和 BFF 的 formula_manifest_v3.json，驗證三者只更新 assets 的這一筆來源指紋。沿用既有出借判斷與公式計算，不改 Java 邏輯或其他來源。
- [ ] 695.4 用原工具重建 SRPP 執行契約及規則包。資產端同步 backend 的 policy_manifest.json、依新規則包與 V3 重產的 d201-registration.sql 與兩份 report golden，驗證 golden 僅規則包識別碼變動。兩案通過離線測試、建置與獨立審查後提交、no-ff 合併、推送並核對遠端。新增登錄並精確比對四欄。依使用者對每次規則包發布的明確要求，唯讀維護診斷另行執行，登錄後立即由 SRPP 主機帶完整 policyBundleSha256、swaggerSha256 查詢台股計算包，即使在驗收時窗外亦須保存並驗證原回應。這項特定指示只取代舊有流程對維護 GET 的時點限制。乾淨 main 只重建並重新建立 business-services 與 bff，核對設定、健康、JAR、9090 連線並重新診斷。未就緒須記 API 驗證未過。正式驗收仍須先核對新版 registry 與 JAR、交易日曆確認當日台股交易、台北時間 09:05 ≤ 現在 < 13:30，並依同一組完整雜湊、完整必讀、同持有人直接資產及獨立驗證確認。時窗外正式驗收記 NOT_YET_EXECUTED。診斷不代表排程採用，禁止改寫舊報告、啟動 producer、補跑、寄信或交易。

## 驗證

以合成資料涵蓋僅行情時間不符、僅價位不符、兩者皆異、來源缺漏或雜湊失敗、逾時、個別指標缺漏、完整資料含零項達標、雷達反向。確認其他檔不受影響，兩軌 09:05、12:00 均驗 HTML 和純文字。資產端驗兩份 golden 僅規則包識別碼變動，模型、正式政策文件、Swagger、V3 公式定義與其他來源不變。核對 V3 唯一來源異動、SQL 及兩個 JAR 內的識別碼。最後三項部署指令限完成合併、推送與登錄後執行。

```sh
S=/Users/steven/.codex/worktrees/tw-low-1223/SRPP
export SRPP_RELEASE_WORKTREE="$S"
(cd "$S" && python3 -m unittest discover -s scripts -p 'test_tw_bear*.py')
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -f backend/pom.xml -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' package
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -f bff/pom.xml -Dtest='*Srpp*Test' package
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate business-services bff
docker inspect asset-business-services asset-bff --format '{{.State.Health.Status}}'
```

## 完成報告

實測結果及待驗證事項記錄於 SRPP 的 reports/tw-low-20261223/release/。
