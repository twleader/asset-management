package com.steven.assets.externalmaterials.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.externalmaterials.model.marketdata.DividendData;
import com.steven.assets.externalmaterials.model.marketdata.DividendNormalization;
import com.steven.assets.externalmaterials.service.port.UsDividendDaySource;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.ResolverStyle;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Explicit-range upcoming dividend adapter backed by Nasdaq's date-scoped
 * dividend calendar.  A scope is complete only when every calendar day returns
 * rCode=200 and an asOf matching the requested date; {@code rows=null} is then a
 * provider-proven empty day, not a transport failure.
 */
@Component
@Slf4j
public class NasdaqDividendCalendarClient implements DividendUpcomingScopeClient, UsDividendDaySource {

    private static final String URL = "https://api.nasdaq.com/api/calendar/dividends?date=";
    private static final String UA = "Mozilla/5.0";
    private static final DateTimeFormatter AS_OF = DateTimeFormatter.ofPattern("EEE, MMM d, uuuu", Locale.US);
    private static final DateTimeFormatter US_DATE = DateTimeFormatter.ofPattern("M/d/uuuu", Locale.US);

    private final HttpClient http;
    private final HttpClient sessionHttp;
    private final ObjectMapper mapper;
    private final Clock clock;
    /**
     * Per-request/day scope cache.  A successful response is reused briefly so a
     * watchlist does not fan out one identical request per symbol; failures are
     * negative-cached only for a short retry window.  Keeping a failure forever
     * would make a transient Nasdaq outage poison the entire trading day and
     * prevent a later decision from recovering without a process restart.
     */
    private static final Duration SUCCESS_CACHE_TTL = Duration.ofMinutes(10);
    private static final Duration FAILURE_CACHE_TTL = Duration.ofSeconds(30);
    private final Map<ScopeKey, CachedScope> dailyScopes = new ConcurrentHashMap<>();

