package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static com.steven.assets.externalmaterials.model.marketdata.VooCompletedSourceWindow.SESSION_COUNT;

/** Pure verification of exact VOO price bars and independent nominal cash events. */
final class VooCompletedEvidenceProof {
    static final String CALENDAR_VERSION = "NYSE_MARKET_CALENDAR_2025_2028_V1";
    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final String ISSUER = "VANGUARD_ISSUER";
    private static final List<String> FIELDS = List.of("open", "high", "low", "close", "volume");
    private static final DateTimeFormatter NASDAQ_DATE = DateTimeFormatter.ofPattern("MM/dd/uuuu", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED).build();

    record CashRow(LocalDate date, BigDecimal cash, BigDecimal stock, long rowId, long snapshotId, String source,
                   String snapshotSha256, boolean qualifiedSnapshot, BigDecimal snapshotCash) {}
    record Bar(BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, long volume) {
        Bar cents() {
            return new Bar(cent(open), cent(high), cent(low), cent(close), volume);
        }
        boolean sameOhlc(Bar other) {
            return open.equals(other.open) && high.equals(other.high) && low.equals(other.low) && close.equals(other.close);
        }
    }
    static final class Unavailable extends IllegalArgumentException {
        Unavailable(String code) { super(code); }
    }

    private VooCompletedEvidenceProof() {}

    static ObjectNode verify(List<LocalDate> sessions, Map<String, byte[]> raw, List<CashRow> canonical) {
        require(sessions.size() == SESSION_COUNT && sessions.stream().sorted().distinct().toList().equals(sessions),
                "VOO_CALENDAR_INVALID");
        LocalDate first = sessions.getFirst(), target = sessions.getLast();
        JsonNode chart = yahooChart(parse(raw, "yahoo"));
        Map<LocalDate, Bar> primary = yahooBars(chart);
        Map<LocalDate, Bar> secondary = nasdaqBars(parse(raw, "nasdaq"));
        require(sessions.equals(List.copyOf(primary.keySet())) && sessions.equals(List.copyOf(secondary.keySet())),
                "VOO_PRICE_SESSION_COVERAGE_MISMATCH");
        BigDecimal last = finmindClose(parse(raw, "finmind"), target);
        var normalized = identity(target, raw);
        var bars = normalized.putArray("bars");
        for (LocalDate day : sessions) {
            Bar yahoo = primary.get(day).cents();
            require(yahoo.sameOhlc(secondary.get(day).cents()), "VOO_PRICE_OHLC_CONFLICT");
            bars.addObject().put("date", day.toString()).put("open", decimal(yahoo.open()))
                    .put("high", decimal(yahoo.high())).put("low", decimal(yahoo.low()))
                    .put("close", decimal(yahoo.close())).put("volume", yahoo.volume());
        }
        require(primary.get(target).cents().close().equals(cent(last)), "VOO_FINMIND_CLOSE_CONFLICT");

        Map<LocalDate, BigDecimal> publisher = issuerCash(raw, first, target);
        Map<LocalDate, BigDecimal> corroboration = yahooCash(chart);
        require(primary.keySet().containsAll(publisher.keySet()) && publisher.keySet().equals(corroboration.keySet()),
                "VOO_CASH_EVENT_COVERAGE_MISMATCH");
        Map<LocalDate, CashRow> rows = new TreeMap<>();
        for (CashRow row : canonical) {
            require(row.date() != null && row.cash() != null && row.stock() != null && row.stock().signum() == 0
                    && row.cash().signum() > 0 && row.qualifiedSnapshot() && row.snapshotCash() != null
                    && row.cash().compareTo(row.snapshotCash()) == 0 && ISSUER.equals(row.source())
                    && row.rowId() > 0 && row.rowId() <= MAX_SAFE_INTEGER
                    && row.snapshotId() > 0 && row.snapshotId() <= MAX_SAFE_INTEGER
                    && row.snapshotSha256() != null && row.snapshotSha256().matches("[a-f0-9]{64}")
                    && rows.putIfAbsent(row.date(), row) == null, "VOO_CANONICAL_CASH_UNVERIFIED");
        }
        require(rows.keySet().equals(publisher.keySet()), "VOO_CANONICAL_CASH_COVERAGE_MISMATCH");
        var cashEvents = normalized.putArray("cashEvents");
        publisher.forEach((day, cash) -> {
            CashRow row = rows.get(day);
            require(cash.compareTo(row.cash()) == 0, "VOO_CANONICAL_CASH_CONFLICT");
            require(cash.setScale(3, RoundingMode.HALF_UP).compareTo(corroboration.get(day)) == 0,
                    "VOO_YAHOO_CASH_CONFLICT");
            cashEvents.addObject().put("date", day.toString()).put("cash", decimal(row.cash()))
                    .put("dividendRowId", row.rowId()).put("sourceSnapshotId", row.snapshotId())
                    .put("source", ISSUER).put("sourceSnapshotSha256", row.snapshotSha256());
        });
        return normalized;
    }

