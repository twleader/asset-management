package com.steven.assets.externalmaterials.client;

import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Stops intraday Nasdaq quote requests after repeated failures, then lets one probe through at a time.
 * Every other request goes straight to the wrapped client.
 */
@Slf4j
final class NasdaqQuotePause extends HttpClient {
    private static final int FAILURES_TO_PAUSE = 5;
    private static final Duration FIRST_PAUSE = Duration.ofMinutes(5);
    private static final Duration MAX_PAUSE = Duration.ofMinutes(60);
    /** A request cancelled after waiting this long counts as unanswered. */
    private static final Duration UNANSWERED = Duration.ofSeconds(8);

    private enum Outcome { ANSWERED, FAILED, NEUTRAL }

    /** Compared by identity, so each request can tell whether it is still the current probe. */
    private static final class Attempt {
        private final Instant sentAt;

        private Attempt(Instant sentAt) {
            this.sentAt = sentAt;
        }
    }

    private final HttpClient http;
    private final Clock clock;

    private final Object lock = new Object();
    private int failures;
    /** Zero while requests flow normally. */
    private Duration pause = Duration.ZERO;
    private Instant retryAt;
    private Attempt probe;

    NasdaqQuotePause(HttpClient http, Clock clock) {
        this.http = http;
        this.clock = clock;
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        if (!isQuote(request)) return http.sendAsync(request, handler);
        var attempt = admit();
        if (attempt == null) return CompletableFuture.failedFuture(new IllegalStateException("NASDAQ_QUOTE_PAUSED"));
        try {
            var pending = http.sendAsync(request, handler);
            pending.whenComplete((response, failure) -> settle(attempt, outcome(attempt, response, failure)));
            // Not the derived future: cancelling that one would leave the real request running.
            return pending;
        } catch (RuntimeException | Error failure) {
            settle(attempt, Outcome.NEUTRAL);
            throw failure;
        }
    }

    private static boolean isQuote(HttpRequest request) {
        return "api.nasdaq.com".equals(request.uri().getHost()) && request.uri().getPath().endsWith("/info");
    }

    /** Returns null while paused or while another probe is running. */
    private Attempt admit() {
        synchronized (lock) {
            Instant now = clock.instant();
            var attempt = new Attempt(now);
            if (pause.isZero()) return attempt;
            if (probe != null || now.isBefore(retryAt)) return null;
            probe = attempt;
            return attempt;
        }
    }

    private Outcome outcome(Attempt attempt, HttpResponse<?> response, Throwable failure) {
        if (failure == null) {
            int status = response.statusCode();
            return status == 403 || status == 429 || status >= 500 ? Outcome.FAILED : Outcome.ANSWERED;
        }
        Throwable cause = failure instanceof CompletionException && failure.getCause() != null
                ? failure.getCause() : failure;
        boolean unanswered = cause instanceof CancellationException
                && !clock.instant().isBefore(attempt.sentAt.plus(UNANSWERED));
        return cause instanceof IOException || unanswered ? Outcome.FAILED : Outcome.NEUTRAL;
    }

    private void settle(Attempt attempt, Outcome outcome) {
        boolean resumed = false;
        long pausedMinutes = 0;
        synchronized (lock) {
            boolean probing = attempt == probe;
            if (probing) probe = null;
            if (outcome == Outcome.ANSWERED) {
                resumed = !pause.isZero();
                failures = 0;
                pause = Duration.ZERO;
                probe = null;
            } else if (outcome == Outcome.FAILED) {
                pausedMinutes = recordFailure(probing);
            }
        }
        if (resumed) log.info("Nasdaq 即時報價恢復查詢");
        if (pausedMinutes > 0) log.warn("Nasdaq 即時報價連續失敗，暫停 {} 分鐘", pausedMinutes);
    }

    /** Returns the minutes of a new or longer pause, or 0 when nothing changes. Call with the lock held. */
    private long recordFailure(boolean probing) {
        if (pause.isZero()) {
            if (++failures < FAILURES_TO_PAUSE) return 0;
            pause = FIRST_PAUSE;
        } else if (probing) {
            Duration doubled = pause.multipliedBy(2);
            pause = doubled.compareTo(MAX_PAUSE) < 0 ? doubled : MAX_PAUSE;
        } else {
            return 0; // Sent before the pause began.
        }
        retryAt = clock.instant().plus(pause);
        return pause.toMinutes();
    }

    @Override
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        return http.send(request, handler);
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                                                            HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
        return http.sendAsync(request, handler, pushPromiseHandler);
    }

    @Override public Optional<CookieHandler> cookieHandler() { return http.cookieHandler(); }
    @Override public Optional<Duration> connectTimeout() { return http.connectTimeout(); }
    @Override public Redirect followRedirects() { return http.followRedirects(); }
    @Override public Optional<ProxySelector> proxy() { return http.proxy(); }
    @Override public SSLContext sslContext() { return http.sslContext(); }
    @Override public SSLParameters sslParameters() { return http.sslParameters(); }
    @Override public Optional<Authenticator> authenticator() { return http.authenticator(); }
    @Override public Version version() { return http.version(); }
    @Override public Optional<Executor> executor() { return http.executor(); }

    /** Takes precedence over the plain UsNasdaqTransport component wherever one is injected. */
    @Configuration(proxyBeanMethods = false)
    static class Wiring {
        @Bean
        @Primary
        UsNasdaqTransport pausingNasdaqTransport() {
            return new UsNasdaqTransport(new NasdaqQuotePause(UsNasdaqTransport.newClient(), Clock.systemUTC()));
        }
    }
}
