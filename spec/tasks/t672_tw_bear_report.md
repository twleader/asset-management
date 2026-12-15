# [t672] 台股熊市判斷與日報缺項逐項處理

**對應 Requirements:** Requirement 199（台股熊市與日報缺項）
**前置任務:** t671
**Liquibase changeset:** 無

## 要做什麼

- [ ] 672.1 SRPP 共用已完成日 TWSE 來源及日曆，本次台股熊市確認優先於 D-212 與 D-202 均線條件，保留原始指標及豁免，回撤首次嚴格小於 10% 後不得再次套用。本輪驗證缺口僅影響相依路徑。揭露五批門檻、缺漏及原有資金限制，不追補、不擴張額度、不跨市場放行。測試前後界線、退出重跌、錯誤來源及單項缺失。
- [ ] 672.2 資產端 BEAR 與 REBALANCE_BEAR_WINDOW 採同一已驗證語意，熊市優先暫停一般輪動。僅 2027-07-01 至 2028-06-30 過渡區間內底線相依於 rotationCompleted。分開處理底線、餘額、已用額與輪動，既有 D-224 等額度缺證仍不可用。測試別名、日期邊界與不完整資料。
- [ ] 672.3 隔離個股日線、除息與收盤的非必要讀取失敗，含外層交易回滾風險。沿用原有缺項狀態，測試一檔失敗時保留另一檔及無關模組。核心來源、政策、身分、日期、權限錯誤仍按原規格失敗。不得新增對外欄位或變更契約。
- [ ] 672.4 依工具同步受控來源、V3、鏡像、golden 與 insert-only SQL。兩案驗證、提交、no-ff 合併、推送及讀回，精確登錄，並依使用者指示立即由 SRPP 用該 hash 唯讀查詢台股業務 API 作部署前診斷及留存回應，時窗外亦查，不計入正式驗收。從乾淨 main 重建及 recreate 必要服務，核對 JAR、連線與同一 hash 診斷讀回。正式計算包驗收限部署後實際台股交易日各合法報告時窗，完整讀取 required_reads、同 owner 直接 L0、獨立驗證。未到時窗標記 NOT_YET_EXECUTED。禁止手動刷新、啟動報告、交易或寄信。

## 驗證

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/tw-bear-1216/SRPP --check
python3 scripts/tests/srpp-formula-v3-test.py
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest' test
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate business-services bff
```

## 完成報告

實際交付與自然排程驗收記入本輪發布收據。
