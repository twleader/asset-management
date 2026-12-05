package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.steven.assets.model.StockDividendHistory;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.service.PriceQueryService.LivePrice;
import com.steven.assets.srpp.SrppJcs;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable, verified report evidence for exactly one instrument. */
public final class VooCompletedEvidence {
    public static final String SYMBOL = "VOO";
    public static final String MARKET = "美股";
    public static final String SOURCE = "SRPP_VOO_COMPLETED_EVIDENCE";
    static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    static final String CALENDAR = "NYSE_MARKET_CALENDAR_2025_2028_V1";
    static final int SESSION_COUNT = 320;
    static final String UNAVAILABLE = "VOO_COMPLETED_EVIDENCE_UNAVAILABLE";
    static final String INVALID = "VOO_COMPLETED_EVIDENCE_INVALID";
    private static final String VANGUARD = "https://advisors.vanguard.com/investments/products/api/funds/0968";
    private static final Set<String> BODY_FIELDS = Set.of("schemaVersion", "calendarVersion", "symbol", "market",
            "currency", "completedDate", "bars", "cashEvents", "sourceSha256");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

    private final Instant capturedAt;
    private final Instant cutoff;
    private final String sha256;
    private final List<Bar> bars;
    private final List<CashEvent> events;

    private VooCompletedEvidence(Instant capturedAt, Instant cutoff, String sha256, List<Bar> bars, List<CashEvent> events) {
        this.capturedAt = capturedAt;
        this.cutoff = cutoff;
        this.sha256 = sha256;
        this.bars = List.copyOf(bars);
        this.events = List.copyOf(events);
    }

    public Instant cutoff() { return cutoff; }
    public Instant capturedAt() { return capturedAt; }
    String sha256() { return sha256; }
    public LocalDate completedDate() { return bars.getLast().date(); }
    List<LocalDate> sessions() { return bars.stream().map(Bar::date).toList(); }
    public List<CashEvent> cashEvents() { return events; }

    public List<StockPriceHistory> rawRowsAsc() {
        return bars.stream().map(row -> StockPriceHistory.builder().stockCode(SYMBOL).market(MARKET)
                .tradingDate(row.date()).openPrice(row.open()).highPrice(row.high()).lowPrice(row.low())
                .closePrice(row.close()).volume(row.volume()).closeSource(SOURCE).build()).toList();
    }

    public List<StockDividendHistory> dividendRows() {
        return events.stream().map(event -> StockDividendHistory.builder().id(event.dividendRowId())
                .stockCode(SYMBOL).market(MARKET).canonicalDate(event.date()).exDividendDate(event.date())
                .year(event.date().getYear()).cashDividend(event.cash()).stockDividend(BigDecimal.ZERO)
                .eventStatus("ACTIVE").resolutionStatus("RESOLVED").source(event.source())
                .sourceSnapshotId(event.sourceSnapshotId()).build()).toList();
    }

    LivePrice quote() {
        Bar last = bars.getLast();
        return new LivePrice(SYMBOL, SYMBOL, MARKET, last.close(), bars.get(bars.size() - 2).close(),
                null, null, null, null, last.open(), last.high(), last.low(), last.volume(),
                last.date().toString(), capturedAt.toString(), true, SOURCE, "VERIFIED_CLOSE");
    }

    public record CashEvent(LocalDate date, BigDecimal cash, long dividendRowId, long sourceSnapshotId,
                            String source, String sourceSnapshotSha256) {}
    private record Bar(LocalDate date, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, long volume) {}

    static VooCompletedEvidence verify(Instant capturedAt, Instant cutoff, List<LocalDate> sessions,
                                       String body, String bodyHash, String raw, String rawHash) {
        LocalDate target = sessions.getLast();
        check(!capturedAt.isBefore(target.atTime(18, 0).atZone(NEW_YORK).toInstant())
                && !capturedAt.isAfter(cutoff) && sessions.size() == SESSION_COUNT);
        check(hash(body).equals(bodyHash) && hash(raw).equals(rawHash));
        JsonNode normalized = parse(body);
        fields(normalized, BODY_FIELDS);
        check(SrppJcs.hash(normalized).equals(bodyHash));
        check(normalized.path("schemaVersion").isInt() && normalized.path("schemaVersion").intValue() == 1
                && CALENDAR.equals(string(normalized, "calendarVersion")) && SYMBOL.equals(string(normalized, "symbol"))
                && MARKET.equals(string(normalized, "market")) && "USD".equals(string(normalized, "currency"))
                && target.toString().equals(string(normalized, "completedDate")));
        verifySources(normalized.path("sourceSha256"), parse(raw), sessions.getFirst(), target);
        List<Bar> bars = verifyBars(normalized.path("bars"), sessions);
        List<CashEvent> events = verifyCash(normalized.path("cashEvents"), Set.copyOf(sessions));
        return new VooCompletedEvidence(capturedAt, cutoff, bodyHash, bars, events);
    }

