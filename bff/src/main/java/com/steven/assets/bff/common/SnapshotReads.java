package com.steven.assets.bff.common;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** 以呼叫頁面的 tenant client 讀取快照，估值與比對前保留 JSON 原始十進位精度。 */
public final class SnapshotReads {
    public static final String LENT_PATH = "/api/snapshots/{id}/fubon-lent-holdings";
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final ObjectReader MAP = JSON.readerFor(new TypeReference<Map<String, Object>>() {});
    private static final ObjectReader HISTORY = JSON.readerFor(new TypeReference<List<Map<String, Object>>>() {});

    private SnapshotReads() {}

    public static Mono<Map<String, Object>> lentHoldings(WebClient client, Long id) {
        return readMap(client.get().uri(LENT_PATH, id));
    }

    public static WebClient.RequestHeadersSpec<?> liveAssetsRequest(WebClient client) {
        return client.get().uri("/api/market-data/live-assets");
    }

    public static Mono<Map<String, Object>> readMap(WebClient.RequestHeadersSpec<?> request) {
        return read(request, MAP);
    }

    public static Mono<List<Map<String, Object>>> history(WebClient client) {
        return read(client.get().uri("/api/snapshots/history"), HISTORY);
    }

    private static <T> Mono<T> read(WebClient.RequestHeadersSpec<?> request, ObjectReader reader) {
        return request.retrieve().bodyToMono(byte[].class)
                .<T>mapNotNull(body -> {
                    try {
                        return reader.readValue(body);
                    } catch (IOException error) {
                        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "無法讀取快照回應", error);
                    }
                }).switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "快照回應不完整")));
    }
}
