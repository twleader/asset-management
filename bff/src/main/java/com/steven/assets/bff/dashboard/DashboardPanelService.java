package com.steven.assets.bff.dashboard;

import com.steven.assets.bff.common.CashValuation;
import com.steven.assets.bff.common.DashboardStockPrices;
import com.steven.assets.bff.common.LatestLentHistory;
import com.steven.assets.bff.common.LentHoldings;
import com.steven.assets.bff.common.LiveAssetsOverlay;
import com.steven.assets.bff.common.SnapshotEnricher;
import com.steven.assets.bff.common.SnapshotReads;
import com.steven.assets.bff.dashboard.dto.DashboardPanelResponse;
import com.steven.assets.bff.dashboard.dto.FundSummary;
import com.steven.assets.bff.dashboard.dto.LentSharesPreview;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * Dashboard 的 Panel 聚合。所有 I/O 都沿用具 tenant context 的 business client。
 * 必要資料不做 empty fallback；選配 live/status 有獨立短預算，整份聚合另有 20 秒上限。
 */
@Service
public class DashboardPanelService {
    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST_MAP =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<Map<String, Object>> MAP =
            new ParameterizedTypeReference<>() {};
    private static final Duration PANEL_BUDGET = Duration.ofSeconds(20);
    private static final Duration OPTIONAL_BUDGET = Duration.ofSeconds(5);

    private final WebClient businessServicesClient;
    private final SnapshotEnricher enricher;
    private final DashboardLookthroughService lookthroughService;
    private final Clock clock;
    private final Duration panelBudget;
    private final Duration optionalBudget;

    @Autowired
    public DashboardPanelService(@Qualifier("businessServicesClient") WebClient businessServicesClient,
                                 SnapshotEnricher enricher,
                                 DashboardLookthroughService lookthroughService) {
        this(businessServicesClient, enricher, lookthroughService, PANEL_BUDGET, OPTIONAL_BUDGET);
    }

    DashboardPanelService(WebClient businessServicesClient, SnapshotEnricher enricher,
                          DashboardLookthroughService lookthroughService,
                          Duration panelBudget, Duration optionalBudget) {
        this(businessServicesClient, enricher, lookthroughService, panelBudget, optionalBudget, Clock.systemUTC());
    }

    public DashboardPanelService(WebClient businessServicesClient, SnapshotEnricher enricher,
                                 DashboardLookthroughService lookthroughService,
                                 Duration panelBudget, Duration optionalBudget, Clock clock) {
        this.clock = clock;
        this.businessServicesClient = businessServicesClient;
        this.enricher = enricher;
        this.lookthroughService = lookthroughService;
        this.panelBudget = panelBudget;
        this.optionalBudget = optionalBudget;
    }

    public Mono<List<Map<String, Object>>> snapshots() {
        return complete(readList("/api/snapshots"));
    }

    public Mono<Map<String, Object>> lentHoldings(Long id) {
        return SnapshotReads.lentHoldings(businessServicesClient, id)
                .timeout(panelBudget, Mono.error(timedOut(null)))
                .map(LentHoldings::present);
    }

    public Mono<Map<String, Object>> confirmLentHoldings(Long id, Map<String, Object> confirmation) {
        return SnapshotReads.readMap(businessServicesClient.put().uri(SnapshotReads.LENT_PATH, id).bodyValue(confirmation))
                .timeout(panelBudget, Mono.error(timedOut(null)))
                .map(LentHoldings::present);
    }

    /** 純計算，不讀寫任何資料。 */
    public LentSharesPreview previewLentShares(LentSharesPreview.Request draft) {
        try {
            return new LentSharesPreview(LentHoldings.previewCombinedShares(
                    draft.currentCashShares(), draft.lentShares(), draft.undeductedShares()));
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
        }
    }

    public Mono<Map<String, Object>> realtime() {
        return Mono.zip(
                businessServicesClient.get().uri("/api/market-data/market-status")
                        .retrieve().bodyToMono(MAP).onErrorReturn(Map.of()),
                SnapshotReads.liveAssetsRequest(businessServicesClient)
                        .retrieve().bodyToMono(MAP).onErrorReturn(Map.of())
        ).map(t -> {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("stockPrices", DashboardStockPrices.fromLiveAssets(t.getT2()));
            body.put("marketStatus", t.getT1());
            body.put("liveAssets", t.getT2());
            CashValuation.realtime(t.getT2(), clock).ifPresent(summary -> body.put("cashSummary", summary));
            return body;
        });
    }

