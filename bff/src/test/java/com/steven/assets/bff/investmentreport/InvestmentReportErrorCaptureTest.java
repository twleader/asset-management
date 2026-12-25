package com.steven.assets.bff.investmentreport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.bff.apierrorlogs.ApiErrorLogDiagnosticRenderer;
import com.steven.assets.bff.apierrorlogs.ApiErrorLogIngestClient;
import com.steven.assets.bff.apierrorlogs.NginxGatewayFailureLogTailer;
import com.steven.assets.bff.apierrorlogs.PublicApiErrorCaptureWebFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** 歸檔路由的 5xx 恰記一筆，Controller 直接回傳的 401／409 不記錄（Task 699）。 */
class InvestmentReportErrorCaptureTest {
    private static final String TOKEN = "synthetic-archive-token";
    private static final String BODY = "{\"html\":\"synthetic-report-body\"}";
    private static final String KEY = "OPEN_SRPP_INVESTMENT_REPORTS";
    private static final String NAME = "SRPP 投資報告歸檔";

    @TempDir Path temp;
    private final ApiErrorLogIngestClient ingest = mock(ApiErrorLogIngestClient.class);

    @Test void unreachableUpstreamRecordsExactlyOnceWithoutBodyOrToken() {
        post(Mono.error(new IllegalStateException("down " + TOKEN + BODY)), TOKEN)
                .expectStatus().isEqualTo(HttpStatus.BAD_GATEWAY);
        assertRecordedOnce(502);
    }

    @Test void upstream5xxRecordsExactlyOnceWithoutBodyOrToken() {
        post(reply(HttpStatus.SERVICE_UNAVAILABLE), TOKEN).expectStatus().is5xxServerError();
        assertThat(mockingDetails(ingest).getInvocations()).hasSize(1);
        assertNoSecrets();
    }

    @Test void unauthorizedAndConflictAreNotRecorded() {
        post(reply(HttpStatus.CONFLICT), "wrong").expectStatus().isUnauthorized();
        post(reply(HttpStatus.CONFLICT), TOKEN).expectStatus().isEqualTo(HttpStatus.CONFLICT);
        verifyNoInteractions(ingest);
    }

    @Test void gatewayConnectionFailureRecordsExactlyOnce() throws Exception {
        String at = LocalDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss"));
        Path log = Files.writeString(temp.resolve("error.log"), at + " [error] 1#1: connect() failed, request: \"POST "
                + InvestmentReportBffController.ARCHIVE_PATH + " HTTP/1.1\"\n");
        new NginxGatewayFailureLogTailer(log.toString(), ingest, new ApiErrorLogDiagnosticRenderer("")).tail();
        verify(ingest).ingest(eq(KEY), eq(NAME), any(), any(), any(), eq(502), any(String.class));
        verifyNoMoreInteractions(ingest);
    }

    private WebTestClient.ResponseSpec post(Mono<ClientResponse> upstream, String token) {
        var service = new InvestmentReportBffService(
                WebClient.builder().exchangeFunction(request -> upstream).build(), new ObjectMapper(), TOKEN);
        return WebTestClient.bindToController(new InvestmentReportBffController(service, TOKEN))
                .webFilter(new PublicApiErrorCaptureWebFilter(ingest, new ApiErrorLogDiagnosticRenderer("")))
                .build().post().uri(InvestmentReportBffController.ARCHIVE_PATH)
                .header(InvestmentReportBffService.TOKEN_HEADER, token)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(BODY).exchange();
    }

    private static Mono<ClientResponse> reply(HttpStatus status) {
        return Mono.just(ClientResponse.create(status)
                .header("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                .body("{\"code\":\"UPSTREAM\",\"detail\":\"synthetic-report-body\"}").build());
    }

    private void assertRecordedOnce(int status) {
        verify(ingest).ingest(eq(KEY), eq(NAME), any(), any(), any(), eq(status), isNull());
        verifyNoMoreInteractions(ingest);
        assertNoSecrets();
    }

    private void assertNoSecrets() {
        assertThat(mockingDetails(ingest).getInvocations()).allSatisfy(call ->
                assertThat(java.util.Arrays.toString(call.getArguments()))
                        .doesNotContain(TOKEN).doesNotContain("synthetic-report-body"));
    }
}
