# [t677] 美股個股波段正式來源、ASML 現金與 Nasdaq 補核

**對應 Requirements:** 174、175、199
**前置任務:** t664、t675、t676
**Liquibase changeset:** 無

## 背景

美股正式擷取把目標、費用、部位及金額留空。另在 12/15 完成日發現 ASML 現金事件差異及 AVGO、MRVL 的 Nasdaq 傳輸錯誤。使用者要補齊真正的資料來源，並已確認目前兩檔非核心庫存屬原持股，非波段。個資與帳戶資料只存本機。

## 要做什麼

- [ ] 677.1 於同輪擷取依 D-185 採有效同檔估值或已核對的最近 52 週完成日原始前高，記錄日期、來源、價格與依據，僅作機械目標。限價仍用當輪報價。不得當作 D-206 研究結論。廣泛市場須檢核正確指數及完成日連續性、現值與前期 MA200、回撤和美股風險。個股須用同一標的、當輪價格與已核日線檢查止穩或既有 D-215。最近完成收盤高於前一收盤且當輪維持該收盤以上可提供止穩事證，未證明不憑空建立新否決。依 D-186 已核總資產、單批／公司／全策略上限及已用額算試算本金。保留雷達、基本面、一般／具名限制、15% 淨利門檻及其他交易條件。
- [ ] 677.2 按同持有人資產快照及即時庫存逐筆對帳。只從原策略檔同層固定私有來源讀取本人歸屬與原始憑據，限版本、大小、嚴格 JSON、非連結、來源指紋與時效。持股按代號、券商、幣別、日期、數量、成本逐列唯一核對。策略腿須有交易編號、成交證明及批次，合計未平倉成本並合併 GOOG／GOOGL。異動、重複、缺漏或不明不得默認零。原持股不改標，不影響原退出規則。按當輪有效買賣價算單邊價差；佣金、最低收費、平台、稅、券商匯價與換匯成本、交割日、可用額由適用且有憑據的條款與逐筆交割來源取得。沿用 t675 雙幣計畫及原幣上限，扣已知預留，不將銀行匯率充作券商匯率。缺一項保留其他資料，不推定零。條款綁定適用個股、通路、期限與券商，原件須在同目錄以指紋定位並重算，不以指紋格式代替內容查核。新來源的實際股數試算另以賣出金額乘已核賣出交易徵費百分比，無條件進位至美元分，由賣出所得扣一次再計獲利稅與 15% 門檻。缺收費證據不可取得完整資格。原版契約不變。
- [ ] 677.3 計畫來源核對個股、有效期、論點、失效條件、批次及覆核期限。比價來源核對當輪獨立行情、時間、價格及量能證明。申報資料不能只憑旗標通關。保留靜態資料原有效期間，動態交割、比價與來源收據須為本輪取得、非未來、最多 300 秒，雙行情同盤相隔最多 120 秒。既有七種正式來源分別核驗，封印 body、來源與 SHA-256，D-239 未成交委託僅政策檢核。缺少資料與已驗阻擋分列，未通過不得產生執行數量。SRPP 提供本機歸屬與證據匯入及可驗證摘要，驗證 D186_MECHANICAL 引用之資產、行情、候選一致性，不能用其他來源替代。Codex、Claude 共用，歷史包不重寫。
- [ ] 677.4 僅 ASML 美股 NASDAQ.stocks 正典與 Yahoo chart，同日金額正典／圖表美元逐對精確核對 2025-07-29 1.856／1.847、2026-02-10 1.9064／1.883、2026-04-27 3.16845／3.177、2026-07-28 2.15072／2.138。核對 ASML 發行人紐約股票股利轉換說明及 Twelve Data 美元除息資料。當 t664 一般比對未過，只准上述組合附加圖表金額來源證據，逐日重驗原調整比率容差 0.000001，business 端驗同次原文與正典。正式計算仍用正典全精度。其他日期、代號、來源、金額或收據不符均不可套用。Nasdaq 同次同 URL 傳輸失敗最多額外一次，留逐次收據。不得對 HTTP、內容衝突或中斷重試，三方收盤及歷史完整性照舊。
- [ ] 677.5 以實際封存檔離線重播與正反測試驗證。無資料不得聲稱已恢復。兩案同步原工具 authority、公式 v3、BFF、golden 及 SQL。獨立審查、建置通過，兩案提交、no-ff 合併、推送及核對後才正式登錄，立即以精確 hash 查 9090 美股業務 API。由乾淨主線重建並重新建立三服務，驗證部署 JAR、健康、連線與同版讀回。無合法窗口只記診斷，等自然採用。不改模型與門檻，不刷新、下單、寄信或補跑日報。

## 驗證

驗證部位缺列、多列、錯 owner、股數或成本異動、成交重複、原持股、費率逾期、雙幣預留、未核金額、報價過期、憑據篡改、策略計畫與上限。驗證四筆股利與金額異動、同次成功補試、補試窮盡、HTTP 與異常不能混用。僅在正式落地及登錄後執行部署命令。

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/tactical-us-1217/SRPP --check
python3 scripts/tests/srpp-formula-v3-test.py
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*UsTactical*Test,*UsReport*Test,*UsCompletedPriceBasis*Test' test
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f external-materials-service/pom.xml -Dtest='*UsPriceBasis*Test' test
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build external-materials-service business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service business-services bff
```

## 完成報告

SRPP reports/tactical-us-20261217/summary.md 記錄各來源的實際覆蓋、缺口、發布及驗收。
