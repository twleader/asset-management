package com.steven.assets.bff.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 682 合成例：存款 200、基金 300、現股台 1000／美 2000／英 300、確認出借 400。
 * 凍結列總資產 3800；補計出借後應為 4200，股票 3700。
 */
public final class LentTrendFixture {
    public static final String HISTORY = "/api/snapshots/history";
    public static final String DETAIL = "/api/snapshots/15";
    public static final String LENT = DETAIL + "/fubon-lent-holdings";
    public static final String OLD_DETAIL = "/api/snapshots/14";
    public static final String OLD_LENT = OLD_DETAIL + "/fubon-lent-holdings";
    public static final String LIVE = "/api/market-data/live-assets";
    public static final String TODAY = LocalDate.now(ZoneId.of("Asia/Taipei")).toString();
    private static final ObjectMapper JSON = new ObjectMapper();

    public final List<String> calls = new CopyOnWriteArrayList<>();
    public final Map<String, Object> basis = new LinkedHashMap<>(Map.ofEntries(
            Map.entry("totalAssets", 3800), Map.entry("totalStockValue", 3300),
            Map.entry("totalTwStockValue", 1000), Map.entry("totalUsStockValue", 2000), Map.entry("totalUkStockValue", 300),
            Map.entry("cashValue", 200), Map.entry("totalTwdDeposit", 200), Map.entry("totalUsdDeposit", 0),
            Map.entry("totalDeposit", 200), Map.entry("totalFundValue", 300), Map.entry("bondValue", 0),
            Map.entry("bondShortValue", 0), Map.entry("bondMidValue", 0), Map.entry("bondLongValue", 0),
            Map.entry("stockValue", 3300), Map.entry("growthValue", 3300), Map.entry("incomeValue", 0)));
    public final Map<String, Object> latest = new LinkedHashMap<>(basis);
    public final Map<String, Object> detail = new LinkedHashMap<>(basis);
    public final Map<String, Object> position = new LinkedHashMap<>(Map.ofEntries(
            Map.entry("brokerId", 41), Map.entry("stockCode", "0050"),
            Map.entry("assetClass", "STOCK"), Map.entry("stockStyle", "GROWTH"),
            Map.entry("referenceCashShares", 0), Map.entry("currentCashShares", 0), Map.entry("lentShares", 4),
            Map.entry("undeductedShares", 0), Map.entry("effectiveLentShares", 4),
            Map.entry("requiresReconfirmation", false), Map.entry("estimatedValue", 400)));
    public final Map<String, Object> loans = new LinkedHashMap<>(Map.of(
            "snapshotId", 15, "snapshotDate", TODAY, "editable", true,
            "positions", List.of(position), "assetClassBasis", basis));
    public final List<Map<String, Object>> history = new ArrayList<>();
    /** 若出借補計被誤套即時覆蓋，台股會變成 99999。 */
    public final Map<String, Object> live = Map.of("snapshotId", 15, "snapshotDate", TODAY,
            "stocks", List.of(Map.of("stockCode", "0050", "market", "台股", "liveValue", 99999)));
    public final Map<String, Mono<ClientResponse>> overrides = new LinkedHashMap<>();
    private final Map<String, Object> oldBodies = new LinkedHashMap<>();

    public LentTrendFixture() {
        latest.putAll(Map.of("id", 15, "snapshotDate", TODAY));
        detail.putAll(Map.of("id", 15, "snapshotDate", TODAY, "stocks", List.of()));
        history.add(new LinkedHashMap<>(Map.of("id", 14, "snapshotDate", "2020-01-01", "totalAssets", 4000)));
        history.add(latest);
    }

    /** 以同一組金額加入舊快照，出借 400，讀取時不可編輯。插在最新列之前，id 已存在則取代該列。 */
    public void addOldLentRow(int id, String date) {
        Map<String, Object> identity = Map.of("id", id, "snapshotDate", date);
        Map<String, Object> row = new LinkedHashMap<>(basis);
        row.putAll(identity);
        Map<String, Object> oldDetail = new LinkedHashMap<>(detail);
        oldDetail.putAll(identity);
        history.removeIf(existing -> Integer.valueOf(id).equals(existing.get("id")));
        history.add(history.size() - 1, row);
        oldBodies.put("/api/snapshots/" + id, oldDetail);
        oldBodies.put("/api/snapshots/" + id + "/fubon-lent-holdings", Map.of("snapshotId", id, "snapshotDate", date,
                "editable", false, "positions", List.of(position), "assetClassBasis", basis));
    }

    /** 舊列沒有登錄時的回應。 */
    private Object emptyLoans(String path) {
        var row = history.stream().filter(item -> path.equals("/api/snapshots/" + item.get("id") + "/fubon-lent-holdings"))
                .findFirst().orElseThrow(() -> new AssertionError("unexpected path " + path));
        return Map.of("snapshotId", row.get("id"), "snapshotDate", row.get("snapshotDate"), "editable", false,
                "positions", List.of());
    }

    public WebClient client() {
        return WebClient.builder().baseUrl("http://business").exchangeFunction(request -> {
            assertThat(request.method()).isEqualTo(HttpMethod.GET);
            String path = request.url().getPath();
            calls.add(path);
            if (overrides.containsKey(path)) return overrides.get(path);
            Object body = switch (path) {
                case HISTORY -> history;
                case DETAIL -> detail;
                case LENT -> loans;
                case LIVE -> live;
                default -> oldBodies.containsKey(path) ? oldBodies.get(path) : emptyLoans(path);
            };
            return Mono.fromCallable(() -> ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(JSON.writeValueAsString(body)).build());
        }).build();
    }

    public static Mono<ClientResponse> failure(int status) {
        return Mono.just(ClientResponse.create(HttpStatus.valueOf(status))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body("{\"message\":\"upstream unavailable\"}").build());
    }
}
