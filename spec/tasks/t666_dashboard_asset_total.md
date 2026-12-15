# [t666] 管理資產的已儲存總值與市場小計以儀表板為準

**對應 Requirements:** Requirement 1（快照管理、Task 450 表單分區）、Requirement 224（確認出借合計持有）
**前置任務:** t665
**Liquibase changeset:** 無

## 背景

上次表單用「即時現股試算加已確認出借快照市值」，而儀表板資產總計在有效出借時取同批快照完整估值，兩頁可能有差額。身為持有人，我要同一份已儲存資產在管理頁與儀表板顯示一致的總值，出借照計，且仍能試算未儲存的變更。

## 要做什麼

**需求與驗收補充**　以同快照、相同來源批次的 DashboardView 資產總計為準。已儲存表單的存款、基金、台股、美股、英股及總值均採該估值口徑。僅在新增或使用者改動資產資料後沿用原有可編輯的試算。此項修訂取代 t665 對未編輯頁的混合估值與 Requirement 1 要求以表單股價重算已儲存摘要的部分，保留彙整列內部自洽、首次完整顯示、各市場報價欄與存檔隔離。金額採未格式化值，顯示沿用既有元位格式。保留儀表板的估值順序及顯示語意，歷年資產延續 t665。

**設計補充與實作**

- [x] 666.1 同一表單 GET /api/bff/snapshot-form/panels/stocks/{id} 在 data 增加 assetSummary，包含 basis（LENT_CLOSE、LIVE、MIXED 或 CLOSE）、totalAssets、totalDeposit、totalFundValue、twStockValue、usStockValue、ukStockValue、cashValues（以「市場_代號」為鍵的各檔現股台幣現值）、lending（與 LentPreview 回應相同的唯讀初始展示，positions、standalone、totalValue、twValue、stockCount、warnings）。保留既有 lentPositions、mergedStocks、股價及原快照指紋。由 BFF service 用 BigDecimal 產生完整摘要，前端不自行產生另一套估值。
- [x] 666.2 有效出借以 bff/common/LentHoldings 與儀表板共用核對及估值投影。若儀表板的 lentAdjustment.totalAssets 存在，總值和三市場直接取該投影的 totalAssets、twStockValue、usStockValue、ukStockValue，存款及基金取同批基礎。現股列用對應快照 currentValue，明示快照估值與報價欄區別。出借已計入總額及台股，只列一次。逐檔與全出借顯示維持 t665；不得自行抓價、猜測、重計、改動券商股數或混入出借成本。待核對、缺價、無法認列者不得增加金額，提示原因。清零或沒有登錄時無出借。
- [x] 666.3 無有效出借依儀表板一般估值。沿用同租戶 GET /api/market-data/live-assets、LatestSnapshotLiveEligibility 及 SnapshotEnricher 的儀表板合併現股口徑。僅同一最新快照 id、日期且市場符合台北今日或當地今日才套 live。三市場均符合且有 liveTotalAssets 就採該總額；其他情況按市場逐檔使用可用的同市場同代號多券商 liveValue 或儀表板的 merged currentValue，連同存款、基金合計。不得把另一快照或交易日的即時估值帶進來。對有效同筆市場資料缺值沿用儀表板合格報價及收盤備援。共用已有投影與閘門，禁止跨頁呼叫。沿用表單獨立讀取平行、選配逾時降級與授權失敗策略。沿用 LENT_HOLDINGS_UNAVAILABLE，live 失敗用 LIVE_ASSETS_UNAVAILABLE 提示。
- [x] 666.3a 依架構複查將 DashboardView.withPanelLiveOverlay 原本的無出借市值與總額選擇移到 bff/common 的唯一投影。管理頁及 DashboardPanelService 的 kpis、allocation category 都使用它，儀表板兩個面板在 data 追加 cashSummary（basis、totalAssets、totalStockValue、totalTwStockValue、totalUsStockValue、totalUkStockValue；可帶逐檔 cashValues 給表單）。表單沿用 666.1 欄位映射。儀表板以 lentAdjustment 的有效總額與市場優先，否則直接呈現 cashSummary。原有股票明細表格的即時報價、損益、可編輯試算不移作整體估值。不得保留另一份逐檔彙總至市場並計算總額的前端實作。
- [x] 666.3b 延續 t424、t449、t523 的去重與身份限制。GET /api/bff/dashboard/realtime 保留舊欄位、只讀 market-status 和 live-assets，三市場皆合格且來源完整時，以同一共用投影額外回傳 cashSummary。已選最新 id 及日期相符才可原子更新相應面板，歷史或有效出借的總額不得被即時值蓋掉。跨午夜僅部分市場適用時，需凍結值才能還原完整摘要，沿用既有面板讀取機制在市場資格或行情變化時保留前值更新，避免同一輪重複請求、盲目刷新、舊批次回應覆蓋及失敗清空。無須新增計時器，不變更既有台北跨日重載規則。兩頁測試要比對無出借、多券商、缺值及跨日的投影，驗證即時續更與身份不合的保護。
- [x] 666.4 同路由四區塊一致的已存快照自摘要第一次顯示即套用 assetSummary，總資產、分項、各市場小計與逐檔現值同源。出借標記和初始明細取自同一份 lending，不等第二次 POST，不先閃現漏計的資產。背景 SSE、即時報價與備註更新不視為使用者修改資產。已儲存頁可在既有定時更新或恢復可見時重讀本頁 stocks，僅原子更新同 id、日期、版本的估值及出借展示，禁止覆寫草稿及舊回應跨路由套用。不得逐 tick 重讀、重複首次四面板載入或另加排程。背景失敗或版本不合保留原完整顯示並提示重載。
- [x] 666.5 日期或資產明細異動後清楚標示未儲存試算，沿用 t665 的現股試算與 POST /api/bff/snapshot-form/lent-preview/{id} 核對。維持現股損益口徑。新增、複製、切頁及重新載入不殘留前次投影。成功儲存重載後恢復已存摘要。不得改變 flattenStocks、券商可賣股數、寫入契約、資料庫、9090 或 SRPP。

