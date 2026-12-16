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
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Fixed public endpoints. FinMind credentials never enter receipt URLs or error diagnostics. */
@Component
public final class UsPriceBasisSources implements UsPriceBasisSourcePort {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String token;

    public UsPriceBasisSources(@Value("${finmind.token:${FINMIND_TOKEN:}}") String token) {
        this.token = token == null ? "" : token.trim();
    }

    @Override
    public Source fetch(Request request) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(URI.create(request.url())).timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json").header("User-Agent", "Mozilla/5.0");
        if ("NASDAQ".equals(request.provider())) builder.header("Referer", "https://www.nasdaq.com/");
        boolean authenticated = "FINMIND".equals(request.provider()) && !token.isEmpty();
        if (authenticated) builder.header("Authorization", "Bearer " + token);
        var status = new AtomicInteger();
        var pending = http.sendAsync(builder.GET().build(), info -> {
            status.set(info.statusCode());
            return new VanguardDividendClient.LimitedBody();
        });
        try {
            var response = pending.get(15, TimeUnit.SECONDS);
            byte[] body = response.body();
            if (authenticated && new String(body, StandardCharsets.UTF_8).contains(token)) {
                throw new IOException("US_SOURCE_CREDENTIAL_ECHO");
            }
            return new Source(response.statusCode(), body);
        } catch (ExecutionException | TimeoutException failure) {
            // A received Nasdaq status, even with an oversized or truncated body, is not a transport retry.
            if ("NASDAQ".equals(request.provider()) && (status.get() != 0
                    || (failure instanceof ExecutionException && !(failure.getCause() instanceof IOException)))) {
                return new Source(status.get(), null);
            }
            throw new IOException("US_SOURCE_UNAVAILABLE");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }
}
