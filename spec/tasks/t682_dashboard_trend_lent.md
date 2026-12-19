# [t682] 儀表板資產歷史趨勢的總資產與投資補計已確認出借

**對應 Requirements:** Requirement 224（確認出借合計持有）、Requirement 1（歷年資產最新列）
**前置任務:** t665、t666
**Liquibase changeset:** 無

## 背景

2026-12-19 儀表板「資產總計」卡已含出借快照市值，但「資產歷史趨勢」的總資產、投資折線與圖例仍是現股口徑，畫面另以一行文字標示出借市值「另列於持股明細」。原因是 `DashboardPanelService.trend()` 只套 `LiveAssetsOverlay`，沒有沿用 t665.4 歷年資產最新列的出借補計。出借中的股票仍屬持有人的投資，總資產應含出借。

## 要做什麼

- [x] 682.1 將 `AssetHistoryService` 的最新列出借讀取與補計（含五秒時限、401／403／404 錯誤透傳、其他錯誤降級為 `lentWarning`、有 `lentValue` 時 `updateLentRates` 否則 `applyToLatest`）抽成 `bff/common` 單一共用元件，歷年資產改用它且行為不變。
- [x] 682.2 `DashboardPanelService.trend()` 改用同一元件：最新列有有效出借時總資產、全部股票、台股與比率取含出借快照估值；降級時維持原即時覆蓋並在面板 warnings 加 `LENT_HOLDINGS_UNAVAILABLE`。不逐歷史列查詢，不回填舊列。
- [x] 682.3 DashboardView 趨勢圖與圖例沿用 BFF 列值，不在前端另加出借。將「另列於持股明細」說明改為依趨勢最新列：有 `lentValue` 時說明總資產與投資已含出借市值；`lentWarning` 時說明出借未計入、待核對。

## 驗證

合成例：存款 200、基金 300、現股（台 1000、美 2000、英 300）、確認出借 400，最新趨勢列總資產 4200、股票 3700、投資 4000（基金加股票），與 KPI 卡、歷年資產最新列相同；無出借、出借待核對、出借讀取逾時、401 透傳與只有一列歷史的情境均有測試。實機唯讀比對儀表板趨勢圖例與資產總計卡、歷年資產最新列三者相同。

```bash
bash scripts/spec-check.sh
mvn -q -f bff/pom.xml test
npm --prefix frontend test
npm --prefix frontend run build
docker compose -p asset-management build --no-cache bff frontend
docker compose -p asset-management up -d --no-deps --force-recreate bff frontend
```

## 完成報告

- 新增 bff/common LatestLentHistory，歷年資產與儀表板 trend 共用同一最新列出借補計；trend 有效出借時不再套即時覆蓋，降級加 LENT_HOLDINGS_UNAVAILABLE。DashboardView 說明改依趨勢最新列 lentValue／lentWarning。
- 2026-12-19 Codex 額度用盡，經使用者明確同意破例：spec 對抗式審查與實作後架構查證均未由 Codex 執行。
- BFF 全套 1,206 項，0 失敗、10 項既有略過（新增 LatestLentHistoryTest 9 項、DashboardTrendLentTest 11 項）；前端 271 項全過，build 成功。
- 僅以 --no-cache 重建並 recreate bff、frontend；bff healthy，HTTP／HTTPS 首頁 200，9090 quotes 回陣列，執行中 jar 含 LatestLentHistory、bundle 含新說明文案。以持有人自己帳號唯讀核對 business 端最新快照出借登錄可核對且基準金額一致；BFF 趨勢輸出需登入瀏覽器確認。
