# [t665] 管理資產與歷年資產最新列補計已確認的台股出借部位

**對應 Requirements:** Requirement 1（管理資產彙整與歷年資產最新列）、Requirement 224（現股與富邦確認出借合計持有）
**前置任務:** t659
**Liquibase changeset:** 無

## 背景

使用者從歷年資產的「管理」進入快照表單時，台股同檔跨券商合併列只有現股。即使儀表板已依同一快照的出借登錄計入持有及估值，表單和歷年資產最新一列仍少了該筆資產。出借未還的股票與債券 ETF 仍屬於持有人。

## 要做什麼

**需求補充與驗收條件（Requirement 1、224）**　身為資產持有人，我要在管理頁看到每檔確認出借的股數、市值、合計持有與含出借的資產總值。每筆有效餘額只計一次，適用所有台股標的，無出借時維持原狀。歷年資產最新列及相關圖表採儀表板同源的含出借快照估值。未核對或缺價要明示，出借不能增加可賣股數、虛增損益或寫入券商持股。

**設計補充**　本任務將原先只在儀表板聚合的出借估值延伸到下列兩個登入頁面。歷年資產最新列有有效出借時以儀表板相同的完整快照基礎取代該列即時覆蓋。管理表單保留現股的即時與編輯預覽，加上同一筆出借快照估值，兩種價格基礎明示區別。這兩項限縮修訂優先於舊版僅儀表板與最新列一律套即時價的敘述。舊歷史序列不回填，編輯指定快照只用該快照自身的登錄。

- [x] 665.1 於 bff/common 共用原 DashboardLentHoldings 核對與投影、精確小數解碼，維持儀表板契約。經既有 tenant WebClient 唯讀 GET /api/snapshots/{id}/fubon-lent-holdings，對同 id、日期、富邦券商、台股代號、確認及現有現股數與同快照 detail.stocks 核對。只採未要求重核、正整數有效股數等於登錄數者，跨券商現股加一次出借。全出借可無該檔現股。重複代號不可重計，無法證實的數量不合併。出借市值只用原服務正數 estimatedValue，無價可展示已確認股數，金額待確認。不得自行抓價或由名稱或代號推定。
- [x] 665.2 GET /api/bff/snapshot-form/panels/stocks/{id} 在原 data 旁擴充唯讀 data.lentPositions 陣列，每檔含 stockCode、stockName、lentShares、totalHeldShares、estimatedValue、canCombine。totalHeldShares 及 estimatedValue 無法採認的欄位回 null，canCombine 代表股數可合併。無登錄或已清零不列。失敗沿用 optional timeout 與授權錯誤策略，降級回空陣列與 LENT_HOLDINGS_UNAVAILABLE 警示。原 snapshot、版本指紋、mergedStocks、現股列與寫入契約不變。
- [x] 665.3 SnapshotFormView 在台股列揭露現股、出借、總持有及含出借市值，無現股的出借另有唯讀明細。台股小計、台股現值與總資產依既有表單加總一次，明示出借快照市值，SSE 或重載不清除或累加。均價、成本、損益、報酬率、配息只取現股，標明口徑。不改 brokerRows、flattenStocks 或可編輯現股。由下列 BFF 預覽核對，限同一編輯路由與日期，該檔台股券商及股數明細未變才可顯示補計。草稿異動使核對失效時暫停相應補計並提示，其他欄位編輯不應誤停。新增、跨快照切換、複製與儲存重載不得帶入其他快照的出借。
- [x] 665.3a 在同一個登入表單 BFF 新增唯讀 POST /api/bff/snapshot-form/lent-preview/{id}。只有編輯頁四區塊就緒且 stocks 有出借登錄才需要預覽。請求為 {snapshotVersion, snapshotDate, twCashValue, twStockCount, groups:[{stockCode, cashValue, brokerRows:[{brokerId, shares}]}]}，只附出借代號對應的台股草稿群組（全出借可缺組，重複群組不可合併，未完成輸入的 shares 用 null），金額及檔數為現有表單的現股預覽。BFF 平行唯讀重取同租戶快照及登錄，核對版本、日期及每檔券商股數多重集合，沿用 665.1、665.2 投影。回傳 {positions, standalone, totalValue, twValue, stockCount, warnings}，positions、standalone 為可合併、有及無現股的兩個陣列，每檔在 665.2 欄位上加 heldValue（現股預覽加有效出借，缺出借價時僅現股）。totalValue 為有效出借估值和，twValue 為含出借台股小計，stockCount 包含全出借檔數，warnings 為可顯示提示陣列。衍生金額由 BFF 以 BigDecimal 計算，瀏覽器沿用原各分項加總總資產，無須傳存款等其他草稿或任何出借金額。版本或日期不合、逾時與失敗不得沿用舊結果，提示未計入，授權錯誤照舊處理。前端合併短時間內更新，路由、重載、股數與日期異動即失效，取消或隔離過期回應。純價格更新時可在新預覽完成前保留前次一致結果，明示更新中。不得回寫或觸發刷新。測試延遲回應與無登錄零預覽請求。
- [x] 665.4 GET /api/bff/asset-history 的最新列由 BFF service 聚合，至多加讀最新一筆的出借與 detail，不逐歷史列查詢。先驗 latest 身分、日期、原凍結金額與出借 assetClassBasis 一致，再用共用投影的完整快照金額及分類（短中長債或股票風格），不可把不同批次即時總額與凍結補計相加。同步台股、全部股票、資產總值、投資比例與相對前列的增加及增幅，比率沿用六位 HALF_UP，無前列或前值零時不產生無依據的增幅。最新列可增加 lentValue（已含的出借市值）、lentWarning（需核對、缺價或無法載入時為 true），由 AssetHistoryView 標示。無有效出借維持原 LiveAssetsOverlay，無登錄不顯示警示。讀取出借失敗需有時限、保留授權失敗語意與警示，現有歷史查詢不因可降級的出借錯誤中斷。
- [x] 665.5 兩頁僅走各自既有 BFF，出借確認仍只在儀表板。不得改後端持久化、匯出、交易、券商、9090 或 SRPP。用合成資料測跨券商、股票及債券、全出借、無紀錄、清零、變動待核對、重複、缺價、選錯快照、失敗降級、表單異動與重載、現股成本及存檔隔離、歷史最新列及衍生值。真實部位資料不得進 Git。

