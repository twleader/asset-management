# [t651] 台股 D-174 觀察封套與 VOO 價基缺口

**對應 Requirements:** Requirement 187（D-201 正式計算包）  
**前置任務:** t649  
**Liquibase changeset:** 無

## 背景

台股正式 D-174 封套定義了 `status` 與 `stateBefore`，但核心計算另外讀取平行 `verified/items`。資料來源不一致時，這些欄位可能使 `UNAVAILABLE` 進入逐檔計算。個股歷史檢查目前亦沒有要求日曆覆蓋既有高水位的基準日。

台股計算包中的 VOO `priceOnlyDaily`、`adjustedDaily` 與匯率判斷共用同一例外區塊。已知美股有現金股利時，adjusted 路徑會拒絕沒有可比價基證據的行情。價格報酬序列和匯率情境的獨立證據因此一併丟失。D-222 仍須取得完成日含息價格區間、原來的雷達和其他所有來源。

## 要做什麼

- [ ] 651.1 `calculateCore` 只接受同一 owner、consumer 及交易日的 `status=VERIFIED` 封套，逐檔資料限於 `stateBefore.items`，排除平行資料和重複代號；空或未知仍維持不可用。仍需精確持股與當輪雷達。正式來源仍由 `SrppReportConsumerStatePort` 負責證明資料，沒有來源時不得自行造帳、匯入或寫入歷史。
- [ ] 651.2 確認當輪 `calendarCoverageEnd` 為前一曆日、可確認區間起日不晚於高水位 `basis_date`、未知日性質一致，且有序交易日曆自區間起至結束均受信任。缺覆蓋時整個該檔擇時不評估，沿用原本價基、回落及執行門檻，歷史回放 fixture 補齊真實語意的日曆欄位。
- [ ] 651.3 VOO 價格報酬、含息價基、匯率情境各自產生證據。沿用既有美股價格報酬驗證，不以價格報酬冒充含息價基，含息失敗留下既有 `UNAVAILABLE` 與固定的缺口主碼。匯率仍走原來的獨立行情、日曆、幣別和費用條件，不放寬 D-222 或任一執行門檻。其他標的行為不變。

## 驗證

```bash
mvn -q -f backend/pom.xml -Dtest=SrppReportExtraCaptureAdapterTest,SrppReportModuleCalculatorTest,SrppRadarPolicyCompatibilityTest,SrppReportMediumDipCalculatorTest test
bash scripts/spec-check.sh
git diff --check
```

包含矛盾與跨 owner/consumer/date 封套、缺失歷史日曆、已驗證來源的既有正常行為，以及 VOO 含息缺口不再清除已驗價基或已存在的匯率查詢。發布時同步公式 manifest 並以精確 hash 讀回 9090；部署驗收和交易日時段的正式採用分別記錄。VOO 含息正典來源及 D-174 觀察帳本的正式移轉需另外驗證後接入。
