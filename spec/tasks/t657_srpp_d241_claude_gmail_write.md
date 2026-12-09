# [t657] SRPP D-241：Claude 核心草稿必須實際寫入 Gmail的 authority 配套發布

**對應 Requirements:** Requirements 187／193（不可變計算包與正式規則來源身分）；只同步規則包 metadata，不變更投資政策、公式或 9090 契約。
**前置任務:** t656（D-240，現行 bundle `b4bf23c058395753f42e8888750a41f37a6f55afd0b64bef03e87606ce081ea1`）
**Liquibase changeset:** 無

## 背景

2026-12-09 12:00 Claude 午報遠端 run（D-240 後未再觸發 safeguards）核心於 12:37 通過預檢與 verify（精簡 HTML 70,680 B＋plain 46,951 B），但 12:41 上下文壓縮後模型自估「放不下」，記 `CORE_GMAIL_HTML_NOT_WRITTEN_CONTEXT_LIMIT` 未呼叫 create_draft，附錄記 `APPENDIX_NOT_RENDERED_CONTEXT_LIMIT` 放棄，零草稿；違反 SRPP 2026-11-04 內嵌傳輸規則。

Steven 同日要求查明並修正。SRPP 以 D-241 明定 `*_CONTEXT_LIMIT` 不是合法失敗碼、核心檢核通過後必須實際呼叫 create_draft（壓縮後自磁碟重讀渲染檔），只有工具實際錯誤才記 `TRANSPORT_LIMIT`，附錄至少建立「未完成」草稿。變更檔案只有 SRPP 文件（`docs/DECISION_LOG.md`、`docs/DAILY_TRADING_AUTOMATION.md`、兩份 Claude SKILL 入口）、`scripts/test_daily_runtime.py`，以及重建後的 `assumptions/daily_runtime_contract.json` 與 `assumptions/policy_manifest.json`。`assumptions/model_inputs.json`、Swagger、任何計算器都未變。

新 bundle：`ea923f7218c99bafd70a95f90ea28d50ba55b5bf687588337ca495fa90276e5c`（SRPP feature `claude/d241-claude-gmail-write` commit `5cbe480`）。不登錄新 bundle 時，SRPP main 一旦合併，`GET /api/public/srpp/report-calculations` 會因 bundle 不符回 409，日報只能回退本機計算器。

## 要做什麼

- [ ] 657.1 精確複製 SRPP feature 的 `assumptions/policy_manifest.json` 原 bytes 到 `backend/src/main/resources/srpp/decision/policy_manifest.json`。`model_inputs.json` 兩端 bytes 必須已相同（SRPP 本輪未改），不得修改。
- [ ] 657.2 以現行 `ruby scripts/srpp-report-policy-register.rb` 完整 stdout 重產 `backend/src/main/resources/srpp/report/d201-registration.sql`（先寫暫存檔、確認非空再移入；stderr 分開）。與 main 版本的差異只能是 bundle SHA 字串替換。不執行正式 SQL。
- [ ] 657.3 以既有 generator 重產 `backend/src/test/resources/srpp/report-same-input-golden.json` 與 `report-long-short-exit-golden.json`（`--srpp-root <SRPP feature>`）；與 main 版本的差異只能是 bundle SHA metadata，所有 case 的金融 expected 輸出與 calculatorHashes 必須完全相同。
- [ ] 657.4 不改任何 Java／BFF production code、公式 manifest、Swagger 與其 mirror、9090 schema／route；`git grep` 舊 bundle SHA 在 main 出現的四個檔案以外不得有其他 bundle 綁定需要更新，若有即停止查證。
- [ ] 657.5 發布（由主控依 `/srpp-policy-release`）：兩 repo feature commit → main `--no-ff` merge → push；從合併後 main 的 SQL 以單一交易 insert-only 登錄，讀回新 row 全文且舊 rows 不變；從乾淨 main 正式設定 rebuild／recreate business-services，核對容器 JAR 內 `policy_manifest.json`、`model_inputs.json`、`9090-api-swagger.md`、`d201-registration.sql` 與合併來源逐位元相同；SRPP host 執行 `verify_9090.py`。部署避開 09:05／12:00 日報時窗（含 13:30 報告截止，13:30 前不部署）、11:46–11:55、21:35、22:25–22:32 與 22:35–23:45。

## 不在範圍

- 任何投資規則、公式、金融閘門、9090 API 行為與 schema。
- 遠端 Claude routine 保存的 prompt（裝置綁定，需原生 App 更新）；SRPP 規格已明定以 D-240／D-241 為準。
- srpp-simulator 的 bundle 同步。

## 驗證

```sh
bash scripts/spec-check.sh
python3 -B scripts/check-srpp-report-authority.py --srpp-root <SRPP feature> --check
python3 -B scripts/generate-srpp-report-golden.py --srpp-root <SRPP feature> --check
python3 -B scripts/generate-srpp-long-short-exit-golden.py --srpp-root <SRPP feature> --check
python3 -B scripts/generate-srpp-formula-v3.py --srpp-root <SRPP feature> --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/current/bin/mvn -q -f backend/pom.xml -Dtest=DecisionPolicyAuthorityTest,SrppPolicyRegistryServiceTest,SrppReportModuleCalculatorTest test
git diff --check
```

## 完成報告

（完成後填寫）
