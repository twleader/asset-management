package com.steven.assets.config;

import com.steven.assets.model.StockAlertTrigger;
import com.steven.assets.repository.JdbcBackupFormatCutover;
import liquibase.integration.spring.SpringLiquibase;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** v1.182.0 在舊結構資料上的實際轉換結果。 */
@Testcontainers
class TimestampWithTimeZoneMigrationPostgresTest {
    private static final String CHANGESET = "db/changelog/changes/v1.182.0-timestamps-with-time-zone.sql";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    DriverManagerDataSource datasource;
    JdbcTemplate jdbc;

    @BeforeEach
    void legacySchema() {
        datasource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
        jdbc.execute("""
                CREATE TABLE export_schedule_setting(id bigint PRIMARY KEY, last_run_at timestamp,
                  updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, gdrive_last_run_at timestamptz);
                CREATE TABLE fund_nav(id bigint PRIMARY KEY, fetched_at timestamp NOT NULL);
                CREATE TABLE stock_alert_trigger(id bigserial PRIMARY KEY, alert_id bigint, group_id bigint,
                  stock_code varchar(20) NOT NULL, market varchar(20) NOT NULL,
                  purpose varchar(16) NOT NULL DEFAULT 'UNSPECIFIED', triggered_at timestamp NOT NULL,
                  price numeric(10,4), monthly_ma numeric(10,4), quarterly_ma numeric(10,4), annual_ma numeric(10,4),
                  k_value numeric(10,4), d_value numeric(10,4), created_at timestamp NOT NULL DEFAULT now());
                CREATE TABLE stock_alert(id bigint PRIMARY KEY, market varchar(20) NOT NULL, last_triggered_at timestamp);
                INSERT INTO export_schedule_setting VALUES
                  (1,'2026-07-15 08:00:01.123456','2026-07-15 08:00:01.123456','2026-07-15 08:00:00+08'),
                  (2,NULL,'2026-01-15 00:30:00',NULL);
                INSERT INTO fund_nav VALUES (1,'2026-07-15 08:00:00');
                INSERT INTO stock_alert_trigger(stock_code,market,alert_id,triggered_at,created_at) VALUES
                  ('VOO','美股',1,'2026-07-15 09:35:00','2026-07-15 21:35:00'),
                  ('VOO','美股',1,'2026-01-15 09:35:00','2026-01-15 22:35:00'),
                  ('VOD','英股',1,'2026-07-15 08:00:00','2026-07-15 15:00:00'),
                  ('2330','台股',1,'2026-07-15 09:00:00','2026-07-15 09:00:00');
                INSERT INTO stock_alert VALUES (1,'美股',NULL),(2,'美股','2026-01-15 16:00:00');
                """);
    }

    @Test
    void convertsEveryClockAndKeepsNullabilityAndDefaults() {
        migrate();

        assertThat(instants("SELECT last_run_at FROM export_schedule_setting ORDER BY id"))
                .containsExactly(Instant.parse("2026-07-15T00:00:01.123456Z"), null);
        assertThat(instants("SELECT updated_at FROM export_schedule_setting ORDER BY id"))
                .containsExactly(Instant.parse("2026-07-15T00:00:01.123456Z"), Instant.parse("2026-01-14T16:30:00Z"));
        assertThat(instants("SELECT gdrive_last_run_at FROM export_schedule_setting ORDER BY id"))
                .as("原本就含時區的欄位不動").containsExactly(Instant.parse("2026-07-15T00:00:00Z"), null);
        assertThat(instants("SELECT fetched_at FROM fund_nav")).containsExactly(Instant.parse("2026-07-15T08:00:00Z"));
        assertThat(instants("SELECT triggered_at FROM stock_alert_trigger ORDER BY id")).containsExactly(
                Instant.parse("2026-07-15T13:35:00Z"), Instant.parse("2026-01-15T14:35:00Z"),
                Instant.parse("2026-07-15T07:00:00Z"), Instant.parse("2026-07-15T01:00:00Z"));
        assertThat(instants("SELECT created_at FROM stock_alert_trigger ORDER BY id")).containsExactly(
                Instant.parse("2026-07-15T13:35:00Z"), Instant.parse("2026-01-15T14:35:00Z"),
                Instant.parse("2026-07-15T07:00:00Z"), Instant.parse("2026-07-15T01:00:00Z"));
        assertThat(instants("SELECT last_triggered_at FROM stock_alert ORDER BY id"))
                .containsExactly(null, Instant.parse("2026-01-15T21:00:00Z"));

        assertThat(columns()).containsExactly(
                "export_schedule_setting.gdrive_last_run_at timestamp with time zone YES null",
                "export_schedule_setting.last_run_at timestamp with time zone YES null",
                "export_schedule_setting.updated_at timestamp with time zone NO CURRENT_TIMESTAMP",
                "fund_nav.fetched_at timestamp with time zone NO null",
                "stock_alert.last_triggered_at timestamp with time zone YES null",
                "stock_alert_trigger.created_at timestamp with time zone NO now()",
                "stock_alert_trigger.triggered_at timestamp with time zone NO null");
    }

