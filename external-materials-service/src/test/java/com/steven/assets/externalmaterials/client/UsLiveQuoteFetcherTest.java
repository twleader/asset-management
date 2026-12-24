package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.model.marketdata.PriceData.PriceResult;
import com.steven.assets.externalmaterials.service.MarketCalendar;
import com.steven.assets.externalmaterials.service.MarketClock;
import com.steven.assets.externalmaterials.service.TradingDateResolver;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static com.steven.assets.externalmaterials.client.UsNasdaqTransportTest.completed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Every source is replaced or is a local process; nothing here opens a network connection. */
@Timeout(30)
class UsLiveQuoteFetcherTest {
    private static final String NOW = "2026-12-18T15:19:47Z";
    private static final String TIME = "Dec 18, 2026 10:19 AM ET";
    private static final String CNBC_TIME = "2026-12-18T10:19:12.000-0500";
    private static final String NASDAQ = """
            {"status":{"rCode":200},"data":{"symbol":"AAPL","companyName":"Apple",
             "marketStatus":"U.S. Trading Session",
             "primaryData":{"lastTradeTimestamp":"Dec 18, 2026 10:19 AM ET","isRealTime":true,
               "lastSalePrice":"$1,001.12","netChange":"-1.25","percentageChange":"+0.125%",
               "bidPrice":"$1,000.00","askPrice":"$1,002.30","volume":"1,234.56"},
             "keyStats":{"dayrange":{"value":"$998.88 - $1,009.00"}}}}
            """;
    private static final String CNBC = """
            {"FormattedQuoteResult":{"FormattedQuote":[{
             "ExtendedMktQuote":{"last":"1.00","last_time":"2026-12-18T10:19:40.000-0500","type":"PRE_MKT"},
             "code":0,"countryCode":"US","curmktstatus":"REG_MKT","currencyCode":"USD","high":"1,010.00",
             "last":"1,003.50","last_time":"2026-12-18T10:19:12.000-0500","low":"997.00","name":"Apple Inc",
             "open":"1,000.25","previous_day_closing":"1,002.00","realTime":"true",
             "source":"Last NASDAQ LS, VOL From CTA","symbol":"AAPL","volume":"9,000"}]}}
            """;

    private final HttpClient http = mock(HttpClient.class);
    private final TradingDateResolver tradingDates = mock(TradingDateResolver.class);
    private final AtomicInteger yahooCalls = new AtomicInteger();
    private volatile Instant now = Instant.parse(NOW);
    private volatile Callable<CompletableFuture<HttpResponse<byte[]>>> nasdaq = reply(404, "");
    private volatile Callable<CompletableFuture<HttpResponse<byte[]>>> cnbc = reply(404, "");
    private volatile UsLiveQuoteFetcher.YahooChart yahoo = symbol -> bytes("{}");
    private Duration limit = Duration.ofSeconds(12);

    @BeforeEach
    void routeSources() {
        when(http.sendAsync(any(), any())).thenAnswer(call ->
                (call.<HttpRequest>getArgument(0).uri().getHost().equals("quote.cnbc.com") ? cnbc : nasdaq).call());
        when(tradingDates.resolve(any(), any(), any())).thenAnswer(call ->
                call.<Instant>getArgument(2).atZone(MarketClock.US_ZONE).toLocalDate());
    }

    // ── selection ───────────────────────────────────────────────────────────

    @Test
    void allThreeSourcesRunAtTheSameTime() {
        var started = new CountDownLatch(3);
        nasdaq = () -> together(started, reply(200, NASDAQ).call());
        cnbc = () -> together(started, reply(200, CNBC).call());
        yahoo = symbol -> together(started, bytes(yahooBody("2026-12-18T15:19:30Z")));
        assertThat(fetch()).get().extracting(PriceResult::source).isEqualTo("CNBC");
        assertThat(started.getCount()).isZero();
        assertThat(yahooCalls.get()).isOne();
        verify(http, times(2)).sendAsync(any(), any());
    }

