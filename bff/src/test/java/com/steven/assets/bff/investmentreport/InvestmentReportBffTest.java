package com.steven.assets.bff.investmentreport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.bff.config.WebClientConfig;
import com.steven.assets.bff.security.AuthConstants;
import com.steven.assets.bff.security.TenantIdentity;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ReactorResourceFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

class InvestmentReportBffTest {
    private static final String TOKEN = "synthetic-archive-token";
    private static final String HEADER = "X-SRPP-Report-Archive-Token";
    private static final String ARCHIVE = InvestmentReportBffController.ARCHIVE_PATH;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AtomicReference<ClientRequest> relayed = new AtomicReference<>();
    private final WebTestClient client = WebTestClient.bindToController(new InvestmentReportBffController(
            new InvestmentReportBffService(WebClient.builder().exchangeFunction(request -> {
                relayed.set(request);
                return Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body("{\"id\":1}").build());
            }).build(), JSON, TOKEN), TOKEN)).build();

    @Test void rejectsInvalidCredentialAndOversizeBeforeRelay() {
        client.post().uri(ARCHIVE).contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                .expectStatus().isUnauthorized().expectBody()
                .jsonPath("$.code").isEqualTo("ARCHIVE_AUTHENTICATION_FAILED");
        client.post().uri(ARCHIVE).header(HEADER, TOKEN, TOKEN)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isUnauthorized();
        client.post().uri(ARCHIVE).header(HEADER, TOKEN)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("x".repeat(2 * 1024 * 1024 + 1)).exchange()
                .expectStatus().isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(relayed.get()).isNull();
    }

    @Test void forwardsOnlyToInternalArchiveAndDisablesCaching() {
        client.post().uri(ARCHIVE).header(HEADER, TOKEN)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                .expectStatus().isOk().expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectBody().jsonPath("$.id").isEqualTo(1);
        assertThat(relayed.get().url().getPath()).isEqualTo("/internal/srpp/investment-reports");
        assertThat(relayed.get().headers().getFirst(HEADER)).isEqualTo(TOKEN);
    }

    @Test void productionBusinessClientReturnsFullSizeDetailWithAdminIdentity() {
        int maxReportBytes = 2 * 1024 * 1024;
        String json = "{\"id\":1,\"html\":\"<p>" + "Z".repeat(maxReportBytes) + "</p>\",\"text\":\"正文\"}";
        AtomicReference<String> forwardedIdentity = new AtomicReference<>();
        var server = HttpServer.create().host("127.0.0.1").port(0)
                .route(routes -> routes.get("/internal/investment-reports/1", (request, response) -> {
                    forwardedIdentity.set(request.requestHeaders().get(AuthConstants.HDR_USER_ROLE));
                    return response.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .sendString(Mono.just(json));
                })).bindNow();
        try {
            var configuration = new WebClientConfig(new ObjectMapper());
            ReflectionTestUtils.setField(configuration, "businessServicesUrl", "http://127.0.0.1:" + server.port());
            var resources = new StaticListableBeanFactory().getBeanProvider(ReactorResourceFactory.class);
            var service = new InvestmentReportBffService(
                    configuration.businessServicesClient(WebClient.builder(), resources), JSON, TOKEN);

            var detail = service.detail(1)
                    .contextWrite(context -> context.put(AuthConstants.CTX_IDENTITY,
                            new TenantIdentity(1L, "ADMIN", "ACTIVE")))
                    .block(Duration.ofSeconds(10));

            assertThat(forwardedIdentity.get()).isEqualTo("ADMIN");
            assertThat(detail).isNotNull();
            assertThat(detail.status()).isEqualTo(200);
            assertThat(detail.body()).isEqualTo(json.getBytes(StandardCharsets.UTF_8));
        } finally {
            server.disposeNow();
        }
    }

    @Test void listKeepsUpstreamOrderInThreeSessionsAndPairsOnlyExactLegacyRun() throws Exception {
        String paired = "legacy:" + "a".repeat(64);
        String missing = "legacy:" + "b".repeat(64);
        var reports = List.of(
                summary(10, paired + ".appendix", "TW_MORNING", "LEGACY_APPENDIX"),
                summary(9, "us-latest", "US", "DAILY"),
                summary(8, missing + ".appendix", "TW_MORNING", "LEGACY_APPENDIX"),
                summary(7, "another-tw-daily", "TW_MORNING", "DAILY"),
                summary(6, paired + ".daily", "TW_MORNING", "DAILY")
        );
        String upstreamBody = JSON.writeValueAsString(reports);
        var business = WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body(upstreamBody).build())).build();
        var archive = new InvestmentReportBffController(
                new InvestmentReportBffService(business, JSON, TOKEN), TOKEN);
        WebTestClient.bindToController(archive).build()
                .get().uri("/api/bff/investment-reports?date=2026-12-11").exchange()
                .expectStatus().isOk().expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectBody()
                .jsonPath("$.sessions.length()").isEqualTo(3)
                .jsonPath("$.sessions[0].code").isEqualTo("TW_MORNING")
                .jsonPath("$.sessions[0].reports[0].id").isEqualTo(7)
                .jsonPath("$.sessions[0].reports[1].id").isEqualTo(6)
                .jsonPath("$.sessions[1].code").isEqualTo("TW_NOON")
                .jsonPath("$.sessions[1].reports").isEmpty()
                .jsonPath("$.sessions[2].code").isEqualTo("US")
                .jsonPath("$.sessions[2].reports[0].id").isEqualTo(9)
                .jsonPath("$.appendices[0].report.id").isEqualTo(10)
                .jsonPath("$.appendices[0].original.id").isEqualTo(6)
                .jsonPath("$.appendices[1].report.id").isEqualTo(8)
                .jsonPath("$.appendices[1].original").hasJsonPath()
                .jsonPath("$.appendices[1].original").doesNotExist();
    }

    private static InvestmentReportListing.Summary summary(long id, String key, String session, String kind) {
        return new InvestmentReportListing.Summary(id, key, "2026-12-11", session, "Codex", kind,
                "IMPORTED", "歷史報告", "2026-12-11T00:00:00Z", "b".repeat(64));
    }
}
