# [t709] 同步退休後六個月的換股規則索引

**對應 Requirements:** 187、199、208、210（本次以 t708 確定的日期取代 t591 舊日期）
**前置任務:** t708
**Liquibase changeset:** 無

## 背景與範圍

2026-12-25 複查發現 SRPP 的換股退出規則索引仍使用退休後一年的標題。按原日期決議，確定退休及配置盤點日為 2028-06-30，僅未完成部位可延至 2028-12-31。兩個日期仍以 t708 的模型為準。這次修正讀取錯誤、舊期限文字及兩年度薪資結算說明，同步相依檔，不變更正式金融公式、交易條件、API、資料庫結構或排程。

## 驗收

- [ ] 709.1 SRPP 修正 rotation_exit 的章節定位。發布檢查要能拒絕失效索引，保留讀取時的全文後備。完整必讀資料須能按包還原。兩軌日報及模型檢核、換股分包測試與舊標題反例均須通過。
- [ ] 709.2 用 SRPP 既有工具重建合約及規則包。資產端同步模型與 manifest、登錄 SQL、受影響的跨語言測試資料及完整模擬服務匯出檔。核對模型僅有 D-215 的 ETF_UNIVERSE 文件指紋更新，所有財務欄位與薪資原始位元延續 t708，V3 與正式政策文件不漂移，註冊只新增，不改寫歷史。
- [ ] 709.3 雙案先在受管分支審查、測試及建置，再各自推送及合併並核對。登錄後立刻用精確新雜湊 GET 台美計算包，保留失敗回應。使用者指定等另一項維護完成後再驗證，不由本次工作啟動後端清理。不手動觸發報告、producer、寄信或交易。僅在實際運行版本及載入資源均核對相符時，才能宣稱對應服務已採用。本次尚未完成的部署與正式時窗內驗收分開列示。

## 驗證方法

在兩案各自根目錄使用現行腳本，資產端的 SRPP_RELEASE_WORKTREE 指向已驗證的 SRPP 功能分支工作區。

```sh
(cd "$SRPP_RELEASE_WORKTREE" && python3 scripts/rule_packs.py check && python3 scripts/policy_bundle.py rules && python3 scripts/daily_runtime_contract.py check)
python3 "$SRPP_RELEASE_WORKTREE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_RELEASE_WORKTREE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_RELEASE_WORKTREE" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
bash scripts/spec-check.sh
```

證據保留於 SRPP 的 reports/retire2028-20261225/recheck/。
