# Task 646 美股計算包 D-236 缺源原因去重

對應 Requirements 187、193、199，延續 t638。11/30、12/01、12/02 兩 consumer 開盤封存包的 ZERO_TARGET_EXIT leg 對同一缺源重複產出 D236_SOURCE_UNAVAILABLE:zero-target-exit-state，觸發現有 uniqueItems。

- [ ] 在 D-236 共用 calculator 收集阻擋摘要時保留第一筆完整原因，保留各 gate receipt 的規則、狀態、原因與引用。維持零量與既有 blocked/no-fallback 行為。維持 wire schema、端點與投資門檻。
- [ ] Regression 覆蓋同缺源至少兩道 gate、摘要唯一、收據不減、交易腿零量。重播三日兩 consumer 封存包驗證原始失敗，僅對離線副本修正摘要及重算內容 hash 後驗證通過。禁止更新舊 DB rows。
- [ ] 同步 generator 管控的公式指紋和相依發布產物。部署後由各 consumer 下一個正式時窗採用驗證；算包採用與交易報價通過分開記錄。

## 驗證

- `mvn -q -f backend/pom.xml -Dtest=SrppZeroTargetHighZoneExitCalculatorTest,UsReportPublisherTest test`
- 從 PostgreSQL 唯讀選出第一次查詢時各 consumer 同 owner 的最後一包。離線檔先用執行中的 BFF jar 驗證，再只去重 leg 摘要、重算 canonical content hash 後重播同一驗證器。
- `python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE"` 和同指令加 `--check`。
- 正式發布後查下一時窗的 `us-api/verification-receipt.json` 與報告結果，按 Codex、Claude 逐一驗收。
