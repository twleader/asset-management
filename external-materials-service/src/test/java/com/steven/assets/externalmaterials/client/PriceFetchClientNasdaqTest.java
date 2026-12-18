package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.service.TradingDateResolver;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static com.steven.assets.externalmaterials.client.UsNasdaqTransportTest.completed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PriceFetchClientNasdaqTest {
    private static final String NOW = "2026-12-18T15:19:47Z";
    private static final String TIME = "Dec 18, 2026 10:19 AM ET";
    private static final String INFO = """
            {"status":{"rCode":200},"data":{"symbol":"AAPL","companyName":"Apple",
             "marketStatus":"U.S. Trading Session",
             "primaryData":{"lastTradeTimestamp":"Dec 18, 2026 10:19 AM ET","isRealTime":true,
               "lastSalePrice":"$1,001.12","netChange":"-1.25","percentageChange":"+0.125%",
               "bidPrice":"$1,000.00","askPrice":"$1,002.30","volume":"1,234.56"},
             "keyStats":{"dayrange":{"value":"$998.88 - $1,009.00"}}}}
            """;
    private final HttpClient http = mock(HttpClient.class);
    private final AtomicInteger opens = new AtomicInteger();

    @Test
    void winterStockPreservesTradeMinuteAndOriginalNumbers() throws Exception {
        reply(200, INFO);
        var resolver = mock(TradingDateResolver.class);
        var at = Instant.parse("2026-12-18T15:19:00Z");
        when(resolver.resolve("AAPL", "美股", at)).thenReturn(LocalDate.of(2026, 12, 18));
        var quote = client(fixed(NOW), resolver).getStockPrice("AAPL", "美股").orElseThrow();
        assertThat(quote.freshnessInstant()).isEqualTo(at);
        assertThat(quote.tradingDate()).isEqualTo("2026-12-18");
        assertThat(quote.price()).isEqualByComparingTo("1001.12");
        assertThat(quote.change()).isEqualByComparingTo("-1.25");
        assertThat(quote.changePct()).isEqualTo(new BigDecimal("-0.125000"));
        assertThat(quote.previousClose()).isEqualByComparingTo("1002.37");
        assertThat(quote.highPrice()).isEqualByComparingTo("1009");
        assertThat(quote.lowPrice()).isEqualByComparingTo("998.88");
        assertThat(quote.buyPrice()).isEqualByComparingTo("1000");
        assertThat(quote.sellPrice()).isEqualByComparingTo("1002.30");
        assertThat(quote.openPrice()).isEqualByComparingTo("1001");
        assertThat(quote.volume()).isEqualTo(1234L);
        assertThat(quote.source()).isEqualTo("NASDAQ");
        assertThat(quote.stockName()).isEqualTo("Apple");
        verify(http).sendAsync(any(), any());
        verify(resolver).resolve("AAPL", "美股", at);
        assertThat(opens.get()).isOne();
    }

    @Test
    void absentChangeFieldsDoNotInventZeroOrPreviousClose() {
        var client = client(fixed(NOW), null);
        String noChange = INFO.replace("\"netChange\":\"-1.25\",", "");
        String noPercent = INFO.replace("\"percentageChange\":\"+0.125%\",", "");
        for (var body : List.of(noChange.replace("\"percentageChange\":\"+0.125%\",", ""),
                INFO.replace("\"-1.25\"", "null").replace("\"+0.125%\"", "null"))) {
            reply(200, body);
            var quote = client.getStockPrice("AAPL", "美股").orElseThrow();
            assertThat(quote.price()).isEqualByComparingTo("1001.12");
            assertThat(quote.change()).isNull();
            assertThat(quote.changePct()).isNull();
            assertThat(quote.previousClose()).isNull();
        }
        reply(200, noChange);
        var percentOnly = client.getStockPrice("AAPL", "美股").orElseThrow();
        assertThat(percentOnly.change()).isNull();
        assertThat(percentOnly.previousClose()).isNull();
        assertThat(percentOnly.changePct()).isEqualByComparingTo("0.125");
        reply(200, noPercent);
        var amountOnly = client.getStockPrice("AAPL", "美股").orElseThrow();
        assertThat(amountOnly.change()).isEqualByComparingTo("-1.25");
        assertThat(amountOnly.previousClose()).isEqualByComparingTo("1002.37");
        assertThat(amountOnly.changePct()).isNull();
        reply(200, INFO.replace("-1.25", "0").replace("+0.125%", "0%"));
        var flat = client.getStockPrice("AAPL", "美股").orElseThrow();
        assertThat(flat.change()).isZero();
        assertThat(flat.changePct()).isZero();
        assertThat(flat.previousClose()).isEqualByComparingTo(flat.price());
    }

    @Test
    void summerEtfTriesEachClassOnceAndKeepsNewYorkDateAcrossTaipeiMidnight() {
        String etf = INFO.replace("AAPL", "SPY").replace(TIME, "Jul 6, 2026 2:06 PM ET")
                .replace("-1.25", "+1.25").replace("1,234.56", "");
        var paths = new java.util.ArrayList<String>();
        when(http.sendAsync(any(), any())).thenAnswer(call -> {
            paths.add(call.<HttpRequest>getArgument(0).uri().getQuery());
            if (paths.size() == 1) return completed(404, new byte[0]);
            return completed(200, bytes(etf));
        });
        var quote = client(fixed("2026-07-06T18:06:58Z"), null).getStockPrice("SPY", "美股").orElseThrow();
        assertThat(paths).containsExactly("assetClass=stocks", "assetClass=etf");
        assertThat(quote.freshnessInstant()).isEqualTo(Instant.parse("2026-07-06T18:06:00Z"));
        assertThat(quote.tradingDate()).isEqualTo("2026-07-06");
        assertThat(quote.volume()).isNull();
        assertThat(quote.change()).isEqualByComparingTo("1.25");
        assertThat(opens.get()).isOne();
    }

    @Test
    void badHttpStatusIdentityPriceOrJsonNeverReachesYahooOrWriter() {
        var client = client(fixed(NOW), null);
        reply(503, INFO);
        assertThat(client.getStockPrice("AAPL", "美股")).isEmpty();
        verify(http, times(2)).sendAsync(any(), any());
        for (String invalid : List.of(
                INFO.replace("200", "\"200\""), INFO.replace("200", "200.0"), INFO.replace("200", "4294967496"),
                INFO.replace("200", "404"), INFO.replace("AAPL", "aapl"), INFO.replace("AAPL", "SPY"),
                INFO.replace("U.S. Trading Session", "After Hours"), INFO.replace("true", "false"),
                INFO.replace("true", "\"true\""), INFO.replace("1,001.12", "0"), INFO.replace("1,001.12", "-9"),
                INFO.replace("1,001.12", "1,0"), INFO.replace("1,001.12", "N/A"), INFO.replace("1,001.12", "1e90"),
                INFO.replace(TIME, ""), INFO.replace(TIME, "Feb 30, 2026 10:19 AM ET"), INFO.replace("AM ET", "AM UTC"),
                INFO.replace("10:19 AM", "10:69 AM"), INFO.replace("10:19 AM", "13:19 PM"),
                INFO.replace("-1.25", "+-1.25"), INFO.replace("-1.25", "1e90"), INFO.replace("0.125%", "0.125%%"),
                INFO.replace("200", "500,\"rCode\":200"), INFO + "{}", "{")) {
            reply(200, invalid);
            assertThat(client.getStockPrice("AAPL", "美股")).as(invalid).isEmpty();
        }
        assertThat(opens.get()).isZero();
    }

    @Test
    void timeMustBeInRegularSessionIncludingEarlyCloseAndTradingCalendar() {
        assertTrade("Dec 18, 2026 9:29 AM ET", "2026-12-18T14:30:00Z", false);
        assertTrade("Dec 18, 2026 9:30 AM ET", "2026-12-18T14:30:00Z", true);
        assertTrade("Dec 18, 2026 3:59 PM ET", "2026-12-18T20:59:59Z", true);
        assertTrade("Dec 18, 2026 3:59 PM ET", "2026-12-18T21:00:00Z", false);
        assertTrade("Dec 24, 2026 12:59 PM ET", "2026-12-24T17:59:59Z", true);
        assertTrade("Dec 24, 2026 1:00 PM ET", "2026-12-24T18:00:00Z", false);
        assertTrade("Jul 3, 2028 1:01 PM ET", "2028-07-03T17:01:10Z", false);
        assertTrade("Dec 25, 2026 9:45 AM ET", "2026-12-25T14:45:30Z", false);
        assertTrade("Dec 19, 2026 9:45 AM ET", "2026-12-19T14:45:30Z", false);
        assertTrade("Jan 9, 2025 9:45 AM ET", "2025-01-09T14:45:30Z", false);
    }

    @Test
    void rejectsPreviousDayFutureStaleAndResolverConflictEvenWhenMarkedRealTime() {
        assertTrade("Dec 17, 2026 10:19 AM ET", NOW, false);
        assertTrade("Dec 18, 2026 10:20 AM ET", NOW, false);
        assertTrade(TIME, "2026-12-18T15:24:00Z", true);
        assertTrade(TIME, "2026-12-18T15:24:00.001Z", false);
        var resolver = mock(TradingDateResolver.class);
        when(resolver.resolve(any(), any(), any())).thenReturn(LocalDate.of(2026, 12, 17));
        reply(200, INFO);
        assertThat(client(fixed(NOW), resolver).getStockPrice("AAPL", "美股")).isEmpty();
        assertThat(opens.get()).isOne();
    }

    @Test
    void slowOptionalOpenCannotRefreshStaleLastTrade() {
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2026-12-18T15:23:58Z"),
                Instant.parse("2026-12-18T15:24:01Z"));
        reply(200, INFO);
        assertThat(client(clock, null).getStockPrice("AAPL", "美股")).isEmpty();
        assertThat(opens.get()).isOne();
        verify(http).sendAsync(any(), any());
    }

    @Test
    void interruptionsAndInvalidSymbolsNeverStartAnAlternateRequest() {
        var client = client(fixed(NOW), null);
        assertThat(client.getStockPrice("../AAPL", "美股")).isEmpty();
        verifyNoInteractions(http);
        when(http.sendAsync(any(), any())).thenAnswer(call -> CompletableFuture.failedFuture(new InterruptedException()));
        try {
            assertThat(client.getStockPrice("AAPL", "美股")).isEmpty();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(client.getStockPrice("SPY", "美股")).isEmpty();
            verify(http).sendAsync(any(), any());
        } finally {
            Thread.interrupted();
        }
        assertThat(opens.get()).isZero();
    }

    private void assertTrade(String trade, String received, boolean expected) {
        reply(200, INFO.replace(TIME, trade));
        var result = client(fixed(received), null).getStockPrice("AAPL", "美股");
        assertThat(result.isPresent()).as("%s received %s", trade, received).isEqualTo(expected);
    }

    private void reply(int status, String body) {
        doAnswer(call -> completed(status, bytes(body))).when(http).sendAsync(any(), any());
    }

    private static byte[] bytes(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private static Clock fixed(String time) {
        return Clock.fixed(Instant.parse(time), ZoneOffset.UTC);
    }

    private PriceFetchClient client(Clock clock, TradingDateResolver resolver) {
        return new PriceFetchClient("", http, clock, resolver, ignored -> {}, System::nanoTime,
                Executors::newSingleThreadExecutor) {
            @Override Optional<BigDecimal> fetchUsTodayOpenFromYahoo(String stockCode) {
                opens.incrementAndGet();
                return Optional.of(new BigDecimal("1001"));
            }
        };
    }
}
