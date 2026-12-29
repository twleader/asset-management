package com.steven.assets.externalmaterials.client;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.steven.assets.externalmaterials.model.marketdata.PriceData.PriceResult;
import com.steven.assets.externalmaterials.service.MarketCalendar;
import com.steven.assets.externalmaterials.service.TradingDateResolver;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.test.util.ReflectionTestUtils;

import static com.steven.assets.externalmaterials.client.UsNasdaqTransportTest.completed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** The wrapped client is always a stand-in; nothing here opens a network connection. */
class NasdaqQuotePauseTest {
    private static final String INFO = "https://api.nasdaq.com/api/quote/AAPL/info?assetClass=stocks";
    private static final String HISTORICAL = "https://api.nasdaq.com/api/quote/AAPL/historical?assetclass=stocks";
    private static final String CNBC = "https://quote.cnbc.com/quote-html-webservice/restQuote/symbolType/symbol";

    private final HttpClient http = mock(HttpClient.class);
    private final List<CompletableFuture<HttpResponse<byte[]>>> sent = new ArrayList<>();
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    };
    private final NasdaqQuotePause client = new NasdaqQuotePause(http, clock);
    private final Logger logger = (Logger) LoggerFactory.getLogger(NasdaqQuotePause.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private volatile Instant now = Instant.parse("2026-12-18T15:00:00Z");

    @BeforeEach
    void setUp() {
        when(http.sendAsync(any(), any())).thenAnswer(call -> {
            var pending = new CompletableFuture<HttpResponse<byte[]>>();
            sent.add(pending);
            return pending;
        });
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detachLogs() {
        logger.detachAppender(logs);
    }

    // ── pausing and probing ─────────────────────────────────────────────────

    @Test
    void fifthConsecutiveFailureStartsThePauseAndNothingIsSentUntilItEnds() {
        fail(4);
        assertThat(logs.list).isEmpty();
        fail(1);
        assertLogs("WARN Nasdaq 即時報價連續失敗，暫停 5 分鐘");
        advance(Duration.ofMinutes(5).minusMillis(1));
        assertPaused();
        advance(Duration.ofMillis(1));
        send();
        assertThat(sent).hasSize(6);
    }

    @Test
    void onlyOneProbeRunsAtATime() {
        startPause();
        advance(Duration.ofMinutes(5));
        var probe = send();
        assertPaused();
        advance(Duration.ofHours(2));
        assertPaused();
        answer(probe, 200);
        send();
        send();
        assertThat(sent).hasSize(8);
    }

    @Test
    void failedProbesDoubleThePauseUpToSixtyMinutes() {
        startPause();
        advance(Duration.ofMinutes(5));
        for (long next : new long[]{10, 20, 40, 60, 60}) {
            fail(1);
            advance(Duration.ofMinutes(next).minusMillis(1));
            assertPaused();
            advance(Duration.ofMillis(1));
        }
        assertThat(logs.list).extracting(event -> event.getArgumentArray()[0])
                .containsExactly(5L, 10L, 20L, 40L, 60L, 60L);
    }

    @Test
    void answeredProbeResumesAndStartsOverFromFiveFailuresAndFiveMinutes() {
        startPause();
        advance(Duration.ofMinutes(5));
        fail(1);
        advance(Duration.ofMinutes(10));
        answer(send(), 200);
        fail(4);
        assertThat(logs.list).hasSize(3);
        fail(1);
        assertLogs("WARN Nasdaq 即時報價連續失敗，暫停 5 分鐘", "WARN Nasdaq 即時報價連續失敗，暫停 10 分鐘",
                "INFO Nasdaq 即時報價恢復查詢", "WARN Nasdaq 即時報價連續失敗，暫停 5 分鐘");
        assertPaused();
    }

    @Test
    void neutralProbeReleasesItsPlaceWithoutChangingThePause() {
        startPause();
        advance(Duration.ofMinutes(5));
        send().cancel(true);
        send().completeExceptionally(new IllegalStateException());
        doThrow(new IllegalArgumentException("rejected")).when(http).sendAsync(any(), any());
        assertThatThrownBy(this::send).isInstanceOf(IllegalArgumentException.class).hasMessage("rejected");
        doAnswer(call -> CompletableFuture.failedFuture(new IOException())).when(http).sendAsync(any(), any());
        send();
        assertLogs("WARN Nasdaq 即時報價連續失敗，暫停 5 分鐘", "WARN Nasdaq 即時報價連續失敗，暫停 10 分鐘");
    }

    // ── classification ──────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(ints = {200, 302, 404})
    void otherStatusesResetTheCount(int status) {
        fail(4);
        answer(send(), status);
        fail(4);
        assertThat(logs.list).isEmpty();
        fail(1);
        assertPaused();
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 429, 500, 503})
    void refusalsAndServerErrorsCount(int status) {
        fail(4);
        answer(send(), status);
        assertPaused();
    }

    @Test
    void timeoutsAndWrappedIoFailuresCount() {
        fail(3);
        send().completeExceptionally(new HttpTimeoutException("late"));
        send().completeExceptionally(new CompletionException(new IOException()));
        assertPaused();
    }

    @Test
    void cancellationCountsOnlyAfterEightSeconds() {
        fail(4);
        var early = send();
        advance(Duration.ofSeconds(8).minusMillis(1));
        early.cancel(true);
        var internal = send();
        internal.completeExceptionally(new IllegalStateException());
        assertThat(logs.list).isEmpty();
        var unanswered = send();
        advance(Duration.ofSeconds(8));
        unanswered.cancel(true);
        assertPaused();
    }

    // ── requests sent before the pause ──────────────────────────────────────

    @Test
    void lateFailuresNeitherExtendThePauseNorReleaseTheProbe() {
        var before = send();
        var during = send();
        startPause();
        before.completeExceptionally(new IOException());
        advance(Duration.ofMinutes(5));
        var probe = send();
        during.completeExceptionally(new IOException());
        assertPaused();
        assertThat(logs.list).hasSize(1);
        probe.completeExceptionally(new IOException());
        assertThat(logs.list.getLast().getArgumentArray()).containsExactly(10L);
    }

    @Test
    void lateAnswerResumesAtOnceEvenWhileAProbeIsRunning() {
        var first = send();
        var second = send();
        startPause();
        answer(first, 200);
        fail(5);
        assertPaused();
        advance(Duration.ofMinutes(5));
        var probe = send();
        answer(second, 404);
        // The former probe is now an ordinary request: the first of five failures.
        probe.completeExceptionally(new IOException());
        fail(3);
        assertThat(logs.list).extracting(ILoggingEvent::getLevel)
                .containsExactly(Level.WARN, Level.INFO, Level.WARN, Level.INFO);
        fail(1);
        assertPaused();
    }

    // ── delegation ──────────────────────────────────────────────────────────

    @Test
    void historicalAndCnbcAlwaysPassThroughWithoutAffectingThePause() {
        for (String url : List.of(HISTORICAL, CNBC)) {
            for (int i = 0; i < 6; i++) send(url).completeExceptionally(new IOException());
        }
        assertThat(logs.list).isEmpty();
        fail(4);
        answer(send(HISTORICAL), 200);
        answer(send(CNBC), 200);
        fail(1);
        for (String url : List.of(HISTORICAL, CNBC)) {
            int before = sent.size();
            answer(send(url), 200);
            assertThat(sent).hasSize(before + 1);
        }
        assertPaused();
        assertThat(logs.list).hasSize(1);
    }

    @Test
    void callerReceivesTheOriginalFutureSoCancellationReachesTheRequest() {
        var pending = send();
        assertThat(pending).isSameAs(sent.getFirst());
        pending.cancel(true);
        assertThat(sent.getFirst()).isCancelled();
    }

    @Test
    void everythingElseIsDelegated() throws Exception {
        try (var real = UsNasdaqTransport.newClient()) {
            var wrapped = new NasdaqQuotePause(real, clock);
            assertThat(wrapped.version()).isEqualTo(real.version());
            assertThat(wrapped.followRedirects()).isEqualTo(real.followRedirects());
            assertThat(wrapped.connectTimeout()).isEqualTo(real.connectTimeout());
            assertThat(wrapped.cookieHandler()).isEqualTo(real.cookieHandler());
            assertThat(wrapped.proxy()).isEqualTo(real.proxy());
            assertThat(wrapped.authenticator()).isEqualTo(real.authenticator());
            assertThat(wrapped.executor()).isEqualTo(real.executor());
            assertThat(wrapped.sslContext()).isSameAs(real.sslContext());
            assertThat(wrapped.sslParameters().getProtocols()).isEqualTo(real.sslParameters().getProtocols());
        }
        startPause();
        var request = request(INFO);
        var body = HttpResponse.BodyHandlers.ofByteArray();
        HttpResponse.PushPromiseHandler<byte[]> push = (initial, promised, acceptor) -> { };
        client.send(request, body);
        client.sendAsync(request, body, push);
        verify(http).send(request, body);
        verify(http).sendAsync(request, body, push);
    }

    // ── with the real callers ───────────────────────────────────────────────

    @Test
    void cnbcStillSuppliesTheQuoteWhileNasdaqIsPaused() {
        now = Instant.parse("2026-12-18T15:19:47Z");
        startPause();
        clearInvocations(http);
        byte[] cnbc = """
                {"FormattedQuoteResult":{"FormattedQuote":[{"code":0,"countryCode":"US","curmktstatus":"REG_MKT",
                 "currencyCode":"USD","high":"1,010.00","last":"1,003.50","last_time":"2026-12-18T10:19:12.000-0500",
                 "low":"997.00","name":"Apple Inc","open":"1,000.25","previous_day_closing":"1,002.00",
                 "realTime":"true","source":"Last NASDAQ LS, VOL From CTA","symbol":"AAPL","volume":"9,000"}]}}
                """.getBytes(StandardCharsets.UTF_8);
        doAnswer(call -> completed(200, cnbc)).when(http).sendAsync(any(), any());
        var dates = mock(TradingDateResolver.class);
        when(dates.resolve(any(), any(), any())).thenReturn(LocalDate.of(2026, 12, 18));
        var fetcher = new UsLiveQuoteFetcher(new UsNasdaqTransport(client), new MarketCalendar(null), dates,
                symbol -> "{}".getBytes(StandardCharsets.UTF_8), clock, Duration.ofSeconds(12));
        assertThat(fetcher.fetch("AAPL")).get().extracting(PriceResult::source).isEqualTo("CNBC");
        verify(http).sendAsync(argThat(request -> request.uri().getHost().equals("quote.cnbc.com")), any());
        verifyNoMoreInteractions(http);
    }

    @Test
    void componentScanInjectsThePausingTransportWhereverOneIsNeeded() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(MarketCalendar.class, () -> new MarketCalendar(null));
            context.registerBean(TradingDateResolver.class, () -> mock(TradingDateResolver.class));
            var scanner = new ClassPathBeanDefinitionScanner(context, false);
            for (Class<?> type : List.of(UsNasdaqTransport.class, NasdaqQuotePause.Wiring.class,
                    UsLiveQuoteFetcher.class, UsPriceBasisSources.class)) {
                scanner.addIncludeFilter(new AssignableTypeFilter(type));
            }
            scanner.scan("com.steven.assets.externalmaterials");
            context.refresh();

            var transport = context.getBean(UsNasdaqTransport.class);
            assertThat(context.getBeansOfType(UsNasdaqTransport.class)).hasSize(2);
            assertThat(ReflectionTestUtils.getField(transport, "http")).isInstanceOf(NasdaqQuotePause.class);
            assertThat(ReflectionTestUtils.getField(context.getBean(UsLiveQuoteFetcher.class), "http"))
                    .isSameAs(transport);
            assertThat(ReflectionTestUtils.getField(context.getBean(UsPriceBasisSources.class), "nasdaq"))
                    .isSameAs(transport);
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private CompletableFuture<HttpResponse<byte[]>> send() {
        return send(INFO);
    }

    private CompletableFuture<HttpResponse<byte[]>> send(String url) {
        return client.sendAsync(request(url), HttpResponse.BodyHandlers.ofByteArray());
    }

    private void fail(int times) {
        for (int i = 0; i < times; i++) send().completeExceptionally(new IOException());
    }

    private void startPause() {
        fail(5);
    }

    private void advance(Duration time) {
        now = now.plus(time);
    }

    private void assertPaused() {
        int before = sent.size();
        assertThatThrownBy(() -> send().join()).hasCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("NASDAQ_QUOTE_PAUSED");
        assertThat(sent).hasSize(before);
    }

    private void assertLogs(String... expected) {
        assertThat(logs.list).extracting(event -> event.getLevel() + " " + event.getFormattedMessage())
                .containsExactly(expected);
    }

    private static void answer(CompletableFuture<HttpResponse<byte[]>> pending, int status) {
        pending.complete(completed(status, new byte[0]).join());
    }

    private static HttpRequest request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).build();
    }
}
