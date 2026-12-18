package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Request;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Source;
import com.steven.assets.externalmaterials.service.port.UsPriceBasisSourcePort;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Fixed public endpoints. FinMind credentials never enter receipt URLs or error diagnostics. */
@Component
public final class UsPriceBasisSources implements UsPriceBasisSourcePort {
    private final HttpClient http;
    private final UsNasdaqTransport nasdaq;
    private final String token;

    @Autowired
    UsPriceBasisSources(@Value("${finmind.token:${FINMIND_TOKEN:}}") String token, UsNasdaqTransport nasdaq) {
        this(token, nasdaq, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    UsPriceBasisSources(String token, UsNasdaqTransport nasdaq, HttpClient http) {
        this.http = http;
        this.nasdaq = nasdaq;
        this.token = token == null ? "" : token.trim();
    }

    @Override
    public Source fetch(Request request) throws IOException, InterruptedException {
        if ("NASDAQ".equals(request.provider())) return nasdaq.historical(request);
        var builder = HttpRequest.newBuilder(URI.create(request.url())).timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json").header("User-Agent", "Mozilla/5.0");
        boolean authenticated = "FINMIND".equals(request.provider()) && !token.isEmpty();
        if (authenticated) builder.header("Authorization", "Bearer " + token);
        var pending = http.sendAsync(builder.GET().build(), ignored -> new VanguardDividendClient.LimitedBody());
        try {
            var response = pending.get(15, TimeUnit.SECONDS);
            byte[] body = response.body();
            if (authenticated && new String(body, StandardCharsets.UTF_8).contains(token)) {
                throw new IOException("US_SOURCE_CREDENTIAL_ECHO");
            }
            return new Source(response.statusCode(), body);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IOException("US_SOURCE_UNAVAILABLE");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }
}
