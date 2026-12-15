package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.AssetTransaction;
import com.steven.assets.repository.AssetTransactionRepository;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.repository.SrppReportRepository.*;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static com.steven.assets.service.srpp.report.SrppStrategyAccountCapture.*;
import static com.steven.assets.service.srpp.report.SrppStrategyAccountRules.accounts;
import static com.steven.assets.service.srpp.report.SrppStrategyAccountRules.enabled;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SrppStrategyAccountCaptureTest {
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final LocalDate DAY = BASELINE.plusDays(7);
    private static final String HASH = "b".repeat(64);
    private final AssetTransactionRepository ledger = mock(AssetTransactionRepository.class);
    private final SrppReportRepository reports = mock(SrppReportRepository.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    @TempDir Path directory;

    private SrppStrategyAccountCapture component(String path) {
        when(manager.getTransaction(any())).thenAnswer(invocation -> {
            TransactionDefinition tx = invocation.getArgument(0);
            assertThat(tx.isReadOnly()).isTrue();
            assertThat(tx.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return new SimpleTransactionStatus();
        });
        return new SrppStrategyAccountCapture(ledger, reports, manager, path);
    }

    private static ObjectNode assets(LocalDate day, String code, String shares) {
        ObjectNode assets = J.objectNode().put("ownerUserId", 7);
        assets.putObject("snapshot").put("id", 9).put("snapshotDate", day.toString())
                .putArray("stocks").addObject().put("id", 5).put("stockCode", code).put("market", "台股")
                .put("shares", shares).put("brokerId", 8).put("brokerDisplayName", "國泰證券").put("currency", "TWD");
        assets.putObject("liveAssets").put("snapshotId", 9).put("snapshotDate", day.toString())
                .putArray("stocks").addObject().put("holdingId", 5).put("stockCode", code).put("market", "台股")
                .put("shares", shares);
        return assets;
    }

    private static AssetTransaction trade(long id, String code, String side, String notes) {
        return AssetTransaction.builder().ownerUserId(7L).id(id).tradeDate(DAY.minusDays(1)).transactionType(side)
                .assetCode(code).assetType("股票").market("台股").channel("國泰證券").currency("TWD")
                .shares(BigDecimal.valueOf(100)).price(BigDecimal.valueOf(20)).amount(BigDecimal.valueOf(2000))
                .fee(BigDecimal.ONE).source("MANUAL").notes(notes).build();
    }

    private static ObjectNode model() {
        ObjectNode m = J.objectNode();
        ObjectNode ex = m.putObject("execution_policy");
        ex.putObject("cathay_us_funding_planning").put("enabled", true).put("settlement_currency", "TWD")
                .put("report_candidates_are_reservations", false);
        ex.putObject("self_managed_funding_d238").put("enabled", true).put("d218_stage_budget_required", false)
                .put("pending_orders_never_required_all_legs_d239", true);
        ex.putObject("zero_target_high_zone_exit_d236").put("enabled", true).put("effective_date", BASELINE.toString());
        m.putObject("zero_target_do_not_rebuy").putArray("zero_target").add("2891").add("GOOGL");
        return m;
    }

    @Test void reportIdentityRequiresOneUnambiguousBrokerAndReconciledHolding() {
        ObjectNode assets = assets(DAY, "00865B", "1000");
        ObjectNode accounts = accounts(7, assets);
        assertThat(accounts.size()).isEqualTo(2);
        for (String name : List.of("CORE_D215", "CORE_D226_BUY")) {
            JsonNode account = accounts.path(name);
            assertThat(account.path("tradeAuthorization").asBoolean(true)).isFalse();
            assertThat(account.path("holdings").get(0).path("symbol").asText()).isEqualTo("00865B");
            assertThat(account.path("scope").asText()).isEqualTo("REPORT_ONLY_OWNER_BROKER");
        }
        assertThatThrownBy(() -> accounts(8, assets)).isInstanceOf(IllegalArgumentException.class);
        ObjectNode live = (ObjectNode) assets.at("/liveAssets/stocks/0");
        live.put("shares", "1001");
        assertThatThrownBy(() -> accounts(7, assets)).isInstanceOf(IllegalArgumentException.class);
        live.put("shares", "1000");
        ((ArrayNode) assets.at("/snapshot/stocks")).add(((ObjectNode) assets.at("/snapshot/stocks/0")).deepCopy()
                .put("id", 6).put("brokerId", 19));
        ((ArrayNode) assets.at("/liveAssets/stocks")).add(live.deepCopy().put("holdingId", 6));
        assertThatThrownBy(() -> accounts(7, assets)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> accounts(7, assets(DAY, "00865B", "0"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(enabled(model())).isTrue();
        ObjectNode old = model();
        old.withObject("execution_policy").withObject("cathay_us_funding_planning").remove("settlement_currency");
        assertThat(enabled(old)).isFalse();
    }

    private ObjectNode file() {
        ObjectNode file = J.objectNode().put("schemaVersion", 1).put("ownerUserId", 7)
                .put("planId", SrppNamedCashBuyBudget.PLAN_ID);
        file.putArray("rows").addObject().put("id", 10).put("tradeDate", DAY.minusDays(1).toString())
                .put("channel", "國泰證券").put("shares", "100").put("price", "20.000")
                .put("amount", "2000").put("fee", "1").put("source", "MANUAL").put("attribution", "OTHER_ALLOCATION");
        return file;
    }

    @Test void explicitOtherAllocationAndSaleDoNotConsumeOrReplenishThePlan() throws Exception {
        Path path = Files.writeString(directory.resolve("test.json"), file().toString());
        var capture = component(path.toString());
        when(ledger.findSatelliteBuildRows(7L, List.of("00881"), START, DAY)).thenReturn(List.of(
                trade(10, "00881", "買", "unrelated private note"), trade(12, "00881", "買", "[SRPP:D223_PLAN]"),
                trade(13, "00881", "賣", null), trade(14, "00881", "買", "[SRPP:OTHER_ALLOCATION]")));
        ObjectNode topup = capture.topup(7, DAY, assets(DAY, "00865B", "1000"), HASH);
        JsonNode plan = topup.path("namedCashRotation");
        assertThat(topup.path("coverage").asText()).isEqualTo("COMPLETE");
        assertThat(plan.path("attributionSha256").asText()).isEqualTo(SrppJcs.hash(file()));
        assertThat(plan.toString()).doesNotContain("unrelated private note");
        assertThat(plan.path("attributedBuys").size()).isEqualTo(3);
        assertThat(plan.at("/fills/rows").size()).isEqualTo(1);
        ObjectNode cfg = J.objectNode().put("enabled", true).put("plan_id", SrppNamedCashBuyBudget.PLAN_ID)
                .put("effective_date", START.toString()).put("total_buy_budget_twd", 400000)
                .put("budget_includes_pending_orders", false).put("budget_includes_buy_fees", true)
                .put("budget_includes_immutable_reservations", true).put("reset_budget_automatically", false);
        ObjectNode reservations = J.objectNode().put("verified", true).put("status", "VERIFIED").put("coverage", "COMPLETE");
        reservations.putArray("rows").addObject().put("reservationId", "test").put("market", "台股").put("symbol", "00881")
                .put("action", "BUY").put("status", "ACTIVE").put("strategy", SrppNamedCashBuyBudget.STRATEGY)
                .put("amount", "5000").put("fees", "7").put("currency", "TWD");
        JsonNode result = SrppNamedCashBuyBudget.evaluate(cfg, plan, null, reservations, DAY, true);
        assertThat(result.path("status").asText()).isEqualTo("PASS");
        assertThat(result.path("usedTwd").asText()).isEqualTo("2001");
        assertThat(result.path("remainingTwd").asText()).isEqualTo("392992");
    }

    @Test void invalidFileOrConflictingNotesNeverInvalidateIndependentAccount() throws Exception {
        Path path = directory.resolve("test.json");
        var capture = component(path.toString());
        var trade = trade(10, "00881", "買", null);
        when(ledger.findSatelliteBuildRows(7L, List.of("00881"), START, DAY)).thenReturn(List.of(trade));
        ObjectNode extra = file(), duplicate = file(), wrongFee = file();
        ((ObjectNode) extra.at("/rows/0")).put("unknown", "value");
        ((ArrayNode) duplicate.path("rows")).add(duplicate.at("/rows/0").deepCopy());
        ((ObjectNode) wrongFee.at("/rows/0")).put("fee", "0");
        for (String bad : List.of(extra.toString(), duplicate.toString(), wrongFee.toString(), file().put("ownerUserId", 9).toString(),
                file().put("planId", "unknown").toString(), file().toString() + "{}", "{\"a\":1,\"a\":2}")) {
            Files.writeString(path, bad);
            ObjectNode topup = capture.topup(7, DAY, assets(DAY, "00865B", "1000"), HASH);
            assertThat(topup.path("coverage").asText()).isEqualTo("PARTIAL");
            assertThat(topup.at("/executionAccounts/CORE_D215/verified").asBoolean()).isTrue();
            assertThat(topup.at("/namedCashRotation/verified").asBoolean()).isFalse();
        }
        Files.writeString(path, file().toString());
        trade.setNotes("[SRPP:D223_PLAN]");
        assertThat(capture.topup(7, DAY, assets(DAY,"00865B","1000"), HASH).at("/namedCashRotation/verified").asBoolean()).isFalse();
    }

    @Test void unclassifiedNewBuysAndFailedReadsDoNotProduceZeroBudgetUse() {
        var capture = component("");
        var tx = trade(10, "00881", "買", "逢低買進");
        when(ledger.findSatelliteBuildRows(7L, List.of("00881"), START, DAY)).thenReturn(List.of(tx))
                .thenThrow(new IllegalStateException("unavailable"));
        for (int i = 0; i < 2; i++) {
            var state = capture.topup(7, DAY, assets(DAY, "00865B", "1000"), HASH);
            assertThat(state.at("/executionAccounts/CORE_D215/verified").asBoolean()).isTrue();
            assertThat(state.at("/namedCashRotation/fills").isMissingNode()).isTrue();
        }
        verify(manager).rollback(any());
    }

    private BaselineRef baseline(boolean corrupt) {
        ObjectNode input = J.objectNode().put("ownerUserId", 7).put("tradingDate", BASELINE.toString());
        ObjectNode historical = assets(BASELINE, "2891", "300");
        input.putObject("sources").set("assets", historical);
        ObjectNode vector = J.objectNode();
        vector.putObject("assets").put("sourceId", "assets").put("validation", "VERIFIED")
                .put("coverage", "COMPLETE").put("sha256", SrppJcs.hash(historical));
        ObjectNode seal = J.objectNode();
        seal.set("input", input);
        seal.set("sourceVector", vector);
        seal.putArray("modules");
        var ref = new BaselineRef(7, BASELINE, UUID.randomUUID(), corrupt ? HASH : SrppJcs.hash(seal));
        Scope scope = new Scope(7, BASELINE, "09:05", HASH, HASH, "test");
        var base = new Base(ref.id(), scope, SrppReportFingerprint.hash(input, vector), Instant.EPOCH,
                Instant.EPOCH, 9, UUID.randomUUID(), input.toString(), vector.toString(), "[]", ref.hash(), Instant.EPOCH);
        when(reports.firstBase(7, BASELINE)).thenReturn(Optional.of(ref));
        when(reports.baselineBody(ref)).thenReturn(Optional.of(base));
        return ref;
    }

    @Test void firstImmutableProjectionIsCachedButLedgerIsAlwaysRechecked() {
        var capture = component("");
        var ref = baseline(false);
        var buy = trade(11, "2891", "買", null);
        when(ledger.findSatelliteBuildRows(7L, Set.of("2891","GOOGL"), BASELINE, DAY)).thenReturn(List.of(buy));
        JsonNode state = capture.exitState(7, DAY, model(), assets(DAY, "2891", "400"), HASH);
        assertThat(state.path("coverage").asText()).isEqualTo("PARTIAL");
        assertThat(state.path("verified").asBoolean()).isFalse();
        JsonNode p = state.at("/positions/0");
        assertThat(p.path("ledgerReconciled").asBoolean()).as(state.toString()).isTrue();
        assertThat(p.path("baselineShares").asText()).isEqualTo("300");
        assertThat(p.path("boughtShares").asText()).isEqualTo("100");
        assertThat(p.path("sellCount").asInt(-1)).isZero();
        assertThat(p.path("batchStatus").asText()).isEqualTo("UNVERIFIED");
        assertThat(state.has("plans")).isFalse();
        for (String count : List.of("300", "400")) {
            if ("400".equals(count)) buy.setTradeDate(BASELINE);
            JsonNode changed = capture.exitState(7, DAY, model(), assets(DAY, "2891", count), HASH).at("/positions/0");
            assertThat(changed.path("ledgerReconciled").asBoolean()).isFalse();
            assertThat(changed.path("sellCount").isNull()).isTrue();
        }
        verify(reports, times(3)).firstBase(7, BASELINE);
        verify(reports).baselineBody(ref);
        verify(ledger, times(3)).findSatelliteBuildRows(7L, Set.of("2891","GOOGL"), BASELINE, DAY);
    }

    @Test void neverSubstituteCurrentSharesForCorruptHistory() {
        var capture = component("");
        baseline(true);
        var state = capture.exitState(7, DAY, model(), assets(DAY, "2891", "400"), HASH);
        assertThat(state.at("/positions/0/baselineShares").isNull()).isTrue();
        assertThat(state.at("/positions/0/sellCount").isNull()).isTrue();
        assertThat(state.at("/positions/0/currentShares").asText()).isEqualTo("400");
        verifyNoInteractions(ledger);
    }
}
