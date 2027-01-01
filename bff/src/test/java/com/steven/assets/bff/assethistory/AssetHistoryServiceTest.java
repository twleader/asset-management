package com.steven.assets.bff.assethistory;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssetHistoryServiceTest {
    private static final String HISTORY = "/api/snapshots/history";
    private static final String DETAIL = "/api/snapshots/15";
    private static final String LENT = DETAIL + "/fubon-lent-holdings";
    private static final String OLD_DETAIL = "/api/snapshots/14";
    private static final String OLD_LENT = OLD_DETAIL + "/fubon-lent-holdings";
    private static final String LIVE = "/api/market-data/live-assets";
    private static final String TODAY = LocalDate.now(ZoneId.of("Asia/Taipei")).toString();
    private static final ObjectMapper JSON = new ObjectMapper();
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Map<String, Object> basis = new LinkedHashMap<>(Map.ofEntries(
            Map.entry("totalAssets", 12100), Map.entry("totalStockValue", 11100),
            Map.entry("totalTwStockValue", 10800), Map.entry("totalUsStockValue", 200), Map.entry("totalUkStockValue", 100),
            Map.entry("cashValue", 900), Map.entry("totalTwdDeposit", 800), Map.entry("totalUsdDeposit", 100),
            Map.entry("totalDeposit", 900), Map.entry("totalFundValue", 100), Map.entry("bondValue", 10800),
            Map.entry("bondShortValue", 0), Map.entry("bondMidValue", 0), Map.entry("bondLongValue", 10800),
            Map.entry("stockValue", 400), Map.entry("growthValue", 300), Map.entry("incomeValue", 100)));
    private final Map<String, Object> latest = new LinkedHashMap<>(basis);
    private final Map<String, Object> detail = new LinkedHashMap<>(basis);
    private final Map<String, Object> bond = new LinkedHashMap<>(Map.ofEntries(
            Map.entry("brokerId", 41), Map.entry("stockCode", "00AAB"),
            Map.entry("assetClass", "BOND"), Map.entry("bondTerm", "LONG"),
            Map.entry("referenceCashShares", 200), Map.entry("currentCashShares", 200), Map.entry("lentShares", 300),
            Map.entry("undeductedShares", 0), Map.entry("effectiveLentShares", 300),
            Map.entry("requiresReconfirmation", false), Map.entry("estimatedValue", 12000)));
    private final Map<String, Object> equity = Map.ofEntries(
            Map.entry("brokerId", 41), Map.entry("stockCode", "ZZZ"),
            Map.entry("assetClass", "STOCK"), Map.entry("stockStyle", "INCOME"),
            Map.entry("referenceCashShares", 0), Map.entry("currentCashShares", 0), Map.entry("lentShares", 1),
            Map.entry("undeductedShares", 0), Map.entry("effectiveLentShares", 1),
            Map.entry("requiresReconfirmation", false), Map.entry("estimatedValue", new BigDecimal("1700.11")));
    private final Map<String, Object> loans = new LinkedHashMap<>(Map.of(
            "snapshotId", 15, "snapshotDate", TODAY, "editable", true,
            "positions", List.of(bond, equity), "assetClassBasis", basis));
    private final List<Map<String, Object>> history = new ArrayList<>();
    private final Map<String, Object> live = Map.of("snapshotId", 15, "snapshotDate", TODAY,
            "stocks", List.of(Map.of("market", "台股", "liveValue", 99999)));
    private final Map<String, Object> oldBodies = new LinkedHashMap<>();
    private String failurePath;
    private int status;

    AssetHistoryServiceTest() {
        latest.putAll(Map.of("id", 15, "snapshotDate", TODAY, "increase", 400, "increaseRate", 0.03, "investmentRate", 0.91));
        detail.putAll(Map.of("id", 15, "snapshotDate", TODAY, "stocks", List.of(
                Map.of("id", 31, "stockCode", "00AAB", "market", "台股", "brokerId", 41, "shares", 200),
                Map.of("id", 32, "stockCode", "00AAB", "market", "台股", "brokerId", 42, "shares", 70))));
        history.add(Map.of("id", 13, "snapshotDate", "2020-01-01", "totalAssets", 11000));
        history.add(Map.of("id", 14, "snapshotDate", "2020-02-01", "totalAssets", 11700));
        history.add(latest);
    }

    private static Map<String, Object> noLoans(int id, String date) {
        return Map.of("snapshotId", id, "snapshotDate", date, "editable", false, "positions", List.of());
    }

    /** 快照 14 與最新快照同額且同樣有出借 13700.11，讀取時不可編輯。 */
    private void lendOnOldRow() {
        var identity = Map.of("id", 14, "snapshotDate", "2020-02-01");
        var row = new LinkedHashMap<>(basis);
        row.putAll(identity);
        history.set(1, row);
        var oldDetail = new LinkedHashMap<>(detail);
        oldDetail.putAll(identity);
        oldBodies.put(OLD_DETAIL, oldDetail);
        oldBodies.put(OLD_LENT, Map.of("snapshotId", 14, "snapshotDate", "2020-02-01", "editable", false,
                "positions", List.of(bond, equity), "assetClassBasis", basis));
    }

    private List<Map<String, Object>> read() {
        WebClient client = WebClient.builder().exchangeFunction(request -> {
            assertThat(request.method()).isEqualTo(HttpMethod.GET);
            String path = request.url().getPath();
            calls.add(path);
            if (path.equals(failurePath)) {
                return status == 0 ? Mono.never() : Mono.just(ClientResponse.create(HttpStatus.valueOf(status)).build());
            }
            Object body = switch (path) {
                case HISTORY -> history;
                case DETAIL -> detail;
                case LENT -> loans;
                case LIVE -> live;
                case "/api/snapshots/13/fubon-lent-holdings" -> noLoans(13, "2020-01-01");
                case OLD_LENT -> oldBodies.getOrDefault(path, noLoans(14, "2020-02-01"));
                case OLD_DETAIL -> oldBodies.get(path);
                default -> throw new AssertionError("unexpected path " + path);
            };
            return Mono.fromCallable(() -> ClientResponse.create(HttpStatus.OK)
                    .header("Content-Type", "application/json").body(JSON.writeValueAsString(body)).build());
        }).build();
        return new AssetHistoryBffController(client, new AssetHistoryService(client, Duration.ofMillis(300)))
                .getHistory().block(Duration.ofSeconds(3)).getBody();
    }

    @Test
    void lentRowUsesCoherentFrozenTotalsClassesAndRates() {
        var result = read();
        assertThat(calls).containsExactlyInAnyOrder(HISTORY, LENT, DETAIL, OLD_LENT, "/api/snapshots/13/fubon-lent-holdings");
        assertThat(result.getFirst()).containsEntry("isLastOfYear", false).doesNotContainKey("lentValue");
        assertThat(result.get(1)).containsEntry("isLastOfYear", true).containsEntry("totalAssets", 11700)
                .doesNotContainKey("lentValue");
        assertThat(result.getLast()).containsEntry("isLastOfYear", true).doesNotContainKey("lentWarning")
                .containsEntry("lentValue", new BigDecimal("13700.11"))
                .containsEntry("totalTwStockValue", new BigDecimal("24500.11"))
                .containsEntry("totalUsStockValue", 200).containsEntry("totalUkStockValue", 100)
                .containsEntry("totalStockValue", new BigDecimal("24800.11"))
                .containsEntry("totalAssets", new BigDecimal("25800.11"))
                .containsEntry("investmentRate", new BigDecimal("0.965116"))
                .containsEntry("increase", new BigDecimal("14100.11"))
                .containsEntry("increaseRate", new BigDecimal("1.205138"))
                .containsEntry("bondValue", new BigDecimal("22800")).containsEntry("bondLongValue", new BigDecimal("22800"))
                .containsEntry("stockValue", new BigDecimal("2100.11")).containsEntry("incomeValue", new BigDecimal("1800.11"));
    }

    @Test
    void bothLentRowsIncludeTheirOwnLoanWithoutAFalseIncrease() {
        lendOnOldRow();
        var result = read();
        assertThat(result.subList(1, 3)).allSatisfy(row -> assertThat(row).doesNotContainKey("lentWarning")
                .containsEntry("lentValue", new BigDecimal("13700.11"))
                .containsEntry("totalTwStockValue", new BigDecimal("24500.11"))
                .containsEntry("totalAssets", new BigDecimal("25800.11")));
        assertThat(result.get(1)).containsEntry("increase", new BigDecimal("14800.11"));
        assertThat((BigDecimal) result.getLast().get("increase")).isZero();
        assertThat(result.getFirst()).containsEntry("totalAssets", 11000).doesNotContainKeys("lentValue", "increase");
    }

    @Test
    void liveLatestRowIsComparedWithTheOldRowIncludingItsLoan() {
        lendOnOldRow();
        loans.put("positions", List.of());
        assertLive(false);
        assertThat(read().getLast()).containsEntry("increase", new BigDecimal("75198.89"));
    }

    @Test
    void failedOldRowKeepsItsValuesAndWarnsOnlyOnItself() {
        lendOnOldRow();
        status = 503;
        for (String path : List.of(OLD_LENT, OLD_DETAIL)) {
            failurePath = path;
            var result = read();
            assertThat(result.get(1)).containsEntry("lentWarning", true).containsEntry("totalAssets", 12100)
                    .doesNotContainKey("lentValue");
            assertThat(result.getFirst()).doesNotContainKey("lentWarning");
            assertThat(result.getLast()).doesNotContainKey("lentWarning")
                    .containsEntry("increase", new BigDecimal("13700.11"));
        }
    }

    @Test
    void zeroOrMissingPreviousAmountCannotRetainOldRates() {
        history.clear();
        history.add(latest);
        assertThat(read().getLast()).containsEntry("increase", null).containsEntry("increaseRate", null);
        history.addFirst(Map.of("id", 14, "snapshotDate", "2020-01-01", "totalAssets", 0));
        assertThat(read().getLast()).containsEntry("increase", new BigDecimal("25800.11")).containsEntry("increaseRate", null);
    }

    @Test
    void emptyHistoryOrNoActiveLoansSkipsUnneededReads() {
        loans.put("positions", List.of());
        assertLive(false);
        assertThat(calls).containsExactlyInAnyOrder(HISTORY, LENT, OLD_LENT, "/api/snapshots/13/fubon-lent-holdings", LIVE);
        calls.clear();
        loans.put("positions", List.of(Map.of("stockCode", "00AAB", "lentShares", 0)));
        assertLive(false);
        assertThat(calls).containsExactlyInAnyOrder(HISTORY, LENT, OLD_LENT, "/api/snapshots/13/fubon-lent-holdings", LIVE);
        calls.clear();
        history.clear();
        assertThat(read()).isEmpty();
        assertThat(calls).containsExactly(HISTORY);
    }

    @Test
    void loansStillInsideCashNeitherWarnNorChangeTheLatestRow() {
        loans.put("positions", List.of());
        var expected = read();
        bond.putAll(Map.of("lentShares", 200, "undeductedShares", 200, "effectiveLentShares", 0));
        bond.remove("estimatedValue");
        loans.put("positions", List.of(bond));
        assertThat(read()).isEqualTo(expected);
        assertLive(false);
        // 與其他須補計的登錄並存時同樣不產生警示。
        loans.put("positions", List.of(bond, equity));
        assertThat(read().getLast()).doesNotContainKey("lentWarning").containsEntry("lentValue", new BigDecimal("1700.11"));
    }

    @Test
    void twoBrokersOfTheSameCodeAreEachAddedOnce() {
        var second = new LinkedHashMap<>(bond);
        second.putAll(Map.of("brokerId", 42, "currentCashShares", 70, "referenceCashShares", 70,
                "lentShares", 50, "undeductedShares", 25, "effectiveLentShares", 25, "estimatedValue", 1000));
        loans.put("positions", List.of(bond, second));
        assertThat(read().getLast()).doesNotContainKey("lentWarning")
                .containsEntry("lentValue", new BigDecimal("13000")).containsEntry("bondLongValue", new BigDecimal("23800"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"identity", "date", "old", "detail", "missing", "amount", "class", "precision"})
    void otherSnapshotOrDifferentFrozenBasisCannotContribute(String issue) {
        switch (issue) {
            case "identity" -> loans.put("snapshotId", 12);
            case "date" -> loans.put("snapshotDate", "2020-02-01");
            case "old" -> loans.put("editable", false);
            case "detail" -> detail.put("id", 14);
            case "missing" -> basis.remove("totalStockValue");
            case "amount" -> detail.put("totalAssets", 12101);
            case "class" -> basis.put("incomeValue", 105);
            case "precision" -> basis.put("totalTwStockValue", new BigDecimal("10800.00000000000001"));
        }
        assertLive(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate", "stale", "cash", "price", "negative", "fractional", "effective", "broker", "undeducted"})
    void invalidPositionWarnsAndDoesNotEraseAnotherVerifiedLoan(String issue) {
        switch (issue) {
            case "duplicate" -> loans.put("positions", List.of(bond, bond, equity));
            case "stale" -> bond.put("requiresReconfirmation", true);
            case "cash" -> bond.putAll(Map.of("currentCashShares", 100, "referenceCashShares", 100));
            case "price" -> bond.remove("estimatedValue");
            case "negative" -> bond.put("estimatedValue", -1);
            case "fractional" -> bond.put("effectiveLentShares", 300.1);
            case "effective" -> bond.put("effectiveLentShares", 299);
            case "undeducted" -> bond.remove("undeductedShares");
            case "broker" -> bond.put("brokerId", 45);
        }
        assertThat(read().getLast()).containsEntry("lentWarning", true).containsEntry("lentValue", new BigDecimal("1700.11"))
                .containsEntry("totalAssets", new BigDecimal("13800.11"));
        loans.put("positions", issue.equals("duplicate") ? List.of(bond, bond) : List.of(bond));
        assertLive(true);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 503, 401, 403, 404})
    void boundedOptionalReadsKeepAccessErrorsAndDegradeOtherFailures(int code) {
        status = code;
        for (String path : List.of(DETAIL, LENT)) {
            failurePath = path;
            if (code == 0 || code == 503) assertLive(true);
            else assertThatThrownBy(this::read).isInstanceOfSatisfying(WebClientResponseException.class,
                    error -> assertThat(error.getStatusCode().value()).isEqualTo(code));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404})
    void oldRowAccessErrorsArePassedThrough(int code) {
        lendOnOldRow();
        status = code;
        for (String path : List.of(OLD_LENT, OLD_DETAIL)) {
            failurePath = path;
            assertThatThrownBy(this::read).isInstanceOfSatisfying(WebClientResponseException.class,
                    error -> assertThat(error.getStatusCode().value()).isEqualTo(code));
        }
    }

    private void assertLive(boolean warning) {
        var row = read().getLast();
        assertThat(row).containsEntry("totalTwStockValue", new BigDecimal("99999"))
                .containsEntry("totalAssets", new BigDecimal("100999")).doesNotContainKey("lentValue");
        if (warning) assertThat(row).containsEntry("lentWarning", true);
        else assertThat(row).doesNotContainKey("lentWarning");
    }
}
