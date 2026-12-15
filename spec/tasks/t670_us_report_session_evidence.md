# [t670] 美股日報逐檔驗證當日配息並保留已核實的結果

**對應 Requirements:** Requirement 199（美股報告包逐項驗證與證據隔離）
**前置任務:** t542、t663、t664、t669
**Liquibase changeset:** 無

## 背景

12 月 15 日美股正式包有 13 檔完成日歷史已核實但當日配息未知。Nasdaq 45 日曆遇非可辨識現金類型會拒收全域，部分歷史來源不能證明當日無事件。另有一檔歷史現金金額衝突。清零賣出已阻擋，凍結 radar 為 null 時，SRPP 存取 stock 使資金證據及其他模組也遭拒。交付時尚有逐檔查證工作未完成。

## 要做什麼

- [ ] 670.1 僅在 external-materials 的 DividendPersister 啟動及 17 時既有背景美股輪次，若原 Nasdaq 展望未完整覆蓋紐約當日到當日加 45 天，獨立查相同 Nasdaq calendar/dividends 來源的紐約當日。每輪同日共用一次有逾時的單日讀取，連失敗也共用，不跨輪次、日期或代號沿用結果。背景例外逐檔隔離，不改 45 日契約、手動同步、其他市場、時間或 GET。沿用既有介面分層與 append-only 觀測，不直接寫股利現況。不得請求報告時抓來源或手動啟動同步。
- [ ] 670.2 同日完整證明須 HTTP 與 rCode 200、asOf 與紐約當日相符，rows 明示 null 或完整陣列。缺欄、格式錯誤、截斷、任何列代號不明或日期不符時禁止證明不存在。完整解析身分後，僅其他確切代號的股利類型或金額無法辨識時可以隔離。指定代號有不支援類型、非正值、日期歧義或組件衝突時整檔失敗，不能以空列成功。代號標準化不得混淆不同股別。沿用 Cash、Special Cash、原精確十進位、元件鍵及原供應商。成功沿用 NASDAQ_DIVIDEND_CALENDAR、V2、NOMINAL_PER_EX_DATE、完整日期組、同日起迄、真實網址及取得時間，無該檔事件才 EMPTY_COMPLETE，正常事件 COMPLETE。失敗記錄原因，不能掩蓋原始缺口、公告或擴張為未來完整。保留當日除息、未知與價基衝突的原阻擋。不更動正典來源優先度。
- [ ] 670.3 SRPP 清零腿保留身分、來源雜湊、必備覆蓋、阻擋數字及收據檢查。已阻擋的缺雷達不讀空物件，保留不可解除原因。可執行腿無完整雷達仍拒絕。以原回應及原始時間離線驗證，禁止借用直接明細或研究價補凍結資料。改善第二來源時戳核實、定稿前逐檔補證與閱讀指引，遵守原截止、權威、交付與投資門檻。
- [ ] 670.4 以 /Users/steven/.codex/worktrees/us-report-1215-fix/SRPP 的來源重建 runtime 與 manifest，檢查規則、兩個 daily consumer 與 simulation。更新 V3 來源指紋及鏡像、authority、golden、登錄 SQL，金融門檻、模型、Swagger 不變。兩專案測試、審查、離線建置後分別 commit、no-ff merge、push 及讀回。僅新增或沿用相同 registry 列，立即以精確 hash 查 9090 美股包。由乾淨 main 重建及 recreate 必要服務，核驗 JAR 及 9090，不以診斷代替自然排程。禁止交易、寄信或改寫舊報告。

## 驗證

以離線合成回應涵蓋跨代號異常、空日、當日事件、重複衝突、日期錯誤及共享成功和失敗，確認未更動原長區間解析及其他同步入口。最後兩個命令僅在兩專案完成推送與登錄後執行。

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/us-report-1215-fix/SRPP --check
python3 scripts/tests/srpp-formula-v3-test.py
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f external-materials-service/pom.xml -Dtest='*Dividend*Test' test
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*UsReport*Test,*UsCurrentSession*Test,SrppReportModuleCalculatorTest,DecisionPolicyAuthorityTest' test
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build external-materials-service business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service business-services bff
```

## 完成報告

測試、離線重播、雜湊、正式服務及下一輪仍待驗證項目分開記錄於本次發布收據。
