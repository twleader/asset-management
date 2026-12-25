package com.steven.assets.integration.news;

import com.steven.assets.service.port.ArticlePageFetchPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/** 短 UA {@code Mozilla/5.0}（長 Chrome UA 易被 WAF 擋）、短逾時、跟隨轉址。 */
@Slf4j
@Component
public class ArticlePageHttpAdapter implements ArticlePageFetchPort {
    /** 連線與請求逾時（抓不到即由呼叫端降級，故取短值不拖慢 poller）。 */
    private static final Duration TIMEOUT = Duration.ofSeconds(6);

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public Optional<String> fetch(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("User-Agent", "Mozilla/5.0")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() / 100 != 2) return Optional.empty();
            return Optional.ofNullable(resp.body());
        } catch (Exception e) {
            log.debug("今日股市分析：回抓新聞發布日失敗（url={}）: {}", url, e.getMessage());
            return Optional.empty();
        }
    }
}