    @Test
    void newerCnbcTradeWinsAndNeverBorrowsAnotherSourcesPriceOrTime() {
        nasdaq = reply(200, NASDAQ);
        cnbc = reply(200, CNBC);
        yahoo = symbol -> bytes(yahooBody("2026-12-18T15:19:30Z"));
        var quote = fetch().orElseThrow();
        assertThat(quote.source()).isEqualTo("CNBC");
        assertThat(quote.price()).isEqualByComparingTo("1003.50");
        assertThat(quote.freshnessInstant()).isEqualTo("2026-12-18T15:19:12Z");
        assertThat(quote.tradingDate()).isEqualTo("2026-12-18");
        // Supplements: Nasdaq first, except the open, which comes from Yahoo's daily bar.
        assertThat(quote.previousClose()).isEqualByComparingTo("1002.37");
        assertThat(quote.change()).isEqualByComparingTo("1.13");
        assertThat(quote.changePct()).isEqualTo(new BigDecimal("0.112733"));
        assertThat(quote.volume()).isEqualTo(1234L);
        assertThat(quote.stockName()).isEqualTo("Apple");
        assertThat(quote.openPrice()).isEqualByComparingTo("1001");
        assertThat(quote.buyPrice()).isEqualByComparingTo("1000");
        assertThat(quote.sellPrice()).isEqualByComparingTo("1002.30");
        assertThat(quote.highPrice()).isEqualByComparingTo("1011");
        assertThat(quote.lowPrice()).isEqualByComparingTo("996");
    }

    @Test
    void newerOrEqualNasdaqTradeWins() {
        nasdaq = reply(200, NASDAQ);
        for (String time : List.of("2026-12-18T10:18:59.999-0500", "2026-12-18T10:19:00.000-0500",
                "2026-12-18T15:19:00.000Z")) {
            cnbc = reply(200, CNBC.replace(CNBC_TIME, time));
            var quote = fetch().orElseThrow();
            assertThat(quote.source()).as(time).isEqualTo("NASDAQ");
            assertThat(quote.price()).isEqualByComparingTo("1001.12");
            assertThat(quote.freshnessInstant()).isEqualTo("2026-12-18T15:19:00Z");
            assertThat(quote.openPrice()).isEqualByComparingTo("1000.25");
        }
    }

    @Test
    void yahooTradeIsUsedOnlyWhenNoOtherSourceQualifies() {
        yahoo = symbol -> bytes(yahooBody("2026-12-18T15:19:40Z"));
        nasdaq = reply(200, NASDAQ);
        assertThat(fetch().orElseThrow().source()).isEqualTo("NASDAQ");
        nasdaq = reply(503, NASDAQ);
        cnbc = reply(200, CNBC.replace("REG_MKT", "PRE_MKT"));
        var quote = fetch().orElseThrow();
        assertThat(quote.source()).isEqualTo("YAHOO");
        assertThat(quote.price()).isEqualByComparingTo("1004.5");
        assertThat(quote.freshnessInstant()).isEqualTo("2026-12-18T15:19:40Z");
        assertThat(quote.previousClose()).isEqualByComparingTo("1003");
        assertThat(quote.change()).isEqualByComparingTo("1.5");
        assertThat(quote.volume()).isEqualTo(7000L);
        assertThat(quote.stockName()).isEqualTo("Apple Yahoo");
        assertThat(quote.buyPrice()).isNull();
        assertThat(quote.sellPrice()).isNull();
        assertThat(quote.highPrice()).isEqualByComparingTo("1011");
        assertThat(quote.lowPrice()).isEqualByComparingTo("996");
    }

    // ── supplements ─────────────────────────────────────────────────────────