    @Test
    void rerunChangesNothing() {
        migrate();
        var rows = jdbc.queryForList("SELECT * FROM stock_alert_trigger ORDER BY id");
        var columns = columns();
        jdbc.update("DELETE FROM databasechangelog");

        migrate();

        assertThat(jdbc.queryForList("SELECT * FROM stock_alert_trigger ORDER BY id")).isEqualTo(rows);
        assertThat(columns()).isEqualTo(columns);
    }

    @Test
    void newWriterStoresTheSameInstantAfterLegacyRowsAreConverted() {
        migrate();
        Instant triggered = Instant.parse("2026-07-16T13:35:00.123456Z");
        try (var factory = new Configuration().addAnnotatedClass(StockAlertTrigger.class)
                .setProperty("hibernate.connection.url", POSTGRES.getJdbcUrl())
                .setProperty("hibernate.connection.username", POSTGRES.getUsername())
                .setProperty("hibernate.connection.password", POSTGRES.getPassword())
                .buildSessionFactory(); var session = factory.openSession()) {
            var transaction = session.beginTransaction();
            session.persist(StockAlertTrigger.builder().alertId(1L).stockCode("VOO").market("美股")
                    .triggeredAt(triggered).createdAt(triggered).build());
            transaction.commit();
            session.clear();
            assertThat(session.createQuery("FROM StockAlertTrigger t WHERE t.market='美股' ORDER BY t.triggeredAt",
                    StockAlertTrigger.class).list()).extracting(StockAlertTrigger::getTriggeredAt).containsExactly(
                    Instant.parse("2026-01-15T14:35:00Z"), Instant.parse("2026-07-15T13:35:00Z"), triggered);
        }
        assertThat(jdbc.queryForObject("SELECT extract(epoch FROM created_at)::text FROM stock_alert_trigger "
                + "ORDER BY id DESC LIMIT 1", String.class)).isEqualTo("1784208900.123456");
    }

    @Test
    void cutoverReadsTheActualExecutionMoment() {
        var cutover = new JdbcBackupFormatCutover(jdbc);
        Instant before = Instant.now();
        migrate();

        assertThat(cutover.timestampsConvertedAt()).hasValueSatisfying(at ->
                assertThat(Duration.between(before, at).abs()).isLessThan(Duration.ofMinutes(5)));
        jdbc.update("DELETE FROM databasechangelog");
        assertThat(cutover.timestampsConvertedAt()).isEmpty();
    }

    @Test
    void changesetListsEachOfThe62ColumnsOnce() throws Exception {
        String sql = new ClassPathResource(CHANGESET).getContentAsString(StandardCharsets.UTF_8);
        List<String> columns = Pattern.compile("\\('(\\w+)','(\\w+)','(?:TAIPEI|UTC|MARKET)'\\)").matcher(sql)
                .results().map(match -> match.group(1) + "." + match.group(2)).toList();
        assertThat(columns).hasSize(62);
        assertThat(new HashSet<>(columns)).hasSize(62);
    }

    private void migrate() {
        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(datasource);
        liquibase.setChangeLog("classpath:" + CHANGESET);
        liquibase.setResourceLoader(new DefaultResourceLoader());
        try {
            liquibase.afterPropertiesSet();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private List<Instant> instants(String sql) {
        return jdbc.query(sql, (rs, row) -> {
            OffsetDateTime at = rs.getObject(1, OffsetDateTime.class);
            return at == null ? null : at.toInstant();
        });
    }

    private List<String> columns() {
        return jdbc.queryForList("""
                SELECT table_name||'.'||column_name||' '||data_type||' '||is_nullable||' '||coalesce(column_default,'null')
                FROM information_schema.columns WHERE table_schema='public' AND data_type LIKE 'timestamp%'
                  AND table_name NOT LIKE 'databasechange%' ORDER BY table_name,column_name
                """, String.class);
    }
}
