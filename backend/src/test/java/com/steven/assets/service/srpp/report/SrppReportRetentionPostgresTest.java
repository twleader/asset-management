package com.steven.assets.service.srpp.report;

import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.repository.SrppReportRepository.ReservationRef;
import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.SourceIdentity;
import com.steven.assets.repository.SrppReportRetentionRepository;
import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.StoredProjection;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.Candidate;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.Cursor;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.LockUnavailable;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore.Summary;
import com.steven.assets.srpp.SrppJcs;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** 以真 PostgreSQL 驗證刪除範圍、資料庫防線與並行讀取，不連正式資料庫。 */
@Testcontainers
class SrppReportRetentionPostgresTest {
    private static final String CHANGESET = "db/changelog/changes/v1.184.0-srpp-report-retention.sql";
    private static final String EMPTY = "{\"bondCandidates\":[],\"reportRows\":[]}";
    private static final String RESERVED = "{\"bondCandidates\":[],\"reportRows\":[{\"symbol\":\"0050\"}]}";
    private static final String H = "a".repeat(64);
    /** 最近的資料也早於 trigger 的 10 天界線，確保刪或不刪由清理條件決定。 */
    private static final LocalDate NEWEST = LocalDate.now(ZoneId.of("Asia/Taipei")).minusDays(20);
    private static final LocalDate EXPIRED = NEWEST.minusDays(30);

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("retention_test").withUsername("assets").withPassword("test-only");

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager manager;
    private SrppReportRetentionRepository store;
    private LocalDate firstBaseDate = LocalDate.of(2000, 1, 1);
    private LocalDate openingDate = LocalDate.of(2000, 1, 2);
    private Set<UUID> referenced = Set.of();
    private Runnable lockWait = () -> {
        throw new AssertionError("unexpected lock wait");
    };

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        store = new SrppReportRetentionRepository(jdbc);
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;"
                + " CREATE TABLE api_error_log_operation(source varchar(16),operation_key varchar(96),"
                + "operation_label varchar(96),display_order int,PRIMARY KEY(source,operation_key));"
                + " CREATE TABLE app_user(id bigint PRIMARY KEY); INSERT INTO app_user VALUES(7),(8);"
                + " CREATE TABLE srpp_policy_registry(policy_bundle_sha256 char(64) PRIMARY KEY);"
                + " INSERT INTO srpp_policy_registry VALUES(repeat('a',64));"
                + " CREATE FUNCTION reject_srpp_immutable_update() RETURNS trigger LANGUAGE plpgsql AS $$"
                + " BEGIN RAISE EXCEPTION '% is immutable; UPDATE is not allowed', TG_TABLE_NAME; END $$;");
        for (String changeset : List.of("v1.150.0-srpp-report-calculations", "v1.160.0-srpp-us-report-calculations",
                "v1.172.0-srpp-report-reservation-projection")) {
            jdbc.execute(new ClassPathResource("db/changelog/changes/" + changeset + ".sql")
                    .getContentAsString(StandardCharsets.UTF_8));
        }
        try (var connection = dataSource.getConnection()) {
            liquibase(connection).update(new Contexts(), new LabelExpression());
        }
    }

    // ---- 保留範圍 ----

    @Test
    void keepsExactlyTheNewestTenDatesOfEachMarketAndRemovesPackagesAndSummariesTogether() {
        List<UUID> kept = new ArrayList<>();
        List<UUID> keptUs = new ArrayList<>();
        for (int day = 0; day < 12; day++) {
            UUID base = base(7, NEWEST.minusDays(day), "09:05", 0);
            summarize(base, EMPTY);
            UUID us = usPackage(NEWEST.minusDays(day));
            if (day < 10) {
                kept.add(base);
                keptUs.add(us);
            }
        }
        // 同一日期有多筆時仍只算一個交易日。
        kept.add(base(7, NEWEST, "12:00", 0));
        keptUs.add(usPackage(NEWEST));

        purge();

        assertThat(bases()).containsExactlyInAnyOrderElementsOf(kept);
        assertThat(ids("srpp_us_report_package")).containsExactlyInAnyOrderElementsOf(keptUs);
        assertThat(count("srpp_report_calculation_package")).isEqualTo(22);
        assertThat(count("srpp_report_reservation_projection")).isEqualTo(10);
    }

    @Test
    void tenOrFewerDatesDeleteNothing() {
        for (int day = 0; day < 9; day++) {
            summarize(base(7, NEWEST.minusDays(day), "09:05", 0), EMPTY);
            usPackage(NEWEST.minusDays(day));
        }
        purge();
        assertThat(bases()).hasSize(9);
        assertThat(count("srpp_us_report_package")).isEqualTo(9);

        summarize(base(7, EXPIRED, "09:05", 0), EMPTY);
        usPackage(EXPIRED);
        purge();
        assertThat(bases()).hasSize(10);
        assertThat(count("srpp_us_report_package")).isEqualTo(10);
    }

    @Test
    void keepsTheFirstBaseOfEachOwnerOnTheStrategyBaselineDate() {
        tenDates();
        firstBaseDate = EXPIRED;
        summarize(base(7, EXPIRED, "12:00", 60), EMPTY);
        UUID first = base(7, EXPIRED, "09:05", 0);
        UUID other = base(8, EXPIRED, "12:00", 120);
        summarize(first, EMPTY);
        summarize(other, EMPTY);
        purge();
        assertThat(expiredBases()).containsExactlyInAnyOrder(first, other);
        assertPairs();
    }

    @Test
    void keepsTheFirstTenOpeningSlotBasesOfEachOwnerOnTheBearHistoryDate() {
        tenDates();
        openingDate = EXPIRED;
        List<UUID> kept = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            UUID base = base(7, EXPIRED, "09:05", 10 + i);
            summarize(base, EMPTY);
            if (i < 10) kept.add(base);
        }
        summarize(base(7, EXPIRED, "12:00", 0), EMPTY);
        UUID other = base(8, EXPIRED, "09:05", 100);
        summarize(other, EMPTY);
        kept.add(other);
        purge();
        assertThat(expiredBases()).containsExactlyInAnyOrderElementsOf(kept);
        assertPairs();
    }

    @Test
    void keepsTheWholeReportWhenAnyOfItsPackagesIsReferenced() {
        tenDates();
        UUID byFirst = base(7, EXPIRED, "09:05", 0);
        UUID bySecond = base(7, EXPIRED, "09:05", 1);
        UUID unreferenced = base(7, EXPIRED, "09:05", 2);
        for (UUID base : List.of(byFirst, bySecond, unreferenced)) summarize(base, EMPTY);
        referenced = Set.of(packages(byFirst).getFirst(), packages(bySecond).getLast(), UUID.randomUUID());
        purge();
        assertThat(expiredBases()).containsExactlyInAnyOrder(byFirst, bySecond);
        assertPairs();
    }

    @Test
    void keepsReportsWithReservationsOrWithoutAVerifiedSummary() {
        tenDates();
        UUID reserved = base(7, EXPIRED, "09:05", 0);
        summarize(reserved, RESERVED);
        UUID missing = base(7, EXPIRED, "09:05", 1);
        // 讀取端只看第一個 package，其他 package 的摘要不算數。
        UUID wrongPackage = base(7, EXPIRED, "09:05", 2);
        summarize(wrongPackage, EMPTY);
        jdbc.update("UPDATE srpp_report_reservation_projection SET package_id=? WHERE package_id=?",
                packages(wrongPackage).getLast(), packages(wrongPackage).getFirst());
        UUID checksum = damaged(3, "projection_checksum=repeat('0',64)");
        UUID metadata = damaged(4, "metadata_sha256=repeat('0',64)");
        UUID version = damaged(5, "projection_version=2");
        UUID owner = damaged(6, "owner_user_id=8");
        UUID content = damaged(7, "projection_jcs=' '||projection_jcs");
        UUID removable = base(7, EXPIRED, "09:05", 8);
        summarize(removable, EMPTY);

        purge();

        assertThat(expiredBases()).containsExactlyInAnyOrder(
                reserved, missing, wrongPackage, checksum, metadata, version, owner, content);
        assertPairs();
    }

    @Test
    void aFullBatchOfKeptReportsDoesNotBlockLaterBatches() {
        tenDates();
        for (int i = 0; i < 105; i++) base(7, EXPIRED, "09:05", i);
        for (int i = 0; i < 230; i++) summarize(base(7, EXPIRED.plusDays(1), "09:05", i), EMPTY);
        for (int i = 0; i < 230; i++) usPackage(EXPIRED);
        tenUsDates();
        purge();
        assertThat(expiredBases()).hasSize(105);
        assertThat(count("srpp_us_report_package")).isEqualTo(10);
        assertPairs();
    }

    @Test
    void keepsUsPackagesReferencedByWatchTransitions() {
        tenUsDates();
        usPackage(EXPIRED);
        UUID kept = usPackage(EXPIRED);
        jdbc.update("INSERT INTO srpp_us_watch_transition(id,package_id,owner_user_id,consumer,market,symbol,"
                + "version_before,version_after,state_before_jcs,state_after_jcs,state_before_sha256,state_after_sha256,"
                + "source_fingerprint_sha256,calculator_version,created_at)"
                + " VALUES(?,?,7,'Codex','US','VOO',0,1,'{}','{}',?,?,?,'v1',now())", UUID.randomUUID(), kept, H, H, H);
        purge();
        assertThat(ids("srpp_us_report_package")).hasSize(11).contains(kept);
    }

    // ---- 並行讀取 ----

    @Test
    void anOpenReservationReadBlocksTheBatchImmediatelyAndSeesACompleteReport() throws Exception {
        tenDates();
        UUID base = base(7, EXPIRED, "09:05", 0);
        summarize(base, EMPTY);
        UUID run = packages(base).getFirst();
        try (Connection reader = dataSource.getConnection()) {
            reader.setAutoCommit(false);
            reader.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            assertThat(value(reader, "SELECT content_sha256 FROM srpp_report_calculation_package WHERE id=?", run)).isEqualTo(H);

            var transaction = new TransactionTemplate(manager);
            assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                    assertThatThrownBy(() -> transaction.execute(tx -> store.deleteTwBases(List.of(base))))
                            .isInstanceOf(LockUnavailable.class));

            var waits = new AtomicInteger();
            lockWait = () -> {
                waits.incrementAndGet();
                try {
                    assertThat(expiredBases()).containsExactly(base);
                    assertThat(value(reader, "SELECT projection_jcs FROM srpp_report_reservation_projection"
                            + " WHERE package_id=?", run)).isEqualTo(EMPTY);
                    assertThat(value(reader, "SELECT content_jcs FROM srpp_report_calculation_package WHERE id=?", run))
                            .isEqualTo("{\"k\":4}");
                    reader.commit();
                } catch (java.sql.SQLException failure) {
                    throw new AssertionError(failure);
                }
            };
            purge();
            assertThat(waits).hasValue(1);
            assertThat(expiredBases()).isEmpty();
        }
    }

    // ---- 資料庫防線 ----

    @Test
    void databaseRejectsUpdatesAndDeletesOutsideTheRetentionJob() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Taipei"));
        for (int age : List.of(10, 11)) {
            base(7, today.minusDays(age), "09:05", 0);
            usPackage(today.minusDays(age));
        }
        for (String[] table : TABLES) {
            assertThatThrownBy(() -> purging("UPDATE " + table[0] + " SET policy_bundle_sha256=policy_bundle_sha256"))
                    .hasMessageContaining(table[0] + " is immutable; UPDATE is not allowed");
            String delete = "DELETE FROM " + table[0] + " WHERE " + table[1] + "=DATE '" + today + "' - ";
            assertThatThrownBy(() -> jdbc.update(delete + 11))
                    .hasMessageContaining("SRPP_REPORT_DELETE_REQUIRES_RETENTION");
            assertThatThrownBy(() -> purging(delete + 10))
                    .hasMessageContaining("SRPP_REPORT_WITHIN_RETENTION");
            assertThat(purging(delete + 11)).isPositive();
        }
    }

    @Test
    void otherImmutableTablesKeepTheOriginalGuardAndRollbackRestoresFullRejection() throws Exception {
        assertThat(triggerFunction("srpp_us_watch_transition")).containsExactly("reject_srpp_immutable_update");
        assertThat(triggerFunction("srpp_us_watch_import")).containsExactly("reject_srpp_immutable_update");
        base(7, EXPIRED, "09:05", 0);
        usPackage(EXPIRED);

        try (var connection = dataSource.getConnection()) {
            liquibase(connection).rollback(1, new Contexts(), new LabelExpression());
        }

        for (String[] table : TABLES) {
            assertThat(triggerFunction(table[0])).containsExactly("reject_srpp_immutable_update");
            assertThatThrownBy(() -> purging("DELETE FROM " + table[0])).hasMessageContaining("is immutable");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_proc WHERE proname='guard_srpp_report_retention'",
                Integer.class)).isZero();
    }

    /** package 須先於 base，否則 FK 會先擋下。 */
    private static final String[][] TABLES = {{"srpp_report_calculation_package", "trading_date"},
            {"srpp_report_calculation_base", "trading_date"}, {"srpp_us_report_package", "session_date"}};

    private static Liquibase liquibase(Connection connection) throws Exception {
        return new Liquibase(CHANGESET, new ClassLoaderResourceAccessor(), new JdbcConnection(connection));
    }

    static Summary summary(SourceIdentity source, String canonical) {
        String metadata = SrppReportReservationProjectionCache.key(source).metadataSha256();
        return new Summary(metadata, 1, new StoredProjection(canonical, SrppJcs.sha256Hex(
                source.owner() + "\n" + source.packageId() + "\n" + metadata + "\n1\n" + canonical)));
    }

    /** 正式的基準日是固定日期，測試改用可控的日期，其餘皆為正式程式。 */
    private void purge() {
        var datedStore = new SrppReportRetentionStore() {
            @Override
            public List<Candidate> expiredTwBases(Cursor after, Set<UUID> runs, LocalDate first, LocalDate opening) {
                return store.expiredTwBases(after, runs, firstBaseDate, openingDate);
            }

            @Override
            public int deleteTwBases(Collection<UUID> baseIds) {
                return store.deleteTwBases(baseIds);
            }

            @Override
            public int deleteExpiredUsPackages() {
                return store.deleteExpiredUsPackages();
            }
        };
        new SrppReportRetentionService(() -> Optional.of(referenced), datedStore, manager, lockWait, System::nanoTime)
                .purge();
    }

    private int purging(String sql) {
        return new TransactionTemplate(manager).execute(tx -> {
            jdbc.queryForObject("SELECT set_config('srpp.report_purge','on',true)", String.class);
            return jdbc.update(sql);
        });
    }

    private void tenDates() {
        for (int day = 0; day < 10; day++) base(7, NEWEST.minusDays(day), "09:05", 0);
    }

    private void tenUsDates() {
        for (int day = 0; day < 10; day++) usPackage(NEWEST.minusDays(day));
    }

    /** 建立一筆 base 與兩筆 package，Claude 較早發布，因此是預留讀取的代表。 */
    private UUID base(long owner, LocalDate date, String slot, int second) {
        UUID id = UUID.randomUUID();
        Instant captured = date.atTime(1, 5).toInstant(ZoneOffset.UTC).plusSeconds(second);
        jdbc.update("INSERT INTO srpp_report_calculation_base(id,owner_user_id,trading_date,report_slot,"
                        + "policy_bundle_sha256,swagger_sha256,calculator_version,source_fingerprint_sha256,captured_at,"
                        + "asset_generated_at,asset_snapshot_id,valuation_capture_id,input_jcs,source_vector_jcs,"
                        + "shared_modules_jcs,shared_content_sha256,created_at)"
                        + " VALUES(?,?,?,?,?,?,'v1',?,?,?,1,?,'{\"k\":1}','{\"k\":2}','{\"k\":3}',?,?)",
                id, owner, date, slot, H, H, SrppJcs.sha256Hex(id.toString()), Timestamp.from(captured),
                Timestamp.from(captured), id, H, Timestamp.from(captured));
        Stream.of("Codex", "Claude").forEach(consumer -> jdbc.update(
                "INSERT INTO srpp_report_calculation_package(id,shared_calculation_id,owner_user_id,consumer,"
                        + "trading_date,report_slot,policy_bundle_sha256,swagger_sha256,calculator_version,"
                        + "consumer_state_sha256,status,input_snapshot_sha256,content_jcs,content_sha256,published_at)"
                        + " VALUES(?,?,?,?,?,?,?,?,'v1',?,'FINAL',?,'{\"k\":4}',?,?)",
                UUID.randomUUID(), id, owner, consumer, date, slot, H, H, H,
                SrppJcs.sha256Hex(consumer + id), H,
                Timestamp.from(captured.plusNanos("Claude".equals(consumer) ? 123_456_000 : 900_000_000))));
        return id;
    }

    /** 以正式讀取端取得的 metadata 建立摘要，藉此驗證清理端組出的身分欄位與它一致。 */
    private void summarize(UUID base, String canonical) {
        var refs = new ArrayList<ReservationRef>();
        long owner = jdbc.queryForObject("SELECT owner_user_id FROM srpp_report_calculation_base WHERE id=?", Long.class, base);
        new TransactionTemplate(manager).executeWithoutResult(tx -> new SrppReportRepository(jdbc)
                .visitUnlinkedReportReservationMetadata(owner, NEWEST.plusDays(1), "09:05", ref -> {
                    if (ref.sharedId().equals(base)) refs.add(ref);
                }));
        ReservationRef ref = refs.getFirst();
        Summary summary = summary(SrppReportReservationProjectionCache.sourceIdentity(ref), canonical);
        jdbc.update("INSERT INTO srpp_report_reservation_projection VALUES(?,?,?,?,?,?)", ref.id(), owner,
                summary.metadataSha256(), summary.version(), canonical, summary.projection().checksum());
    }

    private UUID damaged(int second, String change) {
        UUID base = base(7, EXPIRED, "09:05", second);
        summarize(base, EMPTY);
        assertThat(jdbc.update("UPDATE srpp_report_reservation_projection SET " + change + " WHERE package_id=?",
                packages(base).getFirst())).isEqualTo(1);
        return base;
    }

    private UUID usPackage(LocalDate date) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO srpp_us_report_package(id,owner_user_id,consumer,market,session_date,report_slot,"
                        + "policy_bundle_sha256,swagger_sha256,calculator_version,source_fingerprint_sha256,"
                        + "input_snapshot_sha256,content_sha256,content_jcs,published_at)"
                        + " VALUES(?,7,'Codex','US',?,'US_OPEN_0945',?,?,'v1',?,?,?,'{\"k\":1}',now())",
                id, date, H, H, SrppJcs.sha256Hex(id.toString()), H, H);
        return id;
    }

    private void assertPairs() {
        assertThat(count("srpp_report_calculation_package")).isEqualTo(2 * bases().size());
    }

    private List<UUID> bases() {
        return ids("srpp_report_calculation_base");
    }

    private List<UUID> ids(String table) {
        return jdbc.queryForList("SELECT id FROM " + table, UUID.class);
    }

    private List<UUID> expiredBases() {
        return jdbc.queryForList("SELECT id FROM srpp_report_calculation_base WHERE trading_date<=?", UUID.class,
                EXPIRED.plusDays(1));
    }

    private List<UUID> packages(UUID base) {
        return jdbc.queryForList("SELECT id FROM srpp_report_calculation_package WHERE shared_calculation_id=?"
                + " ORDER BY published_at,id", UUID.class, base);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private List<String> triggerFunction(String table) {
        return jdbc.queryForList("SELECT p.proname FROM pg_trigger t JOIN pg_proc p ON p.oid=t.tgfoid"
                + " WHERE NOT t.tgisinternal AND t.tgrelid=?::regclass", String.class, table);
    }

    private static String value(Connection connection, String sql, UUID id) throws java.sql.SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, id);
            try (var rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getString(1);
            }
        }
    }
}
