# [t683] 出借部位的成本、損益與配息以總持有計算

**對應 Requirements:** Requirement 224（Task 683 補充）
**前置任務:** t659、t665、t666、t682
**Liquibase changeset:** 無

## 背景

儀表板持股表的 00865B 有現股 5,000 股與出借 5,000 股，股數欄已列總持有 10,000，但成本、現值、損益仍以 5,000 股計算。使用者指出出借股票仍屬自己且可隨時召回，各項目都應以 10 張計算。本任務取代 Requirement 224 原「成本與損益以現股口徑呈現」的規則。

## 要做什麼

- [x] 683.1 `bff/common` 的 `LentHoldings` 提供出借成本與合併列改寫（公式見 design.md Requirement 224 的 Task 683 補充），`DashboardPanelService.stocks()` 使用它。`canCombine` 為 false、富邦現股為零或成本未知時保留原列。
- [x] 683.2 `lentAdjustment` 加 `estimatedAnnualDividend`，`historyValues` 與 `AssetSummary` 沿用；無有效出借估值時不變。
- [x] 683.3 `DashboardView`：股數欄以總持有為主並附現股／出借拆分；即時覆蓋依 `shares / cashShares` 放大現股市值；小計與圖表改為總持有；未併入部位才顯示快照市值註記；KPI 年配息與殖利率使用調整值。
- [x] 683.4 `formPositions` 加 `brokerId`、`brokerCashShares`；`SnapshotFormView` 合併列與小計的均價、成本、損益、報酬率、配息含出借，草稿成本修改即時反映。市值待確認或成本未知時不計入並說明。券商列、預覽請求與 PUT 內容不變。

## 驗證

- 合成例：現股 5,000 股成本 244,300、出借 5,000 股、價 51.40 → 成本 488,600、均價 48.86、現值 514,000、損益 25,400、報酬率約 5.2%。
- 多券商：出借成本只取富邦均價，不混入其他券商成本。
- 邊界：即時股數不符、富邦現股為零、成本缺漏、出借市值為空、無出借。
- 前端：即時覆蓋放大、草稿成本修改、PUT 不含出借。

```bash
bash scripts/spec-check.sh
mvn -q -f bff/pom.xml test
npm --prefix frontend test
npm --prefix frontend run build
```

僅重建 `bff`、`frontend` 兩個服務。

## 完成報告

- 2026-12-19 Codex 額度用盡（恢復時間 2026-12-22 08:46），經使用者明確同意破例：spec 對抗式審查與實作後架構查證均未執行，未以其他審查者代替。
- `LentHoldings.combineRows` 將已核對且成本已知的合併列改為總持有，儀表板持股表與持股圖共用；管理資產頁依草稿的富邦現股均價計算出借成本。預估年配息由 `lentAdjustment`、`AssetSummary`、歷年資產最新列共用同一計算。
- BFF 全套 1,212 項，0 失敗、10 項略過；前端 274 項全過，build 成功。
- 合併前以 --no-cache 重建並 recreate bff、frontend（main 的部署設定）；bff healthy，HTTP／HTTPS 首頁 200，9090 quotes 正常，執行中 jar 與 bundle 均含新程式。登入後的實際畫面未驗證，需持有人登入瀏覽器確認。
