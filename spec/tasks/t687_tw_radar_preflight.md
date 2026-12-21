# [t687] 台股雷達跨版本時間解析與一次性預檢診斷

**對應 Requirements:** 111、175、199（台股日報唯讀資料與相同輸入等價）
**前置任務:** t504、t686
**Liquibase changeset:** 無

## 背景

12 月 21 日早報，Claude 的 Python 3.10 無法讀取雷達清單 generatedAt 的九位秒小數，改用 3.12 才能沿用該清單。Codex 預檢先發現 00865B 歸屬，再發現 009826 矛盾，最後逐次找出台股表內的代號和揭露錯誤。希望縮短排錯，不改規則。

## 要做什麼

- [ ] 687.1 在 SRPP scripts/tw_radar.py 限定雷達 generatedAt 的轉換，支援 YYYY-MM-DDTHH:MM:SS、選填小數點及一至九位 ASCII 數字、必要 Z 或正負 HH:MM 偏移。保留原文與原始回應雜湊。校驗日期時間、偏移、未來、快照一致性、順序及版本，不能誤收比接收時間多一奈秒的未來值。不改 started_at 或截止解析、單檔後備、次數與缺口封鎖。兩軌保留實際報價與五檔的獨立查驗。
- [ ] 687.2 只在 SRPP 台股組表預檢失敗時，補充可同時修正的提示與位置，含兩個子帳買後歸屬、建倉矛盾、逐檔表大寫字詞及相關揭露。使用既有規則能夠查證的資訊，明示診斷不授權交易。保留原錯誤、退出碼，不寫出失敗檔、不改正文、不忽略海外代號、不以文字推論新交易。共用規格提醒兩軌先用正確參數、表格及完整證據，保留讀取順序、交易條件、歸檔與時限。
- [ ] 687.3 資產端只以已驗新 SRPP 來源同步 backend 的 policy_manifest.json、d201-registration.sql 和兩套既有 report golden。比對模型、正式政策文件、金融案例、V3 公式、Swagger 位元不變，不改投資邏輯、服務碼、schema、歷史 row、排程或任何 API。兩案通過獨立審查與測試後按使用者指定的 srpp-policy-release 完成 commit、no-ff merge、push 及遠端核對，僅新增登錄、立即做 9090 精確指紋 GET 診斷並保存回應，再由乾淨 main 只重建及 recreate business-services。核對原設定、運行 JAR、健康與日曆、大盤、台股報價和業務回讀。事先確認無進行中的日報，避免混版，勿自行觸發 producer、重跑日報、寄信或交易。正式採用以該輪實際來源、FINAL、L0 與日報驗證為準。

## 驗證

- [ ] 在 SRPP 執行 PYTHONPATH=scripts python3 -m unittest test_tw_report_speed，另用 python3.10 同測雷達清單及批次、非法及未來時間。固定既有輸入檢查產出及失敗封鎖。
- [ ] 在資產端執行 python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check、ruby scripts/tests/srpp-report-policy-register-test.rb，並在 backend 用 mvn -Dtest='*Srpp*Test' test，按正式發布順序完成 docker compose build business-services 及 docker compose up -d --no-deps --force-recreate business-services。保存精確回讀，區分修復與正式採用。
