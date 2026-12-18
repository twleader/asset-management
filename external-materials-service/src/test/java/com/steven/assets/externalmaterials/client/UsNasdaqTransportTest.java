package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Request;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UsNasdaqTransportTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 17);
    private static final Request HISTORY = new Request("NASDAQ", "SPY", DAY, true);
    private final HttpClient http = mock(HttpClient.class);
    private final UsNasdaqTransport transport = new UsNasdaqTransport(http);

    @Test
    void onlyFixedDirectGetWithIsolatedHeadersForBothKindsOfQuote() throws Exception {
        try (var client = UsNasdaqTransport.newClient()) {
            assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
            assertThat(client.followRedirects()).isEqualTo(HttpClient.Redirect.NEVER);
            assertThat(client.connectTimeout()).contains(Duration.ofSeconds(5));
            assertThat(client.authenticator()).isEmpty();
            assertThat(client.cookieHandler()).isEmpty();
        }
        byte[] raw = "{\"data\":null}".getBytes(StandardCharsets.UTF_8);
        var other = mock(HttpClient.class);
        var sources = new UsPriceBasisSources("finmind-only", transport, other);
        when(http.sendAsync(any(), any())).thenAnswer(call -> completed(200, raw));
        assertThat(transport.info("BRK.B", false).body()).isSameAs(raw);
        assertThat(transport.info("SPY", true).body()).isSameAs(raw);
        assertThat(sources.fetch(HISTORY).body()).isSameAs(raw);
        var stock = new Request("NASDAQ", "AAPL", DAY, false);
        assertThat(sources.fetch(stock).body()).isSameAs(raw);
        verifyNoInteractions(other);
        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(4)).sendAsync(requests.capture(), any());
        var all = requests.getAllValues();
        assertThat(all).extracting(r -> r.uri().toString()).containsExactly(
                "https://api.nasdaq.com/api/quote/BRK.B/info?assetClass=stocks",
                "https://api.nasdaq.com/api/quote/SPY/info?assetClass=etf", HISTORY.url(), stock.url());
        for (var request : all) {
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.bodyPublisher()).isEmpty();
            assertThat(request.version()).contains(HttpClient.Version.HTTP_1_1);
            assertThat(request.timeout()).contains(Duration.ofSeconds(
                    request.uri().getPath().endsWith("/info") ? 20 : 15));
            assertThat(request.headers().map()).isEqualTo(Map.of(
                    "User-Agent", List.of("SRPP/1.0"), "Accept", List.of("application/json, text/plain, */*"),
                    "Accept-Language", List.of("en-US,en;q=0.9"), "Accept-Encoding", List.of("identity")));
        }
    }

    @Test
    void invalidSymbolAndOtherProvidersCannotEnterNasdaqTransport() {
        for (String code : new String[]{null, "", "aapl", "../SPY", "SPY?x", "SPY#x", ".A",
                "ABCDEFGHIJKLMNOPQRSTU", "A\n", "A B", "A%2FB"}) {
            assertThatThrownBy(() -> transport.info(code, true)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> transport.historical(new Request("FINMIND", "AAPL", DAY, false)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(http);
    }

    @Test
    void onlyFinMindReceivesItsTokenAndItsEchoStillFails() throws Exception {
        var other = mock(HttpClient.class);
        var sources = new UsPriceBasisSources("finmind-only", transport, other);
        var finmind = new Request("FINMIND", "AAPL", DAY, false);
        var yahoo = new Request("YAHOO", "AAPL", DAY, false);
        when(other.sendAsync(any(), any())).thenAnswer(call -> completed(200, new byte[]{1}))
                .thenAnswer(call -> completed(200, "finmind-only".getBytes(StandardCharsets.UTF_8)));
        assertThat(sources.fetch(yahoo).status()).isEqualTo(200);
        assertThatThrownBy(() -> sources.fetch(finmind)).isInstanceOf(IOException.class)
                .hasMessage("US_SOURCE_CREDENTIAL_ECHO");
        verifyNoInteractions(http);
        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(other, times(2)).sendAsync(requests.capture(), any());
        var all = requests.getAllValues();
        assertThat(all).extracting(r -> r.uri().toString()).containsExactly(yahoo.url(), finmind.url());
        assertThat(all.getFirst().headers().firstValue("Authorization")).isEmpty();
        assertThat(all.getLast().headers().firstValue("Authorization")).contains("Bearer finmind-only");
        assertThat(all).allSatisfy(r -> {
            assertThat(r.headers().firstValue("User-Agent")).contains("Mozilla/5.0");
            assertThat(r.headers().firstValue("Accept")).contains("application/json");
        });
    }

    @Test
    void onlyIoFailureWithoutStatusSignalsTransportRetry() throws Exception {
        when(http.sendAsync(any(), any())).thenAnswer(call -> CompletableFuture.failedFuture(new IOException()))
                .thenAnswer(call -> CompletableFuture.failedFuture(new IllegalStateException()))
                .thenAnswer(call -> completed(503, new byte[]{1}))
                .thenAnswer(call -> completed(404, new byte[0]))
                .thenAnswer(call -> CompletableFuture.failedFuture(new InterruptedException()));
        assertThatThrownBy(() -> transport.historical(HISTORY)).isInstanceOf(IOException.class);
        var internalFailure = transport.historical(HISTORY);
        assertThat(internalFailure.status()).isZero();
        assertThat(internalFailure.body()).isNull();
        assertThat(transport.historical(HISTORY).status()).isEqualTo(503);
        assertThat(transport.historical(HISTORY).status()).isEqualTo(404);
        assertThatThrownBy(() -> transport.historical(HISTORY)).isInstanceOf(InterruptedException.class);
        verify(http, times(5)).sendAsync(any(), any());
    }

    @Test
    void cappedAndTruncatedBodiesRetainReceivedStatusWithoutRetry() throws Exception {
        var subscription = mock(Flow.Subscription.class);
        when(http.sendAsync(any(), any())).thenAnswer(call -> {
            var subscriber = handler(call.getArgument(1), 200);
            subscriber.onSubscribe(subscription);
            subscriber.onNext(List.of(ByteBuffer.allocate(VanguardDividendClient.BODY_LIMIT)));
            verify(subscription, never()).cancel();
            subscriber.onNext(List.of(ByteBuffer.allocate(1)));
            return subscriber.getBody().toCompletableFuture().thenApply(body -> failOnBody());
        }).thenAnswer(call -> {
            handler(call.getArgument(1), 502);
            return CompletableFuture.failedFuture(new IOException("truncated"));
        });
        var info = transport.info("SPY", true);
        verify(subscription).cancel();
        assertThat(info.status()).isEqualTo(200);
        assertThat(info.body()).isNull();
        var history = transport.historical(HISTORY);
        assertThat(history.status()).isEqualTo(502);
        assertThat(history.body()).isNull();
        verify(http, times(2)).sendAsync(any(), any());
    }

    @Test
    void timeoutBoundIncludesBodyAndPendingRequestsAreCancelledOnTimeoutOrInterrupt() throws Exception {
        var beforeHeaders = mock(CompletableFuture.class);
        var afterHeaders = mock(CompletableFuture.class);
        var interrupted = mock(CompletableFuture.class);
        when(beforeHeaders.get(15, TimeUnit.SECONDS)).thenThrow(new TimeoutException());
        when(afterHeaders.get(15, TimeUnit.SECONDS)).thenThrow(new TimeoutException());
        when(interrupted.get(20, TimeUnit.SECONDS)).thenThrow(new InterruptedException());
        when(http.sendAsync(any(), any())).thenAnswer(call -> beforeHeaders)
                .thenAnswer(call -> {
                    handler(call.getArgument(1), 200);
                    return afterHeaders;
                }).thenAnswer(call -> interrupted);
        assertThatThrownBy(() -> transport.historical(HISTORY)).isInstanceOf(IOException.class);
        var failedBody = transport.historical(HISTORY);
        assertThat(failedBody.status()).isEqualTo(200);
        assertThat(failedBody.body()).isNull();
        assertThatThrownBy(() -> transport.info("AAPL", false)).isInstanceOf(InterruptedException.class);
        for (var pending : List.of(beforeHeaders, afterHeaders, interrupted)) verify(pending).cancel(true);
    }

    private static HttpResponse.BodySubscriber<byte[]> handler(HttpResponse.BodyHandler<byte[]> handler, int status) {
        var info = mock(HttpResponse.ResponseInfo.class);
        when(info.statusCode()).thenReturn(status);
        return handler.apply(info);
    }

    private static HttpResponse<byte[]> failOnBody() {
        throw new AssertionError("oversized response must not complete");
    }

    static CompletableFuture<HttpResponse<byte[]>> completed(int status, byte[] body) {
        @SuppressWarnings("unchecked") HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return CompletableFuture.completedFuture(response);
    }
}