    private static List<Bar> verifyBars(JsonNode nodes, List<LocalDate> sessions) {
        check(nodes.isArray() && nodes.size() == SESSION_COUNT);
        List<Bar> bars = new ArrayList<>(SESSION_COUNT);
        for (int i = 0; i < SESSION_COUNT; i++) {
            JsonNode row = nodes.get(i);
            fields(row, Set.of("date", "open", "high", "low", "close", "volume"));
            LocalDate date = sessions.get(i);
            check(date.toString().equals(string(row, "date")));
            BigDecimal open = decimal(row, "open"), high = decimal(row, "high"), low = decimal(row, "low");
            BigDecimal close = decimal(row, "close");
            check(List.of(open, high, low, close).stream().allMatch(value -> value.scale() <= 2));
            check(low.compareTo(open.min(close)) <= 0 && high.compareTo(open.max(close)) >= 0);
            bars.add(new Bar(date, open, high, low, close, positiveLong(row, "volume")));
        }
        return bars;
    }

    private static List<CashEvent> verifyCash(JsonNode nodes, Set<LocalDate> sessions) {
        check(nodes.isArray());
        List<CashEvent> cash = new ArrayList<>(nodes.size());
        Set<Long> dividendRows = new HashSet<>();
        for (JsonNode event : nodes) {
            fields(event, Set.of("date", "cash", "dividendRowId", "sourceSnapshotId", "source", "sourceSnapshotSha256"));
            LocalDate date = LocalDate.parse(string(event, "date"));
            long dividendRow = positiveLong(event, "dividendRowId");
            String source = string(event, "source"), digest = string(event, "sourceSnapshotSha256");
            check(sessions.contains(date) && (cash.isEmpty() || date.isAfter(cash.getLast().date()))
                    && dividendRows.add(dividendRow) && "VANGUARD_ISSUER".equals(source) && isHash(digest));
            cash.add(new CashEvent(date, decimal(event, "cash"), dividendRow,
                    positiveLong(event, "sourceSnapshotId"), source, digest));
        }
        return cash;
    }

    private static void verifySources(JsonNode hashes, JsonNode raw, LocalDate first, LocalDate target) {
        long start = first.atStartOfDay(NEW_YORK).toEpochSecond();
        long end = target.plusDays(1).atStartOfDay(NEW_YORK).toEpochSecond();
        Map<String, String> urls = Map.of(
                "yahoo", "https://query2.finance.yahoo.com/v8/finance/chart/VOO?period1=" + start + "&period2=" + end
                        + "&interval=1d&events=div%2Csplits",
                "nasdaq", "https://api.nasdaq.com/api/quote/VOO/historical?assetclass=etf&fromdate=" + first
                        + "&todate=" + target + "&limit=" + SESSION_COUNT,
                "finmind", "https://api.finmindtrade.com/api/v4/data?dataset=USStockPrice&data_id=VOO&start_date="
                        + target + "&end_date=" + target,
                "vanguardIdentity", VANGUARD, "vanguardProfile", VANGUARD + "/profile",
                "vanguardDistributions", VANGUARD + "/pricing/distributions?hasDistributionYield=false");
        fields(hashes, urls.keySet());
        fields(raw, urls.keySet());
        urls.forEach((source, url) -> {
            JsonNode payload = raw.path(source);
            fields(payload, Set.of("url", "bodyBase64", "sha256"));
            String expected = string(payload, "sha256");
            byte[] bytes = Base64.getDecoder().decode(string(payload, "bodyBase64"));
            check(url.equals(string(payload, "url")) && expected.equals(string(hashes, source))
                    && bytes.length > 0 && expected.equals(hash(bytes)));
        });
    }

    private static JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new IllegalArgumentException(INVALID, e);
        }
    }

    private static String string(JsonNode node, String name) {
        JsonNode value = node.path(name);
        check(value.isTextual() && !value.asText().isBlank());
        return value.textValue();
    }

    private static BigDecimal decimal(JsonNode node, String name) {
        String value = string(node, name);
        check(value.length() <= 64 && value.matches("(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?"));
        BigDecimal decimal = new BigDecimal(value);
        check(decimal.signum() > 0 && decimal.stripTrailingZeros().toPlainString().equals(value));
        return decimal;
    }

    private static long positiveLong(JsonNode node, String name) {
        JsonNode value = node.path(name);
        check(value.isIntegralNumber() && value.canConvertToLong() && value.asLong() > 0 && value.asLong() <= MAX_SAFE_INTEGER);
        return value.asLong();
    }

    private static boolean isHash(String digest) { return digest.matches("[0-9a-f]{64}"); }

    private static void fields(JsonNode node, Set<String> allowed) {
        check(node != null && node.isObject() && node.size() == allowed.size());
        node.fieldNames().forEachRemaining(name -> check(allowed.contains(name)));
    }

    private static void check(boolean good) {
        if (!good) throw new IllegalArgumentException(INVALID);
    }

    static String hash(String bytes) {
        check(bytes != null);
        return hash(bytes.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
