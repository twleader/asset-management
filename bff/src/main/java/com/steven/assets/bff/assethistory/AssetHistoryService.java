package com.steven.assets.bff.assethistory;

import com.steven.assets.bff.common.LentHoldings;
import com.steven.assets.bff.common.LiveAssetsOverlay;
import com.steven.assets.bff.common.SnapshotReads;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 歷年資產按基準日升冪排列，只有最後一列可套用出借快照或即時估值。 */
@Service
public class AssetHistoryService {
    private final WebClient client;
    private final Duration optionalBudget;

    @Autowired
    public AssetHistoryService(@Qualifier("businessServicesClient") WebClient client) {
        this(client, Duration.ofSeconds(5));
    }

    AssetHistoryService(WebClient client, Duration optionalBudget) {
        this.client = client;
        this.optionalBudget = optionalBudget;
    }

    public Mono<List<Map<String, Object>>> history() {
        return SnapshotReads.history(client).flatMap(history -> {
            if (history.isEmpty()) return Mono.just(history);
            markLastOfYear(history);
            Map<String, Object> latest = history.getLast();
            return latestLending(latest).flatMap(values -> {
                latest.putAll(values);
                if (values.containsKey("lentValue")) {
                    LiveAssetsOverlay.updateLentRates(history);
                    return Mono.just(history);
                }
                return SnapshotReads.readMap(client.get().uri("/api/market-data/live-assets"))
                        .timeout(optionalBudget)
                        .onErrorReturn(Map.of())
                        .map(live -> {
                            LiveAssetsOverlay.applyToLatest(history, live);
                            return history;
                        });
            });
        });
    }

    private Mono<Map<String, Object>> latestLending(Map<String, Object> latest) {
        if (!(latest.get("id") instanceof Number id)) return Mono.just(Map.of("lentWarning", true));
        return SnapshotReads.lentHoldings(client, id.longValue())
                .flatMap(loans -> {
                    if (!LentHoldings.hasPositions(loans, latest)) return Mono.<Map<String, Object>>just(Map.of());
                    if (!Boolean.TRUE.equals(loans.get("editable"))) return Mono.just(Map.<String, Object>of("lentWarning", true));
                    return SnapshotReads.readMap(client.get().uri("/api/snapshots/{id}", id))
                            .map(detail -> LentHoldings.historyValues(latest, loans, detail));
                })
                .timeout(optionalBudget)
                .onErrorResume(error -> {
                    int status = error instanceof WebClientResponseException e ? e.getStatusCode().value()
                            : error instanceof ResponseStatusException e ? e.getStatusCode().value() : 0;
                    return status == 401 || status == 403 || status == 404 ? Mono.error(error)
                            : Mono.just(Map.of("lentWarning", true));
                });
    }

    private static void markLastOfYear(List<Map<String, Object>> history) {
        Map<String, Map<String, Object>> last = new HashMap<>();
        for (Map<String, Object> row : history) {
            row.put("isLastOfYear", false);
            if (row.get("id") != null && row.get("snapshotDate") instanceof String date && date.length() >= 4) {
                last.put(date.substring(0, 4), row);
            }
        }
        last.values().forEach(row -> row.put("isLastOfYear", true));
    }
}
