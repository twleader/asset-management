# [t721] 公開資訊排程避開整分邊界，維護部署可略過當日啟動抓取

**對應 Requirements:** Requirement 36、38（公開資訊動態排程）
**前置任務:** t192、t713
**Liquibase changeset:** 無

## 背景

12 月 30 日 news-poller 已啟用 11:45，資料庫與原件只見早上那一輪。同服務的整分回呼曾落在 11:44:59.999。舊 NewsPoller 在整分以當下時分比對 DB，若發生上述抖動就漏掉該分鐘。缺少該次 ticker 的紀錄，不能認定為唯一根因。既有日報和快照保留原樣。

## 要做什麼

- [ ] 721.1 在 external-materials-service 的 NewsPoller.tick 為每分鐘第 2 秒一次（2 * * * * *，Asia/Taipei），用台北當下 HH:mm 比對 crawler_schedule 的 news-poller 已啟用時間。命中時於排程執行緒啟動前記錄實際含秒時刻，不記新聞內容或憑證。保留 running 互斥與獨立執行緒。停用不查、空清單不跑、讀 DB 出錯才回用 08:20、11:30、18:00。不變更設定時分、其他排程、API、資料表、去重、保留、快照或 Drive 行為，不補抓、不回填。
- [ ] 721.2 Compose 的 external-materials-service 傳入 NEWS_SKIP_WARMUP_DATE，預設空字串。NewsPoller 啟用時，只有該字串完全等於啟動時的台北 ISO 日期，才記錄並略過新聞 warmup。預設、錯誤或過期日期沿用原邏輯，停用仍不跑。此參數不改正常 tick 或人工操作。本次維護重建明確傳入當日，禁止手動觸發爬蟲。
- [ ] 721.3 新增離線 NewsPoller 排程測試。直接讀正式註解解析 cron，驗證提前 1 毫秒仍為目標分鐘、相鄰分鐘與跨日、時區、對照舊整分。以可控制時刻驗證 DB 設定命中及未命中、空清單、停用、例外預設與日期開關。禁止真實抓取或發送，無需啟動 Spring 或連線 DB。重建後以容器健康、版本、跳過啟動抓取的日誌驗收，實際匯出留待自然排程。

- [ ] 721.4 同步 SchedulePublicBffController.JOBS 中「財經新聞抓取」的說明，載明每分鐘第 2 秒檢查及可於維護日略過開機抓取。動態（crawler_schedule）、可設定時分及清單結構不變。離線測試核對描述與動態時分，重建 bff 並核對健康與新版說明。

## 驗證

```sh
bash scripts/spec-check.sh
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl external-materials-service,bff -am test
export NEWS_SKIP_WARMUP_DATE="$(TZ=Asia/Taipei date +%F)"
docker compose -p asset-management build external-materials-service bff
docker compose -p asset-management up -d --no-deps --force-recreate external-materials-service bff
docker inspect asset-external-materials-service asset-bff --format '{{.State.Health.Status}}'
docker logs --since 5m asset-external-materials-service 2>&1 | grep NewsPoller
```

## 完成報告

待實作驗收。