    static ObjectNode identity(LocalDate target, Map<String, byte[]> raw) {
        var result = jsonObject().put("schemaVersion", 1).put("symbol", "VOO")
                .put("market", "美股").put("currency", "USD").put("completedDate", target.toString())
                .put("calendarVersion", CALENDAR_VERSION);
        var hashes = result.putObject("sourceSha256");
        raw.forEach((source, bytes) -> hashes.put(source, hash(bytes)));
        return result;
    }

    private static JsonNode yahooChart(JsonNode input) {
        JsonNode chart = input.path("chart");
        var results = chart.path("result");
        require(chart.path("error").isNull() && results.isArray() && results.size() == 1, "VOO_YAHOO_CHART_INVALID");
        var result = results.get(0);
        var meta = result.path("meta");
        require("VOO".equals(meta.path("symbol").textValue()) && "USD".equals(meta.path("currency").textValue())
                && "PCX".equals(meta.path("exchangeName").textValue()) && "ETF".equals(meta.path("instrumentType").textValue())
                && NY.getId().equals(meta.path("exchangeTimezoneName").textValue())
                && "1d".equals(meta.path("dataGranularity").textValue()), "VOO_YAHOO_IDENTITY_MISMATCH");
        return result;
    }

    private static Map<LocalDate, Bar> yahooBars(JsonNode chart) {
        var timestamps = chart.path("timestamp");
        var quotes = chart.path("indicators").path("quote");
        require(timestamps.isArray() && timestamps.size() == SESSION_COUNT && quotes.isArray() && quotes.size() == 1,
                "VOO_YAHOO_PRICE_COUNT_INVALID");
        var q = quotes.get(0);
        for (String field : FIELDS) {
            require(q.path(field).isArray() && q.path(field).size() == SESSION_COUNT, "VOO_YAHOO_BAR_ARRAY_INVALID");
        }
        Map<LocalDate, Bar> out = new TreeMap<>();
        LocalDate previous = null;
        for (int i = 0; i < SESSION_COUNT; i++) {
            LocalDate day = epochDate(timestamps.get(i), "VOO_YAHOO_BAR_DATE_INVALID");
            require(previous == null || day.isAfter(previous), "VOO_YAHOO_BAR_ORDER_INVALID");
            out.put(day, bar(q.path("open").get(i), q.path("high").get(i), q.path("low").get(i),
                    q.path("close").get(i), q.path("volume").get(i), false));
            previous = day;
        }
        return out;
    }

    private static Map<LocalDate, Bar> nasdaqBars(JsonNode input) {
        var data = input.path("data");
        var rows = data.path("tradesTable").path("rows");
        require(exactInt(input.path("status").path("rCode"), 200) && "VOO".equals(data.path("symbol").textValue())
                && rows.isArray() && rows.size() == SESSION_COUNT
                && exactInt(data.path("totalRecords"), SESSION_COUNT), "VOO_NASDAQ_IDENTITY_OR_COUNT_INVALID");
        currency(data, "VOO_NASDAQ_CURRENCY_CONFLICT");
        Map<LocalDate, Bar> out = new TreeMap<>();
        for (JsonNode row : rows) {
            LocalDate day;
            try { day = LocalDate.parse(row.path("date").asText(), NASDAQ_DATE); }
            catch (DateTimeException invalid) { throw new Unavailable("VOO_NASDAQ_DATE_INVALID"); }
            currency(row, "VOO_NASDAQ_CURRENCY_CONFLICT");
            require(out.putIfAbsent(day, bar(row.path("open"), row.path("high"), row.path("low"),
                    row.path("close"), row.path("volume"), true)) == null, "VOO_NASDAQ_DUPLICATE_DATE");
        }
        return out;
    }

