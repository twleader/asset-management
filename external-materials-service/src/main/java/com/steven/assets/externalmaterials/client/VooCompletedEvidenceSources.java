package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.model.marketdata.VooCompletedSourceWindow;
import com.steven.assets.externalmaterials.service.port.VooCompletedSourcePort;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Six fixed public source documents. Credentials only travel in the FinMind request header. */
@Component
public final class VooCompletedEvidenceSources implements VooCompletedSourcePort {
    private final String finmindToken;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public VooCompletedEvidenceSources(@Value("${finmind.token:${FINMIND_TOKEN:}}") String finmindToken) {
        this.finmindToken = finmindToken == null ? "" : finmindToken.trim();
    }

    @Override
    public byte[] fetch(String provider, VooCompletedSourceWindow window) throws InterruptedException, IOException {
        String url = window.urls().get(provider);
        if (url == null) throw new IllegalArgumentException("VOO_SOURCE_PROVIDER_UNKNOWN");
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("User-Agent", "Mozilla/5.0");
        if ("nasdaq".equals(provider)) request.header("Referer", "https://www.nasdaq.com/");
        if ("finmind".equals(provider) && !finmindToken.isEmpty())
            request.header("Authorization", "Bearer " + finmindToken);
        CompletableFuture<HttpResponse<byte[]>> pending = http.sendAsync(
                request.GET().build(), ignored -> new VanguardDividendClient.LimitedBody());
        try {
            var response = pending.get(15, TimeUnit.SECONDS);
            byte[] bytes = response.body();
            if (response.statusCode() != 200 || bytes.length == 0) throw new IOException("VOO_SOURCE_UNAVAILABLE");
            return bytes;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unavailable) {
            throw new IOException("VOO_SOURCE_UNAVAILABLE");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }
}
