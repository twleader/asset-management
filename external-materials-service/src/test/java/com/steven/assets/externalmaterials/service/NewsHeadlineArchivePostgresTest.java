package com.steven.assets.externalmaterials.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 過期新聞封存（Task 714）：以隔離的 PostgreSQL 與正式 changeset 驗證搬移 SQL。 */
class NewsHeadlineArchivePostgresTest {
    private static final Path CHANGES = Path.of("../backend/src/main/resources/db/changelog/changes");
    private static final Instant CUTOFF = Instant.parse("2026-11-27T00:00:00Z");
    private static final Instant EXPIRED = CUTOFF.minusSeconds(1);
    private static final Instant RECENT = CUTOFF.plusSeconds(86_400);
    private static final String COLUMNS =
            "dedupe_key, title, source, url, category, region, summary, published_at, fetched_at";

    private static PostgreSQLContainer<?> pg;
    private static JdbcTemplate jdbc;
    private StockSourceQuery query;

    @BeforeAll
    static void startDatabase() {
        pg = new PostgreSQLContainer<>("postgres:16-alpine");
        pg.start();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()));
    }

    @AfterAll
    static void stopDatabase() {
        if (pg != null) pg.close();
    }

    /** 失敗情境會改動封存表結構，因此每個測試都重新建表。 */
    @BeforeEach
    void createTables() throws Exception {
        jdbc.execute("DROP TABLE IF EXISTS news_headline, news_headline_archive");
        jdbc.execute(Files.readString(CHANGES.resolve("v1.45.0-news-headline.sql")));
        jdbc.execute(Files.readString(CHANGES.resolve("v1.185.0-news-headline-archive.sql")));
        query = new StockSourceQuery(jdbc);
    }

    @Test
    void 只搬移早於cutoff的列且各欄位值相同() {
        upsert("old", "過期", "摘要", EXPIRED);
        query.upsertNews("過期無摘要", "來源", "https://example.com/old-null", "tw-stock", null, null,
                EXPIRED, "old-null");
        upsert("boundary", "剛好等於", "摘要", CUTOFF);
        upsert("recent", "未過期", "摘要", RECENT);
        // 讓 fetched_at 與封存當下不同，才能驗證它是搬移而非重新產生。
        jdbc.update("UPDATE news_headline SET fetched_at = ?", EXPIRED.atOffset(ZoneOffset.UTC));
        List<Map<String, Object>> before = jdbc.queryForList(
                "SELECT " + COLUMNS + " FROM news_headline WHERE dedupe_key IN ('old', 'old-null') ORDER BY dedupe_key");

        assertThat(query.archiveNewsOlderThan(CUTOFF)).isEqualTo(2);

        assertThat(before).hasSize(2);
        assertThat(jdbc.queryForList("SELECT " + COLUMNS + " FROM news_headline_archive ORDER BY dedupe_key"))
                .isEqualTo(before);
        assertThat(keys("news_headline")).containsExactly("boundary", "recent");
        assertThat(jdbc.queryForObject("SELECT count(archived_at) FROM news_headline_archive", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void 同一key再次過期時更新標題但保留舊摘要與首次封存時間() {
        upsert("k", "舊標題", "舊摘要", EXPIRED.minusSeconds(60));
        assertThat(query.archiveNewsOlderThan(CUTOFF)).isEqualTo(1);
        Object firstArchivedAt = archived("k").get("archived_at");

        int round = 0;
        for (String blank : new String[] {null, "", " \n\t"}) {
            String title = "新標題" + round;
            Instant publishedAt = EXPIRED.minusSeconds(30 - round++);
            upsert("k", title, blank, publishedAt);
            Map<String, Object> source = jdbc.queryForMap("SELECT * FROM news_headline WHERE dedupe_key = 'k'");

            assertThat(query.archiveNewsOlderThan(CUTOFF)).isEqualTo(1);

            assertThat(keys("news_headline")).isEmpty();
            assertThat(keys("news_headline_archive")).containsExactly("k");
            assertThat(archived("k"))
                    .containsEntry("title", title)
                    .containsEntry("summary", "舊摘要")
                    .containsEntry("published_at", source.get("published_at"))
                    .containsEntry("fetched_at", source.get("fetched_at"))
                    .containsEntry("archived_at", firstArchivedAt);
        }

        upsert("k", "最終標題", "新摘要", EXPIRED);
        assertThat(query.archiveNewsOlderThan(CUTOFF)).isEqualTo(1);
        assertThat(archived("k"))
                .containsEntry("summary", "新摘要")
                .containsEntry("archived_at", firstArchivedAt);
    }

    @Test
    void 已封存的key重新進入保留期時兩表並存且聯集以原表為準() {
        upsert("k", "舊標題", "舊摘要", EXPIRED);
        query.archiveNewsOlderThan(CUTOFF);
        upsert("k", "新標題", "新摘要", RECENT);

        assertThat(query.archiveNewsOlderThan(CUTOFF)).isZero();

        assertThat(keys("news_headline")).containsExactly("k");
        assertThat(archived("k")).containsEntry("title", "舊標題");
        List<Map<String, Object>> merged = jdbc.queryForList("""
                SELECT DISTINCT ON (dedupe_key) dedupe_key, title, summary
                FROM (
                    SELECT dedupe_key, title, summary, 0 AS priority FROM news_headline
                    UNION ALL
                    SELECT dedupe_key, title, summary, 1 AS priority FROM news_headline_archive
                ) news
                ORDER BY dedupe_key, priority
                """);
        assertThat(merged).containsExactly(Map.of("dedupe_key", "k", "title", "新標題", "summary", "新摘要"));
    }

    @Test
    void 封存表不存在時拋出例外且過期列仍在原表() {
        jdbc.execute("DROP TABLE news_headline_archive");
        assertArchiveFailureKeepsSourceRow();
    }

    /** 封存表不存在會在解析階段就失敗；這裡讓寫入於執行階段失敗，確認刪除會一併還原。 */
    @Test
    void 封存寫入於執行階段失敗時過期列仍在原表() {
        jdbc.execute("ALTER TABLE news_headline_archive ADD CONSTRAINT reject_all CHECK (title IS NULL)");
        assertArchiveFailureKeepsSourceRow();
        assertThat(keys("news_headline_archive")).isEmpty();
    }

    private void assertArchiveFailureKeepsSourceRow() {
        upsert("k", "過期", "摘要", EXPIRED);
        assertThatThrownBy(() -> query.archiveNewsOlderThan(CUTOFF)).isInstanceOf(DataAccessException.class);
        assertThat(keys("news_headline")).containsExactly("k");
    }

    private void upsert(String key, String title, String summary, Instant publishedAt) {
        query.upsertNews(title, "來源", "https://example.com/" + key, "tw-stock", "TW", summary, publishedAt, key);
    }

    private static List<String> keys(String table) {
        return jdbc.queryForList("SELECT dedupe_key FROM " + table + " ORDER BY dedupe_key", String.class);
    }

    private static Map<String, Object> archived(String key) {
        return jdbc.queryForMap("SELECT * FROM news_headline_archive WHERE dedupe_key = ?", key);
    }
}
