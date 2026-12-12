# [t660] 投資報告查閱與歷史匯入

**對應 Requirements:** Requirement 225
**Liquibase changeset:** v1.176.0-investment-reports.sql

## 實作契約

- 正文持久化於獨立表。身分由來源提供的 runKey 唯一綁定，驗證長度與 ASCII 格式，保留 createdAt 指出何時存檔。由使用者明確授權歷史匯入。資料只可新增／查詢。不同 runKey 可代表同日同時段重跑，不做 upsert 覆蓋。歷史 runKey 固定為 legacy:<64 位小寫十六進位執行及重跑識別>.daily 或 .appendix，識別由同一來源 run 目錄、來源、時段及標題中的重跑 suffix 雜湊取得，不從日期推測配對。兩種尾碼分別對應 DAILY／LEGACY_APPENDIX。BFF 以去尾碼後的精確識別配對，正本不存在時顯示未找到原報告。
- 專供排程和匯入器的 POST /api/srpp/investment-reports。請求 Content-Type application/json，最大 2 MiB。獨立 SRPP_REPORT_ARCHIVE_TOKEN，header X-SRPP-Report-Archive-Token，缺配置或不符在持久化前拒絕。內部業務端也驗證服務憑證，瀏覽器網域拒絕此 ingress。與 9090 gateway、API 文件、部署工具及 Tailscale exact route 同步。POST 成功回 200，JSON 含 id、runKey、contentSha256。輸入不合法 400、未授權 401/403、超量 413、同識別矛盾 409。禁止日誌輸出正文與服務憑證。
- 請求欄位如下，均必填。runKey 最多 200 字元，reportDate 為台北日曆 YYYY-MM-DD，session 為 TW_MORNING/TW_NOON/US，consumer 為 Codex/Claude/Unknown，kind 為 DAILY/LEGACY_APPENDIX，status 為 VERIFIED/INCOMPLETE/IMPORTED，title 最多 512 字元，html 和 text 為 UTF-8 字串。text 必須有內容，歷史只有純文字時 html 可為空字串。US 不接受附錄。contentSha256 對 UTF-8 的 HTML、單一 NUL byte、純文字依序做 SHA-256，防止內容在傳輸中改寫。HTML 與文字拒絕 NUL。所有 metadata 亦參與同 runKey 的等同判定。
- 系統管理員 GET /api/bff/investment-reports?date=YYYY-MM-DD，按來源與時段呈現該日報告。BFF 列表回 JSON 物件，sessions 依序固定為三個 {code,reports}，appendices 為 {report,original} 陣列，配對不到時 original 為 null。摘要含 id、runKey、reportDate、session、consumer、kind、status、title、createdAt、contentSha256，無正文。各組保留業務端 createdAt 及 id 倒序。GET /api/bff/investment-reports/{id} 取得相同欄位加 html、text，未知 id 404。兩個讀取皆拒絕未登入或非管理員，禁止共享快取。Business service 提供獨立內部 REST 讀取及同日摘要陣列，BFF 整理三時段和附錄正本關聯。BFF Controller 負責 HTTP 入站與回應組裝，Service 不依賴 Controller。
- 導覽加「投資報告」，預設台北今天，三時段明確呈現，空時段顯示無報告。選日期後切換歷史，逐份開啟正文。歷史附錄明示為歷史附錄，不列入當日主要報告。正文 iframe 使用 sandbox 與限制資源的 CSP，無 script、網路、表單、頂層導覽或同源權限。純文字由 Vue 插值。覆蓋錯誤、無資料及快速切換日期的過期回應。
- SRPP producer 使用驗證完成的本輪本機報告與 HTTP 收據。未來台股每軌每盤一份，美股每個交易時段一份。未來日報不使用 Gmail。歷史匯入只接受指定來源目錄下可辨識的最終產物；缺完成證據時標為 IMPORTED，不臆測已驗證。重跑及歷史附錄保留原版身分，排除證據 JSON、樣板與複本。歷史匯入本身無郵件、下單或行情副作用。

## 舊交付規則移轉

- 取代台股單份 HTML／純文字產出後的 Gmail 草稿與 MIME 完成事件。沿用 daily-core 完整格式檢核及台灣繁體中文檢查。美股沿用目前時段範圍、逐檔覆蓋、雙格式和 D-207 驗證。兩市場都以歸檔實際成功凍結，完成以格式通過及保存後 JSON 指紋讀回兩項具有時區的時間戳為準；COMPLETED 需兩項通過且 reportStatus 為 VERIFIED。
- 保留台股開始後 35 分鐘停止新取數、40 分鐘完成目標與 60 分鐘硬停止，以及所有原有啟動／日曆／Swagger／policy／L0／逐標的金融證據閘門。報告可能具名標示未完成。傳輸失敗重試沿用同 runKey 與內容，不能覆蓋本輪或歷史正本，超過時限留本機正文與錯誤，禁止以 Gmail 後備。
- 最終回報該輪市場、交易日、時段、驗證結果、歸檔 ID／指紋狀態或具名缺口。同步共同規則、分軌入口、合約與實際排程，更新後讀回核對。維護作業不得重跑投資分析。

## 驗證

驗證重試／衝突、日期查詢、正文安全、權限、歷史重入、同日同軌重跑的附錄不錯配、三時段呈現與當日空狀態。前置測試與建置完成後，依正式發布流程落地、登錄、重建服務。最後核對 9090 manifest、匯入計數與已部署端點，並重產 db/schema.sql。
