# [t644] BFF 台股計算包 D-236 policy 雜湊改綁 authorityRevision，修正 502 UPSTREAM_INVALID

**對應 Requirements:** Requirements 187／193（日報計算包經 9090 公開入口交付；BFF 只做結構與完整性驗證，不得擋下合法的正式計算包）
**前置任務:** t638
**Liquibase changeset:** 無

## 背景

**現在的錯誤行為：** 自 2026-11-26 16:51 BFF 部署 t638（D-236 零目標高檔退出）後，只要現行規則包的 model／manifest decision 為 D-236，`GET /api/public/srpp/report-calculations`（台股 09:05／12:00）一律回 `502 UPSTREAM_INVALID`。business-services 內部端點同一請求回 200（2026-12-01 09:05 owner 1 包約 9.59 MB，資料庫 `srpp_report_calculation_package` 每分鐘照常發布），所以失敗發生在 BFF 驗證。

**根因（已用運行中 BFF JAR 的類別重播 2026-12-01 09:05 真實回應確認）：** `SrppReportResponseValidator.validate` 呼叫 `SrppZeroTargetExitValidator.routes`，`routes` 再呼叫 `current(sources.policy)`；`current` 在 D-236 時以 `text(policy,"modelInputsSha256")`、`text(policy,"policyManifestSha256")` 讀 policy 來源本身的兩個雜湊欄位。但台股 producer（`DecisionInputCaptureAdapter`）的 `sources.policy` 只有 `rawModelBytes`、`rawManifestBytes`、`bundleHash`、`typedPolicy` 四欄，兩個雜湊放在回應根層 `authorityRevision`（後端 `SrppReportEnvelopeValidator` 與 BFF `SrppReportResponseValidator` 既有檢查也都是拿 raw bytes 的 SHA-256 比 `authorityRevision`）。只有美股 producer（`UsReportCaptureAdapter`）在 policy 來源放這兩欄。t638 的 BFF 單元測試夾具是手寫合成 policy（含雜湊欄位或 decision 非 D-236），台股 producer 夾具 decision 為 D-201 不觸發 D-236 分支，所以測試沒抓到。

**影響：** 2026-11-26 晚起所有台股日報（Claude／Codex 兩軌）取計算包都 502，全部退回本機後備計算；例如 2026-12-01 早報 0056／00713／00878 因本機無正式 wave 來源而列 `D218_WAVE_SOURCE_MISSING`。

**正確行為：** 台股路徑的 D-236 policy 綁定改以回應根層 `authorityRevision.modelInputsSha256`／`policyManifestSha256` 為期望值（與後端 envelope 驗證同一事實來源）；美股路徑維持以 policy 來源自身欄位為期望值。其他 D-236 檢查（decision 一致、manifest 檔案雜湊、bundle 投影雜湊、policyConfig）不變，且不得放寬。

## 要做什麼

- [ ] 644.1 `bff/.../publicsrpp/SrppZeroTargetExitValidator.java`：新增 `static boolean current(JsonNode policy, JsonNode hashes)`，D-236 時要求 `sha256(rawModelBytes)` 等於 `text(hashes,"modelInputsSha256")`、`sha256(rawManifestBytes)` 等於 `text(hashes,"policyManifestSha256")`；原 `current(JsonNode policy)` 改為 `current(policy, policy)`，美股行為逐位元不變。其餘所有 require（manifest `POLICY_BUNDLE_SHA256`、投影雜湊、`files["assumptions/model_inputs.json"]`、decision 相等且皆為 D-236、`policyConfig(model)`）原樣保留。
- [ ] 644.2 `routes(modules, Context)` 內的 policy 綁定只在 `c.us()` 為 true 時呼叫 `current(policy)`（美股驗證器本來就先呼叫過一次，結果相同）；台股改由 `SrppReportResponseValidator.validate` 在呼叫 `routes` 之前，若 `sources.policy` 含 `rawManifestBytes`，以 `current(policy, authorityRevision)` 執行同一組 D-236 檢查。不得因此略過任何既有檢查，也不得新增「欄位缺漏就放行」的分支：期望雜湊缺漏、非字串或不等仍 fail。
- [ ] 644.3 回歸測試（同一任務內完成）：
  - `SrppZeroTargetExitValidatorTest`：D-236 model／manifest、policy 只有台股四欄（無雜湊欄）時，`current(policy, revision)` 在 revision 雜湊正確時通過；revision 的 model 或 manifest 雜湊改一字、或 revision 缺欄時 fail；`current(policy)`（美股語意）對同一無雜湊欄 policy 仍 fail。
  - `SrppReportResponseValidatorTest`：以既有台股 producer 夾具為基礎，把 policy raw bytes 換成 D-236 manifest／model（以既有夾具建構方式重封 sourceVector／inputSnapshot／authorityRevision），證明整包驗證不再因缺 policy 雜湊欄而 fail；並證明 raw model bytes 遭竄改仍 fail。若既有夾具重封成本過高，可改以最小合成 TW 包直接呼叫 `validate`，但 policy 來源必須是台股 producer 的四欄形狀。
- [ ] 644.4 驗收：BFF 全部測試通過；以修正後 BFF 類別重播 2026-12-01 09:05 真實內部回應（不入庫、不寫入專案，只存在 session scratch）結果為 VALID；重建並 recreate `asset-bff`（只動 BFF，不動 business-services、資料庫、規則包或 registry），之後以 SRPP host 依 Swagger 對 9090 公開入口讀取當輪計算包得 200。

## 驗證

```sh
bash scripts/spec-check.sh
/usr/local/apache-maven/current/bin/mvn -q -f bff/pom.xml -Dtest=SrppZeroTargetExitValidatorTest,SrppReportResponseValidatorTest,SrppUsReportResponseValidatorTest test
/usr/local/apache-maven/current/bin/mvn -q -f bff/pom.xml test
git diff --check
```

## 完成報告

- 不改計算公式、投資政策、Swagger、規則包雜湊、registry、business-services 或資料庫；只改 BFF 驗證器期望雜湊來源。
- 部署與 9090 讀取結果記於 SRPP `reports/2026-12-01-bff-d236-tw-502/`。
