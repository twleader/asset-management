# [t654] 國泰美股複委託依兩幣別規劃資金

**對應 Requirements:** Requirement 187（D-201 正式計算包）
**前置任務:** t489、t645、t653
**Liquibase changeset:** 無

## 背景

資產與匯率已存在唯讀擷取，但美股正式包無專屬規劃資金來源。已交割的台幣與美元可供國泰美股複委託評估，實際一筆交易仍選原券商契約的單一交割幣別。國泰委託、全策略預留及實際交割容量目前尚無完整同輪來源。台股仍使用新台幣。

## 要做什麼

- [ ] 654.1 `execution_policy.cathay_us_funding_planning.enabled=true` 時，只在美股 producer 以同 owner 同輪 frozen assets 建立 `cathay-funding-planning` 與 sourceVector 同名收據。從已交割原幣台幣 `amount`、美元 `originalAmount` 取得餘額，已知 `TRANSIT_*` 負數另列為已知待付，未交割收款不納入。沿用既有 D-152 與 D-238 每日通膨指數化台幣定存／總存款底線，計各幣別非負上限。定存未達底線時台幣上限為零。若同輪已驗資產不存在，各金額與合計均未知。
- [ ] 654.2 只讀既有銀行快取。台北截止日前同日、`LIVE`、`ACTIVE`、銀行來源、正買賣價和時效證明齊全才使用。合計上限以台幣上限加美元上限乘銀行美元買入價，按原有 canonical decimal 精度呈現。缺合格匯率時兩幣別上限仍各自呈現、合計與 FX 為 null，不以歷史或估算換匯。任一幣別已交割餘額不足支付該幣別已知待付時，保留分幣別規劃值，合計上限為 null 並明列未覆蓋原因。底線／費用／掛單應據正式交易依據一筆一幣別再檢查。
- [ ] 654.3 欄位閉合，凍結 `ownerUserId`、`sessionDate`、`broker=CATHAY_SECURITIES`、`scope=US_SUB_BROKERAGE_PLANNING`、兩幣別已交割與 signed 待付、台幣定存／底線、兩幣別與合計上限、最小可驗證雙向 `bankFx`、`pendingAndReservationsVerified=false`、`executableBuyCapacity=null`、`tradeAuthorization=false`、原因碼。planning 源覆蓋由同輪資產與匯率決定，已確認規劃餘額不表示全策略的承諾完整。正式 owner、NY session、Taipei quote date、as-of、source JCS 與 policy/hash 欄位均依現有來源鏈約束。
- [ ] 654.4 舊政策歷史來源集合及正式 immutable bytes 保持可讀。新政策啟用時 backend/BFF 應驗證正確來源身分及防止輸出可執行額，發布契約允許具型別的選用來源。台股報告、現有 US 戰術與其他策略的下單前條件維持，既有 POST／交易功能不擴張，GET 不呼叫 producer 或外部 vendor。

## 驗證

覆蓋同 owner、跨台北午夜與 NY session、USD 原幣／台幣帳面值區分、正負未交割、定存／總量底線、銀行買賣價方向、合格與不合格時效、資產缺失、無匯率時幣別上限與 null 合計、未完整承諾阻止執行、歷史包兼容、新政策來源及收據拒絕錯值。測試只用隔離 fixture 與快取替身。
