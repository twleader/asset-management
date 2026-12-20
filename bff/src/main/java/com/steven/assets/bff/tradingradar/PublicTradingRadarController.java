package com.steven.assets.bff.tradingradar;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;

/** Requirement 86 的匿名唯讀邊界；controller 只委派 configured-admin service。 */
@RestController
@RequestMapping("/api/public/trading-radar")
@RequiredArgsConstructor
public class PublicTradingRadarController {

    private final PublicTradingRadarService service;

    /**
     * {@code email} 省略時 owner 為 configured-admin；帶入合法且 active 帳號的 email 時，
     * owner 改由該帳號決定（Requirement 140）。
     */
    @GetMapping("/today")
    public Mono<ResponseEntity<JsonNode>> today(@RequestParam(required = false) String email) {
        return service.today(email).map(PublicTradingRadarController::toResponse);
    }

    @GetMapping("/stock")
    public Mono<ResponseEntity<JsonNode>> stock(
            @RequestParam(required = false) List<String> stockCode,
            @RequestParam(required = false) List<String> market,
            @RequestParam(required = false) String email) {
        return service.stock(stockCode, market, email).map(PublicTradingRadarController::toResponse);
    }

    @GetMapping("/details")
    public Mono<ResponseEntity<List<JsonNode>>> details(ServerHttpRequest request) {
        // WebFlux can also match HEAD, matrix parameters and decoded path segments.
        if (!HttpMethod.GET.equals(request.getMethod())
                || !"/api/public/trading-radar/details".equals(request.getURI().getRawPath())) {
            throw new PublicTradingRadarRequestException();
        }
        boolean hasBody = request.getHeaders().getContentLength() > 0
                || request.getHeaders().containsHeader(HttpHeaders.TRANSFER_ENCODING);
        return service.details(request.getQueryParams(), hasBody).map(rows -> ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(MediaType.APPLICATION_JSON)
                .body(rows.stream().map(PublicTradingRadarRelay::body).toList()));
    }

    private static ResponseEntity<JsonNode> toResponse(PublicTradingRadarRelay relay) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(relay.body());
    }
}
