package com.steven.assets.bff.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.steven.assets.bff.common.LentTrendFixture.DETAIL;
import static com.steven.assets.bff.common.LentTrendFixture.LENT;
import static com.steven.assets.bff.common.LentTrendFixture.OLD_DETAIL;
import static com.steven.assets.bff.common.LentTrendFixture.OLD_LENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LentHistoryTest {
    private static final Duration BUDGET = Duration.ofMillis(200);
    private final LentTrendFixture f = new LentTrendFixture();

    private List<Map<String, Object>> rows() {
        return SnapshotReads.history(f.client()).block(Duration.ofSeconds(2));
    }

    private List<Map<String, Object>> read(List<Map<String, Object>> history) {
        return LentHistory.read(f.client(), history, BUDGET).block(Duration.ofSeconds(2));
    }

    @Test
    void confirmedLoanReplacesLatestTotalsAndRecomputesRates() {
        var history = rows();
        f.calls.clear();
        var values = read(history);
        assertThat(f.calls).containsExactlyInAnyOrder(LENT, DETAIL, OLD_LENT);
        assertThat(LentHistory.apply(history, values)).isTrue();
        assertThat(LentHistory.unavailable(values)).isFalse();
        var latest = history.getLast();
        assertThat(latest).doesNotContainKey("lentWarning")
                .containsEntry("lentValue", new BigDecimal("400"))
                .containsEntry("totalAssets", new BigDecimal("4200"))
                .containsEntry("totalTwStockValue", new BigDecimal("1400"))
                .containsEntry("totalStockValue", new BigDecimal("3700"))
                .containsEntry("increase", new BigDecimal("200"))
                .containsEntry("investmentRate", new BigDecimal("0.952381"));
        assertThat(new BigDecimal(latest.get("totalFundValue").toString())
                .add((BigDecimal) latest.get("totalStockValue"))).isEqualByComparingTo("4000");
        assertThat(history.getFirst()).doesNotContainKey("lentValue").containsEntry("totalAssets", 4000);
    }

    @Test
    void latestAnnualDividendIncludesLentShares() {
        f.position.putAll(Map.of("referenceCashShares", 10, "currentCashShares", 10));
        f.detail.put("stocks", List.of(Map.of("id", 1, "market", "台股", "stockCode", "0050", "brokerId", 41,
                "shares", 10, "investmentCost", 800, "estimatedDividend", 50)));
        f.latest.put("estimatedAnnualDividend", 1000);
        var history = rows();
        assertThat(LentHistory.apply(history, read(history))).isTrue();
        assertThat((BigDecimal) history.getLast().get("estimatedAnnualDividend")).isEqualByComparingTo("1020");
        assertThat(history.getFirst()).doesNotContainKey("estimatedAnnualDividend");
    }

    @Test
    void singleRowHistoryHasNoPreviousIncrease() {
        f.history.removeFirst();
        var history = rows();
        assertThat(LentHistory.apply(history, read(history))).isTrue();
        assertThat(history.getLast()).containsEntry("totalAssets", new BigDecimal("4200"))
                .containsEntry("increase", null).containsEntry("increaseRate", null);
    }

    @Test
    void emptyHistoryAndNoActiveLoanNeedNoSupplement() {
        assertThat(read(new ArrayList<>())).isEmpty();
        assertThat(f.calls).isEmpty();
        f.loans.put("positions", List.of());
        var history = rows();
        f.calls.clear();
        var values = read(history);
        assertThat(values).containsExactly(Map.of(), Map.of());
        assertThat(f.calls).containsExactlyInAnyOrder(LENT, OLD_LENT);
        assertThat(LentHistory.apply(history, values)).isFalse();
        assertThat(history).isEqualTo(rows());
    }

    @Test
    void notEditableOrMissingIdOnlyWarns() {
        f.loans.put("editable", false);
        var values = read(rows());
        assertThat(values).containsExactly(Map.of(), Map.of("lentWarning", true));
        assertThat(LentHistory.unavailable(values)).isTrue();
        assertThat(read(List.of(Map.of("totalAssets", 1), Map.of("totalAssets", 2))))
                .containsExactly(Map.of(), Map.of("lentWarning", true));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 503})
    void timeoutOrOtherFailureDegradesToWarning(int code) {
        var history = rows();
        for (String path : List.of(LENT, DETAIL)) {
            f.overrides.clear();
            f.overrides.put(path, code == 0 ? Mono.<ClientResponse>never() : LentTrendFixture.failure(code));
            var values = read(history);
            assertThat(LentHistory.unavailable(values)).isTrue();
        }
    }

    @Test
    void consecutiveLentRowsShowNoFalseIncrease() {
        f.addOldLentRow(14, "2020-01-01");
        f.history.addFirst(new LinkedHashMap<>(Map.of("id", 13, "snapshotDate", "2019-12-01", "totalAssets", 4000)));
        var history = rows();
        assertThat(LentHistory.apply(history, read(history))).isTrue();
        assertThat(history.get(1)).doesNotContainKey("lentWarning")
                .containsEntry("lentValue", new BigDecimal("400"))
                .containsEntry("totalTwStockValue", new BigDecimal("1400"))
                .containsEntry("totalAssets", new BigDecimal("4200"))
                .containsEntry("increase", new BigDecimal("200"))
                .containsEntry("increaseRate", new BigDecimal("0.050000"))
                .containsEntry("investmentRate", new BigDecimal("0.952381"));
        assertThat((BigDecimal) history.getLast().get("increase")).isZero();
        assertThat((BigDecimal) history.getLast().get("increaseRate")).isZero();
    }

    @Test
    void onlyRowsNextToAnOldLentRowChange() {
        f.loans.put("positions", List.of());
        f.addOldLentRow(14, "2020-01-01");
        f.history.addFirst(new LinkedHashMap<>(Map.of("id", 13, "snapshotDate", "2019-12-01", "totalAssets", 0,
                "increase", 7, "increaseRate", 7, "investmentRate", 7)));
        f.latest.putAll(Map.of("increase", 0, "increaseRate", 0, "investmentRate", 7));
        f.history.get(1).putAll(Map.of("increaseRate", 7));
        var history = rows();
        var untouched = Map.copyOf(history.getFirst());
        assertThat(LentHistory.apply(history, read(history))).isFalse();
        assertThat(history.getFirst()).isEqualTo(untouched);
        assertThat(history.get(1)).containsEntry("increase", new BigDecimal("4200")).containsEntry("increaseRate", null);
        assertThat(history.getLast()).containsEntry("totalAssets", 3800).containsEntry("investmentRate", 7)
                .containsEntry("increase", new BigDecimal("-400"))
                .containsEntry("increaseRate", new BigDecimal("-0.095238"))
                .doesNotContainKeys("lentValue", "lentWarning");
    }

    @Test
    void failedOldRowWarnsOnlyOnItself() {
        f.addOldLentRow(14, "2020-01-01");
        for (String path : List.of(OLD_LENT, OLD_DETAIL)) {
            f.overrides.clear();
            f.overrides.put(path, LentTrendFixture.failure(503));
            var history = rows();
            var values = read(history);
            assertThat(LentHistory.unavailable(values)).isTrue();
            assertThat(LentHistory.apply(history, values)).isTrue();
            assertThat(history.getFirst()).containsEntry("lentWarning", true).containsEntry("totalAssets", 3800)
                    .doesNotContainKeys("lentValue", "increase");
            assertThat(history.getLast()).doesNotContainKey("lentWarning").containsEntry("increase", new BigDecimal("400"));
        }
    }

    /** 20 列中較舊的 12 列永不回應。共用時限到期後保留已完成列，逐列各自計時會遠超過上限。 */
    @Test
    void sharedBudgetKeepsFinishedRowsInOrderAndCancelsTheRest() {
        f.history.removeFirst();
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        for (int id = 101; id <= 119; id++) {
            f.addOldLentRow(id, LocalDate.of(2020, 1, 1).plusDays(id).toString());
            if (id <= 112) f.overrides.put("/api/snapshots/" + id + "/fubon-lent-holdings", Mono.<ClientResponse>never()
                    .doOnSubscribe(ignored -> peak.accumulateAndGet(active.incrementAndGet(), Math::max))
                    .doOnCancel(active::decrementAndGet));
        }
        var history = rows();
        var ids = history.stream().map(row -> row.get("id")).toList();
        var budget = Duration.ofMillis(600);
        long started = System.nanoTime();
        var values = LentHistory.read(f.client(), history, budget).block(Duration.ofSeconds(5));
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(budget.multipliedBy(2));
        assertThat(peak).hasValue(4);
        assertThat(active).hasValue(0);
        assertThat(LentHistory.apply(history, values)).isTrue();
        assertThat(history).extracting(row -> row.get("id")).isEqualTo(ids);
        assertThat(history.subList(0, 12)).allSatisfy(row -> assertThat(row).containsEntry("lentWarning", true)
                .containsEntry("totalAssets", 3800).doesNotContainKey("lentValue"));
        assertThat(history.subList(12, 20)).allSatisfy(row -> assertThat(row).doesNotContainKey("lentWarning")
                .containsEntry("totalAssets", new BigDecimal("4200")));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404})
    void accessErrorsPropagate(int code) {
        f.addOldLentRow(14, "2020-01-01");
        var history = rows();
        for (String path : List.of(LENT, DETAIL, OLD_LENT, OLD_DETAIL)) {
            f.overrides.clear();
            f.overrides.put(path, LentTrendFixture.failure(code));
            assertThatThrownBy(() -> read(history)).isInstanceOfSatisfying(WebClientResponseException.class,
                    error -> assertThat(error.getStatusCode().value()).isEqualTo(code));
        }
    }
}
