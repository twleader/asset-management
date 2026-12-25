# [t711] 同步 D-222 四項準備金、退休存續率與設定情境

**對應 Requirements:** 187、199、208、210（含 Task 603 的 D-222 修訂）
**前置任務:** t603、t708、t710
**Liquibase changeset:** 無

## 目的

Steven 要求修正 D-222 與退休模擬的不相容，採 2028-06-30 退休、未完成部位至 2028-12-31 及最新配置重跑。SRPP 負責正式試算、輸入和同輪結果驗證。資產端保留既有日報權威和設定情境隔離，模擬不提供交易指示。

## 實作及驗收

- [ ] 711.1 依 SRPP 現行規則，生活費定存 150 萬元、活存 75 萬元、緊急定存和緊急 00865B 各 80 萬元，按 2026 年 8 月購買力建模。國泰緊急份額和富邦策略份額分開，合計不得重複。原 17% 僅作初次調節比較。三檔調節依各自區間位置及匯率、容量處理，無資格、缺證、同分、容量不足不得猜分配。模擬的未來成交假設與現行可執行建議分離。
- [ ] 711.2 SRPP 保留薪資及退休前現金流、逐檔過渡、生活費提領、退休給付、重大支出、費稅、匯率、通膨及市場風險。0050 核心基準與普通上限 13%，符合 D-220 的暫代才適用含費後 18%。同輪模型只報實際計算過的情境，列明抽樣誤差及未建模項目。舊結果與固定比例試算不得冒充本輪結果。
- [ ] 711.3 設定中心維持原 API 與情境用途。從 SRPP 匯出相依程式、當版模型與清單。情境以凍結輸入估算、單獨列出準備金假設及限制，不能取代 SRPP 正式模型，缺少必要輸入時具名阻擋。沒有新增交易、日報、排程、資料庫或寄送動作。
- [ ] 711.4 對齊 backend 決策模型、規則包、公式來源、必要 golden、正式政策文件及只新增的登錄 SQL。重跑既有 SRPP、情境、Java 相關測試與審查。既有財務假設須依可驗證資料更新，檢查新套件身分、設定情境重演、準備金守恆、末期及退休日邊界。發布前確認沒有其他維護及無未受保護的逾期計算資料。兩案推送後精確讀回登錄、部署必要服務並核對執行版本及 9090。日報自然採用獨立回報。

## 驗證

SRPP_RELEASE_WORKTREE 指向核准的 SRPP 工作區。主要測試及發布收據見 SRPP 專案 reports/d222-20261226/。

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_RELEASE_WORKTREE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_RELEASE_WORKTREE" --check
python3 "$SRPP_RELEASE_WORKTREE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
```
