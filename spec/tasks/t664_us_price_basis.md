# [t664] 美股完成日現金除息價基核實

**對應 Requirements:** 174、175、199
**前置任務:** t472、t473、t542、t552、t598、t652、t663
**Liquibase changeset:** v1.177.0-srpp-us-price-basis.sql

## 背景

12/14 美股原始批次 3 完整、1 部分、11 因正現金事件缺乏價格基準證據。正式庫至 12/11 的兩年內上述 11 檔都有 RESOLVED 現金事件。12/11 皆為 NASDAQ_REDIS_CLOSE，AVGO 為 351.8342，同輪研究日線為 350.80。研究用 Yahoo 最近 499 個完成日對照正典，10 檔事件日及三位精度相符，ASML 有 4 筆金額衝突。研究樣本無兩份獨立收盤，不能轉正式證據。整合先前未發布的價基草稿並以本版規格、現行主線為準。

## 要做什麼

- [ ] 664.1 external-materials 只在既有美股 18:00 ET 校正、啟動補缺與既有美股排程補缺點非同步執行。紐約當天 18:00 前用前一交易日，之後可用當天，休市倒推，日曆不可確認即失敗。持股及 stock_alert 聯集，每輪至多 32 個未完成代號，單一在途、有限逾時、逐檔隔離，既有成功不重抓，失敗待下次自然機會。無手動刷新、GET 外呼、新排程或更改 legacy 寫入。保留 t652。
- [ ] 664.2 以 D 為確切完成日。FinMind USStockPrice、Nasdaq historical 獨立收盤逐一核代號、日期且 D 唯一，Nasdaq 支援 stocks、etf，無資料或非適用類型可查另一類，矛盾不得重選。原始十進位 HALF_UP 到美元 0.01，兩者及下述 D 收盤三方相等。缺漏、quota 或矛盾保留具名診斷，不用 Redis 頂替。
- [ ] 664.3 單份 Yahoo chart USD、正確代號、紐約日頻、含 dividend 和 split 查詢，D 往前兩年同曆日到 D 閉區間與可信美股交易日逐日精確相符。拒絕重複、缺日、休市、非正或不合理 OHLC、缺量或負量、split、非現金事件及資料歧義。使用未含息 OHLC 美分 HALF_UP、原量。首列日之後至 D 的現金以有效已解決、快照身分可核實的正典同日加總，拒絕快照衝突、缺漏、配股或不明來源。Yahoo 日期集合相同且金額精確等於正典 HALF_UP 三位小數，若來源保留更多位則精確比原值。三位只是來源佐證，不覆寫正式金額。用 Yahoo 未取整數字驗相鄰日 (adjP/closeP)/(adjE/closeE) 與 1−YahooCashE/closeP 絕對差 ≤0.000001，無事件驗 1，BigDecimal DECIMAL128。正式事件一律正典全精度。無法確認的 ASML 等來源差異保持拒絕。
- [ ] 664.4 原始收據 srpp_us_price_basis_receipt 保留代號、D、provider、capture 時刻、去密 URL/區間、原始 body 與 SHA、解析或失敗原因。每次逐檔嘗試以隨機 UUID attemptId 關聯全部來源收據及一筆結果。srpp_us_price_basis_evidence 每次不論成功、失敗均保存一筆終態，含 attemptId、DB 自增 sequence_id、captured_at、status。UNAVAILABLE 保存具名原因，不可包含可用序列。VERIFIED 綁同次三份成功收據 SHA、代號、市場、D、時刻、官方收盤、現金事件與來源、最大偏差、有序日線。標準十進位字串、JCS SHA256、僅追加、同內容冪等、DB 拒絕 UPDATE/DELETE。正式庫只由部署 migration 建表，不搬移或修寫歷史。先用隔離 PostgreSQL projection 更新 db/schema.sql，上線再逐位元核對。
- [ ] 664.5 business 新增窄 read port，先按精確 symbol、D、captured_at 不晚於 cutoff 選取最新終態（captured_at 降冪，同時刻 sequence_id 降冪），不得先篩選成功。新失敗、來源衝突或損壞必須阻擋，禁止搜尋同日舊成功。只有最新終態 VERIFIED 且所有來源 attemptId 相同才驗 JCS、三份來源身分、原文雜湊、尾列、事件與現行正典一致性，拒絕損壞與截止後資料，禁止回退舊日期。只有通過的 typed snapshot 可沿用 DistributionAdjustedPriceService 正式因子，除息日前價格乘 E 當日 raw close/(raw close + 正典 cash)，量不變，不以 adjclose 當正式輸入。保留通用 guard。美股完成日摘要及逐日序列以同一流程讀取，sourceSha256 納入證據 SHA，closeSource 標 US_PRICE_BASIS_EVIDENCE:加該 SHA。缺證時原有正現金拒絕回應、無事件及短歷史原路徑不變，不讓單檔錯誤使整批失敗。
- [ ] 664.6 美股正式包依當輪交易日曆取得前一交易日 D，單檔釘選同一合格快照。priceHistory 保留原始日期與 OHLC，與 chart 逐列相等，成交量只在 chart 的 volumes 保留原值，計算 K/D 等指標及指定雷達才使用還原日線。D-174 照舊在 raw 高點上扣息一次，D 後至當日現金須另核當日正典覆蓋，缺證明列缺口，當日除息或未知不把即時價與前一日基準混用於指定雷達。D-236 維持原條件，無事件不可硬設 distributionAdjusted，無證仍阻擋。這條來源例外限此三處，收盤以外行情、現有 VOO 台股路徑、交易權限與歷史包不變。
- [ ] 664.7 同步 CLAUDE.md 具名來源範圍、既有 formula v3 來源清單、fixture 及兩端嵌入資源、SRPP 使用規範與驗證、authority、golden、登錄 SQL。公開 API shape 與 Swagger 不變。依 srpp-policy-release 完成兩邊提交、合併、推送、登錄與立即用精確雜湊查 9090 美股計算包，該次僅為部署前診斷。正式 main 重建部署必要服務後，從 SRPP 實際主機以同組 owner、Codex、新規則包與 Swagger 雜湊、當前 NY sessionDate、market=US、US_OPEN_0945 再查 9090 us-report-calculations，兩次保存原始回應。具名失敗記為未驗收，窗外限診斷，正式採用等合法自然排程。

## 驗證

用 scripts/spec-check.sh、兩輪 migration 冪等性及 schema 比對、Maven 受影響服務測試與 SRPP Python 驗證。測正反例包含 1.8226 對 1.823、0.4084 對 0.408、金額真衝突、缺日、休市、拆股、錯代號日期、收盤矛盾、原文損壞、時間越界、同日成功後追加衝突即擋、同時刻以序號決勝、截止後的失敗不影響截止前、跨次收據拒絕、無息短歷史不退化、原始高點 101 扣 1 只得 100、無其他必要證據不得產生交易腿。比對 12/14 已存研究資料與正典只算離線交叉核對。部署後重驗 664.7 精確雜湊的美股計算包並核對健康、映像、JAR、schema、既有背景工作實際收據、15 檔兩個技術 API 的事件、指紋及覆蓋，逐檔列缺口。無合法時窗不補跑日報。
