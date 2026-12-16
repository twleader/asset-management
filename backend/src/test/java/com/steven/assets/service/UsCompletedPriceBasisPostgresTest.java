package com.steven.assets.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.repository.JdbcUsCompletedPriceBasisRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static com.steven.assets.service.UsCompletedPriceBasis.*;
import static com.steven.assets.service.UsPriceBasisTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class UsCompletedPriceBasisPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("t664_reader").withUsername("assets").withPassword("test-only");

    private static final LocalDate DAY = LocalDate.parse("2026-12-11");
    private static JdbcTemplate jdbc;
    private static UsCompletedPriceBasis reader;

    @BeforeAll static void migrate() throws Exception {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
        String schema = Files.readString(Path.of("..", "db", "schema.sql"));
        for (String table : List.of("stock_dividend_history", "stock_dividend_snapshot", "stock_dividend_snapshot_event")) {
            int start = schema.indexOf("CREATE TABLE public." + table + " (");
            jdbc.execute(schema.substring(start, schema.indexOf(";", start) + 1));
        }
        var migration = new ClassPathResource("db/changelog/changes/v1.177.0-srpp-us-price-basis.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        jdbc.execute(migration);
        jdbc.execute(migration);
        reader = new UsCompletedPriceBasis(new JdbcUsCompletedPriceBasisRepository(jdbc), CALENDAR);
    }

    @Test void cutoffThenCaptureThenSequenceGovernWithoutFallingBackToAnEarlierSuccess() {
        var root = noCash("AMZN");
        var at = receipt(root).capturedAt();
        appendSources(root);
        append(root);
        var repository = new JdbcUsCompletedPriceBasisRepository(jdbc);
        assertThat(repository.yahooChart(root.path("chartReceiptSha256").asText())).isEqualTo(raw("YAHOO"));
        assertThat(repository.yahooChart(root.at("/officialCloseReceiptSha256/1").asText())).isNull();
        append(failure("AMZN", at.plusNanos(1000), "US_OFFICIAL_CLOSE_UNVERIFIED"));
        assertThat(reader.find("AMZN", DAY.minusDays(1), at).reason()).isEqualTo(MISSING);
        assertThat(reader.find("AMZN", DAY.plusDays(1), at).reason()).isEqualTo(MISSING);
        assertThat(reader.find("AMZN", DAY, at.minusNanos(1)).reason()).isEqualTo(MISSING);
        assertThat(reader.find("OTHER", DAY, at).reason()).isEqualTo(MISSING);
        assertThat(reader.find("AMZN", DAY, at.plusNanos(999)).snapshot().hash()).isEqualTo(receipt(root).hash());
        append(failure("AMZN", at, "US_CASH_EVENT_MISMATCH"));
        assertThat(reader.find("AMZN", DAY, at).reason()).isEqualTo("US_CASH_EVENT_MISMATCH");
        assertThat(reader.find("AMZN", DAY, at.plusSeconds(1)).reason()).isEqualTo("US_OFFICIAL_CLOSE_UNVERIFIED");
    }

    @Test void newestCrossAttemptReceiptCannotReusePriorSuccessEvenWithIdenticalSourceBytes() {
        var root = noCash("META");
        var at = receipt(root).capturedAt();
        appendSources(root);
        append(root);
        assertThat(reader.find("META", DAY, at).available()).isTrue();
        append(root.deepCopy().put("attemptId", UUID.randomUUID().toString()));
        assertThat(reader.find("META", DAY, at).reason()).isEqualTo(INVALID);
    }

    @Test void joinsCanonicalComponentsWithoutMultiplyingCashAndRejectsNewSnapshotOrUnresolvedRows() {
        var root = body("AVGO", DAY);
        var at = receipt(root).capturedAt();
        appendSources(root);
        append(root);
        assertThat(reader.find("AVGO", DAY, at).reason()).isEqualTo(CONFLICT);
        LocalDate ex = LocalDate.parse(root.path("appliedCashEvents").get(0).path("exDate").asText());
        jdbc.update("""
                INSERT INTO stock_dividend_snapshot(id,stock_code,market,provider,scope_from,scope_to,content_hash,
                        created_at,normalizer_version,amount_basis,date_groups_complete)
                VALUES (1,'AVGO','美股','NASDAQ.stocks',?,?,?, ?,2,'NOMINAL_PER_EX_DATE',true)
                """, ex, DAY, "a".repeat(64), at.atOffset(ZoneOffset.UTC));
        for (int id : List.of(1, 2)) {
            jdbc.update("""
                    INSERT INTO stock_dividend_history(id,stock_code,market,year,cash_dividend,stock_dividend,
                            ex_dividend_date,source,canonical_date,source_snapshot_id,resolution_status)
                    VALUES (?,'AVGO','美股',2026,?,0,?,'NASDAQ.stocks',?,1,'RESOLVED')
                    """, id, id + 1, ex, ex);
        }
        assertThat(reader.find("AVGO", DAY, at).reason()).isEqualTo(CONFLICT);
        for (int id : List.of(1, 2)) {
            jdbc.update("""
                    INSERT INTO stock_dividend_snapshot_event(id,snapshot_id,event_key,ex_dividend_date,
                            cash_dividend,stock_dividend,source_available_at) VALUES (?,1,?,?,?,0,?)
                    """, id, "key" + id, ex, id + 1, at.atOffset(ZoneOffset.UTC));
        }
        assertThat(reader.find("AVGO", DAY, at).snapshot().cashEvents()).singleElement()
                .satisfies(event -> assertThat(event.cash()).isEqualByComparingTo("5"));
        jdbc.update("UPDATE stock_dividend_snapshot_event SET source_available_at=? WHERE id=1",
                at.plusSeconds(1).atOffset(ZoneOffset.UTC));
        assertThat(reader.find("AVGO", DAY, at).reason()).isEqualTo(CONFLICT);
        assertThat(reader.find("AVGO", DAY, at.plusSeconds(1)).available()).isTrue();
        jdbc.update("UPDATE stock_dividend_history SET source_snapshot_id=2 WHERE id=1");
        assertThat(reader.find("AVGO", DAY, at.plusSeconds(1)).reason()).isEqualTo(CONFLICT);
        jdbc.update("UPDATE stock_dividend_history SET source_snapshot_id=1 WHERE id=1");
        jdbc.update("""
                INSERT INTO stock_dividend_history(id,stock_code,market,year,resolution_status)
                VALUES (3,'AVGO','美股',2025,'UNRESOLVED')
                """);
        assertThat(reader.find("AVGO", DAY, at.plusSeconds(1)).reason()).isEqualTo(CONFLICT);
    }

    private static ObjectNode noCash(String symbol) {
        var root = body(symbol, DAY);
        root.putArray("appliedCashEvents");
        return root;
    }

    private static ObjectNode failure(String symbol, Instant at, String reason) {
        return JsonNodeFactory.instance.objectNode().put("symbol", symbol).put("market", MARKET)
                .put("attemptId", UUID.randomUUID().toString()).put("status", "UNAVAILABLE")
                .put("completedDate", DAY.toString()).put("capturedAt", at.toString()).put("reason", reason);
    }

    private static void append(ObjectNode body) {
        var result = receipt(body);
        jdbc.update("""
                INSERT INTO srpp_us_price_basis_evidence(evidence_sha256,attempt_id,status,symbol,
                        completed_date,captured_at,evidence_json) VALUES (?,?,?,?,?,?,?)
                """, result.hash(), result.attemptId(), result.status(), body.path("symbol").asText(), DAY,
                result.capturedAt().atOffset(ZoneOffset.UTC), result.body());
    }

    private static void appendSources(ObjectNode root) {
        for (var source : sources(root)) {
            jdbc.update("""
                    INSERT INTO srpp_us_price_basis_receipt(receipt_sha256,attempt_id,symbol,completed_date,
                            captured_at,provider,receipt_json,response_body) VALUES (?,?,?,?,?,?,?,?)
                    """, source.hash(), source.attemptId(), source.symbol(), source.date(),
                    source.capturedAt().atOffset(ZoneOffset.UTC), source.provider(), source.body(),
                    raw(source.provider()).getBytes(StandardCharsets.UTF_8));
        }
    }
}
