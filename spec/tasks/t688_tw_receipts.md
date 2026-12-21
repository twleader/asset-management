# [t688] 台股日報組表及雙格式核對

**對應 Requirements:** 111、175、199
**前置任務:** t686、t687
**Liquibase changeset:** 無

## 背景

12 月 21 日午報 Codex 讀取 MCP 完整紀錄時誤取最外層 input_facts，另有格式返工，超過目標 6.544 秒。Claude 檢核 D-207 雙格式時台股方向翻譯與逐格換行不符原始文字區塊。兩軌報告均缺完整 Swagger 指紋。

## 要做什麼

- [ ] 688.1 SRPP scripts/tw_report_assembly.py 的 --receipt 支援現有獨立驗證結果及完整 MCP 成功紀錄。核對 GET 路徑、HTTP 200、內外 PASS、無授權、完整 FINAL 與 validation 的套件和 run ID 一致。拒絕缺件、摘要、錯誤及歧義。不得改動原收據或省略展開時的獨立驗證。
- [ ] 688.2 讓台股一般核心預檢及組表預檢共享既有失敗定位，對缺少完整指紋的雙格式提示補齊。提供明確選用的版本來源表，核對原輪 bundle 和 Swagger，舊輸入不自動插表或改寫。檢核判定、退出碼及完整原輸入的 HTML、純文字均維持相同。沿用原本必讀與失敗封鎖。補充同輪操作說明，避免讀錯收據、批次和重作。
- [ ] 688.3 在既有 D-207 獨立核對提供台股原生格式，依標準 renderer 的顯示轉換和欄序比對完整最終指示與調整表。HTML 和純文字任一漏列、改量、錯序、矛盾指示仍失敗。原始格式及美股檢查維持，禁止修改數量或認定交易授權。
- [ ] 688.4 資產端限以正式工具同步 backend 的 policy_manifest.json、d201-registration.sql 和兩套既有 report golden。模型、正式政策文件、V3 公式、Swagger、金融案例不變，無 API、服務碼、資料表或排程變更。通過測試及獨立審查，兩案依 srpp-policy-release 先 commit、no-ff merge、push 與核對，才可新增登錄、立即精確 9090 GET 讀回，從乾淨 main 只重建並 recreate business-services，核對設定、JAR、健康、連線及精確查詢。保留時段外拒絕或尚無新包的收據，勿建立報告、重跑 producer、改寫歷史、寄信或交易。

## 驗證

- [ ] SRPP 跑 PYTHONPATH=scripts python3 -m unittest test_tw_report_speed test_political_decision_overlay 與新增負例，含 MCP 失敗與不一致、雙格式錯漏和數量篡改。固定兩軌既有輸入離線比對歸檔。
- [ ] 在資產端跑 python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check、ruby scripts/tests/srpp-report-policy-register-test.rb，於 backend 跑 mvn -Dtest='*Srpp*Test' test。正式發布按上述順序執行 docker compose build business-services 及 docker compose up -d --no-deps --force-recreate business-services。驗證不冒充日報自然採用。