    public Mono<DashboardPanelResponse> kpis(Long id) {
        return stockSummary("kpis", id);
    }

    public Mono<DashboardPanelResponse> allocation(Long id, String tab) {
        return switch (tab) {
            case "category" -> stockSummary("allocation", id);
            case "assetClass" -> complete(Mono.zip(detail(id), history(id),
                            readList("/api/snapshots/" + id + "/holdings-classified"), optionalLentHoldings(id))
                    .map(t -> response("allocation", id, withLentHoldings(Map.of(
                                    "snapshot", projectSnapshot(t.getT1(), null),
                                    "history", t.getT2(), "classifiedHoldings", t.getT3()),
                            t.getT4().data(), t.getT1(), Map.of()), t.getT4().warnings())));
            case "twStock" -> complete(enrichedDetail(id).flatMap(stock ->
                    lookthroughService.taiwan(stock.detail(), stock.mergedStocks())
                            .map(lookthrough -> response("allocation", id, Map.of(
                                    "snapshot", projectSnapshot(stock.detail(), null),
                                    "twLookthrough", lookthrough), List.of()))));
            case "usStock" -> complete(enrichedDetail(id).flatMap(stock ->
                    lookthroughService.unitedStates(stock.detail(), stock.mergedStocks())
                            .map(lookthrough -> response("allocation", id, Map.of(
                                    "snapshot", projectSnapshot(stock.detail(), null),
                                    "usLookthrough", lookthrough), List.of()))));
            default -> Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支援的資產配置分類"));
        };
    }

    public Mono<DashboardPanelResponse> trend() {
        // 出借只讀最新列（依其 id），與 live-assets 平行；有效出借時不再套即時覆蓋（Task 682）。
        Mono<LentTrend> lentTrend = history(null).flatMap(rows ->
                LatestLentHistory.read(businessServicesClient, rows, optionalBudget)
                        .map(values -> new LentTrend(rows, values)));
        return complete(Mono.zip(lentTrend, liveAssets())
                .map(t -> {
                    List<Map<String, Object>> rows = t.getT1().history();
                    Map<String, Object> values = t.getT1().values();
                    OptionalData live = t.getT2();
                    if (!LatestLentHistory.apply(rows, values)) LiveAssetsOverlay.applyToLatest(rows, live.data(), clock);
                    List<String> warnings = new ArrayList<>(live.warnings());
                    if (LatestLentHistory.unavailable(values)) warnings.add(LatestLentHistory.WARNING);
                    return response("trend", null, Map.of("history", rows), warnings);
                }));
    }

    public Mono<DashboardPanelResponse> deposits(Long id) {
        return snapshotChildren("deposits", id);
    }

    public Mono<DashboardPanelResponse> funds(Long id) {
        return complete(detail(id).map(detail -> {
            Map<String, Object> snapshot = projectSnapshot(detail, "funds");
            @SuppressWarnings("unchecked") // projectSnapshot 已確認每列皆為 JSON 物件
            var funds = (List<Map<String, Object>>) snapshot.get("funds");
            return response("funds", id,
                    Map.of("snapshot", snapshot, "fundSummary", FundSummary.of(funds)), List.of());
        }));
    }

    public Mono<DashboardPanelResponse> stockValues(Long id) {
        return stocks("stock-values", id);
    }

    public Mono<DashboardPanelResponse> holdings(Long id) {
        return stocks("holdings", id);
    }

    private Mono<DashboardPanelResponse> snapshotChildren(String child, Long id) {
        return complete(detail(id).map(snapshot -> response(child, id,
                Map.of("snapshot", projectSnapshot(snapshot, child)), List.of())));
    }

    private Mono<DashboardPanelResponse> stockSummary(String panel, Long id) {
        // detail/close 是一條相依鏈；history、live 與整條鏈平行訂閱。
        return complete(Mono.zip(enrichedDetail(id, true), history(id), liveAssets(), optionalLentHoldings(id))
                .map(t -> {
                    StockSnapshot stock = t.getT1();
                    OptionalData live = t.getT3();
                    OptionalData loans = t.getT4();
                    LiveAssetsOverlay.applyToLatest(t.getT2(), live.data(), clock);
                    List<String> warnings = new ArrayList<>(live.warnings());
                    warnings.addAll(loans.warnings());
                    var cash = CashValuation.project(stock.detail(), stock.mergedStocks(), stock.close(), live.data(), clock);
                    return response(panel, id, withLentHoldings(Map.of(
                            "snapshot", projectSnapshot(stock.detail(), null),
                            "history", t.getT2(),
                            "cashSummary", cash.summary(),
                            "mergedStocks", cash.mergedStocks(),
                            "stockPrices", cash.stockPrices(),
                            "liveAssets", live.data()), loans.data(), stock.detail(), live.data()), warnings);
                }));
    }