    @Test
    void supplementsFallBackInOrderAndMissingValuesStayEmpty() {
        String noChange = NASDAQ.replace("\"netChange\":\"-1.25\",", "").replace("1,234.56", "")
                .replace("\"companyName\":\"Apple\",", "");
        nasdaq = reply(200, noChange);
        cnbc = reply(200, CNBC);
        yahoo = symbol -> bytes(yahooBody("2026-12-18T15:19:30Z"));
        var fromYahoo = fetch().orElseThrow();
        assertThat(fromYahoo.previousClose()).isEqualByComparingTo("1003");
        assertThat(fromYahoo.volume()).isEqualTo(7000L);
        assertThat(fromYahoo.stockName()).isEqualTo("Apple Yahoo");

        yahoo = symbol -> bytes("{}");
        var fromCnbc = fetch().orElseThrow();
        assertThat(fromCnbc.previousClose()).isEqualByComparingTo("1002");
        assertThat(fromCnbc.openPrice()).isEqualByComparingTo("1000.25");
        assertThat(fromCnbc.volume()).isEqualTo(9000L);
        assertThat(fromCnbc.stockName()).isEqualTo("Apple Inc");

        cnbc = reply(200, CNBC.replace("1,002.00", "0.00").replace("1,000.25", "0.00").replace("1,010.00", "0.00")
                .replace("997.00", "0.00").replace("9,000", "0"));
        nasdaq = reply(404, "");
        var bare = fetch().orElseThrow();
        assertThat(bare.source()).isEqualTo("CNBC");
        for (var value : new Object[]{bare.previousClose(), bare.change(), bare.changePct(), bare.openPrice(),
                bare.volume(), bare.buyPrice(), bare.sellPrice()}) assertThat(value).isNull();
        assertThat(bare.highPrice()).isEqualByComparingTo("1003.50");
        assertThat(bare.lowPrice()).isEqualByComparingTo("1003.50");
    }

    @Test
    void yahooOpenNeedsMatchingIdentityCurrencyAndDailyBarButNotAFreshTrade() {
        nasdaq = reply(200, NASDAQ);
        String stale = yahooBody("2026-12-18T14:50:00Z");
        yahoo = symbol -> bytes(stale);
        var quote = fetch().orElseThrow();
        assertThat(quote.openPrice()).isEqualByComparingTo("1001");
        assertThat(quote.highPrice()).as("a stale trade supplies nothing else").isEqualByComparingTo("1009");

        long today = epoch("2026-12-18T14:30:00Z"), yesterday = epoch("2026-12-17T14:30:00Z");
        for (String invalid : List.of(stale.replace("\"symbol\":\"AAPL\"", "\"symbol\":\"SPY\""),
                stale.replace("USD", "CAD"), stale.replace("[" + today, "[" + yesterday),
                stale.replace("[1001]", "[null]"), stale.replace("[1001]", "[0]"), "not json", stale + "{}")) {
            yahoo = symbol -> bytes(invalid);
            assertThat(fetch().orElseThrow().openPrice()).as(invalid).isNull();
        }
    }

    // ── isolation, limits and cancellation ──────────────────────────────────

