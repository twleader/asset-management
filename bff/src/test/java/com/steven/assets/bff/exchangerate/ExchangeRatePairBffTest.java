package com.steven.assets.bff.exchangerate;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ExchangeRatePairBffTest {
    private static final String PAGE = "/api/bff/exchange-rate/pair";
    private static final String BUSINESS = "/api/market-data/exchange-rate/pair";
    private static final String MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private final List<String> calls = new ArrayList<>();

    private WebTestClient page(ClientResponse response) {
        var client = WebClient.builder().exchangeFunction(request -> {
            calls.add(request.method() + " " + request.url());
            return Mono.just(response);
        }).build();
        return WebTestClient.bindToController(new ExchangeRateBffController(client)).build();
    }

    @Test
    void pureGetPreservesDirectionMonthsAndExactDecimalBody() {
        String json = "{\"base\":\"KRW\",\"quote\":\"USD\",\"rates\":[{\"midRate\":0.0007521300}]}";
        for (String months : List.of("", "&months=3")) {
            page(ClientResponse.create(HttpStatus.OK).header(HttpHeaders.CONTENT_TYPE, "application/json")
                    .body(json).build())
                    .get().uri(PAGE + "?base=KRW&quote=USD" + months).exchange()
                    .expectStatus().isOk().expectHeader().contentType("application/json")
                    .expectBody(String.class).isEqualTo(json);
        }
        assertThat(calls).containsExactly("GET " + BUSINESS + "?base=KRW&quote=USD&months=120",
                "GET " + BUSINESS + "?base=KRW&quote=USD&months=3");
    }

    @Test
    void exportPassesThroughTheSelectedPairDatesAndDownloadHeaders() {
        String filename = "attachment; filename=JPY_CNY.xlsx";
        page(ClientResponse.create(HttpStatus.OK).header(HttpHeaders.CONTENT_TYPE, MIME)
                .header(HttpHeaders.CONTENT_DISPOSITION, filename).body("PK").build())
                .get().uri(PAGE + "/export?base=JPY&quote=CNY&start=2026-12-01&end=2026-12-18")
                .exchange().expectStatus().isOk().expectHeader().contentType(MIME)
                .expectHeader().valueEquals(HttpHeaders.CONTENT_DISPOSITION, filename)
                .expectBody(byte[].class).isEqualTo("PK".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(calls).containsExactly("GET " + BUSINESS +
                "/export?base=JPY&quote=CNY&start=2026-12-01&end=2026-12-18");
    }

    @Test
    void backfillDelegatesOnlyOnePost() {
        page(ClientResponse.create(HttpStatus.OK).header(HttpHeaders.CONTENT_TYPE, "application/json")
                .body("{\"counts\":{\"JPY\":0,\"KRW\":10}}").build())
                .post().uri(PAGE + "/backfill?base=JPY&quote=KRW").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.counts.JPY").isEqualTo(0).jsonPath("$.counts.KRW").isEqualTo(10);
        assertThat(calls).containsExactly("POST " + BUSINESS + "/backfill?base=JPY&quote=KRW");
    }

    @Test
    void missingParametersAreRejectedAndUpstreamErrorsPassThrough() {
        var client = page(ClientResponse.create(HttpStatus.BAD_REQUEST).header(HttpHeaders.CONTENT_TYPE,
                "application/problem+json").body("{\"detail\":\"invalid pair\"}").build());
        client.get().uri(PAGE + "?base=USD").exchange().expectStatus().isBadRequest();
        client.get().uri(PAGE + "/export?base=USD&quote=TWD&start=2026-01-01").exchange()
                .expectStatus().isBadRequest();
        assertThat(calls).isEmpty();
        client.get().uri(PAGE + "?base=USD&quote=USD").exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").isEqualTo("invalid pair");
        page(ClientResponse.create(HttpStatus.SERVICE_UNAVAILABLE).build())
                .get().uri(PAGE + "?base=JPY&quote=KRW").exchange().expectStatus().isEqualTo(503);
    }
}