    private Mono<DashboardPanelResponse> stocks(String panel, Long id) {
        return complete(Mono.zip(enrichedDetail(id), liveAssets(), marketStatus(), optionalLentHoldings(id))
                .map(t -> {
                    StockSnapshot stock = t.getT1();
                    OptionalData live = t.getT2();
                    OptionalData status = t.getT3();
                    OptionalData loans = t.getT4();
                    List<String> warnings = new ArrayList<>(live.warnings());
                    warnings.addAll(status.warnings());
                    warnings.addAll(loans.warnings());
                    return response(panel, id, withLentHoldings(Map.of(
                            "snapshot", projectSnapshot(stock.detail(), null),
                            "mergedStocks", LentHoldings.combineRows(
                                    stock.mergedStocks(), loans.data(), stock.detail(), live.data(), clock),
                            "stockPrices", prices(stock, live.data()),
                            "marketStatus", status.data(),
                            "liveAssets", live.data()), loans.data(), stock.detail(), live.data()), warnings);
                }));
    }

    private Map<String, Object> withLentHoldings(Map<String, Object> panel, Map<String, Object> loans,
                                                 Map<String, Object> detail, Map<String, Object> live) {
        Map<String, Object> payload = new LinkedHashMap<>(panel);
        payload.putAll(LentHoldings.project(loans, detail, live, clock));
        return payload;
    }

    private Mono<OptionalData> optionalLentHoldings(Long id) {
        return optional(SnapshotReads.lentHoldings(businessServicesClient, id), LatestLentHistory.WARNING);
    }

    private Mono<StockSnapshot> enrichedDetail(Long id) {
        return enrichedDetail(id, false);
    }

    private Mono<StockSnapshot> enrichedDetail(Long id, boolean deferPricing) {
        return detail(id).flatMap(detail -> {
            if (!(detail.get("stocks") instanceof List<?> stocks)
                    || stocks.stream().anyMatch(row -> !(row instanceof Map<?, ?>))) {
                return Mono.error(invalidResponse());
            }
            enricher.enrichInvestmentCostOriginal(detail);
            return enricher.fetchSnapshotCloseData(detail, true).map(close -> new StockSnapshot(
                    detail, deferPricing ? enricher.mergeStockRows(detail, false)
                            : enricher.buildMergedStocks(detail, close.closeMap(), false, true), close));
        });
    }

    private List<Map<String, Object>> prices(StockSnapshot stock, Map<String, Object> live) {
        return DashboardStockPrices.forSnapshot(stock.detail(), live, stock.close(), clock);
    }

    List<Map<String, Object>> prices(Map<String, Object> snapshot, Map<String, Object> live,
                                    SnapshotEnricher.SnapshotCloseData close) {
        return DashboardStockPrices.forSnapshot(snapshot, live, close, clock);
    }

    void overlayHistory(List<Map<String, Object>> history, Map<String, Object> live) {
        LiveAssetsOverlay.applyToLatest(history, live, clock);
    }

    private Mono<Map<String, Object>> detail(Long id) {
        return businessServicesClient.get().uri("/api/snapshots/{id}", id)
                .retrieve().bodyToMono(MAP)
                .switchIfEmpty(Mono.error(invalidResponse()))
                .map(detail -> {
                    if (!String.valueOf(id).equals(String.valueOf(detail.get("id")))
                            || detail.get("snapshotDate") == null) throw invalidResponse();
                    return detail;
                });
    }

