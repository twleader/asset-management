# [t680] 防止美股排程在讀完 Swagger 前檢查政策

**對應 Requirements:** Requirement 199（美股報告同輪來源與身分核對）
**前置任務:** t676、t679
**Liquibase changeset:** 無

## 背景

2026-12-17 美股 22:35 排程取了 Swagger 前 95 行就執行政策檢查，事後補讀分層目錄並進入共用起跑正文，八批只確認兩批即因順序不符結束，未取直接資產也未存檔。必須在第一個專案讀取步驟就提供正確順序。

## 要做什麼

- [ ] 680.1 只改 SRPP 美股導讀及測試。在專案 AGENTS.md 及 docs/US_REPORT_EVIDENCE.md 明列原季節、本機美股及官方交易日閘門通過後的首個命令。主工作保留原始 started_at，使用 daily_authority_cursor.py 的 us_swagger 起始包，從當輪 Swagger 正本依 swagger_split 原有分層語義先顯示完整目錄，再顯示美股常用路由詳情，包含資產、美股計算包、指數、雷達清單和個股、報價、匯率、交易紀錄、完成日技術、逐日序列與報告存檔。其他適用詳情及必要 schema 仍須讀完。不可用檔案前段、hash 或命令成功代讀。
- [ ] 680.2 一次一批，明示下一步及從零開始的確認序號。未讀完不確認，截斷可 show 重顯或 replan 縮批。避免跳批、重複確認、來源漂移或改寫起始時間。沿用原 35 分鐘查詢截止。讀完與明確確認後才提示以獨立呼叫做政策、runtime 檢查，通過後銜接原 startup、core、美股補充及適用包。確認只記自述，不授權資料存取或取代其他閘門。不改台股流程、排程設定、交易規則、模型、Swagger、服務、金融計算、資料庫結構與權限。
- [ ] 680.3 用真實契約離線測試全文、順序、末批、截斷與續讀、否定案例及台股相容。不得把測試確認當成實讀。以原工具產生執行契約、manifest、政策文件、兩份 golden 及只新增的 SQL，核對兩軌 daily、simulation、authority、公式和案例結果。審查、測試及離線建置通過後兩案 commit、no-ff 合併、推送與遠端讀回。自合併版正式登錄，精確比對四欄與全部歷史列，立即以新 hash 診斷 9090 美股計算包。由乾淨 main 僅重建並 recreate business-services，核對健康、JAR、連線與同 hash 診斷。時窗外診斷不算排程驗收。不得重跑報告、啟動 producer、刷新、寄信或交易。

## 驗證

正式部署指令限兩案推送與登錄完成後使用。

```sh
S=/Users/steven/.codex/worktrees/us-report-1218/SRPP
(cd "$S" && python3 -m unittest discover -s scripts -p test_daily_authority_cursor.py)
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

本輪結果、診斷與自然驗收狀態記錄於 SRPP 的 reports/us-report-20261218/summary.md。