    public NasdaqDividendCalendarClient() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL).build(), UsNasdaqTransport.newClient(),
                new ObjectMapper(), Clock.systemUTC());
    }

    NasdaqDividendCalendarClient(HttpClient http, ObjectMapper mapper, Clock clock) {
        this(http, http, mapper, clock);
    }

    NasdaqDividendCalendarClient(HttpClient http, HttpClient sessionHttp, ObjectMapper mapper, Clock clock) {
        this.http = http;
        this.sessionHttp = sessionHttp;
        this.mapper = mapper.copy().enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .setNodeFactory(com.fasterxml.jackson.databind.node.JsonNodeFactory.withExactBigDecimals(true));
        this.clock = clock;
    }

    @Override
    public UpcomingScope fetch(String stockCode, String market, LocalDate from, LocalDate to) {
        if (!"美股".equals(market)) {
            return UpcomingScope.unavailable("Nasdaq upcoming calendar 僅適用美股");
        }
        if (stockCode == null || stockCode.isBlank() || from == null || to == null
                || from.isAfter(to) || to.isAfter(from.plusDays(45))) {
            return UpcomingScope.unavailable("upcoming dividend scope 不合法");
        }
        ScopeKey key = new ScopeKey(from, to, LocalDate.now(clock));
        CachedScope cached = dailyScopes.compute(key, (ignored, previous) -> {
            Instant now = clock.instant();
            if (previous != null && now.isBefore(previous.expiresAt())) return previous;
            try {
                return CachedScope.success(load(from, to), now.plus(SUCCESS_CACHE_TTL));
            } catch (ScopeFetchException e) {
                return CachedScope.failure(e.getMessage(), now.plus(FAILURE_CACHE_TTL));
            }
        });
        ScopeResult result = cached.result();
        if (!result.complete()) return UpcomingScope.unavailable(result.errorReason());
        ScopeCalendar calendar = result.calendar();
        List<DividendData.DividendEvent> events = calendar.bySymbol()
                .getOrDefault(stockCode.trim().toUpperCase(Locale.ROOT), List.of());
        return new UpcomingScope("NASDAQ_DIVIDEND_CALENDAR", from, to,
                calendar.fetchedAt(), true, events, null,
                java.util.stream.IntStream.rangeClosed(0, (int) ChronoUnit.DAYS.between(from, to))
                        .mapToObj(i -> URL + from.plusDays(i)).toList(),
                DividendNormalization.VERSION, DividendNormalization.NOMINAL,
                DividendNormalization.completeComponents(events), calendar.fetchedAt());
    }

    // Independent of the long-range cache: a failure on another date cannot prove
    // anything about today. The caller owns the response only for its current round.
    @Override
    public Day fetchSessionDay(LocalDate date) {
        String url = URL + date;
        try {
            var request = HttpRequest.newBuilder(URI.create(url)).version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "SRPP/1.0")
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Accept-Encoding", "identity")
                    .GET().build();
            var response = sessionHttp.send(request, HttpResponse.BodyHandlers.ofString());
            Instant at = clock.instant();
            if (response.statusCode() != 200 || !request.uri().equals(response.uri()))
                return failedDay(date, at, "NASDAQ_DAY_HTTP_OR_URL_INVALID");
            if (!date.equals(at.atZone(ZoneId.of("America/New_York")).toLocalDate()))
                return failedDay(date, at, "NASDAQ_DAY_SESSION_CHANGED");
            return sessionDay(date, at, response.body());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return failedDay(date, clock.instant(), "NASDAQ_DAY_INTERRUPTED");
        } catch (Exception failure) {
            return failedDay(date, clock.instant(), "NASDAQ_DAY_UNAVAILABLE_" + failure.getClass().getSimpleName());
        }
    }

    private Day sessionDay(LocalDate date, Instant at, String body) throws com.fasterxml.jackson.core.JsonProcessingException {
        var root = mapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
        var data = root.path("data");
        var calendar = data.path("calendar");
        var rows = calendar.path("rows");
        var status = root.path("status").path("rCode");
        if (!status.isIntegralNumber() || !"200".equals(status.asText())
                || !date.equals(LocalDate.parse(calendar.path("asOf").asText(""), AS_OF.withResolverStyle(ResolverStyle.STRICT)))
                || !(rows.isNull() || rows.isArray())
                || !allRows(root, rows.size()) || !allRows(data, rows.size()) || !allRows(calendar, rows.size()))
            return failedDay(date, at, "NASDAQ_DAY_INCOMPLETE");

        Map<String, List<DividendData.DividendEvent>> events = new HashMap<>();
        Set<String> uncertain = new HashSet<>();
        for (var row : rows) {
            String symbol = symbolKey(row.path("symbol").textValue());
            if (symbol == null || !date.equals(strictDate(row.path("dividend_Ex_Date"))))
                return failedDay(date, at, "NASDAQ_DAY_ROW_IDENTITY_INVALID");
            var payment = row.path("payment_Date");
            LocalDate paid = null;
            if (!payment.isMissingNode() && !payment.isNull() && !"N/A".equalsIgnoreCase(payment.textValue())) {
                paid = strictDate(payment);
                if (paid == null || paid.isBefore(date)) {
                    uncertain.add(symbol);
                    continue;
                }
            }
            String type = row.path("dividend_Type").textValue();
            BigDecimal amount = decimal(row.get("dividend_Rate"));
            if (!("Cash".equals(type) || "Special Cash".equals(type)) || amount == null || amount.signum() <= 0) {
                uncertain.add(symbol);
                continue;
            }
            String id = DividendNormalization.componentId("NASDAQ_CALENDAR", symbol, date.toString(), type,
                    paid == null ? "PAYMENT_UNANNOUNCED" : paid.toString());
            events.computeIfAbsent(symbol, ignored -> new ArrayList<>()).add(new DividendData.DividendEvent(
                    date.getYear(), amount, BigDecimal.ZERO, date.toString(), null,
                    paid == null ? null : paid.toString(), null, id));
        }
        return code -> {
            String key = symbolKey(code);
            if (key == null || uncertain.contains(key))
                return result(date, at, List.of(), "NASDAQ_DAY_SYMBOL_UNVERIFIED");
            var matching = events.getOrDefault(key, List.of());
            if (!DividendNormalization.completeComponents(matching))
                return result(date, at, List.of(), "NASDAQ_DAY_COMPONENT_CONFLICT");
            return result(date, at, matching, null);
        };
    }

    private static String symbolKey(String code) {
        if (code == null || !code.strip().matches("[A-Za-z0-9]+(?:[./^_-][A-Za-z0-9]+)*")) return null;
        String symbol = code.strip().toUpperCase(Locale.ROOT);
        return Set.of("N/A", "NULL", "UNKNOWN").contains(symbol) ? null : symbol;
    }

    private static LocalDate strictDate(JsonNode value) {
        if (!value.isTextual()) return null;
        try { return LocalDate.parse(value.textValue().trim(), US_DATE.withResolverStyle(ResolverStyle.STRICT)); }
        catch (java.time.DateTimeException invalid) { return null; }
    }

    private static boolean allRows(JsonNode node, int rows) {
        for (String field : List.of("totalRecords", "totalrecords", "recordsTotal", "totalCount", "totalRows", "total"))
            if (node.has(field) && !Integer.toString(rows).equals(node.path(field).asText())) return false;
        for (String field : List.of("hasMore", "hasMoreData", "hasNextPage", "truncated", "isTruncated", "partial"))
            if (node.has(field) && (!node.path(field).isBoolean() || node.path(field).booleanValue())) return false;
        return !node.hasNonNull("nextPage") && !node.hasNonNull("next") && !node.hasNonNull("pagination")
                && !node.hasNonNull("nextPageToken") && !node.hasNonNull("continuationToken")
                && (!node.has("offset") || "0".equals(node.path("offset").asText()))
                && (!node.has("totalPages") || "1".equals(node.path("totalPages").asText()));
    }

    private static Day failedDay(LocalDate date, Instant at, String reason) {
        return ignored -> result(date, at, List.of(), reason);
    }

    private static DividendData.DividendFetchResult result(LocalDate date, Instant at,
            List<DividendData.DividendEvent> events, String reason) {
        var status = reason != null ? DividendData.FetchStatus.FAILED : events.isEmpty()
                ? DividendData.FetchStatus.EMPTY_COMPLETE : DividendData.FetchStatus.COMPLETE;
        return new DividendData.DividendFetchResult(PROVIDER, events, status, date, date, at, reason,
                List.of(URL + date), DividendNormalization.VERSION, DividendNormalization.NOMINAL, reason == null, at);
    }

    private ScopeCalendar load(LocalDate from, LocalDate to) {
        Map<String, List<DividendData.DividendEvent>> bySymbol = new HashMap<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            DayCalendar day = fetchDay(date);
            if (!day.complete()) throw new ScopeFetchException(day.errorReason());
            for (SymbolEvent event : day.events()) {
                bySymbol.computeIfAbsent(event.symbol(), ignored -> new ArrayList<>()).add(event.event());
            }
        }
        Map<String, List<DividendData.DividendEvent>> immutable = new HashMap<>();
        bySymbol.forEach((symbol, events) -> immutable.put(symbol, List.copyOf(events)));
        return new ScopeCalendar(Map.copyOf(immutable), clock.instant());
    }

    private DayCalendar fetchDay(LocalDate requested) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(URL + requested))
                    .timeout(Duration.ofSeconds(20)).header("User-Agent", UA)
                    .header("Accept", "application/json").GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return DayCalendar.failed("Nasdaq dividend calendar HTTP " + response.statusCode()
                        + " date=" + requested);
            }
            return parseDay(requested, response.body());
        } catch (Exception e) {
            log.warn("Nasdaq upcoming dividend calendar {} 失敗：{}", requested, e.getMessage());
            return DayCalendar.failed("Nasdaq dividend calendar failed date=" + requested);
        }
    }

    DayCalendar parseDay(LocalDate requested, String body) {
        try {
            JsonNode root = mapper.readTree(body);
            if (root.path("status").path("rCode").asInt(-1) != 200) {
                return DayCalendar.failed("Nasdaq dividend calendar rCode 非 200 date=" + requested);
            }
            JsonNode calendar = root.path("data").path("calendar");
            String asOf = calendar.path("asOf").asText("");
            if (asOf.isBlank() || !LocalDate.parse(asOf, AS_OF).equals(requested)) {
                return DayCalendar.failed("Nasdaq dividend calendar asOf 不符 date=" + requested);
            }
            JsonNode rows = calendar.path("rows");
            if (rows.isMissingNode() || rows.isNull()) return DayCalendar.complete(List.of());
            if (!rows.isArray()) return DayCalendar.failed("Nasdaq dividend calendar rows 非 array");
            List<SymbolEvent> events = new ArrayList<>();
            for (JsonNode row : rows) {
                String symbol = row.path("symbol").asText("").trim().toUpperCase(Locale.ROOT);
                LocalDate exDate = parseDate(row.path("dividend_Ex_Date").asText(null));
                String type = row.path("dividend_Type").asText("");
                if (!java.util.Set.of("Cash", "Special Cash").contains(type))
                    return DayCalendar.failed("Nasdaq calendar cash unit/type unverified date=" + requested);
                BigDecimal amount = decimal(row.get("dividend_Rate"));
                if (symbol.isBlank() || exDate == null || !exDate.equals(requested)
                        || amount == null || amount.signum() <= 0) {
                    return DayCalendar.failed("Nasdaq dividend calendar row 無法完整解析 date=" + requested);
                }
                LocalDate payment = parseDate(row.path("payment_Date").asText(null));
                // US-only：Nasdaq dividend_Rate 只有現金股利，exRightsDate 恆 null。
                events.add(new SymbolEvent(symbol, new DividendData.DividendEvent(
                        exDate.getYear(), amount, BigDecimal.ZERO,
                        exDate.toString(), null, payment == null ? null : payment.toString(), null,
                        DividendNormalization.componentId("NASDAQ_CALENDAR", symbol,
                                exDate.toString(), row.path("dividend_Type").asText("CASH"),
                                payment == null ? "PAYMENT_UNANNOUNCED" : payment.toString()))));
            }
            return DayCalendar.complete(events);
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            return DayCalendar.failed("Nasdaq dividend calendar JSON/date parse failed date=" + requested);
        }
    }

    private static BigDecimal decimal(JsonNode node) {
        if (node == null || node.isNull()) return null;
        try { return DividendNormalization.exact(new BigDecimal(node.asText())); }
        catch (RuntimeException e) { return null; }
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank() || "N/A".equalsIgnoreCase(value)) return null;
        try { return LocalDate.parse(value.trim(), US_DATE); }
        catch (RuntimeException e) { return null; }
    }

    record SymbolEvent(String symbol, DividendData.DividendEvent event) {}

    record DayCalendar(boolean complete, List<SymbolEvent> events, String errorReason) {
        static DayCalendar complete(List<SymbolEvent> events) {
            return new DayCalendar(true, events == null ? List.of() : List.copyOf(events), null);
        }
        static DayCalendar failed(String reason) { return new DayCalendar(false, List.of(), reason); }
    }

    private record ScopeKey(LocalDate from, LocalDate to, LocalDate observedDate) {}
    private record ScopeCalendar(Map<String, List<DividendData.DividendEvent>> bySymbol,
                                 Instant fetchedAt) {}

    private record ScopeResult(ScopeCalendar calendar, String errorReason) {
        static ScopeResult success(ScopeCalendar calendar) { return new ScopeResult(calendar, null); }
        static ScopeResult failure(String reason) { return new ScopeResult(null, reason); }
        boolean complete() { return calendar != null; }
    }

    private record CachedScope(ScopeResult result, Instant expiresAt) {
        static CachedScope success(ScopeCalendar calendar, Instant expiresAt) {
            return new CachedScope(ScopeResult.success(calendar), expiresAt);
        }

        static CachedScope failure(String reason, Instant expiresAt) {
            return new CachedScope(ScopeResult.failure(reason), expiresAt);
        }
    }

    private static final class ScopeFetchException extends RuntimeException {
        private ScopeFetchException(String message) { super(message); }
    }
}
