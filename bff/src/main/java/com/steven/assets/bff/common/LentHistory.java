package com.steven.assets.bff.common;

import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * 資產歷史各列的已確認出借補計（Task 665.4／Task 682／Task 728）。
 * 歷年資產與儀表板趨勢共用：每列只讀自己 id 的出借登錄，有部位才讀 detail，
 * 經 {@link LentHoldings#historyValues} 核對後取代該列總額。
 */
public final class LentHistory {
    public static final String WARNING = "LENT_HOLDINGS_UNAVAILABLE";
    private static final int CONCURRENCY = 4;
    private static final Map<String, Object> UNAVAILABLE = Map.of("lentWarning", true);

    private LentHistory() {}

    /**
     * 讀取各列可套用的出借值，結果與 history 同序等長，不需補計的列為空 Map。
     * 所有列共用 budget，到期保留已完成的列並取消其餘讀取。最新列先讀，避免被舊列占滿時限。
     * 401／403／404 原樣傳遞；其他錯誤或未完成的列降級為 {@code lentWarning}。
     */
    public static Mono<List<Map<String, Object>>> read(WebClient client, List<Map<String, Object>> history,
                                                       Duration budget) {
        if (history == null || history.isEmpty()) return Mono.just(List.of());
        int last = history.size() - 1;
        return Flux.range(0, history.size())
                .map(offset -> last - offset)
                .filter(index -> history.get(index).get("id") instanceof Number)
                .flatMap(index -> readRow(client, history.get(index), index == last)
                        .map(values -> Map.entry(index, values)), CONCURRENCY)
                .take(budget)
                .collectMap(Map.Entry::getKey, Map.Entry::getValue)
                .map(done -> IntStream.rangeClosed(0, last)
                        .mapToObj(index -> done.getOrDefault(index, missing(history.get(index), index == last)))
                        .toList());
    }

    private static Mono<Map<String, Object>> readRow(WebClient client, Map<String, Object> row, boolean latest) {
        long id = ((Number) row.get("id")).longValue();
        return SnapshotReads.lentHoldings(client, id)
                .flatMap(loans -> {
                    if (!LentHoldings.hasPositions(loans, row)) return Mono.just(Map.<String, Object>of());
                    // 舊快照本來就不可編輯，只有最新列以此判斷登錄是否仍有效。
                    if (latest && !Boolean.TRUE.equals(loans.get("editable"))) return Mono.just(UNAVAILABLE);
                    return SnapshotReads.readMap(client.get().uri("/api/snapshots/{id}", id))
                            .map(detail -> LentHoldings.historyValues(row, loans, detail));
                })
                .onErrorResume(error -> {
                    int status = error instanceof WebClientResponseException e ? e.getStatusCode().value()
                            : error instanceof ResponseStatusException e ? e.getStatusCode().value() : 0;
                    return status == 401 || status == 403 || status == 404 ? Mono.error(error)
                            : Mono.just(UNAVAILABLE);
                });
    }

    private static Map<String, Object> missing(Map<String, Object> row, boolean latest) {
        return latest || row.get("id") instanceof Number ? UNAVAILABLE : Map.of();
    }

    /**
     * 將讀取結果寫入各列，並重算受影響列的比率與增減。最新列有 {@code lentValue} 時回 true，呼叫端不得再套即時覆蓋；
     * 否則回 false，由呼叫端接著執行 {@link LiveAssetsOverlay#applyToLatest}。
     */
    public static boolean apply(List<Map<String, Object>> history, List<Map<String, Object>> values) {
        if (history == null || history.isEmpty()) return false;
        for (int i = 0; i < history.size(); i++) history.get(i).putAll(values.get(i));
        boolean previousLent = false;
        for (int i = 0; i < history.size(); i++) {
            boolean lent = values.get(i).containsKey("lentValue");
            if (lent) LiveAssetsOverlay.replaceInvestmentRate(history.get(i));
            if (lent || previousLent) {
                LiveAssetsOverlay.replaceIncrease(history.get(i), i == 0 ? null : history.get(i - 1));
            }
            previousLent = lent;
        }
        return previousLent;
    }

    /** 任一列出借讀取降級：有警示但沒有任何可套用的出借值。 */
    public static boolean unavailable(List<Map<String, Object>> values) {
        return values.stream().anyMatch(row -> Boolean.TRUE.equals(row.get("lentWarning"))
                && !row.containsKey("lentValue"));
    }
}