## 驗證

合成例為同檔現股兩券商 200 股和 70 股，確認出借 300 股、出借估值 12,000 元。合計 570 股，現股現值加 12,000 元，成本與損益不變。執行測試及建置，按部署規範比對設定和來源後僅重建 BFF 與前端。實際登入依序唯讀開啟 /dashboard、/history 及最新列「管理」，比對出借數、合計持有、出借估值、台股與資產加總，再重載確認一次且未寫入庫存。

```bash
bash scripts/spec-check.sh
mvn -q -f bff/pom.xml test
npm --prefix frontend ci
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

2026-12-15 完成。BFF 的 common/LentHoldings、SnapshotReads 共用原儀表板投影與精確解碼，assethistory/AssetHistoryService 及 LiveAssetsOverlay 處理最新列和比率。snapshotform 的 controller、panel service、LentPreviewCalculator 及 LentPreview 提供唯讀預覽。前端透過 api/index.js、snapshotFormLentPreview、面板載入器和狀態元件將結果帶入 SnapshotFormView，AssetHistoryView 標示含出借快照或核對警示。補上 BFF 及表單生命週期測試，納入前端預設測試指令。

- 第一次架構審查指出前端加總出借金額有違分層，依 665.3a 移至 BFF。表單保留原有分項合計，出借不進入券商可編輯列及持久化。預覽日期已用 LocalDate。最終規格與架構審查均通過，機械檢查無阻擋或待查項目。
- BFF 全套 1,151 項通過、10 項既有選用測試跳過，無失敗。後端出借及資產相關測試 55 項通過。前端 258 項通過，表單及載入專測另行重跑均通過，合成畫面驗證及正式建置成功。Vite 仍提示部分分塊超過 500 kB。
- 從同步 main 的功能分支只重建 BFF 與前端，BFF 健康、正式網域 HTTPS 及首頁成功，9090 行情回傳陣列。以已登入帳戶唯讀核對儀表板、歷年資產及編輯頁，歷年最新列與儀表板相符。管理頁台股小計及總資產的增量均等於原出借市值，重載結果相同，成本及損益維持現股口徑。兩頁資產總值差額可由即時表單與快照的各市場現股估值差異完全核對。未儲存或更動實際庫存。
