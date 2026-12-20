package com.steven.assets.bff.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.bff.apierrorlogs.OpenApiRouteCatalog;
import com.steven.assets.bff.common.BusinessErrorAdvice;
import com.steven.assets.bff.security.AuthConstants;
import com.steven.assets.bff.security.BusinessUserClient;
import com.steven.assets.bff.security.TenantIdentity;
import com.steven.assets.bff.tradingradar.PublicTradingRadarController;
import com.steven.assets.bff.tradingradar.PublicTradingRadarExceptionAdvice;
import com.steven.assets.bff.tradingradar.PublicTradingRadarService;
import com.steven.assets.bff.tradingradar.PublicTradingRadarTimeoutException;
import com.steven.assets.bff.tradingradar.PublicTradingRadarUnavailableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.steven.assets.bff.publicapi.PublicContractJsonFixtures.TRADING_RADAR_STOCK_DETAIL;
import static org.assertj.core.api.Assertions.assertThat;

/** Task 686: one tenant, one complete current read and no partial projection. */
class PublicTradingRadarDetailsTest {
    private static final String PATH = "/api/public/trading-radar/details";
    private static final String INTERNAL = "/internal/public-trading-radar/current/details";
    private static final String OWNER = "/internal/users/configured-admin";
    private static final String ACCOUNT = "/internal/users/by-email";
    private static final String ADMIN = """
            {"id":1,"role":"ADMIN","status":"ACTIVE","protectedAdmin":true}
            """;
    private static final String USER = """
            {"id":2,"role":"USER","status":"ACTIVE","protectedAdmin":false}
            """;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ExchangeStrategies CODECS = ExchangeStrategies.builder()
            .codecs(cfg -> cfg.defaultCodecs().maxInMemorySize(16 * 1024 * 1024)).build();
    private final List<ClientRequest> calls = new CopyOnWriteArrayList<>();

    private static String codes(int count) {
        return IntStream.range(0, count).mapToObj(i -> "%04d".formatted(50 + i)).collect(Collectors.joining(","));
    }

    private static String batch(String codes) {
        return Arrays.stream(codes.split(","))
                .map(code -> TRADING_RADAR_STOCK_DETAIL.replace("\"2330\"", "\"" + code + "\""))
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static Mono<ClientResponse> json(String body) {
        return response(HttpStatus.OK, "application/json", body);
    }

    private static Mono<ClientResponse> response(HttpStatus status, String contentType, String body) {
        return Mono.fromSupplier(() -> ClientResponse.create(status, CODECS)
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .header(HttpHeaders.LOCATION, "secret").body(body).build());
    }

    private PublicTradingRadarService service(Mono<ClientResponse> account, Mono<ClientResponse> details) {
        WebClient business = WebClient.builder().baseUrl("http://business.invalid")
                .filter(WebClientConfig.tenantHeaderFilter())
                .exchangeFunction(req -> {
                    calls.add(req);
                    return switch (req.url().getPath()) {
                        case OWNER, ACCOUNT -> account;
                        case INTERNAL -> details;
                        default -> Mono.error(new AssertionError("unexpected downstream request"));
                    };
                }).build();
        return new PublicTradingRadarService(new BusinessUserClient(business), business);
    }

    private WebTestClient client(Mono<ClientResponse> account, Mono<ClientResponse> details) {
        return WebTestClient.bindToController(new PublicTradingRadarController(service(account, details)))
                .controllerAdvice(new PublicTradingRadarExceptionAdvice(), new BusinessErrorAdvice())
                .webFilter((exchange, chain) -> chain.filter(exchange)
                        .contextWrite(ctx -> ctx.put(AuthConstants.CTX_IDENTITY, new TenantIdentity(999L, "USER", "ACTIVE"))))
                .configureClient().codecs(cfg -> cfg.defaultCodecs().maxInMemorySize(16 * 1024 * 1024)).build();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 40})
    void exactSingleReadPreservesAllFieldsAndOwnerIsolation(int count) {
        String csv = count == 1 ? "00A.0-b" : codes(count);
        String body = batch(csv);
        boolean personal = count > 1;
        String url = PATH + "?market=台股&stockCodes=" + csv.replace(",", "%2C")
                + (personal ? "&email=selected@example.invalid" : "");
        client(json(personal ? USER : ADMIN), json(body)).get().uri(URI.create(url))
                .header(AuthConstants.HDR_USER_ID, "77").header(HttpHeaders.AUTHORIZATION, "secret")
                .cookie("SESSION", "secret").exchange()
                .expectStatus().isOk().expectHeader().doesNotExist(HttpHeaders.LOCATION)
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody().consumeWith(result ->
                        assertThat(result.getResponseBodyContent()).containsExactly(body.getBytes(StandardCharsets.UTF_8)));

        assertThat(calls).hasSize(2).allSatisfy(req -> {
            assertThat(req.method()).isEqualTo(HttpMethod.GET);
            assertThat(req.headers().containsHeader(HttpHeaders.AUTHORIZATION)).isFalse();
            assertThat(req.cookies()).isEmpty();
        });
        ClientRequest lookup = calls.getFirst();
        assertThat(lookup.url().getPath()).isEqualTo(personal ? ACCOUNT : OWNER);
        assertThat(lookup.url().getQuery()).isEqualTo(personal ? "email=selected@example.invalid" : null);
        for (String header : List.of(AuthConstants.HDR_USER_ID, AuthConstants.HDR_USER_ROLE, AuthConstants.HDR_USER_STATUS)) {
            assertThat(lookup.headers().getFirst(header)).isNull();
        }
        ClientRequest request = calls.getLast();
        assertThat(request.url().getQuery()).isEqualTo("market=台股&stockCodes=" + csv);
        assertThat(request.headers().getFirst(AuthConstants.HDR_USER_ID)).isEqualTo(personal ? "2" : "1");
        assertThat(request.headers().getFirst(AuthConstants.HDR_USER_ROLE)).isEqualTo(personal ? "USER" : "ADMIN");
        assertThat(request.headers().getFirst(AuthConstants.HDR_USER_STATUS)).isEqualTo("ACTIVE");
    }

