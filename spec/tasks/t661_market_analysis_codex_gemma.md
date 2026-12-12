# [t661] 今日股市分析支援 Codex 與本機 Gemma 4 31B

**對應 Requirements:** Requirement 78（今日股市分析引擎切換，增加 Codex 與 Gemma）
**前置任務:** t337（local 與 Claude）
**Liquibase changeset:** 無

## 背景

目前 `MarketAnalysisService` 引擎白名單只有 local 與 llm，所有非 local 分支送 Claude Batch。新增選單必須接到真實推論；既有 host bridge 僅提供退休情境文字解讀，不能將任意 prompt 誤當市場分析。

## 要做什麼

- [x] 661.1 `market_analysis_setting.engine` 沿用 varchar(16)，設定白名單增加 `codex`、`gemma`，保留原本 `local`、`llm` 與預設；既有 settings endpoint、ADMIN 限制不變。前端下拉使用後端選項，清楚區分 Codex 訂閱與本機 Gemma；模型與 effort 只對 Claude 可用，其餘停用但保留值。狀態文案不得把新引擎失敗誤指 Anthropic。
- [x] 661.2 在 business 以 port 連既有認證 host bridge 新增 exact `POST /market-analysis`，不得新增公開端點或提供任意 prompt／程式執行。請求只接受 `{selection,market}`；selection 原有 `toolId/model/effort/catalogRevision`，market 閉合為 `analysisDate`、`indices`、`news`：限日期 YYYY-MM-DD，indices 固定 TAIEX/DJI/SPX/IXIC/SOX，來自既有 DB 近一年完成日序列與統計、最多 60 筆最近收盤，缺資料空陣列；news 至多 40 筆且只含唯一 `id/title/source/url/publishedAt`。數字、字串、欄位、數量、JSON 大小嚴格限縮，不容許 user prompt、任意工具、provider 或 endpoint。新聞內容視為不可信資料，固定 prompt 將資料與指令區隔並要求忽略新聞內指示，正確使用台灣繁中。
- [x] 661.3 每次從 bridge catalog 解析：Codex 必須 `id=codex`、`adapter=codex_cli`、available 且 runtime model，首個模型及其 defaultEffort；Gemma 必須 `id=ollama`、`adapter=ollama` 且 `gemma4:31b` 精確在可用本機清單，effort null。保留 catalogRevision 驗證，host 在推論前以既有流程再驗工具與模型、Codex 真實訂閱、額度及同登入投影／Ollama metadata local；整個 bridge 共用單工作鎖、授權、程序隔離與 120 秒 worker 限制，不降級或 fallback。退休解讀 `/interpret` 契約、prompt 與推論上限不變；市場用途可使用有限、足以輸出完整 JSON 的不同 token 上限。
- [x] 661.4 模型回 JSON 有 `bias`（BULLISH/BEARISH/NEUTRAL）、0–100 整數 `confidence`、非空 `summary/twContext/usContext`、非空文字陣列 `keyFactors`、新聞 ID 陣列 `newsIds`；大小有界、重複鍵／未知欄／錯誤型別／空值／截斷拒絕。僅依該次輸入唯一 ID 取回新聞欄位，未知或重複 ID 不得生成新聞，既有安全網址、日期與來源篩選仍適用。無輸入新聞回空清單。顯示／郵件維持既有結果形狀，`daily_market_analysis.model`（最多 64 字）標識新引擎及請求型號；actualModel 證據不足不可聲稱已驗證。失敗以安全原因碼寫 FAILED，清舊成功內容且不寄信，不記 prompt、憑證或原始錯誤。
- [x] 661.5 保留 local 同步完成、Claude 非同步 batch、手動重跑、每日多時段與交易日、self-heal 和 `email_sent_at` 既有語意。新引擎為有界同步運算、不寫 Claude PROCESSING/batch；沿既有互斥，scheduled 工作改交受控背景工作、不長時間佔用共用排程池；同日已有新引擎工作時不排隊重送，完成前讀取不得將前次 OK 冒充本次成功；手動與排程重複觸發均於排隊前原子拒絕，失敗不寄信。bridge 最長 120 秒、business 125 秒，BFF 180 秒及前端 200 秒手動 timeout 保留；重啟不得留假 PROCESSING，沿現有 self-heal 和去重條件，不用觸發手動郵件作驗收。
- [x] 661.6 `frontend/nginx-app.conf` 對 exact `/api/bff/today-market-analysis/generate` 增加獨立 location，複用 `/api/` 動態 BFF、proxy headers、20M body 限制並設定 `proxy_read_timeout 200s`，BFF 180 秒先於代理逾時；通用 `/api/` 維持 60 秒；其他既有專屬 location 的 timeout 維持原值，method 與權限仍由原 BFF 管理。驗證 nginx 設定與受控延遲超過 60 秒的 upstream 成功返回、不觸發 504。
- [x] 661.7 新用途輸入與輸出閉合驗證、認證及 model identity、無模型／過期 catalog／bridge 不可用／逾時／忙碌／無費用證據／雲端模型／壞 JSON 均 fail closed；測兩引擎互不 fallback、新聞注入和虛構 ID、結果 mapping、交易日和寄送去重、重啟與並發；回歸既有 Claude、local 與退休情境 bridge，且未授權請求零推論。

