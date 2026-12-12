package com.steven.assets.bff.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InvestmentReportSecurityTest {
    @LocalServerPort private int port;

    @Test void archiveHasOwnServiceGateAndUnauthenticatedBrowserCannotRead() {
        var client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        client.post().uri("/api/srpp/investment-reports").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}").exchange().expectStatus().isUnauthorized().expectBody()
                .jsonPath("$.code").isEqualTo("ARCHIVE_AUTHENTICATION_FAILED");
        client.get().uri("/api/bff/investment-reports?date=2026-12-11").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/bff/investment-reports/15").exchange().expectStatus().isUnauthorized();
        client.get().uri("/internal/investment-reports/15").exchange().expectStatus().isUnauthorized();
    }
}
