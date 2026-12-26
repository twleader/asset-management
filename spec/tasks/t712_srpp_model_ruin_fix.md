# [t712] 同步退休模型兩項計算修正

**對應 Requirements:** 187、199、208、210（沿用 Task 711，不新增需求或 API）
**前置任務:** t711
**Liquibase changeset:** 無

## 目的

Steven 要求檢查 SRPP 規劃與交易邏輯並修正錯誤，再完整發布規則包。SRPP 只修退休模型 `scripts/monthly_engine.py`：熊市減配不再從總報酬重複扣除；其他資產用盡後，先賣出 VT、SGOV、暫代部位及預留現金，全部用盡才記為失敗。投資規則、配置目標、支出、退休日、交易條件與 Swagger 都不變。

規則包由 `5285f7cd2aa0ef0c595f26ca04404b1bc3feb7e04c86e51f081740c94b51781e` 改為 `9f8625432393ff0ae35bd30c337f1ced2fdd2dd25fcc4cd514595b30b43a9604`，決策 D-236、政策 2.78.0、模型 3.25.0 不變。

## 實作及驗收

- [ ] 712.1 由 SRPP `export_settings_runtime.py` 匯出設定中心模擬器。除 `monthly_engine.py`、`policy_manifest.json` 及套件清單外，其他檔案不變。設定中心 API、用途與隔離不變。
- [ ] 712.2 同步 `policy_manifest.json` 原始 bytes、登錄 SQL 與相關 golden。`model_inputs.json`、正式政策文件及公式不變，golden 只換規則包識別，金融輸出不變。
- [ ] 712.3 登錄只新增不改舊列。兩案推送後才登錄，並精確讀回四個欄位。
- [ ] 712.4 從乾淨 main 重建 `srpp-simulator` 與 `business-services`，核對容器內檔案與 main 一致，再由 SRPP 主機實測 9090。日報自然採用另行回報。

## 驗證

`SRPP_RELEASE_WORKTREE` 指向核准的 SRPP 工作區。收據放在 SRPP 專案 `reports/model-ruin-fix-20261226/`。

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_RELEASE_WORKTREE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_RELEASE_WORKTREE" --check
python3 "$SRPP_RELEASE_WORKTREE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
```
