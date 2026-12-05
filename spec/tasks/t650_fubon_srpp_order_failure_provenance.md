# [t650] 保留富邦唯讀委託採集失敗分類

**對應 Requirements:** Requirement 187（不可變報告計算包與富邦唯讀來源）
**前置任務:** t489、t612
**Liquibase changeset:** 無

## 背景

正式資料庫歷史 3,934 筆擷取均為失敗。舊 Java adapter 擷取未結構化的回應片段，只在日誌寫入，再以單一例外取代原因。背景排程把所有上游與本地驗證失敗寫成同一主碼。重啟與日誌清理後，歷史快照本身不足以判斷是上游逾時、帳號、權限還是格式。

## 要做什麼

- [ ] 650.1 在既有 Java 富邦觀測 adapter 封閉分類內網 HTTP 失敗。401/403 為授權拒絕，明確 timeout 為逾時。對既有 broker 回傳的 JSON `detail.reason` 只採行既有公開 allowlist 來區分會話、帳號、委託回應或傳輸缺口，其餘用通用類別。不得儲存、複製或記錄上游原文、token、帳號、個別委託或任意字串。非 HTTP 例外同樣只以固定分類揭露。維持目前只呼叫內網 `/internal/orders/read`，不呼叫其他 broker 路徑。
- [ ] 650.2 scheduler 失敗觀測保留主碼 `FUBON_OFFICIAL_CAPTURE_FAILED`，附加 `failureCode`，本地契約驗證失敗與上游傳輸分開。整輪保持 `UNAVAILABLE`、`complete=false`、`verifiedZero=false`。首輪或最新失敗不得以較早成功或空陣列取代，DB 舊列不回填、不改 migration。
- [ ] 650.3 報告背景來源唯讀採用已保留的分類欄位。只允許封閉分類，舊列或不合法分類維持既有主碼及無額外分類。API 外層 schema、成功證據、交易門檻、既有富邦開關與排程時間依舊。

- [ ] 650.4 Python `OrderResultsService` 分開檢查委託來源日期的格式與同日性。可解析但與本輪日期不一致回 `STALE_SOURCE_DATE`，格式無效回 `INVALID_SOURCE_DATE`。兩類均拒絕擷取。使用中立 port 注入列，驗證服務本身的防線。

## 驗證

```bash
mvn -q -f backend/pom.xml -Dtest=FubonSrppSourceSchedulerTest,SrppReportFubonCaptureTest test
bash scripts/spec-check.sh
git diff --check
```

用合成案例驗證 HTTP 授權、受信任型別原因、不合法原因、本地驗證錯誤、舊列、以及分類從內網回應至失敗觀測可讀。部署後等既有自然採集，若開關或唯讀憑證未確認則保留正式驗收未完成。維護時只讀取精確規則包的商業 API。

## 完成報告

待實作與驗收後填寫。
