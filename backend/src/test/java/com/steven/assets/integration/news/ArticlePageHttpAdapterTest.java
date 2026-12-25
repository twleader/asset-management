package com.steven.assets.integration.news;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class ArticlePageHttpAdapterTest {
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final ArticlePageHttpAdapter adapter = new ArticlePageHttpAdapter();
    private HttpServer server;
    private String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void returnsUtf8BodyForAny2xxWithTheOriginalRequestHeaders() {
        assertThat(adapter.fetch(base + "/200")).contains("<p>發布日</p>");
        assertThat(adapter.fetch(base + "/203")).contains("<p>發布日</p>");
        assertThat(requests).containsExactly(
                "GET /200|Mozilla/5.0|text/html,application/xhtml+xml",
                "GET /203|Mozilla/5.0|text/html,application/xhtml+xml");
    }

    @Test
    void followsRedirectsAndKeepsTheUserAgent() {
        assertThat(adapter.fetch(base + "/302")).contains("<p>發布日</p>");
        assertThat(requests).extracting(r -> r.substring(0, r.lastIndexOf('|')))
                .containsExactly("GET /302|Mozilla/5.0", "GET /200|Mozilla/5.0");
    }

    @Test
    void nonSuccessStatusesAreEmptyEvenWithABody() {
        for (int status : new int[]{304, 403, 404, 429, 500, 503}) {
            assertThat(adapter.fetch(base + "/" + status)).as("HTTP %s", status).isEmpty();
        }
    }

    @Test
    void invalidUrlAndConnectionFailureAreEmptyInsteadOfThrowing() {
        assertThat(adapter.fetch("http://bad host/")).isEmpty();
        assertThat(adapter.fetch(null)).isEmpty();
        server.stop(0);
        assertThat(adapter.fetch(base + "/200")).isEmpty();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + "|"
                    + headers.getFirst("User-Agent") + "|" + headers.getFirst("Accept"));
            int status = Integer.parseInt(exchange.getRequestURI().getPath().substring(1));
            if (status == 302) exchange.getResponseHeaders().add("Location", "/200");
            byte[] body = "<p>發布日</p>".getBytes(StandardCharsets.UTF_8);
            boolean noBody = status == 304;
            exchange.sendResponseHeaders(status, noBody ? -1 : body.length);
            if (!noBody) exchange.getResponseBody().write(body);
        }
    }
}