    @Test
    void oneFailingSourceNeverAffectsTheOthers() {
        nasdaq = () -> { throw new IllegalStateException("synthetic"); };
        cnbc = reply(200, CNBC);
        yahoo = symbol -> { throw new IOException("synthetic"); };
        assertThat(fetch().orElseThrow().source()).isEqualTo("CNBC");
        nasdaq = reply(200, NASDAQ);
        cnbc = () -> CompletableFuture.failedFuture(new InterruptedException());
        assertThat(fetch().orElseThrow().source()).isEqualTo("NASDAQ");
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void sourcesThatNeverAnswerAreCancelledAtTheOverallLimit() {
        limit = Duration.ofMillis(500);
        var stuck = new CompletableFuture<HttpResponse<byte[]>>();
        var yahooStopped = new CountDownLatch(1);
        nasdaq = () -> stuck;
        cnbc = reply(200, CNBC);
        yahoo = symbol -> blockUntilInterrupted(yahooStopped);
        long before = System.nanoTime();
        assertThat(fetch().orElseThrow().source()).isEqualTo("CNBC");
        assertThat(Duration.ofNanos(System.nanoTime() - before)).isBetween(limit, Duration.ofSeconds(8));
        await(() -> stuck.isCancelled() && yahooStopped.getCount() == 0);
    }

    @Test
    void eachSourceRunsAtMostEightRequestsAndQueueingCountsTowardsTheLimit() throws Exception {
        limit = Duration.ofSeconds(2);
        cnbc = reply(200, CNBC);
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        var fetcher = fetcher(symbol -> {
            yahooCalls.incrementAndGet();
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                return blockUntilInterrupted(new CountDownLatch(1));
            } finally {
                active.decrementAndGet();
            }
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Optional<PriceResult>> query = () -> fetcher.fetch("AAPL");
            var results = pool.invokeAll(Collections.nCopies(12, query));
            for (var result : results) assertThat(result.get().orElseThrow().source()).isEqualTo("CNBC");
        }
        assertThat(peak.get()).isEqualTo(8);
        await(() -> active.get() == 0);
    }

    @Test
    void callerInterruptStopsEverySourceAndKeepsTheFlag() throws Exception {
        var started = new CountDownLatch(3);
        var stuckNasdaq = new CompletableFuture<HttpResponse<byte[]>>();
        var stuckCnbc = new CompletableFuture<HttpResponse<byte[]>>();
        var yahooStopped = new CountDownLatch(1);
        nasdaq = () -> { started.countDown(); return stuckNasdaq; };
        cnbc = () -> { started.countDown(); return stuckCnbc; };
        yahoo = symbol -> { started.countDown(); return blockUntilInterrupted(yahooStopped); };
        var result = new CompletableFuture<Optional<PriceResult>>();
        var flag = new AtomicBoolean();
        var caller = Thread.ofVirtual().start(() -> {
            var quote = fetch();
            flag.set(Thread.currentThread().isInterrupted());
            result.complete(quote);
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        caller.interrupt();
        assertThat(result.get(5, TimeUnit.SECONDS)).isEmpty();
        assertThat(flag).isTrue();
        await(() -> stuckNasdaq.isCancelled() && stuckCnbc.isCancelled() && yahooStopped.getCount() == 0);
        // The stocks request was cancelled, so the ETF request must not start.
        verify(http, times(2)).sendAsync(any(), any());
    }

    @Test
    void invalidSymbolsAndInterruptedCallersNeverStartARequest() {
        for (String symbol : new String[]{null, "", "../AAPL", "AAPL?x", "aapl"}) {
            assertThat(fetcher(yahoo).fetch(symbol)).isEmpty();
        }
        Thread.currentThread().interrupt();
        try {
            assertThat(fetch()).isEmpty();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(http);
        assertThat(yahooCalls.get()).isZero();
    }

    @Test
    void timedOutSourceKillsItsProcess() {
        limit = Duration.ofMillis(500);
        cnbc = reply(200, CNBC);
        var seen = new ConcurrentLinkedQueue<ProcessHandle>();
        yahoo = symbol -> UsLiveQuoteFetcher.run(List.of("sleep", "61"));
        var caller = Thread.ofVirtual().start(this::fetch);
        await(() -> {
            sleepers().forEach(seen::add);
            return !seen.isEmpty();
        });
        await(() -> seen.stream().noneMatch(ProcessHandle::isAlive) && !caller.isAlive());
    }

    @Test
    void processOutputIsBoundedAndFailuresAreRejected() throws Exception {
        assertThat(UsLiveQuoteFetcher.run(List.of("echo", "{}"))).asString(StandardCharsets.UTF_8).isEqualTo("{}\n");
        assertThatThrownBy(() -> UsLiveQuoteFetcher.run(List.of("false"))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> UsLiveQuoteFetcher.run(List.of("yes"))).isInstanceOf(IOException.class);
    }

    // ── session and age ─────────────────────────────────────────────────────

    @Test
    void nasdaqTimeMustBeInTheRegularSessionOfATradingDay() {
        assertNasdaq("Dec 18, 2026 9:29 AM ET", "2026-12-18T14:30:00Z", false);
        assertNasdaq("Dec 18, 2026 9:30 AM ET", "2026-12-18T14:30:00Z", true);
        assertNasdaq("Dec 18, 2026 3:59 PM ET", "2026-12-18T20:59:59Z", true);
        assertNasdaq("Dec 18, 2026 3:59 PM ET", "2026-12-18T21:00:00Z", false);
        assertNasdaq("Dec 24, 2026 12:59 PM ET", "2026-12-24T17:59:59Z", true);
        assertNasdaq("Dec 24, 2026 1:00 PM ET", "2026-12-24T18:00:00Z", false);
        assertNasdaq("Jul 3, 2028 1:01 PM ET", "2028-07-03T17:01:10Z", false);
        assertNasdaq("Dec 25, 2026 9:45 AM ET", "2026-12-25T14:45:30Z", false);
        assertNasdaq("Dec 19, 2026 9:45 AM ET", "2026-12-19T14:45:30Z", false);
        assertNasdaq("Jan 9, 2025 9:45 AM ET", "2025-01-09T14:45:30Z", false);
        assertNasdaq("Dec 17, 2026 10:19 AM ET", NOW, false);
        assertNasdaq("Dec 18, 2026 10:20 AM ET", NOW, false);
        assertNasdaq(TIME, "2026-12-18T15:24:00Z", true);
        assertNasdaq(TIME, "2026-12-18T15:24:00.001Z", false);
    }

    @Test
    void yahooTradeBeforeTheCloseIsRejectedOnceTheSessionHasEnded() {
        assertYahoo("2026-12-18T20:59:30Z", "2026-12-18T20:59:59Z", true);
        assertYahoo("2026-12-18T20:59:30Z", "2026-12-18T21:00:00Z", false);
        assertYahoo("2026-12-18T21:00:00Z", "2026-12-18T21:00:00Z", false);
        assertYahoo("2026-12-24T17:59:00Z", "2026-12-24T17:59:59Z", true);
        assertYahoo("2026-12-24T17:59:00Z", "2026-12-24T18:01:00Z", false);
        assertYahoo("2026-12-18T14:29:59Z", "2026-12-18T14:30:30Z", false);
        assertYahoo("2026-12-18T14:30:00Z", "2026-12-18T14:30:00Z", true);
    }

    @Test
    void waitingForAnotherSourceAcrossTheCloseOrAgeLimitDiscardsTheQuote() {
        assertExpiresWhileWaiting("2026-12-18T15:59:12.000-0500", "2026-12-18T20:59:58Z", "2026-12-18T21:00:00Z");
        assertExpiresWhileWaiting("2026-12-24T12:59:12.000-0500", "2026-12-24T17:59:58Z", "2026-12-24T18:00:01Z");
        assertExpiresWhileWaiting(CNBC_TIME, "2026-12-18T15:24:11Z", "2026-12-18T15:24:12.001Z");
    }

    @Test
    void resolverConflictRejectsEverySourcesTrade() {
        doReturn(LocalDate.of(2026, 12, 17)).when(tradingDates).resolve(any(), any(), any());
        nasdaq = reply(200, NASDAQ);
        cnbc = reply(200, CNBC);
        yahoo = symbol -> bytes(yahooBody("2026-12-18T15:19:30Z"));
        assertThat(fetch()).isEmpty();
    }

    // ── source contracts ────────────────────────────────────────────────────

    @Test
    void nasdaqTriesEachAssetClassOnceAndKeepsTheNewYorkDate() {
        now = Instant.parse("2026-07-06T18:06:58Z");
        var queries = new ConcurrentLinkedQueue<String>();
        String etf = NASDAQ.replace(TIME, "Jul 6, 2026 2:06 PM ET").replace("-1.25", "+1.25");
        doAnswer(call -> {
            var uri = call.<HttpRequest>getArgument(0).uri();
            if (!uri.getHost().equals("api.nasdaq.com")) return completed(404, new byte[0]);
            queries.add(uri.getQuery());
            return queries.size() == 1 ? completed(404, new byte[0]) : completed(200, bytes(etf));
        }).when(http).sendAsync(any(), any());
        var quote = fetch().orElseThrow();
        assertThat(queries).containsExactly("assetClass=stocks", "assetClass=etf");
        assertThat(quote.freshnessInstant()).isEqualTo("2026-07-06T18:06:00Z");
        assertThat(quote.tradingDate()).isEqualTo("2026-07-06");
        assertThat(quote.change()).isEqualByComparingTo("1.25");
    }

    @Test
    void invalidNasdaqRepliesAreRejected() {
        for (String invalid : List.of(
                NASDAQ.replace("200", "\"200\""), NASDAQ.replace("200", "200.0"), NASDAQ.replace("200", "4294967496"),
                NASDAQ.replace("200", "404"), NASDAQ.replace("AAPL", "aapl"), NASDAQ.replace("AAPL", "SPY"),
                NASDAQ.replace("U.S. Trading Session", "After Hours"), NASDAQ.replace("true", "false"),
                NASDAQ.replace("true", "\"true\""), NASDAQ.replace("1,001.12", "0"), NASDAQ.replace("1,001.12", "-9"),
                NASDAQ.replace("1,001.12", "1,0"), NASDAQ.replace("1,001.12", "N/A"), NASDAQ.replace("1,001.12", "1e90"),
                NASDAQ.replace(TIME, ""), NASDAQ.replace(TIME, "Feb 30, 2026 10:19 AM ET"),
                NASDAQ.replace("AM ET", "AM UTC"), NASDAQ.replace("10:19 AM", "10:69 AM"),
                NASDAQ.replace("10:19 AM", "13:19 PM"), NASDAQ.replace("-1.25", "+-1.25"),
                NASDAQ.replace("-1.25", "1e90"), NASDAQ.replace("0.125%", "0.125%%"),
                NASDAQ.replace("200", "500,\"rCode\":200"), NASDAQ + "{}", "{")) {
            nasdaq = reply(200, invalid);
            assertThat(fetch()).as(invalid).isEmpty();
        }
    }

    @Test
    void cnbcRequestIsAFixedCredentialFreeGet() {
        cnbc = reply(200, CNBC);
        assertThat(fetch()).isPresent();
        verify(http).sendAsync(argThat(request -> request != null && request.uri().toString().equals(
                "https://quote.cnbc.com/quote-html-webservice/restQuote/symbolType/symbol?symbols=AAPL"
                + "&requestMethod=itv&noform=1&partnerId=2&fund=1&exthrs=1&output=json")
                && request.method().equals("GET") && request.timeout().equals(Optional.of(Duration.ofSeconds(8)))
                && request.version().equals(Optional.of(HttpClient.Version.HTTP_1_1))
                && request.headers().allValues("User-Agent").equals(List.of("SRPP/1.0"))
                && request.headers().firstValue("Cookie").isEmpty()
                && request.headers().firstValue("Authorization").isEmpty()), any());
    }

    @Test
    void invalidCnbcRepliesAreRejected() {
        String row = CNBC.substring(CNBC.indexOf('[') + 1, CNBC.lastIndexOf(']'));
        for (String invalid : List.of(
                CNBC.replace(CNBC_TIME, "2026-12-18"), CNBC.replace(CNBC_TIME, ""),
                CNBC.replace(CNBC_TIME, "2026-12-18T10:19:12-0500"), CNBC.replace(CNBC_TIME, "2026-12-18T10:19:12.000"),
                CNBC.replace(CNBC_TIME, "2026-02-30T10:19:12.000-0500"),
                CNBC.replace("REG_MKT", "PRE_MKT"), CNBC.replace("REG_MKT", "POST_MKT"),
                CNBC.replace("\"realTime\":\"true\"", "\"realTime\":\"false\""),
                CNBC.replace("\"realTime\":\"true\",", ""), CNBC.replace("USD", "JPY"),
                CNBC.replace("\"countryCode\":\"US\"", "\"countryCode\":\"JP\""), CNBC.replace("AAPL", "SPY"),
                CNBC.replace("Last NASDAQ LS", "Exchange"), CNBC.replace("Last NASDAQ LS", "Delayed Last NASDAQ LS"),
                CNBC.replace("\"code\":0", "\"code\":1"), CNBC.replace("\"code\":0", "\"code\":\"0\""),
                CNBC.replace("1,003.50", "0.00"), CNBC.replace("1,003.50", "10,03.50"), CNBC.replace("1,003.50", "UNCH"),
                CNBC.replace("\"code\":0", "\"code\":1,\"code\":0"), CNBC.replace(row, row + "," + row),
                CNBC.replace(row, ""), CNBC.replace("[" + row + "]", row), CNBC + "{}", "{", "null")) {
            cnbc = reply(200, invalid);
            assertThat(fetch()).as(invalid).isEmpty();
        }
        cnbc = reply(500, CNBC);
        assertThat(fetch()).isEmpty();
        cnbc = reply(200, CNBC.replace("Last NASDAQ LS", "Last NYSE Arca"));
        assertThat(fetch()).isPresent();
    }

    @Test
    void invalidYahooTradesAreRejected() {
        String valid = yahooBody("2026-12-18T15:19:30Z");
        for (String invalid : List.of(valid.replace("USD", "GBp"), valid.replace("AAPL", "SPY"),
                valid.replace("1004.5", "0"), valid.replace("1004.5", "\"1004.5\""),
                valid.replace("\"regularMarketTime\"", "\"other\""), yahooBody("2026-12-18T15:19:48Z"),
                yahooBody("2026-12-18T15:14:46Z"), yahooBody("2026-12-17T20:59:59Z"))) {
            yahoo = symbol -> bytes(invalid);
            assertThat(fetch()).as(invalid).isEmpty();
        }
    }

    @Test
    void priceFetchClientOnlyDelegatesUsQuotes() {
        var quotes = mock(UsLiveQuoteFetcher.class);
        var expected = Optional.of(new PriceResult("AAPL", "美股", BigDecimal.TEN, null, null, "CNBC", null,
                null, null, null, null, null, null, null, LocalDate.of(2026, 12, 18), now));
        when(quotes.fetch("AAPL")).thenReturn(expected);
        assertThat(new PriceFetchClient("", quotes).getStockPrice("AAPL", "美股")).isSameAs(expected);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void assertNasdaq(String trade, String received, boolean expected) {
        nasdaq = reply(200, NASDAQ.replace(TIME, trade));
        now = Instant.parse(received);
        assertThat(fetch().isPresent()).as("%s received %s", trade, received).isEqualTo(expected);
    }

    private void assertYahoo(String trade, String received, boolean expected) {
        yahoo = symbol -> bytes(yahooBody(trade));
        now = Instant.parse(received);
        assertThat(fetch().isPresent()).as("%s received %s", trade, received).isEqualTo(expected);
    }

    /** CNBC is admitted at {@code first}; Yahoo then holds the round open until {@code last}. */
    private void assertExpiresWhileWaiting(String trade, String first, String last) {
        now = Instant.parse(first);
        clearInvocations(tradingDates);
        cnbc = reply(200, CNBC.replace(CNBC_TIME, trade));
        yahoo = symbol -> bytes("{}");
        assertThat(fetch()).as("still valid at %s", first).isPresent();
        clearInvocations(tradingDates);
        yahoo = symbol -> {
            // The trading-date check is the last step of CNBC's own admission.
            verify(tradingDates, timeout(5_000)).resolve(any(), any(), any());
            now = Instant.parse(last);
            return bytes("{}");
        };
        assertThat(fetch()).as("expired at %s", last).isEmpty();
    }

    private Optional<PriceResult> fetch() {
        return fetcher(symbol -> {
            yahooCalls.incrementAndGet();
            return yahoo.get(symbol);
        }).fetch("AAPL");
    }

    private UsLiveQuoteFetcher fetcher(UsLiveQuoteFetcher.YahooChart chart) {
        var clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        return new UsLiveQuoteFetcher(new UsNasdaqTransport(http), new MarketCalendar(null), tradingDates,
                chart, clock, limit);
    }

    private static Callable<CompletableFuture<HttpResponse<byte[]>>> reply(int status, String body) {
        return () -> completed(status, bytes(body));
    }

    private static String yahooBody(String trade) {
        long time = epoch(trade);
        long bar = Instant.parse(trade).atZone(MarketClock.US_ZONE).toLocalDate().atTime(9, 30)
                .atZone(MarketClock.US_ZONE).toEpochSecond();
        return """
                {"chart":{"result":[{"meta":{"symbol":"AAPL","currency":"USD","regularMarketPrice":1004.5,
                 "regularMarketTime":%d,"chartPreviousClose":1003.0,"regularMarketDayHigh":1011.0,
                 "regularMarketDayLow":996.0,"regularMarketVolume":7000,"shortName":"Apple Yahoo"},
                 "timestamp":[%d],"indicators":{"quote":[{"open":[1001]}]}}],"error":null}}
                """.formatted(time, bar);
    }

    private static long epoch(String at) {
        return Instant.parse(at).getEpochSecond();
    }

    private static byte[] bytes(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private static <T> T together(CountDownLatch started, T reply) throws Exception {
        started.countDown();
        if (!started.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("sources did not overlap");
        return reply;
    }

    private static byte[] blockUntilInterrupted(CountDownLatch stopped) throws InterruptedException {
        try {
            new CountDownLatch(1).await();
            return new byte[0];
        } finally {
            stopped.countDown();
        }
    }

    private static List<ProcessHandle> sleepers() {
        return ProcessHandle.current().children()
                .filter(child -> child.info().command().orElse("").endsWith("sleep")).toList();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met in time").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }
}
