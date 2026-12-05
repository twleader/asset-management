package com.steven.assets.service.srpp.report;

import com.steven.assets.service.MarketDataService;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;

import static com.steven.assets.service.srpp.report.VooCompletedEvidence.hash;
import static com.steven.assets.service.srpp.report.VooCompletedEvidenceTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

@Testcontainers
class VooCompletedEvidencePostgresTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("t652_voo_reader").withUsername("assets").withPassword("test-only");

    @Test void newestExactDateAttemptAtOrBeforeCutoffGovernsWithDeterministicTieBreak() throws Exception {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
        migrate(jdbc);
        var repo = new VooCompletedEvidenceRepository(jdbc);
        var reader = new VooCompletedEvidenceReader(repo, mock(MarketDataService.class, CALLS_REAL_METHODS));
        var fixture = fixture(CUTOFF);
        String body = SrppJcs.canonicalize(fixture.body()), raw = fixture.raw().toString();
        append(jdbc, COMPLETED.minusDays(1), CAPTURED, "VERIFIED", null, body, raw);
        assertThatThrownBy(() -> reader.load(CUTOFF)).hasMessage(VooCompletedEvidence.UNAVAILABLE);
        append(jdbc, COMPLETED, CAPTURED, "VERIFIED", null, body, raw);
        append(jdbc, COMPLETED, CUTOFF.plusSeconds(1), "UNAVAILABLE", "VOO_SOURCE_UNAVAILABLE", "{}", "{}");
        var selected = repo.findLatest(COMPLETED, CUTOFF).orElseThrow();
        assertThat(selected.status()).isEqualTo("VERIFIED");
        assertThat(selected.capturedAt()).isEqualTo(CAPTURED);
        assertThat(reader.load(CUTOFF).quote().price()).isEqualByComparingTo("669.37");
        append(jdbc, COMPLETED, CAPTURED, "UNAVAILABLE", "VOO_PRICE_OHLC_CONFLICT", "{}", "{}");
        assertThat(repo.findLatest(COMPLETED, CUTOFF).orElseThrow().status()).isEqualTo("UNAVAILABLE");
        assertThatThrownBy(() -> reader.load(CUTOFF)).hasMessage("VOO_PRICE_OHLC_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM srpp_voo_completed_evidence", Integer.class)).isEqualTo(4);
    }

    @Test
    @EnabledIfSystemProperty(named = "t652.archiveReceiptDir", matches = ".+")
    void readsExactArchivedProducerBytesAndRecomputesCashAdjustmentInIsolatedDatabase() throws Exception {
        new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()))
                .execute("CREATE SCHEMA archive");
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl() + "&currentSchema=archive",
                DB.getUsername(), DB.getPassword()));
        migrate(jdbc);
        Path evidence = Path.of(System.getProperty("t652.archiveReceiptDir"));
        String body = Files.readString(evidence.resolve("evidence.json"));
        String raw = Files.readString(evidence.resolve("raw-sources.json"));
        append(jdbc, COMPLETED, Instant.parse("2026-12-04T23:01:00Z"), "VERIFIED", null, body, raw);
        var receipt = new VooCompletedEvidenceReader(new VooCompletedEvidenceRepository(jdbc),
                mock(MarketDataService.class, CALLS_REAL_METHODS)).load(CUTOFF);
        assertThat(receipt.rawRowsAsc()).hasSize(320);
        assertThat(receipt.completedDate()).isEqualTo(COMPLETED);
        assertThat(receipt.quote().price()).isEqualByComparingTo("669.37");
        assertThat(receipt.sha256()).isEqualTo(hash(body));
        assertThat(receipt.cashEvents()).extracting(event -> event.cash().toPlainString())
                .containsExactly("1.74", "1.771", "1.8724", "1.9622", "1.8226");
        var adjusted = new com.steven.assets.service.DistributionAdjustedPriceService().adjustVerifiedVoo(receipt);
        assertThat(adjusted.rowsDesc()).hasSize(320);
        assertThat(adjusted.rowsDesc().getFirst().getClosePrice()).isEqualByComparingTo("669.37");
        assertThat(adjusted.appliedEventDates()).hasSize(5);
    }

    private static void migrate(JdbcTemplate jdbc) throws Exception {
        jdbc.execute(new ClassPathResource("db/changelog/changes/v1.174.0-srpp-voo-completed-evidence.sql")
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private static void append(JdbcTemplate jdbc, java.time.LocalDate date, Instant at,
                               String status, String reason, String body, String raw) {
        jdbc.update("""
                INSERT INTO srpp_voo_completed_evidence(schema_version,symbol,completed_date,captured_at,status,reason,
                    evidence_json,evidence_sha256,raw_sources_json,raw_sources_sha256)
                VALUES (1,'VOO',?,?,?,?,?,?,?,?)
                """, date, at.atOffset(ZoneOffset.UTC), status, reason, body, hash(body), raw, hash(raw));
    }
}