    private Mono<List<Map<String, Object>>> history(Long id) {
        return businessServicesClient.get().uri(builder -> {
                    builder.path("/api/snapshots/history");
                    if (id != null) builder.queryParam("snapshotId", id);
                    return builder.build();
                }).retrieve().bodyToMono(LIST_MAP)
                .switchIfEmpty(Mono.error(invalidResponse()))
                .map(rows -> {
                    if (id != null && (rows.isEmpty() || rows.size() > 2
                            || !String.valueOf(id).equals(String.valueOf(rows.getLast().get("id"))))) {
                        throw invalidResponse();
                    }
                    // Overlay 只改這份回應，不會污染其他 Panel 或任何共用來源。
                    return rows.stream().map(row -> (Map<String, Object>) new LinkedHashMap<>(row)).toList();
                });
    }

    private Mono<List<Map<String, Object>>> readList(String path) {
        return businessServicesClient.get().uri(path).retrieve().bodyToMono(LIST_MAP)
                .switchIfEmpty(Mono.error(invalidResponse()));
    }

    private Mono<OptionalData> liveAssets() {
        return optional(SnapshotReads.liveAssetsRequest(businessServicesClient).retrieve().bodyToMono(MAP),
                "LIVE_ASSETS_UNAVAILABLE");
    }

    private Mono<OptionalData> marketStatus() {
        return optional("/api/market-data/market-status", "MARKET_STATUS_UNAVAILABLE");
    }

    private Mono<OptionalData> optional(String path, String warning) {
        return optional(businessServicesClient.get().uri(path).retrieve().bodyToMono(MAP), warning);
    }

    private Mono<OptionalData> optional(Mono<Map<String, Object>> upstream, String warning) {
        return upstream.switchIfEmpty(Mono.error(invalidResponse()))
                .timeout(optionalBudget)
                .map(data -> new OptionalData(data, List.of()))
                .onErrorResume(error -> preservesStatus(error)
                        ? Mono.error(error)
                        : Mono.just(new OptionalData(Map.of(), List.of(warning))));
    }

    /** 只投影 Panel 必要的 child，避免每份 Panel 都攜帶整頁 detail。 */
    private static Map<String, Object> projectSnapshot(Map<String, Object> detail, String child) {
        Map<String, Object> snapshot = new LinkedHashMap<>(detail);
        snapshot.remove("deposits");
        snapshot.remove("funds");
        snapshot.remove("stocks");
        if (child != null) {
            Object rows = detail.get(child);
            if (!(rows instanceof List<?> list)
                    || list.stream().anyMatch(row -> !(row instanceof Map<?, ?>))) throw invalidResponse();
            snapshot.put(child, rows);
        }
        return snapshot;
    }

    private static DashboardPanelResponse response(String panel, Long id,
                                                    Map<String, Object> data, List<String> warnings) {
        return new DashboardPanelResponse(panel, id, data, warnings);
    }

    private <T> Mono<T> complete(Mono<T> publisher) {
        return publisher.timeout(panelBudget).onErrorMap(DashboardPanelService::mapFailure);
    }

    private static Throwable mapFailure(Throwable error) {
        if (error instanceof ResponseStatusException response) {
            int status = response.getStatusCode().value();
            if (preservesStatus(error) || status == 400 || status == 502 || status == 504) return error;
        }
        if (error instanceof WebClientResponseException response) {
            int status = response.getStatusCode().value();
            if (preservesStatus(error)) {
                // 交由既有 BusinessErrorAdvice 原樣轉送狀態與 body。
                return error;
            }
            if (status == 408 || status == 504) return timedOut(error);
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof TimeoutException
                    || cause instanceof java.net.SocketTimeoutException
                    || cause instanceof io.netty.handler.timeout.TimeoutException
                    || cause instanceof io.netty.channel.ConnectTimeoutException) return timedOut(error);
        }
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "儀表板資料來源暫時無法使用", error);
    }

    private static boolean preservesStatus(Throwable error) {
        int status = error instanceof WebClientResponseException response ? response.getStatusCode().value()
                : error instanceof ResponseStatusException response ? response.getStatusCode().value() : 0;
        return status == 401 || status == 403 || status == 404;
    }

    private static ResponseStatusException timedOut(Throwable cause) {
        return new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "儀表板資料載入逾時", cause);
    }

    private static ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "儀表板資料來源回應不完整");
    }

    private record LentTrend(List<Map<String, Object>> history, Map<String, Object> values) {}
    private record OptionalData(Map<String, Object> data, List<String> warnings) {}
    private record StockSnapshot(Map<String, Object> detail, List<Map<String, Object>> mergedStocks,
                                 SnapshotEnricher.SnapshotCloseData close) {}
}
