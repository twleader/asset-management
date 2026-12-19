package com.steven.assets.bff.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.steven.assets.bff.common.LentTrendFixture.DETAIL;
import static com.steven.assets.bff.common.LentTrendFixture.LENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LatestLentHistoryTest {
    private static final Duration BUDGET = Duration.ofMillis(200);
    private final LentTrendFixture f = new LentTrendFixture();

    private List<Map<String, Object>> rows() {
        return SnapshotReads.history(f.client()).block(Duration.ofSeconds(2));
    }

    private Map<String, Object> read(List<Map<String, Object>> history) {
        return LatestLentHistory.read(f.client(), history, BUDGET).block(Duration.ofSeconds(2));
    }

    @Test
    void confirmedLoanReplacesLatestTotalsAndRecomputesRates() {
        var history = rows();
        f.calls.clear();
        var values = read(history);
        assertThat(f.calls).containsExactly(LENT, DETAIL);
        assertThat(LatestLentHistory.apply(history, values)).isTrue();
        assertThat(LatestLentHistory.unavailable(values)).isFalse();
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
        assertThat(LatestLentHistory.apply(history, read(history))).isTrue();
        assertThat((BigDecimal) history.getLast().get("estimatedAnnualDividend")).isEqualByComparingTo("1020");
        assertThat(history.getFirst()).doesNotContainKey("estimatedAnnualDividend");
    }

    @Test
    void singleRowHistoryHasNoPreviousIncrease() {
        f.history.removeFirst();
        var history = rows();
        assertThat(LatestLentHistory.apply(history, read(history))).isTrue();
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
        assertThat(values).isEmpty();
        assertThat(f.calls).containsExactly(LENT);
        assertThat(LatestLentHistory.apply(history, values)).isFalse();
        assertThat(history.getLast()).containsEntry("totalAssets", 3800).doesNotContainKey("lentWarning");
    }

    @Test
    void notEditableOrMissingIdOnlyWarns() {
        f.loans.put("editable", false);
        var values = read(rows());
        assertThat(values).containsOnlyKeys("lentWarning");
        assertThat(LatestLentHistory.unavailable(values)).isTrue();
        List<Map<String, Object>> noId = new ArrayList<>(List.of(new java.util.HashMap<>(Map.of("totalAssets", 1))));
        assertThat(read(noId)).containsEntry("lentWarning", true);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 503})
    void timeoutOrOtherFailureDegradesToWarning(int code) {
        var history = rows();
        for (String path : List.of(LENT, DETAIL)) {
            f.overrides.clear();
            f.overrides.put(path, code == 0 ? Mono.<ClientResponse>never() : LentTrendFixture.failure(code));
            var values = read(history);
            assertThat(LatestLentHistory.unavailable(values)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404})
    void accessErrorsPropagate(int code) {
        var history = rows();
        for (String path : List.of(LENT, DETAIL)) {
            f.overrides.clear();
            f.overrides.put(path, LentTrendFixture.failure(code));
            assertThatThrownBy(() -> read(history)).isInstanceOfSatisfying(WebClientResponseException.class,
                    error -> assertThat(error.getStatusCode().value()).isEqualTo(code));
        }
    }
}
