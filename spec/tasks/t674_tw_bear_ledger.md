# [t674] 由開窗時資產與成交自動重建台股熊市帳

**對應 Requirements:** Requirement 199 補充
**前置任務:** t672、t673
**Liquibase changeset:** 無

## 背景

現有報告期待手填 tw_bear_ledger，週帳亦不能跨週。使用者要求直接從開窗當時資產與交易紀錄還原。這輪台股特例報告起點 2026-12-16，終點、普通窗口及美股依既有規則。

## 要做什麼

- [ ] 674.1 於台股 SrppReportProducerScheduler 外層既有 TransactionTemplate 先取 owner/date 交易鎖並完成盤後已發布檢查，再新增使用相同 manager、REQUIRES_NEW、readOnly、ISOLATION_REPEATABLE_READ 的獨立交易，包覆 report-reservations、一般預留、資產、週帳、歷史底稿、全窗成交及來源組裝，同用取得鎖後的 DB 快照。個別行情原隔離機制不變。返回後外層仍持原鎖並負責 publish，內層不重取鎖、不寫入或發布。驗證兩個交易設定與並行提交成交及庫存異動不會拆散前後讀值。於該擷取及來源向量內新增 tw-bear-history，保留外層 ownerUserId、tradingDate、policyBundleSha256、market=TW、openedOn。僅於本次起點至高點離開 24 個月範圍內提供歷史證據，適用性由 SRPP 依指數連續性及退出條件判斷。opening 從同人開窗日 09:05 正常時段已封印 base，按 captured_at,id 正序限前十筆，取首份價格完整資料，以前筆同 snapshotId 但價格不足為唯一可跳過條件，只採完整當筆全部內容，庫存更新不可混搭，校驗每筆原封印、內容指紋、時點及身分。缺失、封印異動或失真不可跳過重設。僅傳必要 baseId、sharedContentSha256、capturedAt、ownerUserId、tradingDate、reportSlot、policyBundleSha256、modelInputsSha256、policyManifestSha256、歷史 policy 的 rawModelBytes 與 rawManifestBytes、sources 及 sourceVector 之 assets、classifications、subaccounts、report-reservations、fx、ledger（由開窗時已涵蓋當日的成交及正式預留核實專戶有無動用）。不得遞迴附帶其他來源。歷史與現行 bundle 可不同。避免漫掃大型 JSON，不改表、API 路由、Swagger、排程或權限。
- [ ] 674.2 transactions 依同人台股交易紀錄按成交日由開窗日至當輪含首尾完整擷取，提供 ownerUserId、start、end、count、coverage、rows。各筆有 id、tradeDate、symbol、direction、channel、shares、price、amount、fee、tag 及可用的去重識別，不外傳原註記。明確熊市、定期、短線、其他策略、一般及衝突分別處理，缺證不可回空冒充成功。開窗與交易證據可獨立揭露。驗證同日拆單、跨週、日期邊界、同人隔離、偽造、部分缺證及正反例。
- [ ] 674.3 SRPP 僅採已驗同輪來源於本次台股特例，以原文 SHA-256 核對開窗 authority 兩個雜湊，覆核 manifest 的 POLICY_BUNDLE_SHA256、files 內模型身分及清單摘要。即使現行模型已改，仍取原始模型計算預算。測歷史與現行模型不同仍用歷史、歷史原文異動即降級。核對開窗來源指紋及時點。原開窗台幣可用額依共享資金、交割、預留及通膨底線，另列 D-224 非緊急債券 ETF 5% 底線以上且可售部位，借出不重計，專戶及累計使用有證才增列，未賣出不作現金。依四高股息與 0050 白名單、實際買進及用途，排除定期、短線、他用與 00881，無專碼一般合格買進保守占批且揭露推定，同日合併、部分占批、費用分列。矛盾、重複或區間不全禁止往下推進；五階比例、遞增、冷卻、正式閘門及交易權限不變。退出後不得套用。用真實只讀證據離線核算並保留原報告。
- [ ] 674.4 依 srpp-policy-release 同步規則、V3 身分、golden、insert-only SQL，完成規格、架構審查、測試及建置，再由兩案 feature 合併推送，正式登錄並立即以新 hash 讀 9090 保存診斷，從乾淨 main 建置並重新建立必要容器。驗 JAR、registry、健康及 SRPP 主機 Swagger 對應的日曆、指數、報價與精確 hash 業務回讀。窗外診斷不得代替合法時窗同人 L0 正式驗收。不得重跑生產器、寄信或交易。

## 驗證

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/bear-ledger-1216/SRPP --check
python3 scripts/tests/srpp-formula-v3-test.py
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*Srpp*Test,DecisionPolicyAuthorityTest' test
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate business-services bff
```

## 完成報告

保存開窗及批次試算、驗證及正式發布收據，區分排程採用及離線驗算。
