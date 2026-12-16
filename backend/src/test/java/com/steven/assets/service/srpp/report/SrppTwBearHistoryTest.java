package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.model.AssetTransaction;
import com.steven.assets.repository.AssetTransactionRepository;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.repository.SrppReportRepository.Base;
import com.steven.assets.repository.SrppReportRepository.BaselineRef;
import com.steven.assets.repository.SrppReportRepository.Scope;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.steven.assets.service.srpp.report.SrppTwBearHistory.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SrppTwBearHistoryTest {
    private static final LocalDate DAY = OPEN.plusDays(7);
    private static final Instant START = Instant.parse("2026-12-16T01:05:01.590483257Z");
    private static final Instant NOW = START.plus(7, ChronoUnit.DAYS);
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final String CURRENT = "a".repeat(64);
    private final AssetTransactionRepository ledger = mock(AssetTransactionRepository.class);
    private final SrppReportRepository reports = mock(SrppReportRepository.class);
    private final SrppTwBearHistory history = new SrppTwBearHistory(ledger, reports);

    private ObjectNode capture() {
        return history.capture(7, DAY, CURRENT, NOW);
    }

    private BaselineRef baseline(int minute, int snapshot, boolean priced, String defect) {
        Instant at = START.plusSeconds(minute * 60L);
        String model = "{\"model\":1}";
        ObjectNode manifest = J.objectNode();
        manifest.putObject("files").put("assumptions/model_inputs.json", SrppJcs.sha256Hex(model));
        String bundle = SrppJcs.hash(manifest);
        manifest.put("POLICY_BUNDLE_SHA256", bundle);
        ObjectNode input = J.objectNode().put("ownerUserId", defect.equals("owner") ? 8 : 7)
                .put("tradingDate", OPEN.toString()).put("slot", "09:05").put("capturedAt", at.toString());
        input.putObject("authority").put("calculatorVersion", "test")
                .put("modelInputsSha256", SrppJcs.sha256Hex(model))
                .put("policyManifestSha256", SrppJcs.sha256Hex(manifest.toString()));
        ObjectNode sources = input.putObject("sources");
        sources.putObject("policy").put("bundleHash", bundle).put("rawManifestBytes", manifest.toString())
                .put("rawModelBytes", defect.equals("model") ? "{}" : model);
        sources.putObject("swagger").put("sha256", CURRENT);
        ObjectNode assets = sources.putObject("assets").put("generatedAt", at.toString()).put("targetPriceComplete", priced);
        assets.putObject("snapshot").put("id", snapshot).put("snapshotDate", OPEN.toString()).putArray("stocks");
        assets.putObject("liveAssets").put("snapshotId", snapshot).put("snapshotDate", OPEN.toString()).putArray("stocks");
        sources.putObject("report-reservations").put("ownerUserId", 7).put("tradingDate", OPEN.toString())
                .put("policyBundleSha256", bundle);
        sources.putArray("ledger");
        sources.putObject("fx");
        sources.putObject("subaccounts");
        sources.putObject("classifications");
        sources.putObject(KEY).put("historical", true);
        ObjectNode vector = J.objectNode();
        sources.fields().forEachRemaining(e -> vector.putObject(e.getKey()).put("sourceId", e.getKey())
                .put("validation", "VERIFIED").put("coverage", "COMPLETE")
                .put("sha256", SrppJcs.hash(e.getValue())).put("capturedAt", at.toString()));
        if (defect.equals("receipt")) assets.put("extra", "unsealed");
        ObjectNode seal = J.objectNode();
        seal.set("input", input);
        seal.set("sourceVector", vector);
        seal.putArray("modules");
        var ref = new BaselineRef(7, OPEN, UUID.randomUUID(), defect.equals("seal") ? CURRENT : SrppJcs.hash(seal));
        Scope scope = new Scope(7, OPEN, "09:05", bundle, CURRENT, "test");
        Instant db = at.truncatedTo(ChronoUnit.MICROS);
        Base base = new Base(ref.id(), scope, defect.equals("fingerprint") ? CURRENT : SrppReportFingerprint.hash(input, vector),
                defect.equals("clock") ? db.plusSeconds(1) : db, db, snapshot, UUID.randomUUID(),
                input.toString(), vector.toString(), "[]", ref.hash(), db);
        when(reports.baselineBody(ref)).thenReturn(Optional.of(base));
        return ref;
    }

    private AssetTransaction trade(long id, LocalDate day, String notes) {
        return AssetTransaction.builder().id(id).ownerUserId(7L).tradeDate(day).assetCode("00919")
                .market("台股").assetType("股票").transactionType("買").channel("甲").currency("TWD")
                .shares(BigDecimal.TEN).price(BigDecimal.valueOf(25)).amount(BigDecimal.valueOf(250))
                .fee(BigDecimal.ONE).notes(notes).source("MANUAL").build();
    }

    @Test void earliestCompleteBaseIsPinnedAndOnlyTradesAreUpdatedAcrossWeeks() {
        var first = baseline(0, 15, false, "");
        var complete = baseline(1, 15, true, "");
        var later = baseline(2, 15, true, "");
        when(reports.openingBases(7, OPEN)).thenReturn(List.of(first, complete, later));
        when(ledger.findTwBearTrades(7, OPEN, DAY)).thenReturn(List.of());
        ObjectNode empty = capture();
        assertThat(empty.path("coverage").asText()).isEqualTo("COMPLETE");
        assertThat(empty.at("/transactions/count").asInt()).isZero();
        assertThat(empty.at("/opening/baseId").asText()).isEqualTo(complete.id().toString());
        assertThat(empty.at("/opening/policyBundleSha256").asText()).isNotEqualTo(CURRENT);
        assertThat(empty.at("/opening/sources").has(KEY)).isFalse();
        assertThat(empty.at("/opening/sources").size()).isEqualTo(6);
        ((ObjectNode) empty.path("opening")).put("baseId", "changed");
        var firstLeg = trade(1, OPEN, "逢低買進，補足庫存。(Codex 意見，依 00919 標的與補庫存用途，推定占用本輪台股熊市第 1 批。)");
        var secondLeg = trade(2, OPEN, "定期定額");
        var thirdLeg = trade(3, DAY, "熊市");
        when(ledger.findTwBearTrades(7, OPEN, DAY)).thenReturn(List.of(firstLeg, secondLeg, thirdLeg));
        ObjectNode current = capture();
        assertThat(current.at("/opening/baseId").asText()).isEqualTo(complete.id().toString());
        assertThat(current.at("/transactions/count").asInt()).isEqualTo(3);
        assertThat(current.at("/transactions/start").asText()).isEqualTo(OPEN.toString());
        assertThat(current.at("/transactions/end").asText()).isEqualTo(DAY.toString());
        assertThat(current.at("/transactions/rows/0/tag").asText()).isEqualTo("STANDARD");
        assertThat(current.at("/transactions/rows/1/tag").asText()).isEqualTo("DCA");
        assertThat(current.at("/transactions/rows/2/tag").asText()).isEqualTo("BEAR");
        assertThat(current.toString()).doesNotContain("notes", "Codex", "逢低買進");
        verify(reports).baselineBody(first);
        verify(reports).baselineBody(complete);
        verify(reports, never()).baselineBody(later);
    }

    @Test void invalidEarlierBaseCannotBeSkippedOrEraseTrades() {
        for (String defect : List.of("owner", "clock", "model", "receipt", "seal", "fingerprint")) {
            var first = baseline(0, 15, false, defect);
            var later = baseline(1, 15, true, "");
            when(reports.openingBases(7, OPEN)).thenReturn(List.of(first, later));
            ObjectNode result = capture();
            assertThat(result.path("coverage").asText()).as(defect).isEqualTo("PARTIAL");
            assertThat(result.has("opening")).isFalse();
            assertThat(result.has("transactions")).isTrue();
            verify(reports, never()).baselineBody(later);
        }
    }

    @Test void changedSnapshotAndFutureOpeningFailClosed() {
        var first = baseline(0, 15, false, "");
        var second = baseline(1, 16, true, "");
        when(reports.openingBases(7, OPEN)).thenReturn(List.of(first, second));
        assertThat(capture().has("opening")).isFalse();
        when(reports.openingBases(7, OPEN)).thenReturn(List.of(second));
        assertThat(capture().has("opening")).isTrue();
        assertThat(history.capture(7, OPEN, CURRENT, START).has("opening")).isFalse();
    }

    @Test void missingOrContradictoryBookNeverCountsAsZero() {
        var full = baseline(0, 15, true, "");
        when(reports.openingBases(7, OPEN)).thenReturn(List.of(full));
        var foreign = trade(1, DAY, null);
        foreign.setOwnerUserId(8L);
        for (var row : List.of(foreign, trade(1, OPEN.minusDays(1), null), trade(1, DAY.plusDays(1), null))) {
            when(ledger.findTwBearTrades(7, OPEN, DAY)).thenReturn(List.of(row));
            assertThat(capture().has("transactions")).isFalse();
        }
        var a = trade(1, DAY, null);
        var b = trade(2, DAY, null);
        a.setBrokerFilledNo("same");
        b.setBrokerFilledNo("same");
        when(ledger.findTwBearTrades(7, OPEN, DAY)).thenReturn(List.of(a, b));
        assertThat(capture().has("transactions")).isFalse();
        when(ledger.findTwBearTrades(7, OPEN, DAY)).thenThrow(new IllegalStateException("missing"));
        ObjectNode result = capture();
        assertThat(result.has("opening")).isTrue();
        assertThat(result.has("transactions")).isFalse();
        assertThat(result.path("coverage").asText()).isEqualTo("PARTIAL");
    }

    @Test void onlyLastAssistantSuffixIsCommentary() {
        assertThat(tag("定期定額(Codex 意見，熊市)")).isEqualTo("DCA");
        assertThat(tag("逢低買進(短線操作)")).isEqualTo("SHORT");
        assertThat(tag("逢低買進(Codex 意見，熊市)明示定期")).isEqualTo("AMBIGUOUS");
        assertThat(tag("熊市定期定額")).isEqualTo("AMBIGUOUS");
        assertThat(tag("[SRPP:OTHER_ALLOCATION]")).isEqualTo("OTHER");
        assertThat(tag("[SRPP:UNKNOWN]")).isEqualTo("AMBIGUOUS");
        assertThat(tag(null)).isEqualTo("STANDARD");
    }

    @Test void evidenceOnlyDuringTheConfirmedCycleRange() {
        assertThat(applies(OPEN.minusDays(1))).isFalse();
        assertThat(applies(OPEN)).isTrue();
        assertThat(applies(LocalDate.of(2028, 10, 6))).isTrue();
        assertThat(applies(LocalDate.of(2028, 10, 7))).isFalse();
    }
}
