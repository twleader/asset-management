package com.steven.assets.service;

import com.steven.assets.dto.AssetSnapshotDto;
import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.security.CurrentUserContext;
import com.steven.assets.security.TenantGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Task 728：以真實外鍵與交易驗證出借登錄沿用，以及一次性補齊 SQL。 */
@DataJpaTest(showSql = false, properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.liquibase.enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({AssetService.class, AssetSnapshotMutationLock.class, SnapshotAggregateCalculator.class,
        SnapshotLentCarryPostgresTest.Config.class})
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SnapshotLentCarryPostgresTest {
    private static final long OWNER = 91L;
    private static final long OTHER_OWNER = 92L;
    private static final LocalDate DATE = LocalDate.of(2026, 3, 10);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @MockitoBean HoldingCostCachePort holdingCostCache;
    @MockitoBean MarketDataService marketDataService;
    @MockitoBean StockMasterService stockMasterService;
    @MockitoBean FundNavService fundNavService;
    @MockitoBean FundDividendService fundDividendService;
    @MockitoBean AssetClassifier assetClassifier;
    @MockitoBean SnapshotStockScopeOwnershipPort stockScopeOwnershipPort;
    @MockitoBean InstitutionService institutionService;

    @Autowired AssetService assets;
    @Autowired AssetSnapshotRepository snapshots;
    @Autowired CurrentUserContext currentUser;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void seed() {
        currentUser.setEffectiveUserId(OWNER);
        // entity 只存 id，補上與正式表相同的外鍵。
        jdbc.execute("ALTER TABLE fubon_lent_holding DROP CONSTRAINT IF EXISTS lent_snapshot_fk");
        jdbc.execute("ALTER TABLE fubon_lent_holding DROP CONSTRAINT IF EXISTS reject_carry");
        jdbc.execute("TRUNCATE fubon_lent_holding");
        snapshots.deleteAll();
        jdbc.execute("ALTER TABLE fubon_lent_holding ADD CONSTRAINT lent_snapshot_fk "
                + "FOREIGN KEY (snapshot_id) REFERENCES asset_snapshot(id) ON DELETE CASCADE");
    }

    @Test
    void newerSnapshotCarriesLoansOfItsOwnerOnlyAndKeepsTheOriginals() {
        Long previous = snapshot(OWNER, DATE);
        Long other = snapshot(OTHER_OWNER, DATE.plusDays(1));
        loan(previous, "TST1", 300, true);
        loan(previous, "TST2", 0, false);
        loan(other, "TST3", 70, false);
        var originals = loans(previous);
        var otherLoans = loans(other);

        Long created = create(DATE.plusDays(2));

        assertThat(loans(created)).containsExactly(originals.getFirst());
        assertThat(loans(previous)).isEqualTo(originals).hasSize(2);
        assertThat(loans(other)).isEqualTo(otherLoans);
        assertThat(loans(create(DATE.minusDays(1)))).isEmpty();
        assertThat(count()).isEqualTo(4);
    }

    @Test
    void failedCarryRollsBackTheNewSnapshot() {
        Long previous = snapshot(OWNER, DATE);
        loan(previous, "TST1", 300, false);
        jdbc.execute("ALTER TABLE fubon_lent_holding ADD CONSTRAINT reject_carry CHECK (snapshot_id = " + previous + ")");
        assertThatThrownBy(() -> create(DATE.plusDays(1))).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshots.count()).isEqualTo(1);
        assertThat(loans(previous)).hasSize(1);
    }

    @Test
    void backfillFillsOnlyLatestSnapshotsWithoutLoansAndIsIdempotent() {
        Long previous = snapshot(OWNER, DATE);
        // id 順序與日期相反，確認以日期判斷。
        Long older = snapshot(OWNER, DATE.minusDays(5));
        Long latest = snapshot(OWNER, DATE.plusDays(1));
        loan(older, "OLD1", 10, false);
        loan(previous, "TST1", 300, true);
        loan(previous, "TST2", 0, false);

        // 次大快照沒有登錄時不往前找。
        Long gapOldest = snapshot(OTHER_OWNER, DATE.minusDays(1));
        snapshot(OTHER_OWNER, DATE);
        Long gapLatest = snapshot(OTHER_OWNER, DATE.plusDays(1));
        loan(gapOldest, "TST3", 70, false);

        // 最新快照已有登錄，即使股數為零也不補。
        Long recordedPrevious = snapshot(93L, DATE);
        Long recordedLatest = snapshot(93L, DATE.plusDays(1));
        loan(recordedPrevious, "TST4", 40, false);
        loan(recordedLatest, "TST5", 0, false);
        var originals = loans(previous);

        assertThat(backfill()).isEqualTo(1);
        assertThat(loans(latest)).containsExactly(originals.getFirst());
        assertThat(loans(previous)).isEqualTo(originals);
        assertThat(loans(gapLatest)).isEmpty();
        assertThat(loans(recordedLatest)).hasSize(1);
        assertThat(backfill()).isZero();
        assertThat(count()).isEqualTo(7);
    }

    private int backfill() {
        try {
            return jdbc.update(new ClassPathResource(
                    "db/changelog/changes/v1.186.0-carry-lent-holding-to-latest-snapshot.sql")
                    .getContentAsString(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private Long create(LocalDate date) {
        return assets.createSnapshot(new AssetSnapshotDto.CreateSnapshotRequest(
                date, BigDecimal.ONE, null, List.of(), List.of(), List.of())).id();
    }

    private Long snapshot(long owner, LocalDate date) {
        return snapshots.saveAndFlush(AssetSnapshot.builder().ownerUserId(owner).snapshotDate(date)
                .usdExchangeRate(BigDecimal.ONE).build()).getId();
    }

    private void loan(Long snapshotId, String code, long lent, boolean pending) {
        jdbc.update("""
                INSERT INTO fubon_lent_holding (snapshot_id, broker_id, stock_code, lent_shares, reference_cash_shares,
                    undeducted_shares, confirmed_at, revision, requires_reconfirmation)
                VALUES (?, 41, ?, ?, 500, ?, '2026-02-09T10:00:00.123456Z', 4, ?)""",
                snapshotId, code, lent, lent / 2, pending);
    }

    /** 除 snapshot_id 外的全部欄位。 */
    private List<Map<String, Object>> loans(Long snapshotId) {
        return jdbc.queryForList("""
                SELECT broker_id, stock_code, lent_shares, reference_cash_shares, undeducted_shares, confirmed_at,
                    revision, requires_reconfirmation
                  FROM fubon_lent_holding WHERE snapshot_id = ? ORDER BY stock_code""", snapshotId);
    }

    private long count() {
        return jdbc.queryForObject("SELECT count(*) FROM fubon_lent_holding", Long.class);
    }

    @TestConfiguration
    static class Config {
        @Bean CurrentUserContext currentUserContext() { return new CurrentUserContext(); }
        @Bean TenantGuard tenantGuard(CurrentUserContext currentUser) { return new TenantGuard(currentUser); }
    }
}
