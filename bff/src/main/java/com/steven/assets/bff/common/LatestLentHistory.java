package com.steven.assets.bff.common;

import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 資產歷史最新列的已確認出借補計（Task 665.4／Task 682）。
 * 歷年資產與儀表板趨勢共用：只讀最新列 id 的出借登錄與 detail，經 {@link LentHoldings#historyValues}
 * 核對後取代該列總額；不逐歷史列查詢、不回填舊列。
 */
public final class LatestLentHistory {
    public static final String WARNING = "LENT_HOLDINGS_UNAVAILABLE";

    private LatestLentHistory() {}

    /**
     * 讀取最新列可套用的出借值。401／403／404 原樣傳遞；其他錯誤或逾時降級為 {@code lentWarning}。
     * 歷史為空時回空 Map，不做任何讀取。
     */
    public static Mono<Map<String, Object>> read(WebClient client, List<Map<String, Object>> history, Duration budget) {
        if (history == null || history.isEmpty()) return Mono.just(Map.of());
        Map<String, Object> latest = history.getLast();
        if (!(latest.get("id") instanceof Number id)) return Mono.just(Map.of("lentWarning", true));
        return SnapshotReads.lentHoldings(client, id.longValue())
                .flatMap(loans -> {
                    if (!LentHoldings.hasPositions(loans, latest)) return Mono.<Map<String, Object>>just(Map.of());
                    if (!Boolean.TRUE.equals(loans.get("editable"))) return Mono.just(Map.<String, Object>of("lentWarning", true));
                    return SnapshotReads.readMap(client.get().uri("/api/snapshots/{id}", id))
                            .map(detail -> LentHoldings.historyValues(latest, loans, detail));
                })
                .timeout(budget)
                .onErrorResume(error -> {
                    int status = error instanceof WebClientResponseException e ? e.getStatusCode().value()
                            : error instanceof ResponseStatusException e ? e.getStatusCode().value() : 0;
                    return status == 401 || status == 403 || status == 404 ? Mono.error(error)
                            : Mono.just(Map.of("lentWarning", true));
                });
    }

    /**
     * 將讀取結果寫入最新列。有 {@code lentValue} 時重算比率並回 true，呼叫端不得再套即時覆蓋；
     * 否則回 false，由呼叫端沿用原 {@link LiveAssetsOverlay#applyToLatest} 版本。
     */
    public static boolean apply(List<Map<String, Object>> history, Map<String, Object> values) {
        if (history == null || history.isEmpty() || values == null) return false;
        history.getLast().putAll(values);
        if (!values.containsKey("lentValue")) return false;
        LiveAssetsOverlay.updateLentRates(history);
        return true;
    }

    /** 出借讀取降級：有警示但沒有任何可套用的出借值。 */
    public static boolean unavailable(Map<String, Object> values) {
        return values != null && Boolean.TRUE.equals(values.get("lentWarning")) && !values.containsKey("lentValue");
    }
}
