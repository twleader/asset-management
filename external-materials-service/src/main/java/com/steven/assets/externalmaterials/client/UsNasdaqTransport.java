package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Request;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Source;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** Credential-free public quote requests. Only the completed-price producer owns a retry budget. */
@Component
final class UsNasdaqTransport {
    private final HttpClient http;

    UsNasdaqTransport() {
        this(newClient());
    }

    UsNasdaqTransport(HttpClient http) {
        this.http = http;
    }

    static HttpClient newClient() {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    static boolean validSymbol(String symbol) {
        return symbol != null && symbol.matches("[A-Z0-9][A-Z0-9.-]{0,19}");
    }

    Source info(String symbol, boolean etf) throws IOException, InterruptedException {
        if (!validSymbol(symbol)) throw new IllegalArgumentException("NASDAQ_SYMBOL_INVALID");
        return get("https://api.nasdaq.com/api/quote/" + symbol + "/info?assetClass="
                + (etf ? "etf" : "stocks"), 20);
    }

    Source historical(Request request) throws IOException, InterruptedException {
        if (!"NASDAQ".equals(request.provider())) throw new IllegalArgumentException("NASDAQ_PROVIDER_INVALID");
        return get(request.url(), 15);
    }

    /** Also used for the CNBC quote, which needs the same isolated headers, body limit and cancellation. */
    Source get(String url, int seconds) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        var request = HttpRequest.newBuilder(URI.create(url)).version(HttpClient.Version.HTTP_1_1)
                .timeout(Duration.ofSeconds(seconds))
                .header("User-Agent", "SRPP/1.0")
                .header("Accept", "application/json, text/plain, */*")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Accept-Encoding", "identity")
                .GET().build();
        var status = new AtomicInteger();
        var pending = http.sendAsync(request, info -> {
            status.set(info.statusCode());
            return new VanguardDividendClient.LimitedBody();
        });
        try {
            var response = pending.get(seconds, TimeUnit.SECONDS);
            if (Thread.interrupted()) throw new InterruptedException();
            return new Source(response.statusCode(), response.body());
        } catch (ExecutionException | TimeoutException failure) {
            if (failure.getCause() instanceof InterruptedException stop) throw stop;
            // Even a truncated or over-limit response with headers is a response, never a transport retry.
            int received = status.get();
            if (received != 0 || (failure instanceof ExecutionException && !(failure.getCause() instanceof IOException))) {
                return new Source(received, null);
            }
            throw new IOException("US_SOURCE_UNAVAILABLE");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }
}
