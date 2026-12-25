# [t702] 移除未使用的 Excel 匯入服務

**對應 Requirements:** 5（Excel 匯入匯出）、225（架構符規）
**前置任務:** t701
**Liquibase changeset:** 無

## 背景

`ExcelImportService` 的 controller 端點早已移除，正式程式沒有呼叫端，只剩測試引用。使用者決定刪除。

## 要做什麼

- [x] 702.1 刪除 `backend/src/main/java/com/steven/assets/service/ExcelImportService.java` 與 其單元測試檔。
- [x] 702.2 `TransitProcessingLifecyclePostgresTest` 移除匯入相關的注入與案例。該案例所驗證的行為（同日覆蓋快照時保留 `FUBON_SYNC` 在途列）若沒有其他測試涵蓋，改為直接呼叫 `AssetService.updateSnapshot` 驗證。其他測試中僅提及類別名稱的註解一併更正。
- [x] 702.3 刪除只被匯入服務使用的方法，例如 `RealizedGainRepository.deleteByOwnerUserId`，刪除前以 `grep -ran` 確認主程式與測試都沒有其他呼叫端。`AssetService`、匯出功能與 Apache POI 依賴保留。
- [x] 702.4 更新 `spec/design.md`、`spec/requirements.md`、`spec/steering/product.md` 對現況的描述。資料表的 `MANUAL` 預設值與約束不變。歷史任務檔不改。

## 驗證

```bash
grep -ran "ExcelImport" backend/src   # 應無輸出
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -f pom.xml -pl backend -am test
```

匯出端點與前端按鈕不變，部署後 `GET /api/bff/**` 的匯出路由仍存在。

## 完成報告

2026-12-25 完成 702.1–702.4。

- 另刪除只剩匯入服務使用的 `RealizedGainRepository.deleteByOwnerUserId`、`InstitutionService.matchBankByKeyword`、`matchBrokerByKeyword`。
- 在途列保留的整合測試改為直接呼叫 `AssetService.updateSnapshot`，斷言不變。
- 銀行與券商的 `keywords` 欄位與設定頁保留，目前後端沒有使用端。
