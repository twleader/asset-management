package com.steven.assets.repository;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Task 693：以合成資料驗證 v1.175 舊表升級為券商主鍵與待扣股數。 */
@Testcontainers
class FubonLentHoldingBrokerMigrationPostgresTest {
    private static final String CHANGES = "db/changelog/changes/";
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaction;

    @BeforeAll static void connect() {
        var datasource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(datasource));
    }

    @BeforeEach void legacySchema() {
        jdbc.execute("DROP TABLE IF EXISTS fubon_lent_holding, broker, asset_snapshot");
        jdbc.execute("CREATE TABLE asset_snapshot (id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE broker (id BIGINT PRIMARY KEY, code VARCHAR(50) NOT NULL UNIQUE)");
        jdbc.execute("INSERT INTO asset_snapshot VALUES (1), (2)");
        jdbc.execute("INSERT INTO broker VALUES (31, 'alpha'), (47, 'fubon')");
        apply("v1.175.0-fubon-lent-holdings.sql");
    }

    @Test void upgradesAndBackfillsLegacyRowsWithoutChangingTheirContentAndCanRunAgain() {
        jdbc.execute("""
                INSERT INTO fubon_lent_holding (snapshot_id, stock_code, lent_shares, reference_cash_shares,
                    confirmed_at, revision, requires_reconfirmation) VALUES
                    (1, 'TST1', 300, 200, '2026-02-09T10:00:00Z', 4, false),
                    (2, 'TST1', 90, 0, '2026-02-10T10:00:00Z', 2, true)""");
        String original = """
                SELECT snapshot_id, stock_code, lent_shares, reference_cash_shares, confirmed_at, revision,
                    requires_reconfirmation FROM fubon_lent_holding ORDER BY snapshot_id""";
        List<Map<String, Object>> before = jdbc.queryForList(original);

        upgrade();
        assertThat(jdbc.queryForList(original)).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT DISTINCT broker_id, undeducted_shares FROM fubon_lent_holding"))
                .containsExactly(Map.of("broker_id", 47L, "undeducted_shares", 0L));

        insert(1, 31, 300, 200, 200);
        var constraints = constraints();
        upgrade();
        assertThat(constraints()).isEqualTo(constraints);
        assertThat(jdbc.queryForObject("""
                SELECT undeducted_shares FROM fubon_lent_holding WHERE broker_id = 31""", Long.class)).isEqualTo(200);
        assertThat(constraints).anySatisfy(definition ->
                assertThat(definition).isEqualTo("PRIMARY KEY (snapshot_id, broker_id, stock_code)"));
    }

    @Test void enforcesBrokerIdentityAndUndeductedRange() {
        upgrade();
        insert(1, 47, 300, 200, 0);
        insert(1, 31, 300, 200, 200);
        assertThatThrownBy(() -> insert(1, 47, 10, 10, 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert(2, 99, 10, 10, 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert(2, null, 10, 10, 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert(2, 47, 10, 10, -1)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert(2, 47, 10, 20, 11)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert(2, 47, 20, 10, 11)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM broker WHERE id = 31"))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("DELETE FROM asset_snapshot WHERE id = 1");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fubon_lent_holding", Long.class)).isZero();
    }

    @Test void existingRowsWithoutFubonFailAndRollBackWhileAnEmptyTableUpgrades() {
        jdbc.execute("DELETE FROM broker WHERE code = 'fubon'");
        upgrade();
        assertThat(constraints()).anySatisfy(definition -> assertThat(definition).contains("broker_id, stock_code"));

        legacySchema();
        jdbc.execute("DELETE FROM broker WHERE code = 'fubon'");
        jdbc.execute("""
                INSERT INTO fubon_lent_holding (snapshot_id, stock_code, lent_shares, reference_cash_shares,
                    confirmed_at, revision) VALUES (1, 'TST1', 300, 200, now(), 1)""");
        assertThatThrownBy(FubonLentHoldingBrokerMigrationPostgresTest::upgrade)
                .isInstanceOf(DataAccessException.class).hasMessageContaining("broker code fubon does not exist");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                 WHERE table_name = 'fubon_lent_holding' AND column_name IN ('broker_id', 'undeducted_shares')""",
                Long.class)).isZero();
    }

    private static void upgrade() {
        transaction.executeWithoutResult(ignored -> apply("v1.180.0-lent-holding-broker.sql"));
    }

    private static void apply(String file) {
        try {
            jdbc.execute(new ClassPathResource(CHANGES + file).getContentAsString(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void insert(long snapshotId, Integer brokerId, long lent, long cash, long undeducted) {
        jdbc.update("""
                INSERT INTO fubon_lent_holding (snapshot_id, broker_id, stock_code, lent_shares, reference_cash_shares,
                    undeducted_shares, confirmed_at, revision) VALUES (?, ?, 'TST1', ?, ?, ?, now(), 1)""",
                snapshotId, brokerId, lent, cash, undeducted);
    }

    private static List<String> constraints() {
        return jdbc.queryForList("""
                SELECT pg_get_constraintdef(oid) FROM pg_constraint
                 WHERE conrelid = 'fubon_lent_holding'::regclass ORDER BY conname""", String.class);
    }
}
