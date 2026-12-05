# [t653] 台股 D-174 正式包唯讀消費經驗證的觀察版本

**對應 Requirements:** Requirement 187（D-201 正式計算包）  
**前置任務:** t489、t651  
**Liquibase changeset:** 無，使用專用唯讀 host 資料掛載

## 背景

目前臺股 `SrppReportConsumerStatePort` 永遠回 `UNAVAILABLE`，而既有 Python 台股觀察 helper 使用每軌獨立帳本作唯一寫入。兩份現有帳本的七筆最新觀察已從原始 quote/radar、歷史 `UPDATED` 收據及五份同 owner、consumer、日期、時段的正式 immutable package 逐檔對上。這批資料是歷史基線，不能在新包當作當日新增觀察。共用 base 可能比現在候選狀態更早，狀態版本選擇必須以實際重用 base 的 capturedAt 為界。沒有 verified state 的風險阻擋維持作用。

## 要做什麼

- [ ] 653.1 以既有 SRPP 台股 Python writer 加入唯讀投影。投影來源須是實際 `screen()` 的 `UPDATED` 和已確認持股，核對原始 quote/radar/body 及穩定 Python 觀察指紋。正式 owner/consumer 由當輪同一份已驗證交易日、時段、政策、直接獨立 L0 與 `FINAL` 包取得，禁止由本機無 owner 帳本推論。輸出版本化、不可變、單一市場、單一軌道、同帳戶、明確收據及逐筆前序雜湊的觀察投影，使用既有檔案鎖及同檔案系統原子寫入。空清單與失敗不冒稱「完整無觀察」。兩軌共用同一 helper 與實際運行規格，從 frozen source 明確傳入正式包和獨立 L0；`CORE_SELL_GUARD` 的缺口不等於包身分不可驗。已驗包不因已有擇時欄位而跳過必要的觀察保存。缺同輪包/L0 時仍可依既有條件產生報告與本機結果，但任何未經 owner 證明的更新不得發布為正式投影，且不能冒稱達成連續性。不新增第二套可寫觀察機制。
- [ ] 653.2 一次性歷史種子僅由完整原始收據、官方 `FINAL` 包的內容／輸入雜湊及持有契合重新比對，按實際日期與 source identity 對每筆立證。只允許目前已查證的七筆，不能回寫正式 `FINAL`。使用維護匯入時保留真實 publication time 與歷史 observation time；遺失後續版本檢測、當輪允許的缺口及策略範圍須單列。禁止回退只適用於相同身分與 scope，且 publication time ≤ 實際 base cutoff 的候選集合。若 V1 於 09:06、V2 於 09:08 發布，重用 09:07 base 時只允許 V1；較晚 base 可選 V2，不能靜默使用較舊版本。
- [ ] 653.3 資產服務讀取在部署配置中明確提供的專用唯讀投影目錄，只接受來自受控 writer 的封閉檔名與無 symlink 路徑的不可變版本。都要驗 schema、市場、依政策解析的 owner、consumer、scope、來源／前序雜湊、資料內容雜湊、bounded 大小及時間。依實際 base `capturedAt` 選擇最晚當時已發布的相符版本。不能把同輪在 base 之後新增的資料當成當時已知。當前帳本未完整同步或該檔比較價基、日曆、持有或同輪雷達缺失，仍具名不可用。新 consumer state 在時間與 scope 證明齊全時可只採用確定逐檔資料，模組其餘維持 PARTIAL。未知或已不持有標的不可加入不存在的 source vector ref 與破壞整份有效封套。舊包和其他市場讀取保持所有既有條件。
- [ ] 653.4 以 committed projection receipt（如同本機正式日報原始證據）記本輪版本被採用、缺當輪覆蓋、補充後備及不採用原因。資產 GET 永遠只讀。若排程未產生可信新狀態，保持舊歷史和 fail-closed，報告仍按既有生命週期製作。

## 歷史匯入範圍

一次性匯入輸入必須由維護環境明確提供凍結允許清單。清單採用私有發布收據 `srpp-tw-sources-20261205/d174-historical-observation-proof.json` 的精確 SHA-256 `12a5789c8db9dfc2c7f440410bbb54e5c817315a4128f9a04179a1665ee1eb54`。以 `observations` 七筆與 `batches` 五筆關聯 scope 完整核對，逐筆匹配消費者、代號、帳戶、觀察時間、state/evidence/receipt 指紋和正式包 ID／內容／輸入雜湊。原始資料位置與同身份可重跑查證方式由清單保存；資產量與私有檔案原文不進 Git。摘要與筆數只供對照，准入以精確 SHA 與原始收據重驗決定。這些資料證明最近一次可驗的更新和前序帳本，未能查證更早首次武裝時刻時只標成已確認的歷史基線。

## 驗證

測錯 owner/市場/時段/軌道、同輪較晚發布、較早 base 重用、未知前序、內容篡改、只部分標的、已賣清且不在 universe、缺確切交易日日曆、同輸入重跑、並發、投影不存在以及歷史新種子不能回填。12/4 歷史只可用 `--read-only` 重播，部署後自然收據才可驗明新來源採用。證明既有指標與交易條件不變，未有逐檔驗證的數量始終不能形成交易建議。發布時遵循兩專案正式結版程序。
