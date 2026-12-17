# [t679] 保留台股熊市配置缺口並排除境外代號

**對應 Requirements:** Requirement 199（台股報告的資料缺口與市場範圍）
**前置任務:** t673、t674、t677
**Liquibase changeset:** 無

## 背景

2026-12-17 Codex 早報最後一次核心格式檢查因熊市分批觀察表含 VOO 而失敗，沒有歸檔。分批條件表也有硬編的境外代號。

## 要做什麼

- [ ] 679.1 SRPP 台股早午報共用表僅改顯示。保留同輪 FINAL 身分、market:美股:VOO 來源識別和雜湊驗證。只有原有 UNAVAILABLE 與 VOO_NASDAQ_IDENTITY_OR_COUNT_INVALID 同時符合且來源可核對時，才在動態配置列說明 320 個已完成交易日資料未通過核對，選檔與最終配置仍待核對。分批條件表改用境外核心類別，保持與 0050 的順序、原比例及不合格份額留現金。兩表純文字和 HTML 都不能含境外代號。不改驗證器、數值、投資閘門、模型、公式、行情、權限、排程、DB 結構及 API。
- [ ] 679.2 測試兩軌、已核對或其他原因、雜湊不符及代號回歸。用本日封存事實離線比較原版及新顯示，原規則身分只用於歷史回放，確認原先唯一的 tw-scope-only 錯誤消失且未放寬檢查。禁止改寫歷史或將回放當作交付。
- [ ] 679.3 用原工具重建 SRPP 執行契約與 manifest，驗 daily 兩軌、simulation，核對資產端精確 bytes、政策文件與公式 v3。重產兩份 golden，除包身分外內容不變。以 Ruby 原工具產生只新增 SQL，執行 authority gate 和回歸。兩案審查及離線建置通過後提交、no-ff 合併、推送並讀回。正式登錄比對精確四欄，保留所有歷史列，立即以完整 hash 由 SRPP 唯讀讀回 9090 台股計算包作診斷。從乾淨 main 僅重建及 recreate business-services，核對健康、JAR、三路連線與精確 hash 讀回。自然排程採用須另依有效時窗、完整必讀、同持有人直接資產與獨立驗證確認。不得啟動 producer、刷新、補跑、寄信或交易。

## 驗證

以下部署命令限合併、推送、登錄後執行。

```sh
S=/Users/steven/.codex/worktrees/tw-scope-1217/SRPP
(cd "$S" && python3 -m unittest discover -s scripts -p test_tw_bear_review.py)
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

實際結果與未完成驗收記錄於 SRPP 的 reports/tw-scope-20261217/summary.md。
