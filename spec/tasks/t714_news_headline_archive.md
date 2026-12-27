# [t714] 過期新聞改為封存

**對應 Requirements:** Requirement 31，Task 714 補充段落（過期新聞移到封存表，不再直接刪除）
**前置任務:** 無
**Liquibase changeset:** v1.185.0-news-headline-archive.sql

## 背景

`NewsPoller` 每輪抓取後呼叫 `StockSourceQuery.deleteNewsOlderThan(cutoff)`，直接刪除 `published_at` 早於保留期（`news-scraper.retention-days`，預設 30 天）的 `news_headline` 列。使用者之後要用歷史新聞標註、訓練與測試本機模型，因此過期的列要保留。

2026-12-27 唯讀實測：`news_headline` 有 7,980 列，含索引 6.8 MB，涵蓋約 30 天。長期保留標題與摘要，一年約增加 82 MB。

採「移動」而非「雙寫」：現有表的大小與查詢不變，也不需為全部新聞存兩份。

`upsertNews` 不查封存表，因此已封存的新聞再次被抓到時會重新進入 `news_headline`，在下次成功封存前兩表並存；若來源把發布時間改到保留期內，則並存到再次過期為止。這是接受的行為，不修改 `upsertNews`。離線合併歷史時取兩表聯集，同一 `dedupe_key` 以 `news_headline` 的列為準。

## 要做什麼

- [x] 714.1 新增 `backend/src/main/resources/db/changelog/changes/v1.185.0-news-headline-archive.sql`，並在 `db.changelog-master.yaml` 末尾 include。以 `CREATE TABLE IF NOT EXISTS news_headline_archive` 建立下列欄位，不建其他索引、不加外鍵，rollback 為 `DROP TABLE IF EXISTS news_headline_archive`：
  - `dedupe_key VARCHAR(64) PRIMARY KEY`
  - `title VARCHAR(500) NOT NULL`、`source VARCHAR(100) NOT NULL`、`url VARCHAR(1024) NOT NULL`、`category VARCHAR(32) NOT NULL`
  - `region VARCHAR(16)`、`summary TEXT`（皆可為 null）
  - `published_at TIMESTAMPTZ NOT NULL`、`fetched_at TIMESTAMPTZ NOT NULL`
  - `archived_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
- [x] 714.2 `external-materials-service` 的 `StockSourceQuery.deleteNewsOlderThan(Instant)` 改為 `archiveNewsOlderThan(Instant)`，回傳搬移筆數。必須是**單一 SQL 陳述式**：`WITH expired AS (DELETE FROM news_headline WHERE published_at < ? RETURNING …) INSERT INTO news_headline_archive (…) SELECT … FROM expired ON CONFLICT (dedupe_key) DO UPDATE`。cutoff 沿用 `atOffset(ZoneOffset.UTC)` 綁定。衝突時更新 `title`、`published_at`、`fetched_at`，`summary` 為新值空白或 null 時保留已封存的值，`archived_at` 維持第一次封存的時間。不得拆成先 INSERT 再 DELETE 兩句。
- [x] 714.3 `NewsPoller.run()` 改呼叫新方法。cutoff 計算、try/catch 降級與執行順序不變；失敗與完成的 log 文字由「清理」改為「封存」。同步更新該檔與 `application.yml` 中描述保留期清理的註解。
- [x] 714.4 既有測試中對 `deleteNewsOlderThan` 的引用改為新方法。在 `external-materials-service` 新增一個 PostgreSQL 整合測試類（Testcontainers `postgres:16-alpine`，直接執行 `v1.45.0-news-headline.sql` 與本 changeset 建表），涵蓋：
  - 過期列移到封存表且各欄位值相同，未過期列與剛好等於 cutoff 的列留在原表，回傳筆數正確。
  - 同一 `dedupe_key` 再次過期時只有一列，標題更新、null 與空白摘要都不覆蓋舊摘要、`archived_at` 不變。
  - 已封存的 key 以 `upsertNews` 重新寫入且發布時間在保留期內時，不被搬移，兩表各有一列；以 `dedupe_key` 去重並優先取 `news_headline` 的聯集查詢只回傳一列，且為新值。
  - 封存寫入失敗（例如封存表不存在）時拋出例外，且過期列仍在 `news_headline`。
- [x] 714.5 部署後重產 `db/schema.sql`，並更新檔頭「產生當下表數」。

不改：保留天數、`news_headline` 的結構與讀取端、去重鍵公式、API、前端、排程、匯出檔。不抓取新聞內文。

## 驗證

```bash
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
$M -o -f pom.xml -pl common,external-materials-service -am test
$M -o -f pom.xml -pl common,backend -am test
bash scripts/spec-check.sh
```

部署時先重建 business-services（由 Liquibase 建表），再重建 external-materials-service，最後重啟 bff。之後確認：

```bash
docker exec asset-postgres psql -U assets -d assets -c "SELECT count(*), min(published_at), max(published_at) FROM news_headline_archive"
docker exec asset-postgres psql -U assets -d assets -c "SELECT count(*) FROM news_headline h JOIN news_headline_archive a USING (dedupe_key)"
bash scripts/tests/schema-sql-drift-test.sh
```

external-materials-service 啟動時的 warmup 會跑一輪抓取與封存。第二個查詢在首次封存後預期為 0；非 0 時逐列確認屬於上述重新抓取的並存情形。

## 完成報告

2026-12-27 完成 714.1–714.5 的程式與測試。

- 完整測試（以 `e8702e9c` 為底）：common 4、backend 4567（略過 10）、external-materials-service 1115，失敗 0。新測試類為 `NewsHeadlineArchivePostgresTest`，共 5 案。
- 規格與架構審查皆由 Codex gpt-6.1-sol／high 執行，第 2 輪通過。
- 偏差一：714.5 改在合併前完成。以一次性 PostgreSQL 16 容器載入現有 `db/schema.sql`、套用本 changeset 後匯出，只套回新表的差異（135 張增為 136 張）。部署後再以防漂移腳本確認。
- 偏差二：封存失敗的測試另加「寫入於執行階段失敗」一案，因為表不存在時 SQL 在解析階段就失敗，驗不到刪除還原。
- 偏差三：`InternalPriceController` 的 Javadoc 一併由「清理」改為「封存」。
