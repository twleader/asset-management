package com.steven.assets.externalmaterials.client;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@link TxNightReportClient} 與 {@link TyphoonNoticeClient} 的 HTTP 行為，只連本機測試伺服器。 */
class HtmlSourceClientsTest {
    private static final Duration LONG = Duration.ofSeconds(10);
    private static final Duration SHORT = Duration.ofMillis(200);

    private final AtomicReference<Headers> received = new AtomicReference<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        respond("/ok", 200);
        respond("/error", 503);
        server.createContext("/moved", exchange -> {
            exchange.getResponseHeaders().add("Location", "/ok");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        release.countDown();
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void productionEndpointsAndTimeoutsAreUnchanged() {
        assertThat(TxNightReportClient.SOURCE).hasToString(
                "https://www.taifex.com.tw/cht/3/futDailyMarketExcel?marketCode=1&commodity_id=TX");
        assertThat(TxNightReportClient.REQUEST_TIMEOUT).isEqualTo(Duration.ofSeconds(8));
        assertThat(TyphoonNoticeClient.SOURCE).hasToString("https://www.dgpa.gov.tw/typh/daily/nds.html");
        assertThat(TyphoonNoticeClient.REQUEST_TIMEOUT).isEqualTo(Duration.ofSeconds(15));
    }

    @Test
    void springCreatesBothClients() {
        try (var context = new AnnotationConfigApplicationContext(
                TxNightReportClient.class, TyphoonNoticeClient.class)) {
            assertThat(context.getBean(TxNightReportClient.class)).isNotNull();
            assertThat(context.getBean(TyphoonNoticeClient.class)).isNotNull();
        }
    }

    @Test
    void txReportReturnsBodyOnlyFor200AndDoesNotFollowRedirects() throws Exception {
        assertThat(new TxNightReportClient(uri("/ok"), LONG).fetchReport()).contains("臺北市");
        assertThat(new TxNightReportClient(uri("/error"), LONG).fetchReport()).isEmpty();
        assertThat(new TxNightReportClient(uri("/moved"), LONG).fetchReport()).isEmpty();
    }

    @Test
    void txReportPropagatesTimeoutAndInterruption() {
        assertThatThrownBy(() -> new TxNightReportClient(uri("/slow"), SHORT).fetchReport())
                .isInstanceOf(HttpTimeoutException.class);
        assertInterrupted(() -> new TxNightReportClient(uri("/slow"), LONG).fetchReport());
    }

    @Test
    void typhoonNoticeSendsHeadersAndFollowsRedirects() throws Exception {
        assertThat(new TyphoonNoticeClient(uri("/moved"), LONG).fetchNotice()).isEqualTo("臺北市");
        assertThat(received.get().getFirst("User-Agent")).isEqualTo("Mozilla/5.0");
        assertThat(received.get().getFirst("Accept")).isEqualTo("text/html");
    }

    @Test
    void typhoonNoticeRejectsNon200AndPropagatesTimeoutAndInterruption() {
        assertThatThrownBy(() -> new TyphoonNoticeClient(uri("/error"), LONG).fetchNotice())
                .isInstanceOf(IllegalStateException.class).hasMessage("DGPA HTTP 503");
        assertThatThrownBy(() -> new TyphoonNoticeClient(uri("/slow"), SHORT).fetchNotice())
                .isInstanceOf(HttpTimeoutException.class);
        assertInterrupted(() -> new TyphoonNoticeClient(uri("/slow"), LONG).fetchNotice());
    }

    private static void assertInterrupted(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(call).isInstanceOf(InterruptedException.class);
        } finally {
            Thread.interrupted();
        }
    }

    private void respond(String path, int status) {
        server.createContext(path, exchange -> {
            received.set(exchange.getRequestHeaders());
            byte[] body = "臺北市".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }
}
