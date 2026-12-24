package com.steven.assets.externalmaterials.client;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.steven.assets.externalmaterials.model.marketdata.PriceData.PriceResult;
import com.steven.assets.externalmaterials.service.MarketCalendar;
import com.steven.assets.externalmaterials.service.MarketClock;
import com.steven.assets.externalmaterials.service.TradingDateResolver;
import com.steven.assets.service.srpp.us.UsSessionTimes;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Queries Nasdaq, CNBC and Yahoo at the same time and adopts one verified regular-session trade.
 * Empty means "no update": the caller keeps the quote and time already in Redis.
 */
@Slf4j
@Component
final class UsLiveQuoteFetcher {
    private static final String NASDAQ = "NASDAQ";
    private static final String CNBC = "CNBC";
    private static final String YAHOO = "YAHOO";
    private static final int MAX_CONCURRENT_PER_SOURCE = 8;
    private static final int REQUEST_SECONDS = 8;
    private static final Duration QUOTE_LIMIT = Duration.ofSeconds(12);
    private static final Duration MAX_AGE = Duration.ofSeconds(300);

    private static final ObjectReader JSON = new ObjectMapper().reader()
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final DateTimeFormatter NASDAQ_TIME =
            DateTimeFormatter.ofPattern("MMM d, uuuu h:mm a 'ET'", Locale.US).withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter CNBC_TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSXX", Locale.US).withResolverStyle(ResolverStyle.STRICT);
    private static final String DECIMAL = "(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?";
    private static final Pattern PRICE = Pattern.compile("\\$?" + DECIMAL);
    private static final Pattern CHANGE = Pattern.compile("[+-]?" + DECIMAL);

    /** Yahoo rejects the Java HTTP client, so production runs curl. Tests replace it. */
    @FunctionalInterface
    interface YahooChart {
        byte[] get(String symbol) throws Exception;
    }

    /** The daily bar may supply today's open even when Yahoo's own last trade is not usable. */
    private record YahooReply(PriceResult quote, LocalDate barDate, BigDecimal open) {
        private static final YahooReply NONE = new YahooReply(null, null, null);
    }

    private final UsNasdaqTransport http;
    private final MarketCalendar calendar;
    private final TradingDateResolver tradingDates;
    private final YahooChart yahooChart;
    private final Clock clock;
    private final Duration limit;
    private final Map<String, Semaphore> slots = Map.of(
            NASDAQ, new Semaphore(MAX_CONCURRENT_PER_SOURCE),
            CNBC, new Semaphore(MAX_CONCURRENT_PER_SOURCE),
            YAHOO, new Semaphore(MAX_CONCURRENT_PER_SOURCE));

    @Autowired
    UsLiveQuoteFetcher(UsNasdaqTransport http, MarketCalendar calendar, TradingDateResolver tradingDates) {
        this(http, calendar, tradingDates, UsLiveQuoteFetcher::curlYahoo, Clock.systemUTC(), QUOTE_LIMIT);
    }

    UsLiveQuoteFetcher(UsNasdaqTransport http, MarketCalendar calendar, TradingDateResolver tradingDates,
                       YahooChart yahooChart, Clock clock, Duration limit) {
        this.http = http;
        this.calendar = calendar;
        this.tradingDates = tradingDates;
        this.yahooChart = yahooChart;
        this.clock = clock;
        this.limit = limit;
    }

    Optional<PriceResult> fetch(String symbol) {
        if (!UsNasdaqTransport.validSymbol(symbol) || Thread.currentThread().isInterrupted()) return Optional.empty();
        long deadline = System.nanoTime() + limit.toNanos();
        var nasdaqTask = start(NASDAQ, () -> nasdaq(symbol));
        var cnbcTask = start(CNBC, () -> cnbc(symbol));
        var yahooTask = start(YAHOO, () -> yahoo(symbol));
        try {
            var nasdaq = await(symbol, NASDAQ, nasdaqTask, deadline);
            var cnbc = await(symbol, CNBC, cnbcTask, deadline);
            var yahoo = Objects.requireNonNullElse(await(symbol, YAHOO, yahooTask, deadline), YahooReply.NONE);
            if (Thread.currentThread().isInterrupted()) return Optional.empty();
            // Waiting for the slowest source may cross the close or the age limit, so check all of them again.
            Instant now = clock.instant();
            return select(fresh(nasdaq, now) ? nasdaq : null, fresh(cnbc, now) ? cnbc : null,
                    fresh(yahoo.quote(), now) ? yahoo.quote() : null, yahoo);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } finally {
            // Never joins: a cancelled source releases its own slot, request or curl process.
            for (var task : List.of(nasdaqTask, cnbcTask, yahooTask)) task.cancel(true);
        }
    }

