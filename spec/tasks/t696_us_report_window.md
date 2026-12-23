# [t696] 美股早盤取數與即時凍結

**對應 Requirements:** 174、175（完成日摘要與技術序列）、199（美股報告）
**前置任務:** t664、t690、t695
**Liquibase changeset:** 無

## 背景

12 月 23 日原輪取數使用 bars=260，15 檔收到 400，之後才取得 250 筆規格的回應。比價結束至凍結約 115 秒，包內資產在凍結時為 300.861 秒。另有 Yahoo 完成日收盤缺值、配息事件矛盾及上市歷史不足。改善能避免的延誤，不降低三方核對條件，不用前日補缺。

## 要做什麼

- [ ] 696.1 SRPP 新增 scripts/us_report_window.py 與離線測試。先由排程完成原始時間、本機及官方日曆、Swagger、規則包、必讀、直接資產和正式計算 GET 或具名拒絕。執行者仍負責實讀、核實聯集及各階段來源適用性。以 timing.json 核實原起跑、季節、當日與原 35 分鐘或更早截止。限定同一已綁定的政策帳戶和本輪目錄，拒絕重複取數、凍結後外查、越界路徑和覆寫。
- [ ] 696.2 依序分段取四個美國指數，驗後取當輪雷達清單與美股唯一精確明細（同時至多三筆），再依執行者已核實的有序聯集取匯率及完成日摘要、逐檔序列。每批至多 40 檔，超過用原分批流程，不得截短。統一用 fetch_9090 的 D-232 有界 GET 與收據。首次序列請求即用 250 筆，明訂研究所需 252 日以上不改 API 上限。保留每次原件、直接寫入預檢預期位置。失敗按用途列缺，其他檔繼續。以既有驗證器複核，顯示最早到期來源、共同及個別缺口。
- [ ] 696.3 必要查核完成或已確認不能補證後，使用者的報告執行者可明確指定成對行情為最後一查。用 us_quote_pair 原流程，逐檔隔離來源錯誤，缺獨立來源不得升格。已有同輪行情者只能用本機凍結途徑。預檢後立即以真實系統時間排他寫入 freeze.json，同一基準重跑預檢及同帳戶、同消費者、同規則包與 Swagger 的獨立驗證。即使拒絕或來源缺件也保留其他結果並列缺口，絕不回填時間、重查、宣稱已讀或替代最後採用判斷。原 300 秒、比價、必要證據和交易門檻不變。更新 AGENTS.md 與 docs/US_REPORT_EVIDENCE.md 的操作順序，逐檔分清有效阻擋、缺證與補充，不以非必要缺件中斷，不新增排程或交易能力。
- [ ] 696.4 用既有工具產生 SRPP 執行契約和規則包。資產端同步 backend 的 policy_manifest.json、兩份 report golden 與 d201-registration.sql。驗證模型、正式政策文件、V3、Swagger、金融案例不變。兩專案通過測試、離線建置、獨立審查後各自 commit、no-ff 合併、推送並核對遠端。正式新增登錄後立即以完整新雜湊及 Swagger 查 9090 us-report-calculations，驗原文與登錄四欄，再從乾淨 main 重建及重新建立 business-services，核對設定、健康、JAR、一般 9090 及兩軌精確雜湊。外窗僅診斷，拒絕與未就緒不能算通過。禁止手動啟動 producer、重跑、修改原件、寄信或交易。

## 驗證

離線覆蓋請求範圍、原件指紋、同輪截止與排他性、錯檔隔離、300 秒邊界、正式包拒絕、成對行情後即時凍結及不可重查。以原輪檔案唯讀複核，保留原報告狀態。最後兩項部署限兩案落地與登錄後。

```sh
S=/Users/steven/.codex/worktrees/us-fix-1223/SRPP
export SRPP_RELEASE_WORKTREE="$S"
(cd "$S" && python3 -m unittest discover -s scripts -p 'test_us_*.py')
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -f backend/pom.xml -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest,UsReport*Test' package
# 合併、核對兩案遠端、登錄及首次診斷後，在正式主線另行執行
(
  set -eu
  E=/Users/steven/Project/SRPP/reports/us-fix-20261223
  cd /Users/steven/Project/asset-management-main
  test "$(git branch --show-current)" = main
  test -z "$(git status --porcelain)"
  test -f .env
  test "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)"
  test "$(git rev-parse HEAD)" = "$(awk '$2=="refs/heads/main"{print $1}' "$E/asset-management-refs-final")"
  test "$(docker inspect asset-frontend --format '{{index .Config.Labels "com.docker.compose.project"}}')" = asset-management
  docker compose -p asset-management build business-services
  docker compose -p asset-management up -d --no-deps --force-recreate business-services
)
```