    private static BigDecimal finmindClose(JsonNode input, LocalDate expected) {
        var rows = input.path("data");
        require(exactInt(input.path("status"), 200) && rows.isArray() && rows.size() == 1,
                "VOO_FINMIND_SOURCE_COUNT_INVALID");
        var row = rows.get(0);
        require("VOO".equals(row.path("stock_id").textValue())
                && expected.equals(iso(row.path("date"), "VOO_FINMIND_DATE_INVALID")), "VOO_FINMIND_IDENTITY_MISMATCH");
        currency(row, "VOO_FINMIND_CURRENCY_CONFLICT");
        return bar(row.path("Open"), row.path("High"), row.path("Low"), row.path("Close"), row.path("Volume"), false).close();
    }

    private static Map<LocalDate, BigDecimal> yahooCash(JsonNode chart) {
        var events = chart.path("events");
        require(events.isMissingNode() || events.isObject(), "VOO_YAHOO_EVENT_SCHEMA_INVALID");
        for (var event : events.properties()) {
            String key = event.getKey();
            require("dividends".equals(key) || ("splits".equals(key) && events.path(key).isObject()
                    && events.path(key).isEmpty()), "VOO_YAHOO_NON_CASH_EVENT");
        }
        Map<LocalDate, BigDecimal> cash = new TreeMap<>();
        var dividends = events.path("dividends");
        require(dividends.isMissingNode() || dividends.isObject(), "VOO_YAHOO_EVENT_SCHEMA_INVALID");
        for (var entry : dividends.properties()) {
            var row = entry.getValue();
            var day = epochDate(row.path("date"), "VOO_YAHOO_CASH_DATE_INVALID");
            require(cash.putIfAbsent(day, positive(row.path("amount"), false)) == null, "VOO_YAHOO_DUPLICATE_CASH");
        }
        return cash;
    }

    private static Map<LocalDate, BigDecimal> issuerCash(Map<String, byte[]> raw, LocalDate first, LocalDate target) {
        var identity = parse(raw, "vanguardIdentity");
        var profile = parse(raw, "vanguardProfile");
        require("0968".equals(identity.path("portId").textValue()) && "VOO".equals(identity.path("fundIdentifier").textValue())
                && trueFlag(identity.path("isETF")) && "922908363".equals(profile.path("cusip").textValue())
                && "VOO.IV".equals(profile.path("iovTicker").textValue()) && trueFlag(profile.path("isETF")),
                "VOO_VANGUARD_IDENTITY_MISMATCH");
        currency(identity, "VOO_VANGUARD_CURRENCY_CONFLICT");
        currency(profile, "VOO_VANGUARD_CURRENCY_CONFLICT");
        var splits = profile.path("fundSplits");
        require(splits.isArray(), "VOO_VANGUARD_SPLITS_UNKNOWN");
        for (JsonNode split : splits) {
            LocalDate day = iso(split.path("fundSplitEffectiveDate"), "VOO_VANGUARD_SPLIT_DATE_INVALID");
            require(day.isBefore(first) || day.isAfter(target), "VOO_VANGUARD_SPLIT_PRESENT");
        }
        var payouts = parse(raw, "vanguardDistributions");
        require(payouts.isArray() && !payouts.isEmpty(), "VOO_VANGUARD_DISTRIBUTIONS_UNKNOWN");
        Map<LocalDate, BigDecimal> grouped = new TreeMap<>();
        Set<String> components = new HashSet<>();
        for (JsonNode row : payouts) {
            LocalDate day = iso(row.path("exDividendDate"), "VOO_VANGUARD_CASH_DATE_INVALID");
            LocalDate pay = iso(row.path("payableDate"), "VOO_VANGUARD_PAYMENT_DATE_INVALID");
            var type = row.path("typeCode").asText();
            currency(row, "VOO_VANGUARD_CURRENCY_CONFLICT");
            require(!pay.isBefore(day) && Set.of("INC", "CGST", "CGLT", "ROC").contains(type), "VOO_VANGUARD_CASH_INVALID");
            BigDecimal cash = positive(row.path("amount"), false);
            if (!day.isBefore(first) && !day.isAfter(target)) {
                require(components.add(day + ":" + type), "VOO_VANGUARD_DUPLICATE_CASH");
                grouped.merge(day, cash, BigDecimal::add);
            }
        }
        return grouped;
    }

