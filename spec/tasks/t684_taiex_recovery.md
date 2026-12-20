# [t684] 修復富邦指數推播停滯與加權指數圖表備援

**對應 Requirements:** Requirements 116、43（指數即時）、67（分時日線）、108、66、143（閘道探測與錯誤）
**前置任務:** t381、t372、t421
**Liquibase changeset:** 無

## 背景

2026-12-20 查得最新富邦指數停在 12/14，工作執行緒在 fugle-marketdata 2.5.0rc5 client.py:227 的 connect 等待不退出，網路失敗若未 on_open 不會啟動 SDK 認證計時，SSE 仍開著，重連旗標無人處理。12/19 13:29:15 的 502 則是健康檢查在 BFF 重建時打到大盤。舊分時圖直接取 Yahoo。兩者須分開驗收。

## 要做什麼

- [x] 684.1 只在 fubon-broker-service 保有一個有效 indices 訂閱。沿用啟用旗標、驗證 token、以 TWSE INDEX tickers 查驗設定代號與精確五欄 SSE。每輪取得獨立可退役的 client，不破壞共用帳務、REST 或個股連線。SDK connect/subscribe 各最多 5 秒，cleanup 2 秒，含未 open 失敗的忙等也必須停止，不能只 timeout 後留下空轉 thread。禁止把失敗設成認證成功。晚完成工作計入有界容量並隔離，啟動 single-flight，驗證不阻塞 ASGI。以世代隔離回呼、停機與舊連線。驗 subscribed 對應頻道、代號及非空 id，5 秒缺 ACK、斷線、錯誤或連線失聯要有限退避重新建立與訂閱。記消毒原因和 ACK，禁止輸出憑證、帳戶、SDK 原文或交易操作。
- [x] 684.2 external-materials 既有 SSE consumer 獨立於阻塞讀取監測，以 MarketClock.isTwMarketOpenKnown 明確 true 的連續開盤期間為限，開盤或起動寬限 90 秒，距最近新鮮已提交來源時間超過 90 秒（無值也算），記錄既有 FUBON_TAIEX_INDEX_STREAM 一次並關閉該輪 SSE，重開同一 token GET /internal/market-data/taiex-index/stream 加內部 X-Taiex-Recover: stale，Python 收到後要求換連線重訂。兩端各限每 90 秒最多一次主動要求，不跨休市或停止重用。每輪故障僅首報，新鮮已提交資料才能重置。舊事件、同時間重送、DB 失敗、心跳不能當新點。停用或設定不全不做新工作。沿用同日、正數、微秒與未來容忍 30 秒。兩分鐘 TaiexIndexPoller 僅當日且來源未逾 90 秒才用富邦，否則走現有 Yahoo 五分鐘，日期驗證且嚴格較新才寫，不能覆寫同日已確認收盤，不寫 tick、日內高低或日線。
- [x] 684.3 僅 external-materials 於同日精確設定 TWSE/INDEX 事件 DB APPLIED 後，依台北 09:00 至 13:30 來源時間向下取五分鐘以專用 Redis 日期鍵（TTL 7 天）聚合每格實際接納的開高低收及最後來源微秒，原子拒絕舊或相同時間（四值與 TTL 均不動）。開為第一筆、高低為極值、收為最新點，終端格同理；均須正規正十進位精度最多 20、scale 最多 10，去除 DB 補零，禁止浮點轉換，錯值或高低範圍不合整條備援。僅代表接納樣本，不補造缺漏，不作正式日 K 或策略來源。API 只投影圖表需要的 close，與即時快取分開且失敗互不阻斷。抽出 port 與純判定邏輯。TWSE 分時圖仍回 55 格當地 ISO 時間與 BigDecimal close，未到格為 null。僅已知交易日當天、09:00 起連續無缺、過去格末距最後有效點不逾 90 秒、僅盤中 09:00 至未滿 13:30 檢查目前最新點不逾 90 秒（可跨格等待首點，不能填造）。13:30 起僅要求 54 個完整格加上當日 13:30:00（含）至 13:31:00（不含）的終端收盤格，不等待 13:35，不要求終端格距現在 90 秒內。否則整條回原 Yahoo，含冷啟、休市、故障與非法值，絕不逐格拼接。非 TWSE、證交所完成日線、公開 API 與策略不變。
- [x] 684.4 取代原健康檢查目標，十秒 wget 僅打 Nginx 容器 127.0.0.1:9091/healthz，僅 GET 代理 bff:8080/actuator/health，其餘拒絕，未就緒應失敗，不映射 host；保持 9090 allowlist、Swagger、Tailscale、業務日誌與 tailer，更新契約測試。不得新增交易權限、外部 API 或定時業務排程。

## 驗證

離線重現 SDK 永久等待與失聯、過期重送、停機競態、日曆關閉與未知、備援順位、真 Redis 聚合開高低收與同時間重送及精度邊界、整條圖表來源（含 13:31 與 14:00 完整圖仍選富邦、缺收盤格改 Yahoo）和探測隔離。使用已安裝測試依賴的 Python。先比對 main 環境與掛載，驗收只重建受影響服務。

```bash
(cd fubon-broker-service && PYTHONPATH=src python3 -m pytest -q)
mvn -q -f external-materials-service/pom.xml test
ruby scripts/tests/docker-external-api-openapi-test.rb
docker compose -p asset-management build fubon-broker-service external-materials-service api-gateway
docker compose -p asset-management up -d --no-deps --force-recreate fubon-broker-service external-materials-service api-gateway
docker exec asset-api-gateway wget -qO- http://127.0.0.1:9091/healthz
curl -fsS 'http://127.0.0.1:9090/api/public/market-index?market=TWSE&range=d'
curl -fsS 'http://127.0.0.1:9090/api/public/market-index?market=TWSE&range=1m'
```

檢查真實 ACK、CPU、服務健康、圖表內容、9090 健康路徑拒絕。休市分開列示未驗證的盤中推送，不寫入模擬資料到正式環境。

## 完成報告

2026-12-20（台北時間）已完成開發及合併前部署驗收。

- 舊容器的指數執行緒占滿一個核心，多次取樣都停在 SDK 的 connect。隔離環境重現開通前錯誤未啟動認證計時器、disconnect 後仍等待。新版本用實際 Speed wrapper 依序模擬失敗、無回應與重試，約 6.65 秒後收妥訂閱確認及合約格式的 SSE。再要求換線，第四輪訂閱成功，關閉後沒有殘留工作執行緒。12/14 首次中斷的外部誘因無法從現存紀錄還原。
- 規格與架構審查通過。富邦服務 1,034 項、行情服務 1,039 項、BFF 相關 31 項測試皆通過，涵蓋盤中失聯、重送防護、真實 Redis 五分鐘聚合與整條備援。9090 契約及隔離閘道故障測試通過，BFF 離線時健康檢查失敗且不產生大盤查詢錯誤。
- 僅重建閘道、富邦及行情服務，均 healthy。13:45:01 收到 IX0001 訂閱確認，持續觀察超過 90 秒，未重連。兩個指數執行緒皆為等待狀態。容器內健康檢查回 UP，公開 9090 拒絕健康路徑，報價回傳陣列。12/18 日線收盤 38,437.38，休市備援分時回傳 55 格，末值四捨五入後相符。
- 12/20 休市，富邦最新入庫仍為 12/14。未注入模擬點位，12/21 開盤後才可由真實新點確認持續入庫及富邦分時圖。
