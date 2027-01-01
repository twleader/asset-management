package com.steven.assets.bff.dashboard;

import com.steven.assets.bff.common.LentTrendFixture;
import com.steven.assets.bff.common.SnapshotEnricher;
import com.steven.assets.bff.dashboard.dto.DashboardPanelResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.steven.assets.bff.common.LentTrendFixture.DETAIL;
import static com.steven.assets.bff.common.LentTrendFixture.HISTORY;
import static com.steven.assets.bff.common.LentTrendFixture.LENT;
import static com.steven.assets.bff.common.LentTrendFixture.LIVE;
import static com.steven.assets.bff.common.LentTrendFixture.OLD_DETAIL;
import static com.steven.assets.bff.common.LentTrendFixture.OLD_LENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Task 682、728：儀表板趨勢各列與歷年資產共用同一出借補計。 */
class DashboardTrendLentTest {
    private final LentTrendFixture f = new LentTrendFixture();

    private DashboardPanelResponse trend() {
        WebClient client = f.client();
        return new DashboardPanelService(client, new SnapshotEnricher(client), new DashboardLookthroughService(client),
                Duration.ofSeconds(2), Duration.ofMillis(200)).trend().block(Duration.ofSeconds(3));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> history(DashboardPanelResponse response) {
        return (List<Map<String, Object>>) response.data().get("history");
    }

    private static BigDecimal amount(Map<String, Object> row, String key) {
        return new BigDecimal(String.valueOf(row.get(key)));
    }

    @Test
    void latestRowIncludesConfirmedLoanAndSkipsLiveOverlay() {
        var result = trend();
        assertThat(result.warnings()).isEmpty();
        assertThat(f.calls).containsExactlyInAnyOrder(HISTORY, LENT, DETAIL, OLD_LENT, LIVE);
        var rows = history(result);
        var latest = rows.getLast();
        assertThat(amount(latest, "totalAssets")).isEqualByComparingTo("4200");
        assertThat(amount(latest, "totalStockValue")).isEqualByComparingTo("3700");
        assertThat(amount(latest, "totalTwStockValue")).isEqualByComparingTo("1400");
        assertThat(amount(latest, "totalUsStockValue")).isEqualByComparingTo("2000");
        assertThat(amount(latest, "totalUkStockValue")).isEqualByComparingTo("300");
        assertThat(amount(latest, "lentValue")).isEqualByComparingTo("400");
        assertThat(amount(latest, "totalFundValue").add(amount(latest, "totalStockValue"))).isEqualByComparingTo("4000");
        assertThat(amount(latest, "increase")).isEqualByComparingTo("200");
        assertThat(latest).doesNotContainKey("lentWarning");
        assertThat(rows.getFirst()).doesNotContainKey("lentValue");
    }

    @Test
    void everyLentRowIsIncludedWithoutAFalseIncrease() {
        f.addOldLentRow(14, "2020-01-01");
        var result = trend();
        assertThat(result.warnings()).isEmpty();
        assertThat(history(result)).allSatisfy(row -> {
            assertThat(amount(row, "totalAssets")).isEqualByComparingTo("4200");
            assertThat(amount(row, "lentValue")).isEqualByComparingTo("400");
        });
        assertThat(amount(history(result).getLast(), "increase")).isZero();
    }

    @Test
    void liveOverlayComparesWithTheOldRowIncludingItsLoan() {
        f.addOldLentRow(14, "2020-01-01");
        f.loans.put("positions", List.of());
        var latest = history(trend()).getLast();
        // 即時台股 99999，加存款 200、基金 300，再減前列 4200。
        assertThat(amount(latest, "totalAssets")).isEqualByComparingTo("100499");
        assertThat(amount(latest, "increase")).isEqualByComparingTo("96299");
    }

    @Test
    void severalFailedRowsProduceOneWarning() {
        f.addOldLentRow(14, "2020-01-01");
        f.overrides.put(OLD_LENT, LentTrendFixture.failure(503));
        var oldOnly = trend();
        assertThat(oldOnly.warnings()).containsExactly("LENT_HOLDINGS_UNAVAILABLE");
        assertThat(history(oldOnly).getFirst()).containsEntry("lentWarning", true);
        assertThat(history(oldOnly).getLast()).doesNotContainKey("lentWarning");
        f.overrides.put(LENT, LentTrendFixture.failure(503));
        assertThat(trend().warnings()).containsExactly("LENT_HOLDINGS_UNAVAILABLE");
    }

    @Test
    void singleRowHistoryIsSafe() {
        f.history.removeFirst();
        var latest = history(trend()).getLast();
        assertThat(amount(latest, "totalAssets")).isEqualByComparingTo("4200");
        assertThat(latest).containsEntry("increase", null).containsEntry("increaseRate", null);
    }

    @Test
    void emptyHistoryDoesNoLoanRead() {
        f.history.clear();
        var result = trend();
        assertThat(history(result)).isEmpty();
        assertThat(result.warnings()).isEmpty();
        assertThat(f.calls).containsExactlyInAnyOrder(HISTORY, LIVE);
    }

    @Test
    void noActiveLoanKeepsLiveOverlayWithoutWarning() {
        f.loans.put("positions", List.of());
        var result = trend();
        var latest = history(result).getLast();
        assertThat(result.warnings()).isEmpty();
        assertThat(f.calls).containsExactlyInAnyOrder(HISTORY, LENT, OLD_LENT, LIVE);
        assertThat(latest).doesNotContainKeys("lentValue", "lentWarning");
        assertThat(amount(latest, "totalTwStockValue")).isEqualByComparingTo("99999");
    }

    @Test
    void unconfirmedLoanWarnsAndKeepsLiveOverlay() {
        f.loans.put("editable", false);
        var result = trend();
        var latest = history(result).getLast();
        assertThat(result.warnings()).containsExactly("LENT_HOLDINGS_UNAVAILABLE");
        assertThat(latest).containsEntry("lentWarning", true).doesNotContainKey("lentValue");
        assertThat(amount(latest, "totalTwStockValue")).isEqualByComparingTo("99999");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 503})
    void loanReadTimeoutOrFailureDegradesWithWarning(int code) {
        for (String path : List.of(LENT, DETAIL)) {
            f.overrides.clear();
            f.overrides.put(path, code == 0 ? Mono.<ClientResponse>never() : LentTrendFixture.failure(code));
            var result = trend();
            var latest = history(result).getLast();
            assertThat(result.warnings()).containsExactly("LENT_HOLDINGS_UNAVAILABLE");
            assertThat(latest).containsEntry("lentWarning", true).doesNotContainKey("lentValue");
            assertThat(amount(latest, "totalTwStockValue")).isEqualByComparingTo("99999");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404})
    void loanAccessErrorsArePassedThrough(int code) {
        f.addOldLentRow(14, "2020-01-01");
        for (String path : List.of(LENT, DETAIL, OLD_LENT, OLD_DETAIL)) {
            f.overrides.clear();
            f.overrides.put(path, LentTrendFixture.failure(code));
            assertThatThrownBy(this::trend).isInstanceOfSatisfying(WebClientResponseException.class,
                    error -> assertThat(error.getStatusCode().value()).isEqualTo(code));
        }
    }

    @Test
    void liveFailureWithConfirmedLoanStillUsesLoanTotals() {
        f.overrides.put(LIVE, LentTrendFixture.failure(503));
        var result = trend();
        assertThat(result.warnings()).containsExactly("LIVE_ASSETS_UNAVAILABLE");
        assertThat(amount(history(result).getLast(), "totalAssets")).isEqualByComparingTo("4200");
    }
}