    private <T> FutureTask<T> start(String source, Callable<T> query) {
        var permits = slots.get(source);
        var task = new FutureTask<>(() -> {
            permits.acquire();
            try {
                return query.call();
            } finally {
                permits.release();
            }
        });
        Thread.ofVirtual().name("us-quote-" + source).start(task);
        return task;
    }

    private static <T> T await(String symbol, String source, FutureTask<T> task, long deadline)
            throws InterruptedException {
        try {
            return task.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (ExecutionException failure) {
            warn(symbol, source, failure.getCause());
        } catch (TimeoutException late) {
            warn(symbol, source, late);
        }
        return null;
    }

    private static void warn(String symbol, String source, Throwable failure) {
        log.warn("美股即時報價來源失敗 {} {}: {}", symbol, source, failure.getClass().getSimpleName());
    }

    private static Optional<PriceResult> select(PriceResult nasdaq, PriceResult cnbc, PriceResult yahoo,
                                                YahooReply yahooBar) {
        PriceResult adopted = cnbc == null
                || nasdaq != null && !cnbc.freshnessInstant().isAfter(nasdaq.freshnessInstant()) ? nasdaq : cnbc;
        if (adopted == null) adopted = yahoo;
        if (adopted == null) return Optional.empty();

        LocalDate day = adopted.tradingDate();
        // Supplement order: CNBC comes last because its volume may not cover the whole market.
        var sameDay = Stream.of(nasdaq, yahoo, cnbc)
                .filter(quote -> quote != null && day.equals(quote.tradingDate())).toList();
        BigDecimal price = adopted.price();
        BigDecimal previousClose = first(sameDay, PriceResult::previousClose);
        BigDecimal change = previousClose == null ? null : price.subtract(previousClose);
        BigDecimal changePct = change == null ? null
                : change.multiply(BigDecimal.valueOf(100)).divide(previousClose, 6, RoundingMode.HALF_UP);
        BigDecimal open = yahooBar.open() != null && day.equals(yahooBar.barDate())
                ? yahooBar.open() : first(sameDay, PriceResult::openPrice);
        return Optional.of(new PriceResult(adopted.stockCode(), adopted.market(), price, change, changePct,
                adopted.source(), first(sameDay, PriceResult::stockName),
                first(sameDay, PriceResult::buyPrice), first(sameDay, PriceResult::sellPrice), open, previousClose,
                prices(price, sameDay, PriceResult::highPrice).max(Comparator.naturalOrder()).orElseThrow(),
                prices(price, sameDay, PriceResult::lowPrice).min(Comparator.naturalOrder()).orElseThrow(),
                first(sameDay, PriceResult::volume), day, adopted.freshnessInstant()));
    }

    private static <T> T first(List<PriceResult> quotes, Function<PriceResult, T> field) {
        return quotes.stream().map(field).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static Stream<BigDecimal> prices(BigDecimal price, List<PriceResult> quotes,
                                             Function<PriceResult, BigDecimal> field) {
        return Stream.concat(Stream.of(price), quotes.stream().map(field)
                .filter(value -> value != null && value.signum() > 0));
    }

    /** Full admission check when one source completes. */
    private PriceResult admit(PriceResult quote) {
        return fresh(quote, clock.instant()) && calendar.isUsTradingDay(quote.tradingDate())
                && quote.tradingDate().equals(
                        tradingDates.resolve(quote.stockCode(), quote.market(), quote.freshnessInstant()))
                ? quote : null;
    }

    /** The trade and the check must both fall in the same regular session, at most 300 seconds apart. */
    private static boolean fresh(PriceResult quote, Instant now) {
        if (quote == null) return false;
        Instant trade = quote.freshnessInstant();
        LocalDate day = quote.tradingDate();
        return !trade.isBefore(day.atTime(9, 30).atZone(MarketClock.US_ZONE).toInstant())
                && !trade.isAfter(now) && !trade.isBefore(now.minus(MAX_AGE))
                && now.isBefore(UsSessionTimes.scheduledClose(day));
    }

    // ── NASDAQ ──────────────────────────────────────────────────────────────

    private PriceResult nasdaq(String symbol) throws InterruptedException {
        for (boolean etf : new boolean[]{false, true}) {
            try {
                var response = http.info(symbol, etf);
                if (response.status() != 200 || response.body() == null) continue;
                var quote = admit(parseNasdaq(symbol, JSON.readTree(response.body())));
                if (quote != null) return quote;
            } catch (IOException | RuntimeException failure) {
                warn(symbol, NASDAQ, failure);
            }
        }
        return null;
    }

    private static PriceResult parseNasdaq(String symbol, JsonNode root) {
        JsonNode status = root.path("status").path("rCode");
        JsonNode data = root.path("data");
        JsonNode primary = data.path("primaryData");
        BigDecimal price = price(primary.path("lastSalePrice").asText("").trim());
        if (!status.isIntegralNumber() || !status.canConvertToInt() || status.intValue() != 200
                || !symbol.equals(data.path("symbol").textValue())
                || !"U.S. Trading Session".equals(data.path("marketStatus").textValue())
                || !primary.path("isRealTime").booleanValue() || price == null) return null;

        // The provider supplies a minute, not the receipt second. Preserve its start through Redis.
        Instant trade = LocalDateTime.parse(primary.path("lastTradeTimestamp").asText(""), NASDAQ_TIME)
                .atZone(MarketClock.US_ZONE).toInstant();
        BigDecimal change = parseNasdaqChange(primary.path("netChange"), false);
        // Only validated: a malformed percentage means the reply cannot be trusted.
        parseNasdaqChange(primary.path("percentageChange"), true);
        // The API no longer returns the previous close (2026/04), only the change from it.
        BigDecimal previousClose = change == null || price.compareTo(change) <= 0 ? null : price.subtract(change);

        JsonNode keyStats = data.path("keyStats");
        BigDecimal[] range = parseRange(keyStats.path("dayrange").path("value").asText(""));
        if (range[0] == null && range[1] == null) {
            range = parseRange(keyStats.path("Dayrange").path("value").asText(""));
        }
        return quote(symbol, NASDAQ, price, text(data.path("companyName")),
                parseDollar(primary.path("bidPrice").asText("")), parseDollar(primary.path("askPrice").asText("")),
                null, previousClose, range[0], range[1],
                PriceFetchClient.parseLong(primary.path("volume").asText("")), trade);
    }

    private static BigDecimal parseNasdaqChange(JsonNode field, boolean percent) {
        if (field.isMissingNode() || field.isNull()) return null;
        String value = field.asText().trim();
        if (percent && value.endsWith("%")) value = value.substring(0, value.length() - 1).trim();
        if (value.length() > 64 || !CHANGE.matcher(value).matches()) {
            throw new NumberFormatException("NASDAQ_CHANGE_INVALID");
        }
        return new BigDecimal(value.replace(",", ""));
    }

    private static BigDecimal parseDollar(String value) {
        return PriceFetchClient.parseDecimal(value.replace("$", ""));
    }

    /** Returns {high, low}. */
    private static BigDecimal[] parseRange(String value) {
        String[] parts = value.split("-");
        if (parts.length < 2) return new BigDecimal[]{null, null};
        BigDecimal a = parseDollar(parts[0]);
        BigDecimal b = parseDollar(parts[1]);
        return a == null || b == null || a.compareTo(b) >= 0 ? new BigDecimal[]{a, b} : new BigDecimal[]{b, a};
    }

    // ── CNBC ────────────────────────────────────────────────────────────────

    private PriceResult cnbc(String symbol) throws IOException, InterruptedException {
        var response = http.get("https://quote.cnbc.com/quote-html-webservice/restQuote/symbolType/symbol?symbols="
                + symbol + "&requestMethod=itv&noform=1&partnerId=2&fund=1&exthrs=1&output=json", REQUEST_SECONDS);
        return response.status() != 200 || response.body() == null ? null
                : admit(parseCnbc(symbol, JSON.readTree(response.body())));
    }

    private static PriceResult parseCnbc(String symbol, JsonNode root) {
        JsonNode quotes = root.path("FormattedQuoteResult").path("FormattedQuote");
        JsonNode row = quotes.path(0);
        JsonNode code = row.path("code");
        String feed = row.path("source").asText("");
        BigDecimal price = price(row.path("last").asText(""));
        if (!quotes.isArray() || quotes.size() != 1 || !code.isInt() || code.intValue() != 0
                || !symbol.equals(row.path("symbol").textValue())
                || !"USD".equals(row.path("currencyCode").textValue())
                || !"US".equals(row.path("countryCode").textValue())
                || !"true".equals(row.path("realTime").asText()) // CNBC sends this flag as a string.
                || !"REG_MKT".equals(row.path("curmktstatus").textValue())
                || !feed.startsWith("Last NASDAQ LS") && !feed.startsWith("Last NYSE Arca")
                || price == null) return null;
        Long volume = PriceFetchClient.parseLong(row.path("volume").asText(""));
        return quote(symbol, CNBC, price, text(row.path("name")), null, null,
                cnbcPrice(row, "open"), cnbcPrice(row, "previous_day_closing"),
                cnbcPrice(row, "high"), cnbcPrice(row, "low"), volume == null || volume <= 0 ? null : volume,
                OffsetDateTime.parse(row.path("last_time").asText(""), CNBC_TIME).toInstant());
    }

    /** CNBC uses 0.00 for a value it does not have. */
    private static BigDecimal cnbcPrice(JsonNode row, String field) {
        return price(row.path(field).asText(""));
    }

    // ── YAHOO ───────────────────────────────────────────────────────────────

    private YahooReply yahoo(String symbol) throws Exception {
        JsonNode chart = JSON.readTree(yahooChart.get(symbol)).path("chart").path("result").path(0);
        JsonNode meta = chart.path("meta");
        if (!symbol.equals(meta.path("symbol").textValue()) || !"USD".equals(meta.path("currency").textValue())) {
            return YahooReply.NONE;
        }
        BigDecimal price = yahooPrice(meta.path("regularMarketPrice"));
        JsonNode time = meta.path("regularMarketTime");
        PriceResult quote = price == null || !time.isIntegralNumber() ? null
                : quote(symbol, YAHOO, price,
                        Optional.ofNullable(text(meta.path("shortName"))).orElseGet(() -> text(meta.path("longName"))),
                        null, null, null, yahooPrice(meta.path("chartPreviousClose")),
                        yahooPrice(meta.path("regularMarketDayHigh")), yahooPrice(meta.path("regularMarketDayLow")),
                        meta.path("regularMarketVolume").isIntegralNumber()
                                ? meta.path("regularMarketVolume").longValue() : null,
                        Instant.ofEpochSecond(time.longValue()));
        JsonNode bar = chart.path("timestamp").path(0);
        return new YahooReply(admit(quote),
                bar.isIntegralNumber() ? newYorkDate(Instant.ofEpochSecond(bar.longValue())) : null,
                yahooPrice(chart.path("indicators").path("quote").path(0).path("open").path(0)));
    }

    private static BigDecimal yahooPrice(JsonNode value) {
        if (!value.isNumber()) return null;
        BigDecimal price = value.decimalValue().setScale(4, RoundingMode.HALF_UP);
        return price.signum() > 0 ? price : null;
    }

    private static byte[] curlYahoo(String symbol) throws Exception {
        return run(List.of("curl", "-s", "--fail", "--max-time", Integer.toString(REQUEST_SECONDS),
                "-H", "User-Agent: Mozilla/5.0",
                "https://query2.finance.yahoo.com/v8/finance/chart/" + symbol + "?interval=1d&range=1d"));
    }

    /**
     * An interrupt does not wake a thread blocked on process output. A second thread reads it, so this one
     * stays interruptible and always kills the process, which also ends the reader.
     */
    static byte[] run(List<String> command) throws Exception {
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            var output = new FutureTask<>(
                    () -> process.getInputStream().readNBytes(VanguardDividendClient.BODY_LIMIT + 1));
            Thread.ofVirtual().name("us-quote-yahoo-output").start(output);
            byte[] body = output.get(REQUEST_SECONDS + 1, TimeUnit.SECONDS);
            if (body.length > VanguardDividendClient.BODY_LIMIT
                    || !process.waitFor(1, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("YAHOO_RESPONSE_INVALID");
            }
            return body;
        } finally {
            process.destroyForcibly();
        }
    }

    // ── shared parsing ──────────────────────────────────────────────────────

    private static PriceResult quote(String symbol, String source, BigDecimal price, String name,
                                     BigDecimal bid, BigDecimal ask, BigDecimal open, BigDecimal previousClose,
                                     BigDecimal high, BigDecimal low, Long volume, Instant trade) {
        return new PriceResult(symbol, "美股", price, null, null, source, name, bid, ask, open, previousClose,
                high, low, volume, newYorkDate(trade), trade);
    }

    private static LocalDate newYorkDate(Instant at) {
        return at.atZone(MarketClock.US_ZONE).toLocalDate();
    }

    private static BigDecimal price(String value) {
        if (value.length() > 64 || !PRICE.matcher(value).matches()) return null;
        BigDecimal price = new BigDecimal(value.replace("$", "").replace(",", ""));
        return price.signum() > 0 ? price : null;
    }

    private static String text(JsonNode value) {
        return value.asText("").isBlank() ? null : value.asText();
    }
}