    @Test
    void invalidSelectorFailsBeforeAnyOwnerOrDataIo() {
        var client = client(json(ADMIN), json("[]"));
        for (String query : List.of("", "market=台股", "stockCodes=001", "market=美股&stockCodes=0050",
                "market=台股&market=台股&stockCodes=0050", "market=台股&stockCodes=0050&ownerId=1",
                "market=台股&stockCodes=0050&stockCodes=0051", "market=台股&stockCodes", "market=台股&stockCodes=",
                "market=台股&stockCodes=0050,0050", "market=台股&stockCodes=0050,", "market=台股&stockCodes=0050,,0051",
                "market=台股&stockCodes=0050%20", "market=台股&stockCodes=%252C", "market=台股&stockCodes=xxxxxxxxxxxxx",
                "market=台股&stockCodes=0050!", "market=台股&stockCodes=" + codes(41))) {
            client.get().uri(URI.create(PATH + "?" + query)).exchange().expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.title").isEqualTo("Invalid trading radar request");
        }
        for (String email : List.of("email", "email=", "email=%20", "email=bad", "email=x@a.org&email=x@a.org")) {
            client.get().uri(URI.create(PATH + "?market=美股&" + email)).exchange().expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.title").isEqualTo("Invalid trading radar email");
        }
        String valid = "?market=台股&stockCodes=0050";
        for (String alias : List.of(PATH + ";alternate", PATH.replace("details", "d%65tails"))) {
            client.get().uri(URI.create(alias + valid)).exchange().expectStatus().is4xxClientError();
        }
        client.method(HttpMethod.GET).uri(PATH + valid).contentLength(1).bodyValue("x")
                .exchange().expectStatus().isBadRequest();
        client.method(HttpMethod.GET).uri(PATH + valid + "&email=bad").contentLength(1).bodyValue("x")
                .exchange().expectStatus().isBadRequest().expectBody()
                .jsonPath("$.title").isEqualTo("Invalid trading radar email");
        assertThat(calls).isEmpty();
    }

    @Test
    void wrongOwnerNeverReachesCurrentRead() {
        client(json(USER), json("[]")).get().uri(PATH + "?market=台股&stockCodes=0050")
                .exchange().expectStatus().isEqualTo(503);
        client(json(USER.replace("ACTIVE", "DISABLED")), json("[]")).get()
                .uri(PATH + "?market=台股&stockCodes=0050&email=x@a.org")
                .exchange().expectStatus().isEqualTo(503);
        assertThat(calls).extracting(call -> call.url().getPath()).containsExactly(OWNER, ACCOUNT);
    }

