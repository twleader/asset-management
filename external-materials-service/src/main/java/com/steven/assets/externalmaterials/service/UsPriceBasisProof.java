package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class UsPriceBasisProof {
    static final String MARKET = "美股";
    static final ZoneId NY = ZoneId.of("America/New_York");
    static final BigDecimal TOLERANCE = new BigDecimal("0.000001");
    private static final MathContext PRECISION = MathContext.DECIMAL128;
    private static final DateTimeFormatter NASDAQ_DATE = DateTimeFormatter.ofPattern("MM/dd/uuuu")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();

    private UsPriceBasisProof() {}

    record Close(String sourceCloseText, BigDecimal normalizedClose) {}
    record CashEvent(LocalDate exDate, BigDecimal cash, String source) {}
    record Bar(LocalDate date, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, long volume) {}
    record ChartProof(List<Bar> rows, BigDecimal maxDifference, Map<LocalDate, BigDecimal> cashDifferences) {}
    static final class Rejected extends IllegalArgumentException {
        Rejected(String reason) { super(reason); }
    }

    static JsonNode parse(byte[] bytes) {
        try {
            JsonNode root = JSON.readTree(bytes);
            require(root != null && root.isObject(), "US_PRICE_BASIS_INVALID_JSON");
            return root;
        } catch (IOException e) {
            throw new Rejected("US_PRICE_BASIS_INVALID_JSON");
        }
    }

    static Close close(JsonNode value, boolean nasdaq) {
        String original = value.asText();
        require(value.isNumber() || value.isTextual(), "US_OFFICIAL_CLOSE_UNVERIFIED");
        if (nasdaq && value.isTextual()) {
            require(original.matches("\\$?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?"),
                    "NASDAQ_CLOSE_INVALID");
        }
        String plain = nasdaq ? original.replace("$", "").replace(",", "") : original;
        return new Close(original, cents(positive(plain)));
    }

    static Close finmindClose(JsonNode root, String symbol, LocalDate target) {
        var status = root.path("status");
        require(status.isIntegralNumber() && status.canConvertToInt(), "FINMIND_STATUS_INVALID");
        require(status.intValue() == 200, "FINMIND_STATUS_" + status.intValue());
        var rows = root.path("data");
        require(rows.isArray(), "FINMIND_PAYLOAD_INVALID");
        currency(root);
        Close found = null;
        for (JsonNode row : rows) {
            require(symbol.equals(row.path("stock_id").textValue()), "FINMIND_SYMBOL_MISMATCH");
            currency(row);
            LocalDate date = parseDate(row, DateTimeFormatter.ISO_LOCAL_DATE, "FINMIND_DATE_INVALID");
            if (!date.equals(target)) continue;
            require(found == null, "FINMIND_DUPLICATE_COMPLETED_DATE");
            found = close(row.path("Close"), false);
        }
        require(found != null, "FINMIND_COMPLETED_DATE_NOT_PUBLISHED");
        return found;
    }

    static Close nasdaqClose(JsonNode root, String symbol, LocalDate target) {
        JsonNode data = root.path("data");
        var status = root.path("status").path("rCode");
        require(status.isIntegralNumber() && status.canConvertToInt(), "NASDAQ_STATUS_INVALID");
        if (data.hasNonNull("symbol")) {
            require(symbol.equals(data.path("symbol").textValue()), "NASDAQ_SYMBOL_MISMATCH");
        }
        currency(root);
        currency(data);
        if (status.intValue() == 404 && data.isNull()) throw new Rejected("NASDAQ_NO_DATA");
        require(status.intValue() == 200, "NASDAQ_STATUS_" + status.intValue());
        require(!data.isNull(), "NASDAQ_NO_DATA");
        require(symbol.equals(data.path("symbol").textValue()), "NASDAQ_SYMBOL_MISMATCH");
        JsonNode rows = data.path("tradesTable").path("rows");
        require(!data.path("tradesTable").isNull() && !rows.isNull(), "NASDAQ_NO_DATA");
        require(rows.isArray(), "NASDAQ_DAILY_ROWS_UNAVAILABLE");
        Close accepted = null;
        for (JsonNode row : rows) {
            LocalDate date = parseDate(row, NASDAQ_DATE, "NASDAQ_DATE_INVALID");
            currency(row);
            if (row.hasNonNull("symbol")) require(symbol.equals(row.path("symbol").textValue()), "NASDAQ_SYMBOL_MISMATCH");
            if (!date.equals(target)) continue;
            require(accepted == null, "NASDAQ_DUPLICATE_COMPLETED_DATE");
            accepted = close(row.path("close"), true);
        }
        require(accepted != null, "NASDAQ_NO_DATA");
        return accepted;
    }

    private static void currency(JsonNode node) {
        for (String field : List.of("currency", "currencyCode", "quoteCurrency")) {
            require(!node.hasNonNull(field) || "USD".equals(node.path(field).textValue()), "US_CURRENCY_MISMATCH");
        }
    }

    private static LocalDate parseDate(JsonNode row, DateTimeFormatter format, String problem) {
        try {
            String text = row.path("date").asText();
            LocalDate date = LocalDate.parse(text, format);
            require(format.format(date).equals(text), problem);
            return date;
        } catch (DateTimeException invalid) {
            throw new Rejected(problem);
        }
    }

    static ChartProof chart(JsonNode root, String symbol, List<LocalDate> sessions,
                            BigDecimal officialClose, List<CashEvent> canonicalEvents) {
        require(!sessions.isEmpty(), "US_CHART_CALENDAR_MISMATCH");
        LocalDate start = sessions.getFirst();
        LocalDate target = sessions.getLast();
        JsonNode results = root.path("chart").path("result");
        require(root.path("chart").path("error").isNull() && results.isArray() && results.size() == 1, "US_CHART_PAYLOAD_INVALID");
        JsonNode chart = results.get(0);
        JsonNode meta = chart.path("meta");
        require(symbol.equals(meta.path("symbol").asText()) && "USD".equals(meta.path("currency").asText())
                        && "1d".equals(meta.path("dataGranularity").asText())
                        && NY.getId().equals(meta.path("exchangeTimezoneName").asText()),
                "US_CHART_IDENTITY_INVALID");
        JsonNode times = chart.path("timestamp");
        require(times.isArray() && times.size() == sessions.size(), "US_CHART_CALENDAR_MISMATCH");
        JsonNode events = chart.path("events");
        require(events.isMissingNode() || events.isObject(), "US_CHART_EVENTS_INVALID");
        for (var entry : events.properties()) {
            String action = entry.getKey();
            if ("dividends".equals(action)) continue;
            require(Set.of("splits", "capitalGains").contains(action)
                    && events.path(action).isObject() && events.path(action).isEmpty(), "US_NONCASH_ACTION_UNVERIFIED");
        }
        Map<LocalDate, BigDecimal> providerCash = cashEvents(events.path("dividends"), start, target);
        Map<LocalDate, CashEvent> canonicalCash = new TreeMap<>();
        for (CashEvent event : canonicalEvents) {
            require(event.exDate().isAfter(start) && !event.exDate().isAfter(target)
                            && sessions.contains(event.exDate()) && event.cash().signum() > 0
                            && canonicalCash.putIfAbsent(event.exDate(), event) == null,
                    "US_CASH_EVENT_MISMATCH");
        }
        require(providerCash.keySet().equals(canonicalCash.keySet()), "US_CASH_EVENT_MISMATCH");
        Map<LocalDate, BigDecimal> differences = new TreeMap<>();
        providerCash.forEach((day, amount) -> {
            var event = canonicalCash.get(day);
            var exact = event.cash();
            var expected = amount.scale() > 3 ? exact : exact.setScale(3, RoundingMode.HALF_UP);
            if (expected.compareTo(amount) != 0) {
                require(knownAsmlPair(symbol, event, amount), "US_CASH_EVENT_MISMATCH");
                differences.put(day, amount);
            }
        });
        for (String series : List.of("quote", "adjclose")) {
            var array = chart.path("indicators").path(series);
            require(array.isArray() && array.size() == 1, "US_CHART_PAYLOAD_INVALID");
        }
        JsonNode quote = chart.path("indicators").path("quote").path(0);
        JsonNode adjusted = chart.path("indicators").path("adjclose").path(0).path("adjclose");
        for (String field : List.of("open", "high", "low", "close", "volume")) {
            require(quote.path(field).isArray() && quote.path(field).size() == sessions.size(),
                    "US_CHART_PAYLOAD_INVALID");
        }
        require(adjusted.isArray() && adjusted.size() == sessions.size(), "US_CHART_PAYLOAD_INVALID");
        List<Bar> bars = new ArrayList<>(sessions.size());
        BigDecimal previousRatio = null;
        BigDecimal previousClose = null;
        BigDecimal maxDifference = BigDecimal.ZERO;
        for (int index = 0; index < sessions.size(); index++) {
            LocalDate date = timestamp(times.get(index));
            require(date.equals(sessions.get(index)), "US_CHART_CALENDAR_MISMATCH");
            if (date.equals(target)) {
                require(!quote.path("close").get(index).isNull() && !adjusted.get(index).isNull(),
                        "US_CHART_COMPLETED_CLOSE_MISSING");
            }
            BigDecimal originalClose = number(quote.path("close").get(index));
            BigDecimal originalOpen = number(quote.path("open").get(index));
            BigDecimal originalHigh = number(quote.path("high").get(index));
            BigDecimal originalLow = number(quote.path("low").get(index));
            require(originalHigh.compareTo(originalOpen.max(originalClose)) >= 0
                    && originalLow.compareTo(originalOpen.min(originalClose)) <= 0, "US_CHART_BAR_INVALID");
            BigDecimal ratio = number(adjusted.get(index)).divide(originalClose, PRECISION);
            if (previousRatio != null) {
                BigDecimal observed = previousRatio.divide(ratio, PRECISION);
                // Corroborate Yahoo's adjustment using its published precision only.
                BigDecimal cash = providerCash.getOrDefault(date, BigDecimal.ZERO);
                BigDecimal expected = BigDecimal.ONE.subtract(cash.divide(previousClose, PRECISION), PRECISION);
                BigDecimal difference = observed.subtract(expected, PRECISION).abs();
                require(difference.compareTo(TOLERANCE) <= 0, "US_ADJCLOSE_RATIO_DRIFT");
                maxDifference = maxDifference.max(difference);
            }
            previousRatio = ratio;
            previousClose = originalClose;
            BigDecimal open = cents(originalOpen);
            BigDecimal high = cents(originalHigh);
            BigDecimal low = cents(originalLow);
            BigDecimal close = cents(originalClose);
            JsonNode volume = quote.path("volume").get(index);
            require(volume.isIntegralNumber() && volume.canConvertToLong() && volume.longValue() >= 0
                            && high.compareTo(open.max(close)) >= 0 && low.compareTo(open.min(close)) <= 0,
                    "US_CHART_BAR_INVALID");
            bars.add(new Bar(date, open, high, low, close, volume.longValue()));
        }
        require(bars.getLast().close().compareTo(officialClose) == 0, "US_OFFICIAL_CLOSE_UNVERIFIED");
        return new ChartProof(List.copyOf(bars), maxDifference, Map.copyOf(differences));
    }

    // Task 677.4: only these documented USD amounts may differ. No FX or percentage tolerance.
    private static boolean knownAsmlPair(String symbol, CashEvent event, BigDecimal chartCash) {
        if (!"ASML".equals(symbol) || !"NASDAQ.stocks".equals(event.source())) return false;
        String pair = decimal(event.cash()) + "/" + decimal(chartCash);
        return switch (event.exDate().toString()) {
            case "2025-07-29" -> "1.856/1.847".equals(pair);
            case "2026-02-10" -> "1.9064/1.883".equals(pair);
            case "2026-04-27" -> "3.16845/3.177".equals(pair);
            case "2026-07-28" -> "2.15072/2.138".equals(pair);
            default -> false;
        };
    }

    private static Map<LocalDate, BigDecimal> cashEvents(JsonNode rows, LocalDate start, LocalDate target) {
        require(rows.isMissingNode() || rows.isObject(), "US_CHART_EVENTS_INVALID");
        Map<LocalDate, BigDecimal> loaded = new TreeMap<>();
        for (Map.Entry<String, JsonNode> pair : rows.properties()) {
            JsonNode event = pair.getValue();
            JsonNode epoch = event.path("date");
            require(pair.getKey().equals(epoch.asText()), "US_CHART_EVENTS_INVALID");
            LocalDate date = timestamp(epoch);
            currency(event);
            require(!date.isBefore(start) && !date.isAfter(target), "US_CASH_EVENT_OUTSIDE_WINDOW");
            if (date.equals(start)) continue;
            require(loaded.putIfAbsent(date, number(event.path("amount"))) == null,
                    "US_CASH_EVENT_MISMATCH");
        }
        return loaded;
    }

    private static LocalDate timestamp(JsonNode value) {
        require(value != null && value.isIntegralNumber() && value.canConvertToLong(), "US_CHART_DATE_INVALID");
        return Instant.ofEpochSecond(value.longValue()).atZone(NY).toLocalDate();
    }

    private static BigDecimal cents(BigDecimal amount) {
        BigDecimal value = amount.setScale(2, RoundingMode.HALF_UP);
        require(value.signum() > 0, "US_PRICE_BASIS_NONPOSITIVE");
        return value;
    }

    private static BigDecimal number(JsonNode node) {
        require(node.isNumber(), "US_PRICE_BASIS_NUMBER_INVALID");
        return positive(node.asText());
    }

    private static BigDecimal positive(String raw) {
        try {
            BigDecimal value = new BigDecimal(raw);
            require(value.signum() > 0 && value.precision() <= 30 && Math.abs(value.scale()) <= 20,
                    "US_PRICE_BASIS_NUMBER_INVALID");
            return value;
        } catch (NumberFormatException invalid) {
            throw new Rejected("US_PRICE_BASIS_NUMBER_INVALID");
        }
    }

    static void require(boolean valid, String reason) {
        if (!valid) throw new Rejected(reason);
    }

    static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
