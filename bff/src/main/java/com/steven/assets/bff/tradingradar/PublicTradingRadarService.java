package com.steven.assets.bff.tradingradar;

import com.fasterxml.jackson.databind.JsonNode;
import com.steven.assets.bff.publicapi.StrictPublicJsonResponse;
import com.steven.assets.bff.security.AuthConstants;
import com.steven.assets.bff.security.BffUser;
import com.steven.assets.bff.security.BusinessUserClient;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 公開今日交易雷達的 configured-admin owner boundary（Requirement 86 / Task 347）。
 *
 * <p>bootstrap 與資料 downstream 是兩個刻意分離的 publisher：前者任何 HTTP、transport、
 * codec 或 projection error 都先轉成固定 unavailable 訊號；後者才以已驗證 owner 的顯式
 * tenant headers 呼叫純 current read，並清除匿名 request 可能帶入的 Reactor 身分。</p>
 */
@Service
@RequiredArgsConstructor
public class PublicTradingRadarService {

    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9.\\-]{1,12}$");
    private static final Pattern MARKET = Pattern.compile("^[\\p{L}0-9]{1,10}$");
    private static final Pattern EMAIL = Pattern.compile(
            "^[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}$", Pattern.CASE_INSENSITIVE);
    private static final int EMAIL_MAX_LENGTH = 254;
    private static final Set<String> BATCH_QUERY = Set.of("market", "stockCodes", "email");
    private static final Duration DOWNSTREAM_TIMEOUT = Duration.ofSeconds(5);

    private final BusinessUserClient users;
    private final WebClient businessServicesClient;

    /**
     * {@code email} 省略時 owner 為 configured-admin；帶入合法且 active 帳號的 email 時，
     * owner 改由該帳號決定（Requirement 140）。
     */
    public Mono<PublicTradingRadarRelay> today(String email) {
        return relay(uri -> uri.path("/internal/public-trading-radar/current/list").build(),
                StrictPublicJsonResponse.Contract.TRADING_RADAR_LIST, email)
                .map(PublicTradingRadarRelay::new);
    }

    /** 指定展開列的 selector 在 BFF 本地先完整驗證，無效輸入不能 bootstrap 或 outbound。 */
    public Mono<PublicTradingRadarRelay> stock(List<String> stockCodes, List<String> markets, String email) {
        // email 的錯誤契約優先於 selector，避免不合法 email 被偽裝成 selector 錯誤。
        String normalizedEmail = normalizeEmail(email);
        String stockCode = singleSelector(stockCodes, CODE);
        String market = singleSelector(markets, MARKET);
        return relay(uri -> uri.path("/internal/public-trading-radar/current/stock")
                .queryParam("stockCode", stockCode)
                .queryParam("market", market)
                .build(), StrictPublicJsonResponse.Contract.TRADING_RADAR_STOCK_DETAIL, normalizedEmail)
                .map(PublicTradingRadarRelay::new);
    }

    /** Validate a single decoded CSV, preserving order and leading zeros. Never split repeated keys. */
    public Mono<List<PublicTradingRadarRelay>> details(MultiValueMap<String, String> query, boolean hasBody) {
        String email = normalizeEmail(query.getFirst("email"));
        if (query.containsKey("email") && (query.get("email").size() != 1 || email == null)) {
            throw new PublicTradingRadarEmailRequestException();
        }
        if (hasBody || !BATCH_QUERY.containsAll(query.keySet()) || !List.of("台股").equals(query.get("market"))
                || !query.containsKey("stockCodes") || query.get("stockCodes").size() != 1) {
            throw new PublicTradingRadarRequestException();
        }
        String csv = query.getFirst("stockCodes");
        if (csv == null || csv.length() > StrictPublicJsonResponse.MAX_RADAR_DETAILS * 13 - 1) {
            throw new PublicTradingRadarRequestException();
        }
        String[] codes = csv.split(",", -1);
        if (codes.length > StrictPublicJsonResponse.MAX_RADAR_DETAILS
                || Arrays.stream(codes).anyMatch(code -> !CODE.matcher(code).matches())
                || Arrays.stream(codes).distinct().count() != codes.length) {
            throw new PublicTradingRadarRequestException();
        }
        return relay(uri -> uri.path("/internal/public-trading-radar/current/details")
                        .queryParam("market", "台股").queryParam("stockCodes", csv).build(),
                StrictPublicJsonResponse.Contract.TRADING_RADAR_DETAILS, email)
                .onErrorMap(InvalidMediaTypeException.class, ignored -> new PublicTradingRadarPayloadException())
                .map(body -> matchDetails(body, codes));
    }

    private List<PublicTradingRadarRelay> matchDetails(JsonNode body, String[] codes) {
        if (body.size() != codes.length) {
            throw new PublicTradingRadarPayloadException();
        }
        for (int i = 0; i < codes.length; i++) {
            JsonNode stock = body.get(i).get("stock");
            if (!"台股".equals(stock.get("market").textValue())
                    || !codes[i].equals(stock.get("stockCode").textValue())) {
                throw new PublicTradingRadarPayloadException();
            }
        }
        return body.valueStream().map(PublicTradingRadarRelay::new).toList();
    }

    private Mono<JsonNode> relay(
            java.util.function.Function<org.springframework.web.util.UriBuilder, java.net.URI> uri,
            StrictPublicJsonResponse.Contract contract, String email) {
        return resolveOwner(email).flatMap(admin -> businessServicesClient.get()
                .uri(uri)
                .header(AuthConstants.HDR_USER_ID, String.valueOf(admin.id()))
                .header(AuthConstants.HDR_USER_ROLE, admin.role())
                .header(AuthConstants.HDR_USER_STATUS, admin.status())
                .accept(MediaType.APPLICATION_JSON)
                .exchangeToMono(response -> relayResponse(response, contract))
                .timeout(DOWNSTREAM_TIMEOUT)
                .onErrorMap(java.util.concurrent.TimeoutException.class,
                        ignored -> new PublicTradingRadarTimeoutException())
                .contextWrite(ctx -> ctx.delete(AuthConstants.CTX_IDENTITY)));
    }

    /**
     * email trim 後非空白時，owner 改由該帳號決定（僅需 {@code id}／{@code role}／{@code status} 非 null
     * 且 active，不必是 configured-admin——與既有 bootstrap 分支的唯一差異）；否則沿用既有
     * configured-admin bootstrap（Task 465：查找最多五秒，保留既有固定 503 契約）。
     */
    private Mono<BffUser> resolveOwner(String email) {
        String trimmed = normalizeEmail(email);
        if (trimmed != null) {
            return Mono.defer(() -> users.byEmail(trimmed))
                    .timeout(DOWNSTREAM_TIMEOUT)
                    .onErrorMap(ignored -> new PublicTradingRadarUnavailableException())
                    .switchIfEmpty(Mono.error(new PublicTradingRadarUnavailableException()))
                    .flatMap(account -> {
                        if (account == null || account.id() == null || account.role() == null
                                || account.status() == null || !account.isActive()) {
                            // 查無帳號與帳號非 ACTIVE 必須回完全相同的訊息，避免此參數成為帳號列舉工具。
                            return Mono.error(new PublicTradingRadarUnavailableException());
                        }
                        return Mono.just(account);
                    });
        }
        Mono<BffUser> bootstrap = Mono.defer(users::configuredAdmin)
                .timeout(DOWNSTREAM_TIMEOUT)
                .onErrorMap(ignored -> new PublicTradingRadarUnavailableException())
                .switchIfEmpty(Mono.error(new PublicTradingRadarUnavailableException()));
        return bootstrap.flatMap(admin -> {
            if (admin == null || admin.id() == null || admin.role() == null || admin.status() == null
                    || !admin.configuredAdmin() || !admin.isActive()) {
                return Mono.error(new PublicTradingRadarUnavailableException());
            }
            return Mono.just(admin);
        });
    }

    /** {@code null}／空白回傳 {@code null}（沿用 configured-admin）；格式不合法在呼叫 business 前就地拒絕。 */
    private String normalizeEmail(String email) {
        if (email == null) {
            return null;
        }
        String trimmed = email.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > EMAIL_MAX_LENGTH || !EMAIL.matcher(trimmed).matches()) {
            throw new PublicTradingRadarEmailRequestException();
        }
        return trimmed;
    }

    private Mono<JsonNode> relayResponse(
            ClientResponse response, StrictPublicJsonResponse.Contract contract) {
        if (response.statusCode().is2xxSuccessful()) {
            if (contract == StrictPublicJsonResponse.Contract.TRADING_RADAR_DETAILS
                    && !HttpStatus.OK.equals(response.statusCode())) {
                return response.releaseBody().then(Mono.error(new PublicTradingRadarPayloadException()));
            }
            return StrictPublicJsonResponse.decode(response, contract, PublicTradingRadarPayloadException::new);
        }
        if (response.statusCode().equals(HttpStatus.NOT_FOUND)) {
            return response.releaseBody().then(Mono.error(new PublicTradingRadarStockNotFoundException()));
        }
        return response.createException().flatMap(Mono::error);
    }

    private String singleSelector(List<String> values, Pattern pattern) {
        if (values == null || values.size() != 1 || values.getFirst() == null) {
            throw new PublicTradingRadarRequestException();
        }
        String normalized = values.getFirst().trim();
        if (normalized.isEmpty() || !pattern.matcher(normalized).matches()) {
            throw new PublicTradingRadarRequestException();
        }
        return normalized;
    }
}