- [x] 661.8 主機 bridge installer 修復重複啟動：job 本次透過 bootstrap 載入時不再 kickstart（RunAtLoad 已啟動）；若 plist 相同且 job 已載入，明確 install 仍需 kickstart 取代同路徑更新的舊程序。兩路都以 launchctl 讀回，失敗回既有穩定 code，另附固定 operation 與非零整數 exitCode，不外洩 stdout/stderr、token、registry 或帳號；既有狀態／憑證不變。不得把原先缺失 stderr 的失敗原因當已證實。用 mock launchctl 測新安裝、plist 切換、job 缺失、原地更新及失敗分類；另以隔離 label 實機核對時序，不干擾正式橋接。

## 驗證

```bash
python3 -B -m unittest discover -s scripts/tests -p 'test_srpp_local_ai_bridge.py'
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml test
cd frontend && npm run build
```

依 `/run-stack` rebuild/recreate 受影響容器並重新安裝 host bridge；以不寄信的方式驗證四個引擎選項、持久設定、連線／模型狀態，確保真正推論驗證僅經受控資料與手動流程且如實記錄 Codex 訂閱／Gemma 是否成功；不讓健康檢查冒充推論成功。實際交易日寄送另以自然排程驗證，不為此手動寄信。

## 完成報告

已完成：後端保留既有 local／Claude，新增 Codex 與 Gemma 分流、固定用途主機橋接、新聞 ID 來源驗證及排程互斥；前端選單及 Nginx generate 逾時已更新。安裝器 bootstrap 後不再立即 kickstart，原地更新仍重啟，失敗僅回固定步驟與數值狀態碼。基準測試依既有 API／匯率／股利／交易與雷達契約修正，未變更金融業務程式。

驗證：`mvn -q -f backend/pom.xml clean test` 4,315 項、0 失敗、0 錯誤、10 略過；bridge Python 測試 119 項、installer 測試 6 項通過；前端 build 與 Nginx 隔離 65 秒延遲測試通過。Codex 與 gemma4:31b 已以隔離合成市場資料實際推論並通過結構與新聞 ID 驗證，Codex 模型來源為 REQUESTED_ONLY；Gemma provider 回報 gemma4:31b。規格與實作已完成獨立 Codex 審查。

執行期驗收：feature bridge 載入成功，認證與選用工具能力正常；feature 的 business/frontend 已重建，服務健康，GET settings 與登入頁面均確認四個引擎，保留既有 local 設定。未手動觸發正式分析或寄信；自然交易日排程結果仍待其正常執行後驗證。先前 JOB_RESTART_FAILED 原始診斷已遺失，不能確定成因。
