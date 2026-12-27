# [t713] 公開資訊每次匯出的原件與 SRPP 兩軌判讀證據

**對應 Requirements:** 38、50、63（本機匯出與 Drive）、187、199（SRPP authority）
**前置任務:** t712
**Liquibase changeset:** 無

## 背景

同日 public_info_YYYY-MM-DD.json 會持續換版，晚上所見不能還原早午報。使用者要保留每一次匯出與 Claude、Codex 的實際證據供未來審核。

## 要做什麼

- [ ] 713.1 在 external-materials-service 的 NewsPoller.exportPublicInfoJson 共用出口，原唯一 JSON 暫存檔序列化完成後、發布每日檔之前，呼叫獨立的本機檔案元件。從本輪暫存檔讀原始 bytes，不重查資料、重序列化或讀每日檔。以原輸出目錄和台北日期寫 public_info_snapshots/YYYY-MM-DD/<UUID>/<64位小寫SHA-256>.json。排他建立 UUID 子目錄，拒絕快照根及日期目錄的符號連結，在專屬目錄先寫暫存再原子移入目標。相同內容與並行各保留一份。不得覆蓋、清除、上傳快照或記錄新聞正文。
- [ ] 713.2 快照失敗走既有本機 JSON 失敗路徑，舊每日檔不替換，不續做 Excel 或上傳舊檔。若每日檔後續發布失敗，保留已完成快照，不能冒充成功發布。停用不寫。保持所有 trigger、每日檔路徑、格式、既有 Excel 和 Drive 成功流程、API、DB、交易邊界及排程不變。測試同日不同版、並行、同內容、原始位元組、摘要、停用、路徑衝突和失敗隔離。
- [ ] 713.3 SRPP 在台股早午報獨立留存各軌實讀檔、版本、逐類分數、已評狀態、事實與公開理由及引用，缺資料不回填。此庫使用專案工具同步 SRPP manifest、必要的模擬器 runtime、golden 與登錄 SQL。模型、公式及 Swagger 不變。不觸發爬蟲、日報、模型訓練、寄信或交易。
- [ ] 713.4 兩庫先離線驗證及建置，兩庫各自 feature commit、main no-ff merge、push 核對後，才 insert-only 登錄並核對原列，立即以精確 hash 唯讀探測 9090。從正式 main 重建及 recreate 受影響服務，核對 JAR 和健康狀態，重驗 9090。時窗外不宣稱排程採用。自然匯出另驗快照與兩軌採用。

## 驗證

以下使用乾淨主線正式環境部署，SRPP_RELEASE_WORKTREE 為受控 SRPP 完整路徑，部署段在登錄後執行。

```sh
bash scripts/spec-check.sh
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl external-materials-service -am test
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_RELEASE_WORKTREE" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
docker compose -p asset-management build external-materials-service business-services srpp-simulator
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service business-services srpp-simulator
docker compose -p asset-management ps external-materials-service business-services srpp-simulator
```

## 完成報告

驗證結果與自然採用缺口另記 SRPP 本輪發布收據。
