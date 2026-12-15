package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.externalmaterials.model.marketdata.VooCompletedSourceWindow;
import com.steven.assets.externalmaterials.service.port.VooCompletedSourcePort;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VooCompletedEvidenceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LocalDate FIRST = LocalDate.parse("2025-08-28");
    private static final LocalDate D = LocalDate.parse("2026-12-04");
    private static final VooCompletedSourceWindow WINDOW = new VooCompletedSourceWindow(FIRST, D);
    private static final Instant CAPTURE_AT = Instant.parse("2026-12-04T23:01:00Z");
    private static final LocalDate CASH_DAY = LocalDate.parse("2026-09-28");
    private static final String SNAPSHOT_HASH = "a".repeat(64);
    private static final String RECEIPT = "SELECT %s FROM srpp_voo_completed_evidence "
            + "WHERE completed_date=? AND captured_at<=?::timestamptz ORDER BY captured_at DESC, sequence_id DESC LIMIT 1";
    private final MarketCalendar calendar = new MarketCalendar(null);
    private final VooCompletedSourcePort client = mock(VooCompletedSourcePort.class);
    private final MarketClock clock = new MarketClock(calendar, Clock.fixed(CAPTURE_AT, ZoneOffset.UTC));
    private final VooCompletedEvidenceProducer producer = new VooCompletedEvidenceProducer(calendar, clock, client, null);
    private final List<LocalDate> days = producer.sessions(D);

    @Test
    void boundedTaipeiRetryRequestsBothIndependentProducers() throws Exception {
        var voo = mock(VooCompletedEvidenceProducer.class);
        var holdings = mock(UsPriceBasisProducer.class);
        var retry = new UsCompletedEvidenceRetry(voo, holdings);
        retry.retryMissing();
        verify(voo).requestRetry();
        verify(holdings).requestCapture();
        var schedules = UsCompletedEvidenceRetry.class.getDeclaredMethod("retryMissing")
                .getAnnotationsByType(Scheduled.class);
        assertThat(schedules).allMatch(s -> "Asia/Taipei".equals(s.zone()))
                .extracting(Scheduled::cron).containsExactly("0 40 8,11 * * MON-FRI", "0 15 13 * * MON-FRI");
    }

    @Test
    void marketClockUsesNewYorkCompletionEvenOnShortSessionAndHoliday() {
        assertThat(producer.latestEligible(Instant.parse("2026-11-27T22:59:59Z"))).contains(LocalDate.parse("2026-11-25"));
        assertThat(producer.latestEligible(Instant.parse("2026-11-27T23:00:00Z"))).contains(LocalDate.parse("2026-11-27"));
        assertThat(producer.latestEligible(Instant.parse("2026-12-05T03:00:00Z"))).contains(D);
        assertThat(producer.latestEligible(Instant.parse("2026-12-06T23:01:00Z"))).contains(D);
        assertThat(producer.latestEligible(Instant.parse("2025-01-09T23:01:00Z"))).contains(LocalDate.parse("2025-01-08"));
        assertThat(producer.latestEligible(Instant.parse("2029-01-02T23:00:00Z"))).isEmpty();
        assertThat(days).hasSize(320).startsWith(FIRST).endsWith(D)
                .doesNotContain(LocalDate.parse("2026-05-25"));
    }

    @Test
    void verifiesCashExactlyAndKeepsYahooVolume() {
        var basis = VooCompletedEvidenceProof.verify(days, synthetic(days), cashRows());
        assertThat(basis.path("bars")).hasSize(320);
        assertThat(basis.path("bars").get(319).path("close").asText()).isEqualTo("103.13");
        assertThat(basis.path("bars").get(319).path("volume").asLong()).isEqualTo(101);
        assertThat(basis.path("cashEvents").get(0).path("cash").asText()).isEqualTo("1.8226");
        assertThat(basis.path("cashEvents").get(0).path("sourceSnapshotSha256").asText()).isEqualTo(SNAPSHOT_HASH);
    }

    @Test
    void failsClosedOnMissingDuplicateNonSessionAndWrongBasis() throws IOException {
        var raw = synthetic(days);
        var chart = yahoo(raw);
        var result = (ObjectNode) chart.path("chart").path("result").get(0);
        result.withObjectProperty("meta").put("currency", "CAD");
        raw.put("yahoo", JSON.writeValueAsBytes(chart));
        assertRejected(raw, cashRows(), "VOO_YAHOO_IDENTITY_MISMATCH");

        raw = synthetic(days.subList(1, days.size()));
        assertRejected(raw, cashRows(), "VOO_YAHOO_PRICE_COUNT_INVALID");
        var duplicate = new ArrayList<>(days);
        duplicate.set(0, days.get(1));
        assertRejected(synthetic(duplicate), cashRows(), "VOO_YAHOO_BAR_ORDER_INVALID");
        var nonSession = new ArrayList<>(days);
        nonSession.set(0, days.getFirst().minusDays(1));
        assertRejected(synthetic(nonSession), cashRows(), "VOO_PRICE_SESSION_COVERAGE_MISMATCH");

        raw = synthetic(days);
        raw.put("finmind", rawString(raw, "finmind").replace(D.toString(), D.minusDays(1).toString()).getBytes(StandardCharsets.UTF_8));
        assertRejected(raw, cashRows(), "VOO_FINMIND_IDENTITY_MISMATCH");
        raw = synthetic(days);
        raw.put("vanguardProfile", rawString(raw, "vanguardProfile").replace("[]",
                "[{\"fundSplitEffectiveDate\":\"2026-09-28\"}]").getBytes(StandardCharsets.UTF_8));
        assertRejected(raw, cashRows(), "VOO_VANGUARD_SPLIT_PRESENT");
        raw = synthetic(days);
        raw.put("yahoo", rawString(raw, "yahoo").replace("1.823", "1.822").getBytes(StandardCharsets.UTF_8));
        assertRejected(raw, cashRows(), "VOO_YAHOO_CASH_CONFLICT");
        assertRejected(synthetic(days), List.of(), "VOO_CANONICAL_CASH_COVERAGE_MISMATCH");
        assertRejected(synthetic(days), List.of(cash(CASH_DAY.toString(), "1.823", 1)), "VOO_CANONICAL_CASH_CONFLICT");
        raw = synthetic(days);
        raw.put("nasdaq", rawString(raw, "nasdaq").replace("105.01", "105.02").getBytes(StandardCharsets.UTF_8));
        assertRejected(raw, cashRows(), "VOO_PRICE_OHLC_CONFLICT");
    }

    @Test
    void postgresReceiptPersistsReadbackRejectsMutationAndUsesNewestFailureAsOf() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            var datasource = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            var jdbc = new JdbcTemplate(datasource);
            jdbc.execute(Files.readString(Path.of("../db/schema.sql")));
            String migration = Files.readString(Path.of("../backend/src/main/resources/db/changelog/changes/"
                    + "v1.174.0-srpp-voo-completed-evidence.sql"));
            jdbc.execute(migration);
            var store = new VooCompletedEvidenceStore(jdbc, new JdbcTransactionManager(datasource));
            String fixture = System.getProperty("voo.archived.fixture");
            var historical = fixture == null ? null : Path.of(fixture);
            var canonical = historical == null ? cashRows() : archivedCash();
            var raw = historical == null ? synthetic(days) : archivedSources(historical);
            populateCanonical(jdbc, canonical);

            var capture = new VooCompletedEvidenceProducer(calendar, clock, client, store);
            for (var item : raw.entrySet()) when(client.fetch(item.getKey(), WINDOW)).thenReturn(item.getValue());
            capture.captureLatest(CAPTURE_AT);
            capture.captureLatest(CAPTURE_AT.plusSeconds(1));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM srpp_voo_completed_evidence", Integer.class)).isEqualTo(1);
            assertThat(read(jdbc, "status", CAPTURE_AT.plusSeconds(1))).isEqualTo("VERIFIED");
            jdbc.execute(migration);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM srpp_voo_completed_evidence", Integer.class)).isEqualTo(1);
            String evidence = read(jdbc, "evidence_json", CAPTURE_AT);
            String sources = read(jdbc, "raw_sources_json", CAPTURE_AT);
            assertThat(read(jdbc, "evidence_sha256", CAPTURE_AT)).isEqualTo(VooCompletedEvidenceProof.hash(evidence));
            assertThat(read(jdbc, "raw_sources_sha256", CAPTURE_AT)).isEqualTo(VooCompletedEvidenceProof.hash(sources));
            assertThat(JSON.readTree(sources)).hasSize(6);
            if (historical != null) {
                assertThat(JSON.readTree(evidence).path("bars").get(319).path("close").asText()).isEqualTo("669.37");
                var cashEvents = JSON.readTree(evidence).path("cashEvents");
                assertThat(cashEvents).hasSize(5);
                var nominalCashByDay = new LinkedHashMap<String, String>();
                cashEvents.forEach(event -> nominalCashByDay.put(event.path("date").asText(), event.path("cash").asText()));
                assertThat(nominalCashByDay).containsExactlyInAnyOrderEntriesOf(Map.of(
                        "2025-09-29", "1.74", "2025-12-22", "1.771", "2026-03-27", "1.8724",
                        "2026-06-26", "1.9622", "2026-09-28", "1.8226"));
                Files.writeString(historical.resolve("evidence.json"), evidence);
                Files.writeString(historical.resolve("raw-sources.json"), sources);
            }

            var later = Instant.parse("2026-12-04T23:02:00Z");
            var subsequentClock = new MarketClock(calendar, Clock.fixed(later, ZoneOffset.UTC));
            var retry = new VooCompletedEvidenceProducer(calendar, subsequentClock, client, store);
            when(client.fetch("yahoo", WINDOW)).thenThrow(new IOException("sensitive source response"));
            retry.captureLatest(later);
            retry.captureLatest(later.plusSeconds(1));
            assertThat(read(jdbc, "status", CAPTURE_AT)).isEqualTo("VERIFIED");
            assertThat(read(jdbc, "status", later)).isEqualTo("UNAVAILABLE");
            assertThat(read(jdbc, "reason", later)).isEqualTo("VOO_SOURCE_UNAVAILABLE");
            assertThat(store.verified(D, CAPTURE_AT)).isTrue();
            assertThat(store.verified(D, later)).isFalse();
            String partialSources = read(jdbc, "raw_sources_json", later);
            assertThat(JSON.readTree(partialSources)).hasSize(5);
            assertThat(partialSources).doesNotContain("sensitive source response");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM srpp_voo_completed_evidence", Integer.class)).isEqualTo(2);
            for (String mutation : List.of("UPDATE srpp_voo_completed_evidence SET reason=NULL",
                    "DELETE FROM srpp_voo_completed_evidence", "TRUNCATE srpp_voo_completed_evidence")) {
                assertThatThrownBy(() -> jdbc.execute(mutation)).isInstanceOf(DataAccessException.class)
                        .hasMessageContaining("append-only");
            }
            assertThatThrownBy(() -> jdbc.execute("INSERT INTO srpp_voo_completed_evidence "
                    + "(schema_version,symbol,completed_date,captured_at,status,evidence_json,evidence_sha256,raw_sources_json,raw_sources_sha256)"
                    + " VALUES(1,'VOO','2026-12-04',now(),'VERIFIED','{}','wrong','{}','wrong')"))
                    .isInstanceOf(DataAccessException.class).hasMessageContaining("check constraint");
            if (historical == null) assertDelayedDecember14Publication(jdbc, store);
        }
    }

    private void assertDelayedDecember14Publication(JdbcTemplate jdbc, VooCompletedEvidenceStore store)
            throws Exception {
        LocalDate target = LocalDate.parse("2026-12-14");
        Instant first = Instant.parse("2026-12-14T23:00:00Z");
        Instant morning = Instant.parse("2026-12-15T00:40:00Z");
        Instant noon = Instant.parse("2026-12-15T03:40:00Z");
        Instant afternoon = Instant.parse("2026-12-15T05:15:00Z");
        var days = producer.sessions(target);
        var window = new VooCompletedSourceWindow(days.getFirst(), target);
        var raw = synthetic(days);
        var shortNasdaq = synthetic(days.subList(0, 319)).get("nasdaq");
        var emptyFinmind = "{\"status\":200,\"data\":[]}".getBytes(StandardCharsets.UTF_8);
        var sources = mock(VooCompletedSourcePort.class);
        for (var vendor : window.urls().keySet()) {
            byte[] full = raw.get(vendor);
            if ("nasdaq".equals(vendor)) when(sources.fetch(vendor, window)).thenReturn(shortNasdaq, full);
            else if ("finmind".equals(vendor)) when(sources.fetch(vendor, window)).thenReturn(emptyFinmind, emptyFinmind, full);
            else when(sources.fetch(vendor, window)).thenReturn(full);
        }
        for (var at : List.of(first, morning, noon, afternoon)) {
            var fixed = new MarketClock(calendar, Clock.fixed(at, ZoneOffset.UTC));
            var capture = new VooCompletedEvidenceProducer(calendar, fixed, sources, store);
            if (at.equals(first)) capture.captureLatest(at);
            else capture.retryLatest(at);
        }
        assertThat(jdbc.queryForList("""
                SELECT coalesce(reason,status) FROM srpp_voo_completed_evidence
                 WHERE completed_date=? ORDER BY captured_at,sequence_id
                """, String.class, target)).containsExactly("VOO_NASDAQ_IDENTITY_OR_COUNT_INVALID",
                        "VOO_FINMIND_SOURCE_COUNT_INVALID", "VERIFIED");
        assertThat(store.verified(target, morning)).isFalse();
        assertThat(store.verified(target, noon.minusNanos(1))).isFalse();
        assertThat(store.verified(target, noon)).isTrue();
        for (var vendor : window.urls().keySet()) verify(sources, times(3)).fetch(vendor, window);
    }

    private void assertRejected(Map<String, byte[]> raw, List<VooCompletedEvidenceProof.CashRow> cash, String reason) {
        assertThatThrownBy(() -> VooCompletedEvidenceProof.verify(days, raw, cash))
                .isInstanceOf(VooCompletedEvidenceProof.Unavailable.class).hasMessage(reason);
    }

    private static String read(JdbcTemplate db, String column, Instant cutoff) {
        return db.queryForObject(RECEIPT.formatted(column), String.class, D, cutoff.toString());
    }


    private static ObjectNode yahoo(Map<String, byte[]> raw) throws IOException {
        return (ObjectNode) JSON.readTree(raw.get("yahoo"));
    }

    private static String rawString(Map<String, byte[]> raw, String source) {
        return new String(raw.get(source), StandardCharsets.UTF_8);
    }

    private static List<VooCompletedEvidenceProof.CashRow> cashRows() {
        return List.of(cash(CASH_DAY.toString(), "1.8226", 1));
    }

    private static List<VooCompletedEvidenceProof.CashRow> archivedCash() {
        return List.of(cash("2025-09-29", "1.74", 1), cash("2025-12-22", "1.771", 2),
                cash("2026-03-27", "1.8724", 3), cash("2026-06-26", "1.9622", 4), cash("2026-09-28", "1.8226", 5));
    }

    private static VooCompletedEvidenceProof.CashRow cash(String day, String amount, long id) {
        var value = new BigDecimal(amount);
        return new VooCompletedEvidenceProof.CashRow(LocalDate.parse(day), value, BigDecimal.ZERO,
                id, 1, "VANGUARD_ISSUER", SNAPSHOT_HASH, true, value);
    }

    private static Map<String, byte[]> synthetic(List<LocalDate> days) {
        Map<String, byte[]> raw = new LinkedHashMap<>();
        var yahoo = JSON.createObjectNode();
        var chart = yahoo.putObject("chart").putNull("error").putArray("result").addObject();
        chart.putObject("meta").put("symbol", "VOO").put("currency", "USD").put("exchangeName", "PCX")
                .put("instrumentType", "ETF").put("exchangeTimezoneName", MarketClock.US_ZONE.getId()).put("dataGranularity", "1d");
        var times = chart.putArray("timestamp");
        var quotes = chart.putObject("indicators").putArray("quote").addObject();
        for (String field : List.of("open", "high", "low", "close", "volume")) quotes.putArray(field);
        long cashAt = CASH_DAY.atTime(9,30).atZone(MarketClock.US_ZONE).toEpochSecond();
        chart.putObject("events").putObject("dividends").putObject(Long.toString(cashAt)).put("date",cashAt)
                .put("amount", new BigDecimal("1.823"));
        var nasdaq = JSON.createObjectNode();
        nasdaq.putObject("status").put("rCode", 200);
        var n = nasdaq.putObject("data").put("symbol", "VOO").put("totalRecords", days.size())
                .putObject("tradesTable").putArray("rows");
        for (LocalDate day : days) {
            times.add(day.atTime(9,30).atZone(MarketClock.US_ZONE).toEpochSecond());
            quotes.withArray("open").add(100);
            quotes.withArray("high").add(new BigDecimal("105.005"));
            quotes.withArray("low").add(99);
            quotes.withArray("close").add(new BigDecimal("103.125"));
            quotes.withArray("volume").add(101);
            n.addObject().put("date", day.format(DateTimeFormatter.ofPattern("MM/dd/uuuu"))).put("open","100")
                    .put("high","105.01").put("low","99").put("close","103.13").put("volume","102");
        }
        put(raw, "yahoo", yahoo.toString());
        put(raw, "nasdaq", nasdaq.toString());
        put(raw, "finmind", """
                {"status":200,"data":[{"date":"%s","stock_id":"VOO","Open":100,"High":105.01,
                "Low":99,"Close":103.13,"Volume":103}]}
                """.formatted(days.getLast()));
        put(raw, "vanguardIdentity", "{\"portId\":\"0968\",\"fundIdentifier\":\"VOO\",\"isETF\":true}");
        put(raw, "vanguardProfile", "{\"cusip\":\"922908363\",\"iovTicker\":\"VOO.IV\",\"isETF\":true,\"fundSplits\":[]}");
        put(raw, "vanguardDistributions", """
                [{"typeCode":"INC","amount":1.8226,"exDividendDate":"2026-09-28","payableDate":"2026-09-30"}]
                """);
        return raw;
    }

    private static void put(Map<String, byte[]> raw, String key, String value) {
        raw.put(key, value.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, byte[]> archivedSources(Path dir) throws IOException {
        Map<String, byte[]> raw = new LinkedHashMap<>();
        for (String source : WINDOW.urls().keySet()) {
            raw.put(source, Files.readAllBytes(dir.resolve(source + ".json")));
        }
        return raw;
    }

    private static void populateCanonical(JdbcTemplate jdbc, List<VooCompletedEvidenceProof.CashRow> rows) {
        jdbc.update("""
                INSERT INTO stock_dividend_snapshot
                    (id,stock_code,market,provider,scope_from,scope_to,content_hash,created_at,
                     normalizer_version,amount_basis,date_groups_complete)
                VALUES (1,'VOO','美股','VANGUARD_ISSUER','2025-08-28','2026-12-04',?,'2026-11-16 00:00:00+00',
                        2,'NOMINAL_PER_EX_DATE',true)
                """, SNAPSHOT_HASH);
        for (var row : rows) {
            jdbc.update("""
                    INSERT INTO stock_dividend_snapshot_event
                        (id,snapshot_id,event_key,year,ex_dividend_date,cash_dividend,stock_dividend)
                    VALUES (?,1,?,?,?,?,0)
                    """, row.rowId(), "fixture-event-" + row.rowId(), row.date().getYear(), row.date(), row.cash());
            jdbc.update("""
                    INSERT INTO stock_dividend_history (id,stock_code,market,year,ex_dividend_date,cash_dividend,
                        stock_dividend,source,canonical_date,source_snapshot_id,resolution_status)
                    VALUES (?,'VOO','美股',?,?,?,0,'VANGUARD_ISSUER',?,1,'RESOLVED')
                    """, row.rowId(), row.date().getYear(), row.date(), row.cash(), row.date());
        }
    }
}
