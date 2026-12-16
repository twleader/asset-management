# [t673] 台股建倉資料驗證與熊市候選說明

**對應 Requirements:** Requirement 220（009826 建倉上限與交易決定分列）
**前置任務:** t623、t672
**Liquibase changeset:** 無

## 背景

2026-12-16 兩份早報辨識熊市，開窗帳缺證，既有補額與 D-215 受阻。另一路徑 009826 已過觀察期，上市至 12 月 15 日有 92 根完整日線，雷達需 241 根才有完整年線。正式節奏試算 3 張，SrppReportExtraCaptureAdapter.assess 因 dataComplete=false 使來源 UNAVAILABLE，將純容量擋成零。D-143 依當輪精確雷達判方向，NO_TRADE 中性，不要求本檔具有 241 日年線。必須保留缺項及原有驗證。

## 要做什麼

- [ ] 673.1 僅對台股 009826、2026-11-02 至 2027-06-30（含），在原本 assess 各身分、來源、日曆、時間與價格判準之內，將 dataComplete 的要求限縮為完整或本項短歷史證明。短歷史僅得 PARTIAL/VERIFIED，保留原始欄位及雜湊，不能成為完整雷達。日曆已驗，涵蓋 2026-08-03 上市至前一曆日，完成交易日嚴格遞增，上市日起逐日精確對齊 61 至 240 根台股 009826 日線，正數可信收盤，無缺、重、亂序、額外列。空配息陣列。同日 LIVE 非收盤正價報價及精確雷達，時間不得在未來，兩者各距驗證時刻至多 5 分鐘，雷達當日同價且價格時間一致。版本 TW_RULES_V28、EVIDENCE_GATE_V2 並通過 SrppRadarPolicy.decisionFailure 的相容檢查。dataComplete 明確 false、action 與 candidateAction 同為 NO_TRADE，年線為 null、annualConfirmation=UNAVAILABLE，MA5、20、60 正數，K、D 在 0 至 100，dailyCandle 日期與收盤精確符合最後完成日。欄位錯誤保留不可用，不能拋錯中止其他標的。完整路徑、其他標的、完整雷達與 D-227 仍照原門檻。
- [ ] 673.2 僅恢復經核對的 D-143 建倉容量，由既有公式、預留、共享資金及 gate 產出。逐一查核其他模組不會據此取得缺年線的交易資格。測真實形狀正反例、條件邊界與其他代號，核對既有 BFF 驗證及 SRPP 消費端。SRPP 對新短歷史正數腿另獨立重驗來源，保留 D-188、報價五檔、折溢價、雷達、事件、去重、D-152、配置與時效。不得解除已封存的零張或阻擋。禁止更改金融門檻、建立委託、刷新或補跑生產器。
- [ ] 673.3 SRPP 早午報以相同來源分開呈現四檔高股息、0050 的配置、低檔條件、候選與缺項。先依 13.5% 及個別缺口核對高股息，未確認的額度、實際成交及 D-224 保留缺項，不能視為零。若有經持有人確認的開窗資料，限當窗、同人、同日完整成交證據與正式預留核對後試算下一批，後續不得以當日現金重設。本項不產生交易權限。VOO 的 320 日資料不足與雷達大盤過期照實揭露，不放寬。
- [ ] 673.4 同步兩案規則、V3 公式及鏡像、golden、insert-only SQL，兩案驗證及 no-ff 合併推送後登錄。依使用者指示立即用精確新 hash 讀 9090 作部署前診斷並保存，結果不作正式驗收且不能代替部署後回讀。再從乾淨 main 建置並重新建立必要容器，核對 registry 及運行 JAR 原文，依 SRPP Swagger 驗日曆、指數與報價。從 SRPP 實機用最終精確 policyBundleSha256 與 swaggerSha256 再次唯讀 GET /api/public/srpp/report-calculations 並保存原始回應與驗證收據。時窗外只作診斷，正式驗收記 NOT_YET_EXECUTED。正式採用另待實際合法交易時窗之完整必讀、同 owner L0 與獨立驗證。不得改歷史、排程、API、交易權限或寄信。

## 驗證

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/bear-buy-1216/SRPP --check
python3 scripts/tests/srpp-formula-v3-test.py
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' test
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate business-services bff
```

## 完成報告

依當輪實測保存收據，區分離線與正式排程證據。
