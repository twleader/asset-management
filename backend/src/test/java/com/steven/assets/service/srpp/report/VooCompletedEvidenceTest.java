package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.service.DistributionAdjustedPriceService;
import com.steven.assets.service.MarketDataService;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static com.steven.assets.service.srpp.report.VooCompletedEvidence.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

public class VooCompletedEvidenceTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    public static final Instant CUTOFF = Instant.parse("2026-12-07T01:05:00Z");
    static final Instant CAPTURED = Instant.parse("2026-12-04T23:07:00Z");
    static final LocalDate COMPLETED = LocalDate.parse("2026-12-04");
    private static final MarketDataService CALENDAR_SERVICE = mock(MarketDataService.class,
            org.mockito.Answers.CALLS_REAL_METHODS);
    private static final VooCompletedEvidenceReader READER = new VooCompletedEvidenceReader(null, CALENDAR_SERVICE);

    @Test
    void calendarUsesConservativeNewYorkBoundaryAndOfficialFullDayClosures() {
        List<LocalDate> sessions = READER.requiredSessions(CUTOFF);
        assertThat(sessions).hasSize(320).endsWith(COMPLETED)
                .doesNotContain(LocalDate.parse("2026-05-25"), LocalDate.parse("2026-11-26"));
        assertThat(READER.requiredSessions(Instant.parse("2026-11-27T22:59:59Z")).getLast())
                .isEqualTo(LocalDate.parse("2026-11-25"));
        assertThat(READER.requiredSessions(Instant.parse("2026-11-27T23:00:00Z")).getLast())
                .isEqualTo(LocalDate.parse("2026-11-27"));
        assertThat(CALENDAR_SERVICE.isTradingDayCachedOnly(MARKET, LocalDate.parse("2025-01-09")))
                .contains(false);
    }

    @Test
    void verifiedReceiptIsImmutableAndExactCashFactorDoesNotChangeTerminalOrVolume() {
        VooCompletedEvidence receipt = fixtureReceipt();
        assertThat(receipt.quote().quoteStatus()).isEqualTo("VERIFIED_CLOSE");
        assertThat(receipt.quote().price()).isEqualByComparingTo("669.37");
        var raw = receipt.rawRowsAsc();
        raw.getLast().setClosePrice(BigDecimal.ZERO);
        assertThat(receipt.rawRowsAsc().getLast().getClosePrice()).isEqualByComparingTo("669.37");
        var adjusted = new DistributionAdjustedPriceService().adjustVerifiedVoo(receipt);
        assertThat(adjusted.appliedEventDates()).containsExactly(receipt.sessions().get(SESSION_COUNT - 220));
        assertThat(adjusted.rowsDesc().getFirst().getClosePrice()).isEqualByComparingTo("669.37");
        assertThat(adjusted.rowsDesc().getLast().getClosePrice()).isEqualByComparingTo("665.59590012");
        assertThat(adjusted.rowsDesc().getLast().getVolume()).isEqualTo(100_001);
    }

    @Test
    void rejectsTamperedBytesIncompleteDatesFutureCaptureAndWrongIdentity() {
        Fixture fixture = fixture(CUTOFF);
        var incomplete = fixture.body().deepCopy();
        incomplete.withArray("bars").remove(1);
        assertThatThrownBy(() -> read(fixture, incomplete, CAPTURED)).hasMessage(INVALID);
        var duplicate = fixture.body().deepCopy();
        ((ObjectNode) duplicate.withArray("bars").get(1)).put("date", fixture.sessions().getFirst().toString());
        assertThatThrownBy(() -> read(fixture, duplicate, CAPTURED)).hasMessage(INVALID);
        assertThatThrownBy(() -> read(fixture, fixture.body().deepCopy().put("currency", "TWD"), CAPTURED))
                .hasMessage(INVALID);
        assertThatThrownBy(() -> read(fixture, fixture.body().deepCopy().put("symbol", "VO"), CAPTURED))
                .hasMessage(INVALID);
        assertThatThrownBy(() -> read(fixture, fixture.body().deepCopy().put("completedDate", "2026-12-03"), CAPTURED))
                .hasMessage(INVALID);
        assertThatThrownBy(() -> read(fixture, fixture.body(), CUTOFF.plusSeconds(1))).hasMessage(INVALID);
        assertThatThrownBy(() -> read(fixture, fixture.body(), CAPTURED.minusSeconds(421))).hasMessage(INVALID);
        String original = fixture.raw().toString();
        String canonical = SrppJcs.canonicalize(fixture.body());
        assertThatThrownBy(() -> verify(CAPTURED, CUTOFF, fixture.sessions(), canonical + " ",
                hash(canonical + " "), original, hash(original))).hasMessage(INVALID);
        fixture.raw().withObjectProperty("yahoo").put("bodyBase64", "e30=");
        String mutated = fixture.raw().toString();
        assertThatThrownBy(() -> verify(CAPTURED, CUTOFF, fixture.sessions(), canonical,
                hash(canonical), mutated, hash(original))).hasMessage(INVALID);
        assertThatThrownBy(() -> read(fixture, fixture.body(), CAPTURED)).hasMessage(INVALID);
    }

    public static VooCompletedEvidence fixtureReceipt() {
        Fixture fixture = fixture(CUTOFF);
        return read(fixture, fixture.body(), CAPTURED);
    }

    public static VooCompletedEvidence archivedReceipt() throws IOException {
        Path source = Path.of(System.getProperty("t652.archiveReceiptDir"));
        String body = Files.readString(source.resolve("evidence.json"));
        String raw = Files.readString(source.resolve("raw-sources.json"));
        return verify(Instant.parse("2026-12-04T23:01:00Z"), CUTOFF, READER.requiredSessions(CUTOFF),
                body, hash(body), raw, hash(raw));
    }

    private static VooCompletedEvidence read(Fixture f, ObjectNode body, Instant capturedAt) {
        String exact = SrppJcs.canonicalize(body);
        return verify(capturedAt, CUTOFF, f.sessions(), exact, hash(exact), f.raw().toString(), hash(f.raw().toString()));
    }

    record Fixture(List<LocalDate> sessions, ObjectNode body, ObjectNode raw) {}

    static Fixture fixture(Instant cutoff) {
        List<LocalDate> sessions = READER.requiredSessions(cutoff);
        LocalDate first = sessions.getFirst(), target = sessions.getLast();
        var body = JSON.objectNode().put("schemaVersion", 1).put("calendarVersion", CALENDAR).put("symbol", SYMBOL)
                .put("market", MARKET).put("currency", "USD").put("completedDate", target.toString());
        var bars = body.putArray("bars");
        for (LocalDate date : sessions) {
            bars.addObject().put("date", date.toString()).put("open", "666.7").put("high", "675")
                    .put("low", "660").put("close", "669.37").put("volume", 100_001);
        }
        body.putArray("cashEvents").addObject().put("date", sessions.get(SESSION_COUNT - 220).toString()).put("cash", "3.7955")
                .put("dividendRowId", 3).put("sourceSnapshotId", 4).put("source", "VANGUARD_ISSUER")
                .put("sourceSnapshotSha256", "a".repeat(64));
        String vanguard = "https://advisors.vanguard.com/investments/products/api/funds/0968";
        var hashes = body.putObject("sourceSha256");
        ObjectNode raw = JSON.objectNode();
        Map.of("yahoo", "https://query2.finance.yahoo.com/v8/finance/chart/VOO?period1="
                        + first.atStartOfDay(NEW_YORK).toEpochSecond() + "&period2=" + target.plusDays(1).atStartOfDay(NEW_YORK).toEpochSecond()
                        + "&interval=1d&events=div%2Csplits",
                "nasdaq", "https://api.nasdaq.com/api/quote/VOO/historical?assetclass=etf&fromdate=" + first
                        + "&todate=" + target + "&limit=" + SESSION_COUNT,
                "finmind", "https://api.finmindtrade.com/api/v4/data?dataset=USStockPrice&data_id=VOO&start_date="
                        + target + "&end_date=" + target,
                "vanguardIdentity", vanguard, "vanguardProfile", vanguard + "/profile",
                "vanguardDistributions", vanguard + "/pricing/distributions?hasDistributionYield=false")
                .forEach((key, url) -> {
                    String bytes = JSON.objectNode().put("fixtureSource", key).toString();
                    String sha = hash(bytes);
                    raw.putObject(key).put("url", url).put("sha256", sha)
                            .put("bodyBase64", Base64.getEncoder().encodeToString(bytes.getBytes(StandardCharsets.UTF_8)));
                    hashes.put(key, sha);
                });
        return new Fixture(sessions, body, raw);
    }
}
