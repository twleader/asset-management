# [t700] 交易雷達服務移除 Web 請求依賴並發布新規則包

**對應 Requirements:** 48（雷達匯出快照）、199（美股報告來源指紋）、225（架構符規）
**前置任務:** t699
**Liquibase changeset:** 無

## 背景

`TradingRadarService.get()` 直接讀 `RequestContextHolder`，業務邏輯因此依賴 Web 層。該檔位元組列入公式 V3 來源指紋，改動後必須產生新的 V3，並以新的規則包雜湊登錄。登錄表以規則包雜湊為主鍵且不可更新，所以 SRPP 端也必須有對應的來源變更，否則同一雜湊會對應兩份公式清單。

## 要做什麼

- [x] 700.1 在 `backend/src/main/java/com/steven/assets/security/` 新增 `CurrentRequestUser`，方法 `Optional<Long> effectiveUserId()`。沒有 HTTP 請求，或請求沒有使用者身分時回傳空值。`RequestContextHolder` 只在此類別與既有 `TenantFilterAspect` 使用。
- [x] 700.2 `TradingRadarService.get()` 改由 `CurrentRequestUser` 取得代號，有值才呼叫 `snapshotStore.save`。寫入或讀取身分失敗仍只記警告，不影響回應。`getCurrent()`、`getList()`、`getListForOwner()` 仍不寫快照。`recomputeAndStoreForOwner()` 仍以傳入的帳號重算，不讀請求狀態，並照常呼叫 `snapshotStore.saveRecomputed()` 供匯出排程使用。`ownerTargets()` 沒有身分時仍拋 `UnauthenticatedException`。
- [x] 700.3 測試涵蓋：有請求且有身分時保存一次、有請求無身分不保存、背景執行緒呼叫 `get()` 時不保存且不拋例外、Redis 寫入失敗仍回應、`recomputeAndStoreForOwner()` 在沒有請求時仍保存一份快照。
- [x] 700.4 架構測試斷言 `com.steven.assets.service` 套件（含子套件）不引用 `org.springframework.web.context` 與 `jakarta.servlet`。
- [x] 700.5 t701–t704 全部完成後才產生一次 V3。若 V3 已綁定的類別把資料型別或邏輯移到新檔案，新檔案必須加入 `scripts/generate-srpp-formula-v3.py` 的同一來源清單，已移動的檔案更新路徑。以 `python3 scripts/generate-srpp-formula-v3.py --srpp-root <SRPP feature>` 產生 `spec/fixtures/srpp_formula_manifest_v3.json`、`SrppFormulaCatalog.java` 與 BFF 鏡像。`formulaVersion` 與所有 `calculationId` 不變。
- [x] 700.6 SRPP 在 Git 管理的 feature worktree 於 `docs/DECISION_LOG.md` 記錄本次資產端來源指紋更新，寫明不改規則、模型與交易條件，再依序執行 `daily_runtime_contract.py build` 與 `policy_bundle.py build`，並通過三種 consumer 檢查。不改其他 SRPP 規則、排程或驗證器。
- [x] 700.7 資產端同步 `backend/src/main/resources/srpp/decision/policy_manifest.json`、`backend/src/main/resources/srpp/report/d201-registration.sql`、`backend/src/test/resources/srpp/report-same-input-golden.json` 與 `report-long-short-exit-golden.json`。案例的金融輸出必須與修改前逐值相同，只允許身分雜湊改變。`model_inputs.json`、`d201-policy-document.json` 與 Swagger 不變。
- [x] 700.8 發布順序：兩專案各自 commit、`--no-ff` 合併、推送並核對遠端，再以單一交易執行已合併的 insert-only SQL 並讀回四欄，最後從乾淨 main 重建服務。不得 UPDATE 或 DELETE 登錄列，不得手動啟動 producer、重跑報告、寄信或交易。

## 驗證

```bash
S=<SRPP feature worktree 絕對路徑>
export SRPP_RELEASE_WORKTREE="$S"
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
$M -o -f pom.xml -pl backend -am test -Dtest='TradingRadar*Test,*SrppReport*Test,DecisionPolicyAuthorityTest,UsReport*Test' -Dsurefire.failIfNoSpecifiedTests=false
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
```

部署後以唯讀 SQL 核對登錄列，並核對 business-services JAR 內的規則包清單與合併來源逐位元相同。

## 完成報告

2026-12-25 完成 700.1–700.7，正式登錄與部署見文末。

- `TradingRadarService` 的 `get()` 與 `ownerTargets()` 改由 `CurrentRequestUser` 取得代號。沒有請求時 `ownerTargets()` 仍拋 `UnauthenticatedException`。
- `ServiceWebIndependenceArchitectureTest` 檢查 service 套件不引用 Web 請求型別。
- SRPP 規則包由 `c895815e…` 換為 `cc1e0463a8218cdb4f59a8d2841cc9cd5bf7a70ad7e66ee2affc6663c21f695d`，公式 V3 為 `3ad64db11faea685670c3131fede5b7a37b30e1ddc1b416fe64019bbe2fca0a4`。
- 兩份 golden（111 與 15 案）與修改前逐值比對，只有 `policyBundleSha256` 不同。
- 規格審查三輪（第 3 輪通過），架構審查第 1 輪通過，皆由 Codex gpt-6.1-sol／high 執行。

**發布（2026-12-25）**：SRPP merge `15a4ac3`，資產端 merge `47d52fc1`，遠端皆已核對。登錄以單一交易新增 1 列，四欄讀回與 SQL 相符，原有 139 列雜湊不變。運行中 JAR 的四份規則包資源與 main 逐位元相同，SRPP 主機的 9090 連線檢查 PASS。

**未驗證**：正式日報採用新規則包須待下一個合法交易日時窗（`NOT_YET_EXECUTED`）。