    private static Bar bar(JsonNode open, JsonNode high, JsonNode low, JsonNode close, JsonNode volume, boolean text) {
        BigDecimal o = positive(open, text), h = positive(high, text), l = positive(low, text), c = positive(close, text);
        require(l.compareTo(o.min(c)) <= 0 && o.max(c).compareTo(h) <= 0, "VOO_OHLC_ORDER_INVALID");
        long units;
        try { units = positive(volume, text).longValueExact(); }
        catch (ArithmeticException invalid) { throw new Unavailable("VOO_VOLUME_INVALID"); }
        require(units > 0 && units <= MAX_SAFE_INTEGER && cent(l).signum() > 0, "VOO_BAR_VALUE_INVALID");
        return new Bar(o, h, l, c, units);
    }

    private static BigDecimal positive(JsonNode node, boolean text) {
        String literal = text && node.isTextual() ? node.textValue() : !text && node.isNumber() ? node.asText() : "";
        if (text) {
            require(literal.matches("\\$?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?"), "VOO_DECIMAL_INVALID");
            literal = literal.replace(",", "").replace("$", "");
        }
        try {
            BigDecimal value = new BigDecimal(literal);
            require(value.signum() > 0 && value.precision() <= 30 && value.scale() >= -15 && value.scale() <= 20,
                    "VOO_DECIMAL_INVALID");
            return value;
        } catch (NumberFormatException invalid) { throw new Unavailable("VOO_DECIMAL_INVALID"); }
    }

    private static boolean exactInt(JsonNode node, int expected) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() == expected;
    }

    private static boolean trueFlag(JsonNode node) { return node.isBoolean() && node.booleanValue(); }

    private static void currency(JsonNode node, String code) {
        for (String key : List.of("currency", "currencyCode", "quoteCurrency")) {
            if (node.hasNonNull(key)) require("USD".equals(node.path(key).textValue()), code);
        }
    }

    private static LocalDate epochDate(JsonNode date, String code) {
        require(date.isIntegralNumber() && date.canConvertToLong(), code);
        try { return Instant.ofEpochSecond(date.longValue()).atZone(NY).toLocalDate(); }
        catch (DateTimeException invalid) { throw new Unavailable(code); }
    }

    private static LocalDate iso(JsonNode date, String code) {
        require(date.isTextual() && date.textValue().length() == 10, code);
        try { return LocalDate.parse(date.textValue()); }
        catch (DateTimeException invalid) { throw new Unavailable(code); }
    }

    private static JsonNode parse(Map<String, byte[]> raw, String source) {
        byte[] bytes = raw.get(source);
        require(bytes != null, "VOO_SOURCE_UNAVAILABLE");
        try { return JSON.readTree(bytes); }
        catch (java.io.IOException invalid) { throw new Unavailable("VOO_SOURCE_JSON_INVALID"); }
    }

    private static BigDecimal cent(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }
    private static String decimal(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }

    static ObjectNode jsonObject() { return JSON.createObjectNode(); }

    static String json(JsonNode body) {
        try { return JSON.writeValueAsString(body); }
        catch (java.io.IOException invalid) { throw new IllegalStateException("VOO_EVIDENCE_ENCODING_FAILED"); }
    }

    static String hash(String text) { return hash(text.getBytes(StandardCharsets.UTF_8)); }

    static String hash(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (NoSuchAlgorithmException missing) { throw new IllegalStateException("VOO_SHA256_UNAVAILABLE"); }
    }

    private static void require(boolean valid, String code) {
        if (!valid) throw new Unavailable(code);
    }
}
