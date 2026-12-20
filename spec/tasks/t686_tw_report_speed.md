# [t686] 台股早午報加速及 9090 雷達批次

**對應 Requirements:** 111、175、199
**前置任務:** t504、t679、既有 trading-radar/stock 與 today
**Liquibase changeset:** v1.179.0-trading-radar-details-error-log.sql（只新增一筆錯誤目錄種子）

## 背景

兩軌台股 09:05、12:00 逐檔重建整份雷達，產表亦對同一 D236 重複驗證。只消除等價重工。批次是一次新的取樣，不能宣稱盤中不同秒數值相同。

## 要做什麼

- [ ] 686.1 既有 GET today、stock 介面與行為不變。新增 9090 GET /api/public/trading-radar/details。BFF 只允許唯一 market=台股、唯一 stockCodes（解碼後半形逗號分隔 1..40 個互異、大小寫與前導零保留的 [A-Za-z0-9.-]{1,12}，無空白、無空段）、至多一個既有 email。拒 unknown、重複鍵與錯值 400，先驗 email，再驗 selector，錯誤不查 owner。沿用 stock 的 configured-admin 或 ACTIVE by-email、各五秒解析及清理、內部身分隔離，無外來憑證或租戶 header 轉送。business 新增與 stock 同級內部 GET /details，只收同一對嚴格選擇器，驗證後調一次 getCurrent，不 refresh、寫 snapshot、匯出、叫供應商或加 cache。共用原 stock 精確市場代號與第一筆匹配語義，依查詢順序回 JSON 頂層陣列，每項為完整 TradingRadarStockDetailResponse，少任一檔整批 404，無 partial。
- [ ] 686.2 BFF 沿用 stock 下游五秒時限與原消毒 400/404/502/503/504、no-store 及限制回應大小。只對齊需求設定有界批次容量，超限或非法 body 不放行。逐項沿用 StrictPublicJsonResponse 完整明細驗證，再驗長度、精確順序與 selector、共同 generatedAt、ruleVersion、actionPolicyVersion、market 及 usMarket 快照，拒缺欄、錯型與未知欄。比照 stock 同步 Security、精確 gateway GET（禁止 HEAD、其他 method 或別名）、前端隔離、Tailscale 私網設定與測試、錯誤目錄兩端及操作文件。BFF 與後端使用 OPEN_TRADING_RADAR_DETAILS，台股批次交易雷達，GET /api/public/trading-radar/details，排序 95。在 db/changelog/changes/v1.179.0-trading-radar-details-error-log.sql 加入 OPEN_API 的 api_error_log_operation 種子，沿用唯一鍵 ON CONFLICT DO NOTHING，在 master 1.178 後登記，檢查同鍵內容一致。不得改歷史 changeset、更新其他資料或更動表結構。以 scripts/tests/api-error-log-operation-parity-test.rb 核對三方，部署後再驗 DB。暫不開新 listener 或公網。更新金融 YAML、契約測試、衍生文件與計數為金融 29 加觀測 1，共 30，舊路由及觀測契約不變。
- [ ] 686.3 SRPP 兩軌台股依原日曆、Swagger-first、規則閘門後，用同輪同 owner 成功清單的唯一台股 selector 按序每組最多 40。沿用 Codex loopback→Tailscale、Claude 僅 Tailscale，保留原始回應、時間、截止及重試界線，每次至多 8 秒且合計不超過三個在途。執行索引明列傳輸對應既有單檔契約，每個通過的明細計一次成功，禁止重查或以 list 代替。整批無明細之可後備失敗才按既有逐檔路徑處理，不繞過 400、截止、資料衝突、重複成功、缺口或不完整回應的封鎖。逐檔核對版本、市場、代號、時效與獨立報價，保持推薦前五檔與最後成交要求。
- [ ] 686.4 SRPP 產表在同一次台股 render 內只重用完整輸入未變的成功 D236 核驗，變更與跨次須重驗，保留原逐腿及完整性檢查。共用原模板、預檢和產表入口，不填補判斷或缺口。中間重複證據可無損還原，最終保留完整資料。規則全文與順序保留，台股適度增批，截斷須縮批重讀，禁止自動確認。保留兩軌早午報 35/40/60 分鐘界線、投資條件、交易及歸檔規則。美股行為維持。
- [ ] 686.5 以 render-9090-openapi-docs.rb 與 sync-srpp-swagger-identity.py 生成、檢查，按正式工具生成 runtime、manifest、policy document、兩套 golden、只新增登錄 SQL 及 authority gate。模型及金融公式不變。兩案驗證後 commit、no-ff 合併、推送讀回，核對合併 bytes，登錄後立即精確 hash 查 9090 台股業務 API 作診斷，保存原始回應，不計入正式驗收。正式驗收另須重建、核對權威、同輪日曆與交易日台北 09:05 至 13:30 前等條件，窗外記 NOT_YET_EXECUTED。乾淨 main 只重建及 recreate 受影響服務，核對運行權威、容器、健康、私網及業務 API。不觸發 producer、補跑日報、交易或寄信。

## 驗證

- [ ] 固定 current 對照批量與原逐檔完整 JSON、次序、同碼異市場與只讀一次。覆蓋 1/40/41、缺檔、重複、非法參數、owner 隔離、錯誤消毒、回應污染、超時、防繞路、金融及觀測 OpenAPI、前端與 Tailscale 契約。跑受影響 Maven 測試及建置。
- [ ] 用凍結資料對照兩軌早午報輸出與驗證拒絕情境、規則完整性、錯誤後備界線，分開報告本機效益、實際 9090 回讀與尚待自然排程驗收的範圍。
