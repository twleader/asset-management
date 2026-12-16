# [t678] 報表只同步 JSON 至 Google Drive，本機保留 Excel 與 JSON

**對應 Requirements:** Requirement 55（十個匯出點雙格式），延伸 37、48、50、51、54、63 的同步與提示
**前置任務:** t269、t270、t271、t272、t280、t282、t283
**Liquibase changeset:** 無

## 背景

使用者希望在本機保留可開啟的試算表，Google Drive 僅供 JSON 取用。以往把兩份檔案一起上傳，累積了大量 Excel 副本。既有雲端 Excel 由使用者授權一次性清理，程式不得新增清理或刪除功能。

## 要做什麼

- [x] 678.1 資產總覽、已實現損益、匯率、大盤指數、油價金價、交易紀錄、交易雷達的 DualFormatExportWriter 保持本機雙檔、原始內容、下載、相同主檔名、原子寫入及獨立錯誤。每個既有同步入口只傳本次成功寫入的 .json 一次，不再等待 .xlsx 成功。JSON 寫入失敗不得上傳 Excel 或回撿舊 JSON。既有下載專用入口不增加同步。
- [x] 678.2 TradingCalendarExportScheduleService 逐年度獨立判斷 JSON，不依賴 Excel 路徑。兩年度正常產四份本機檔、上傳兩份 JSON。逐年回報跳過和失敗，截斷後仍能辨識兩年。StockAlertTriggerExportService 立即及事件延後同步只傳 JSON，保留每人去抖、到期重查設定與最新成功 JSON 的行為，未產檔不新排上傳。NewsPoller 的排程與兩種手動入口只上傳 public_info 當日 JSON，保持本機 JSON 先寫、失敗時不寫 Excel 的例外。
- [x] 678.3 保留啟用、主要管理者、路徑、逾時及速率限制檢查，報表上傳邊界拒絕非 .json 來源或目的檔名。停用不觸發同步，失敗不回滾本機。原本代表 Excel 的 gdrivePath 或 xlsxGdrivePath 留空，警示原 gdrivePath 仍指 JSON，其餘沿用 jsonGdrivePath。保留本機欄位與 API 形狀。新單檔結果使用 json 加空白及既有結果（成功前綴為「json 成功：」），未啟用為 null，整輪無檔可保留原非成功原因。上傳狀態上限 512 字元、本機共用狀態上限 500 字元。歷史紀錄不重寫。
- [x] 678.4 前端十個頁面與 BFF 排程說明明示本機兩份、雲端僅 JSON。共用提示與爬蟲辨識新 JSON 成功前綴、舊雙檔皆成功，保留本機缺檔與同步失敗、跳過警告，逾時或暫時未上傳不可顯示成功。不得顯示 null。保留既有排程、路由、資料庫、SRPP、備份 remote 及券商唯讀邊界。
- [x] 678.5 更新各服務測試與前端狀態測試。使用上傳替身核對實際次數、來源、目的地和零 Excel 上傳，涵蓋停用、部分失敗、同名舊檔、長路徑、逐年、警示延後及爬蟲手動操作。不可為測試觸發正式匯出、爬取、寄信或交易。

## 驗證

使用經 main 部署設定比對的驗收工作目錄，確認實際 Compose 專案為 asset-management。保留既有 BFF 健康及上游恢復檢查，驗證發布的前端文案及程式包。
```bash
bash scripts/spec-check.sh
mvn -q -f backend/pom.xml -Dtest='*Export*Test,*Gdrive*Test,*DualFormat*Test' test
mvn -q -f external-materials-service/pom.xml -Dtest='NewsPoller*Test,*Gdrive*Test' test
mvn -q -f bff/pom.xml -Dtest=SchedulePublicBffControllerTest test
(cd frontend && npm ci && npm test && npm run build)
docker compose -p asset-management build business-services external-materials-service bff frontend
docker compose -p asset-management up -d --no-deps --force-recreate business-services external-materials-service bff frontend
docker compose -p asset-management ps
curl -fsS 'http://127.0.0.1:9090/api/public/market-index?market=TWSE&range=1m' > /dev/null
curl -fsS http://127.0.0.1:9090/api/quotes > /dev/null
docker exec asset-frontend sh -c 'grep -l "只上傳 JSON" /usr/share/nginx/html/assets/*.js'
```

## 完成報告

2026-12-17 完成。後端共用匯出、逐年日曆、警示立即與延後同步、公開資訊與兩個上傳程式皆已調整。更新九條排程說明、十頁設定與結果提示。雲端 Excel 欄位保留為空，既有手動下載和本機雙格式維持原有用途。

- 後端 593 項、外部資料服務 74 項、BFF 41 項、前端 270 項均通過。後端含 rclone 測試，其中一項僅限 Linux 大小寫敏感檔案系統，已另外使用隔離 Linux 容器執行通過。前端建置成功。
- 四項服務已重建並重新建立容器。前端實際資源包含「只上傳 JSON」。公開資訊於啟動時自然匯出，本機同時產出兩種格式，Drive 僅新增 JSON，兩端 JSON 校驗碼一致，資料庫狀態為「json 成功」。其餘入口以測試替身驗證，未另行觸發正式匯出。
- 初審提及的交易日曆上傳時間說明已改為兩次共 90 秒，既有 HTTP 逾時預算不變。無資料庫異動，未變更備份與 SRPP。