## 驗證

合成例：存款 200、基金 300、台美英現股 1000、2000、300，確認出借 400。儀表板及管理頁同為 4200，台股 1400，即時報價變動不改變含出借快照總額。測無出借即時值、跨日、歷史、非同一快照、缺價、出借待核對、初次顯示、重載、修改與存檔隔離。實機唯讀比對同快照儀表板、管理及重新整理，金額與個資不寫入 Git。

```bash
bash scripts/spec-check.sh
mvn -q -f bff/pom.xml test
npm --prefix frontend test
npm --prefix frontend run build
docker compose -p asset-management build bff frontend
docker compose -p asset-management up -d --no-deps --force-recreate bff
docker exec asset-bff wget -qO- http://127.0.0.1:8080/actuator/health
docker compose -p asset-management up -d --no-deps --force-recreate frontend
curl -fsSI http://localhost/
curl -fsS http://127.0.0.1:9090/api/quotes | python3 -c 'import json,sys;assert isinstance(json.load(sys.stdin),list)'
```

## 完成報告

- 儀表板和已存表單以共用的 CashValuation 計算現股估值，並優先採用 LentHoldings 的有效出借快照總額。新增或更動資產與日期時顯示未儲存試算，報價和備註更新保留已存摘要。
- 規格與架構審查通過。第一輪架構審查指出兩頁各有一套現股加總，已移除前端重複計算，第二輪無待修項目。spec-check 通過，無資料庫與對外契約異動。
- BFF 全套 1,180 項，通過 1,170 項，跳過 10 項既有 SRPP 選跑測試。前端全套 265 項及另行執行的相關測試組 62 項均通過，正式建置成功。後端出借、庫存與資產服務回歸測試 55 項通過。
- 僅重建並更新 BFF 及 frontend，確認執行映像及部署設定符合預期。BFF 健康、首頁 HTTP 及 HTTPS 回應 200，9090 報價回傳 JSON 陣列，未登入的資產表單面板回應 401。business-services 保持原容器。
- 2026-12-15 盤中以瀏覽器唯讀比對同一份快照。儀表板、歷年資產、管理資產首載及重整的總額差額皆為零。存款、基金與三市場現值加總相符，台股小計含已確認出借一次。核對跨券商持股的現股與出借股數及市值分列。首載及重整各讀取一次股票面板，均未呼叫出借試算或儲存。