    @Test
    void invalidPartialOrMixedSnapshotNeverReleasesAnyRows() throws IOException {
        String valid = batch("0050,0051");
        List<String> bad = new ArrayList<>(List.of("", "[]", TRADING_RADAR_STOCK_DETAIL, valid + "{}",
                batch("0050"), batch("0051,0050"), batch("0050,0050"), batch("0050,0051,0052"), batch(codes(41)),
                valid.replace("2026-08-26T00:00:00Z", "invalid-time"),
                valid.replace("\"台股\"", "\"美股\""), valid.replace("\"台股\"", "null"),
                valid.replace("\"stockCode\":", "\"stockCode\":\"0051\",\"stockCode\":"),
                valid.replace("\"stockName\":", "\"secret\":true,\"stockName\":"),
                valid.replace("\"held\":false", "\"held\":0"), valid.replace("\"held\":false,", "")));
        for (String key : List.of("ruleVersion", "actionPolicyVersion", "generatedAt", "market", "usMarket")) {
            var mixed = JSON.readTree(valid);
            ObjectNode second = (ObjectNode) mixed.get(1);
            if (second.get(key).isObject()) {
                ((ObjectNode) second.get(key)).put("price", 12345);
            } else {
                second.put(key, "2026-08-26T00:00:01Z");
            }
            bad.add(mixed.toString());
        }
        for (String body : bad) {
            expectProblem(json(body), 502);
        }
        expectProblem(response(HttpStatus.PARTIAL_CONTENT, "application/json", valid), 502);
        expectProblem(response(HttpStatus.OK, "text/html", valid), 502);
        expectProblem(response(HttpStatus.OK, "bogus", valid), 502);
        expectProblem(response(HttpStatus.NOT_FOUND, "application/json", "secret"), 404);
        expectProblem(response(HttpStatus.INTERNAL_SERVER_ERROR, "application/json", "secret"), 502);
    }

    @Test
    void refusePayloadBeyondBusinessClientLimitEvenWithOtherwiseValidJson() {
        expectProblem(json(" ".repeat(16 * 1024 * 1024) + batch("0050,0051")), 502);
    }

    private void expectProblem(Mono<ClientResponse> reply, int status) {
        client(json(ADMIN), reply).get().uri(PATH + "?market=台股&stockCodes=0050,0051").exchange()
                .expectStatus().isEqualTo(status).expectHeader().doesNotExist(HttpHeaders.LOCATION)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(status).consumeWith(result ->
                        assertThat(new String(result.getResponseBodyContent(), StandardCharsets.UTF_8))
                                .doesNotContain("secret", "stockCode", "ruleVersion"));
    }

    @Test
    void fiveSecondTimeoutCancelsEachStage() {
        for (int stage = 0; stage < 3; stage++) {
            var cancelled = new AtomicBoolean();
            var never = Mono.<ClientResponse>never().doOnCancel(() -> cancelled.set(true));
            var service = service(stage == 2 ? json(ADMIN) : never, never);
            var query = new LinkedMultiValueMap<String, String>();
            query.add("stockCodes", "0050");
            query.add("market", "台股");
            if (stage == 1) {
                query.add("email", "x@a.org");
            }
            StepVerifier.withVirtualTime(() -> service.details(query, false)).expectSubscription()
                    .expectNoEvent(Duration.ofMillis(4999)).thenAwait(Duration.ofMillis(1))
                    .expectError(stage == 2 ? PublicTradingRadarTimeoutException.class : PublicTradingRadarUnavailableException.class)
                    .verify(Duration.ofSeconds(2));
            assertThat(cancelled).isTrue();
        }
        assertThat(calls).extracting(call -> call.url().getPath()).containsExactly(OWNER, ACCOUNT, OWNER, INTERNAL);
    }

    @Test
    void operationCatalogIncludesOnlyTheExactGet() {
        assertThat(OpenApiRouteCatalog.ROUTES).containsEntry("GET " + PATH,
                new OpenApiRouteCatalog.Operation("OPEN_TRADING_RADAR_DETAILS", "台股批次交易雷達"))
                .doesNotContainKeys("POST " + PATH, "HEAD " + PATH, "GET " + PATH + "/extra");
    }
}
