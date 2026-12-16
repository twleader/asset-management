package com.steven.assets.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.steven.assets.model.CanonicalDividendFinancialGuard;
import com.steven.assets.model.CanonicalDividendResolver;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Dividend;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Source;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt;
import com.steven.assets.service.port.UsCompletedPriceBasisReadPort;
import com.steven.assets.srpp.SrppDecimal;
import com.steven.assets.srpp.SrppJcs;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Exact-session evidence shared by the completed-day endpoints and frozen US report capture. */
@Service
@RequiredArgsConstructor
public class UsCompletedPriceBasis {
    public static final String MARKET = "美股";
    public static final String MISSING = "US_PRICE_BASIS_EVIDENCE_UNAVAILABLE";
    public static final String INVALID = "US_PRICE_BASIS_EVIDENCE_INVALID";
    public static final String CONFLICT = "US_CANONICAL_CASH_CONFLICT";
    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");
    private static final BigDecimal MAX_DRIFT = new BigDecimal("0.000001");
    private static final Set<String> ROOT = Set.of("symbol", "market", "completedDate", "chartSnapshotSha256",
            "attemptId", "status", "capturedAt", "chartReceiptSha256",
            "officialCloseReceiptSha256", "officialClose", "appliedCashEvents", "verificationMaxDiff", "rows");
    private static final Set<String> FAILED = Set.of("symbol", "market", "completedDate", "capturedAt", "status",
            "attemptId", "reason");
    private static final Set<String> CHART = Set.of("symbol", "completedDate", "capturedAt", "attemptId", "provider",
            "requestStart", "requestEnd", "url", "responseSha256", "reason");
    private static final Set<String> CLOSE = Set.of("symbol", "completedDate", "capturedAt", "attemptId", "provider",
            "requestStart", "requestEnd", "url", "responseSha256", "reason", "currency", "sourceCloseText", "normalizedClose");
    private static final Set<String> BAR = Set.of("date", "open", "high", "low", "close", "volume");
    private static final Set<String> EVENT = Set.of("exDate", "cash", "source");
    private static final Set<String> DUAL_EVENT = Set.of("exDate", "cash", "source", "chartCash", "chartSource");
    private static final JsonMapper CHART_JSON = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES).build();

    private final UsCompletedPriceBasisReadPort repository;
    private final TradingRadarSessionCalendarPort calendar;

    public record Lookup(Snapshot snapshot, String reason) {
        /** Only missing sources or insufficient history may retain the original no-event path.
         * The caller still has to prove the absence of positive or unresolved events. */
        public boolean canUseLegacyWithoutEvents() {
            if (available() || reason == null) return false;
            return switch (reason) {
                case MISSING, "US_CHART_CALENDAR_MISMATCH", "US_PRICE_BASIS_CALENDAR_UNAVAILABLE",
                     "US_PRICE_BASIS_INTERRUPTED", "FINMIND_COMPLETED_DATE_NOT_PUBLISHED",
                     "NASDAQ_DAILY_ROWS_UNAVAILABLE", "NASDAQ_NO_DATA" -> true;
                default -> reason.matches("(FINMIND|NASDAQ|YAHOO)_(TRANSPORT_UNAVAILABLE|EMPTY_RESPONSE|(HTTP|STATUS)_[0-9]+)");
            };
        }

        public boolean available() { return snapshot != null; }
    }

    public record CashEvent(LocalDate date, BigDecimal cash, String source) {}

    private record Bar(LocalDate date, BigDecimal open, BigDecimal high, BigDecimal low,
                       BigDecimal close, long volume) {}

    /** Holds immutable financial facts; JPA row-shaped objects are materialized only for pure calculation. */
    public static final class Snapshot {
        private final String symbol;
        private final LocalDate completedDate;
        private final String hash;
        private final List<Bar> bars;
        private final List<CashEvent> cashEvents;

        private Snapshot(String symbol, LocalDate completedDate, String hash,
                         List<Bar> bars, List<CashEvent> cashEvents) {
            this.symbol = symbol;
            this.completedDate = completedDate;
            this.hash = hash;
            this.bars = List.copyOf(bars);
            this.cashEvents = List.copyOf(cashEvents);
        }

        public String symbol() { return symbol; }
        public LocalDate completedDate() { return completedDate; }
        public String hash() { return hash; }
        public String closeSource() { return "US_PRICE_BASIS_EVIDENCE:" + hash; }
        public List<CashEvent> cashEvents() { return cashEvents; }

        public List<StockPriceHistory> rawRowsAsc() {
            return bars.stream().map(row -> StockPriceHistory.builder()
                    .stockCode(symbol).market(MARKET).tradingDate(row.date())
                    .openPrice(row.open()).highPrice(row.high()).lowPrice(row.low()).closePrice(row.close())
                    .volume(row.volume()).closeSource(closeSource()).build()).toList();
        }
    }

    // One read-only transaction per symbol pins the current canonical rows and isolates failed reads.
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ)
    public Lookup find(String symbol, LocalDate completedDate, Instant cutoff) {
        if (symbol == null || symbol.isBlank() || completedDate == null || cutoff == null) return new Lookup(null, MISSING);
        try {
            var stored = repository.latest(symbol, completedDate, cutoff);
            if (stored.isEmpty()) return new Lookup(null, MISSING);
            var receipt = stored.get();
            var root = verifiedJson(receipt.hash(), receipt.body());
            require(receipt.attemptId() != null && receipt.capturedAt() != null && !receipt.capturedAt().isAfter(cutoff));
            identity(root, symbol, completedDate, receipt, receipt.capturedAt());
            require(MARKET.equals(text(root, "market")) && text(root, "status").equals(receipt.status()));
            if ("UNAVAILABLE".equals(receipt.status())) {
                keys(root, FAILED);
                String reason = text(root, "reason");
                require(reason.matches("[A-Z][A-Z0-9_]{2,99}"));
                return new Lookup(null, reason);
            }
            require("VERIFIED".equals(receipt.status()));
            keys(root, ROOT);
            BigDecimal officialClose = price(root, "officialClose");
            BigDecimal drift = decimal(root, "verificationMaxDiff");
            require(drift.signum() >= 0 && drift.compareTo(MAX_DRIFT) <= 0);
            verifySources(root, symbol, completedDate, receipt, officialClose);
            List<Bar> bars = bars(root.path("rows"), completedDate, officialClose);
            List<CashEvent> cash = cashEvents(root, bars, symbol);
            var current = repository.activeDividends(symbol, bars.getFirst().date(), completedDate);
            if (!matchesCanonical(symbol, cash, current, cutoff)) return new Lookup(null, CONFLICT);
            return new Lookup(new Snapshot(symbol, completedDate, receipt.hash(), bars, cash), null);
        } catch (DataAccessException unavailable) {
            return new Lookup(null, MISSING);
        } catch (IllegalArgumentException | ArithmeticException | DateTimeException invalid) {
            return new Lookup(null, INVALID);
        }
    }

    private static JsonNode verifiedJson(String hash, String body) {
        require(hash != null && HASH.matcher(hash).matches() && body != null && SrppJcs.sha256Hex(body).equals(hash));
        JsonNode json = SrppJcs.parseStrict(body);
        require(SrppJcs.canonicalize(json).equals(body));
        return json;
    }

    private static void identity(JsonNode json, String symbol, LocalDate date, UsPriceBasisReceipt receipt, Instant at) {
        require(symbol.equals(text(json, "symbol")) && date.equals(date(json, "completedDate"))
                && receipt.attemptId().toString().equals(text(json, "attemptId"))
                && at != null && at.truncatedTo(ChronoUnit.MICROS).equals(at)
                && !at.isBefore(date.atTime(18, 0).atZone(NY).toInstant()) && !at.isAfter(receipt.capturedAt())
                && at.toString().equals(text(json, "capturedAt")));
    }

    private void verifySources(JsonNode root, String symbol, LocalDate date, UsPriceBasisReceipt receipt,
                               BigDecimal officialClose) {
        JsonNode order = root.path("officialCloseReceiptSha256");
        require(order.isArray() && order.size() == 2 && order.get(0).isTextual() && order.get(1).isTextual());
        String finmind = order.get(0).textValue(), nasdaq = order.get(1).textValue(), yahoo = text(root, "chartReceiptSha256");
        Map<String, String> hashes = Map.of("FINMIND", finmind, "NASDAQ", nasdaq, "YAHOO", yahoo);
        require(hashes.values().stream().allMatch(hash -> HASH.matcher(hash).matches()));
        List<Source> sources = repository.sources(finmind, nasdaq, yahoo);
        Set<String> remaining = new HashSet<>(hashes.keySet());
        require(sources != null && sources.size() == remaining.size());
        for (Source source : sources) {
            require(source != null && remaining.remove(source.provider())
                    && hashes.get(source.provider()).equals(source.hash())
                    && receipt.attemptId().equals(source.attemptId()) && symbol.equals(source.symbol())
                    && date.equals(source.date()) && source.responseLength() > 0);
            JsonNode json = verifiedJson(source.hash(), source.body());
            identity(json, symbol, date, receipt, source.capturedAt());
            String provider = source.provider();
            String digest = text(json, "responseSha256");
            require(provider.equals(text(json, "provider")) && HASH.matcher(digest).matches()
                    && digest.equals(source.responseSha256()) && date.equals(date(json, "requestEnd")));
            LocalDate start = date(json, "requestStart");
            String url = text(json, "url");
            if ("YAHOO".equals(provider)) {
                keys(json, CHART);
                require("VERIFIED".equals(text(json, "reason")) && digest.equals(text(root, "chartSnapshotSha256"))
                        && date.minusYears(2).equals(start)
                        && url.equals("https://query2.finance.yahoo.com/v8/finance/chart/" + symbol + "?period1="
                        + start.atStartOfDay(NY).toEpochSecond() + "&period2=" + date.plusDays(1).atStartOfDay(NY).toEpochSecond()
                        + "&interval=1d&events=div%2Csplits%2CcapitalGains&includeAdjustedClose=true"));
            } else {
                keys(json, CLOSE);
                require("AVAILABLE".equals(text(json, "reason")) && "USD".equals(text(json, "currency"))
                        && price(json, "normalizedClose").compareTo(officialClose) == 0);
                String original = text(json, "sourceCloseText");
                if ("NASDAQ".equals(provider)) {
                    String prefix = "https://api.nasdaq.com/api/quote/" + symbol + "/historical?assetclass=";
                    String period = "&fromdate=" + start + "&todate=" + date + "&limit=10";
                    require(start.equals(date.minusDays(1)) && (url.equals(prefix + "etf" + period)
                            || url.equals(prefix + "stocks" + period)) && original.matches("\\$?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?"));
                    original = original.replace("$", "").replace(",", "");
                } else {
                    require(start.equals(date) && url.equals("https://api.finmindtrade.com/api/v4/data?dataset=USStockPrice&data_id="
                            + symbol + "&start_date=" + start + "&end_date=" + date));
                }
                BigDecimal close = new BigDecimal(original);
                require(close.precision() <= 30 && close.scale() >= -20 && close.scale() <= 20
                        && close.setScale(2, RoundingMode.HALF_UP).compareTo(officialClose) == 0);
            }
        }
    }

    private List<Bar> bars(JsonNode records, LocalDate completed, BigDecimal officialClose) {
        require(records.isArray() && !records.isEmpty() && records.size() <= 732);
        List<Bar> bars = new ArrayList<>(records.size());
        for (LocalDate day = completed.minusYears(2); !day.isAfter(completed); day = day.plusDays(1)) {
            var resolved = calendar.resolve(MARKET, day);
            require(resolved != null && day.equals(resolved.date())
                    && resolved.status() != TradingRadarSessionCalendarPort.Status.UNKNOWN);
            if (resolved.status() == TradingRadarSessionCalendarPort.Status.CLOSED) continue;
            require(bars.size() < records.size());
            JsonNode row = records.get(bars.size());
            keys(row, BAR);
            require(day.equals(date(row, "date")));
            BigDecimal open = price(row, "open"), high = price(row, "high"), low = price(row, "low"), close = price(row, "close");
            long volume = decimal(row, "volume").longValueExact();
            require(volume >= 0 && high.compareTo(open.max(close)) >= 0 && low.compareTo(open.min(close)) <= 0);
            bars.add(new Bar(day, open, high, low, close, volume));
        }
        require(bars.size() == records.size() && completed.equals(bars.getLast().date())
                && bars.getLast().close().compareTo(officialClose) == 0);
        return bars;
    }

    private List<CashEvent> cashEvents(JsonNode root, List<Bar> bars, String symbol) {
        var cash = root.path("appliedCashEvents");
        require(cash.isArray() && cash.size() < bars.size());
        // Check the original chart even for a three-field ASML event; otherwise omission could hide a conflict.
        var chart = "ASML".equals(symbol) ? asmlChartCash(root, bars) : null;
        if (chart != null) require(chart.size() == cash.size());
        Set<LocalDate> dates = new HashSet<>();
        bars.forEach(bar -> dates.add(bar.date()));
        List<CashEvent> events = new ArrayList<>();
        LocalDate previous = bars.getFirst().date();
        for (JsonNode event : cash) {
            LocalDate day = date(event, "exDate");
            BigDecimal amount = decimal(event, "cash");
            require(day.isAfter(previous) && dates.contains(day) && amount.signum() > 0);
            var source = text(event, "source");
            if (chart == null) keys(event, EVENT);
            else verifyAsmlAmount(event, day, source, amount, chart.get(day));
            events.add(new CashEvent(day, amount, source));
            previous = day;
        }
        return events;
    }

    private Map<LocalDate, BigDecimal> asmlChartCash(JsonNode root, List<Bar> bars) {
        String body = repository.yahooChart(text(root, "chartReceiptSha256"));
        require(body != null && SrppJcs.sha256Hex(body).equals(text(root, "chartSnapshotSha256")));
        JsonNode chart;
        try {
            chart = CHART_JSON.readTree(body).path("chart");
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException(INVALID);
        }
        require(chart.path("error").isNull() && chart.path("result").isArray() && chart.path("result").size() == 1);
        var result = chart.path("result").get(0);
        var meta = result.path("meta");
        require("ASML".equals(text(meta, "symbol")) && "USD".equals(text(meta, "currency"))
                && "1d".equals(text(meta, "dataGranularity")) && NY.getId().equals(text(meta, "exchangeTimezoneName")));
        var events = result.path("events");
        require(events.isMissingNode() || events.isObject());
        var dividends = events.path("dividends");
        require(dividends.isMissingNode() || dividends.isObject());
        Map<LocalDate, BigDecimal> observed = new HashMap<>();
        for (var pair : dividends.properties()) {
            var item = pair.getValue();
            var epoch = item.path("date");
            require(epoch.isIntegralNumber() && epoch.canConvertToLong() && pair.getKey().equals(epoch.asText()));
            LocalDate day = Instant.ofEpochSecond(epoch.longValue()).atZone(NY).toLocalDate();
            for (String field : List.of("currency", "currencyCode", "quoteCurrency")) {
                require(!item.hasNonNull(field) || "USD".equals(item.path(field).textValue()));
            }
            if (day.equals(bars.getFirst().date())) continue;
            var amount = item.path("amount");
            require(amount.isNumber() && amount.decimalValue().signum() > 0
                    && observed.putIfAbsent(day, amount.decimalValue()) == null);
        }
        return observed;
    }

    private static void verifyAsmlAmount(JsonNode event, LocalDate day, String source, BigDecimal cash, BigDecimal observed) {
        require(observed != null);
        var expected = observed.scale() > 3 ? cash : cash.setScale(3, RoundingMode.HALF_UP);
        if (expected.compareTo(observed) == 0) {
            keys(event, EVENT);
            return;
        }
        keys(event, DUAL_EVENT);
        require("NASDAQ.stocks".equals(source) && "YAHOO".equals(text(event, "chartSource"))
                && decimal(event, "chartCash").compareTo(observed) == 0);
        String pair = text(event, "cash") + "/" + text(event, "chartCash");
        require(switch (day.toString()) {
            case "2025-07-29" -> "1.856/1.847".equals(pair);
            case "2026-02-10" -> "1.9064/1.883".equals(pair);
            case "2026-04-27" -> "3.16845/3.177".equals(pair);
            case "2026-07-28" -> "2.15072/2.138".equals(pair);
            default -> false;
        });
    }

    private static boolean matchesCanonical(String symbol, List<CashEvent> cash, List<Dividend> rows, Instant cutoff) {
        if (rows == null) return false;
        var facts = new ArrayList<CanonicalDividendFinancialGuard.Fact>();
        Map<LocalDate, String> sources = new HashMap<>();
        Map<LocalDate, BigDecimal> componentCash = new HashMap<>();
        Set<Long> components = new HashSet<>();
        for (Dividend row : rows) {
            if (!qualified(row, symbol, cutoff)) return false;
            // Each joined history row and each component can appear several times. Deduplicate by persisted identity.
            facts.add(new CanonicalDividendFinancialGuard.Fact("history:" + row.id(), symbol, MARKET, row.date(),
                    row.cash(), row.stock(), row.status(), row.snapshotId(), null));
            String first = sources.putIfAbsent(row.date(), row.source());
            if (first != null && !first.equals(row.source())) return false;
            if (components.add(row.component().id())) componentCash.merge(row.date(), row.component().cash(), BigDecimal::add);
        }
        var canonical = CanonicalDividendFinancialGuard.assess(facts);
        if (!canonical.available() || cash.size() != canonical.events().size()) return false;
        for (int i = 0; i < cash.size(); i++) {
            var event = cash.get(i);
            var current = canonical.events().get(i);
            if (!event.date().equals(current.date()) || event.cash().compareTo(current.cash()) != 0
                    || !event.source().equals(sources.get(event.date()))
                    || current.cash().compareTo(componentCash.getOrDefault(event.date(), BigDecimal.ZERO)) != 0) return false;
        }
        return true;
    }

    private static boolean qualified(Dividend row, String symbol, Instant cutoff) {
        if (row == null || row.id() <= 0 || row.date() == null || !row.date().equals(row.exDate())
                || row.rightsDate() != null || row.cash() == null || row.cash().signum() <= 0
                || row.stock() == null || row.stock().signum() != 0
                || CanonicalDividendResolver.rank(MARKET, row.source()) >= 100) return false;
        var snapshot = row.snapshot();
        if (snapshot == null || row.snapshotId() == null || snapshot.id() != row.snapshotId()
                || !symbol.equals(snapshot.symbol()) || !MARKET.equals(snapshot.market())
                || !row.source().equals(snapshot.provider()) || snapshot.version() != 2 || !snapshot.groupsComplete()
                || !"NOMINAL_PER_EX_DATE".equals(snapshot.basis()) || snapshot.hash() == null || !HASH.matcher(snapshot.hash()).matches()
                || snapshot.from() == null || snapshot.to() == null || row.date().isBefore(snapshot.from())
                || row.date().isAfter(snapshot.to()) || snapshot.createdAt() == null || snapshot.createdAt().isAfter(cutoff)) return false;
        var component = row.component();
        return component != null && component.id() > 0 && row.date().equals(component.exDate())
                && component.rightsDate() == null && component.cash() != null && component.cash().signum() > 0
                && component.stock() != null && component.stock().signum() == 0
                && (component.availableAt() == null || !component.availableAt().isAfter(cutoff));
    }

    private static void keys(JsonNode node, Set<String> expected) {
        require(node.isObject() && node.size() == expected.size() && expected.stream().allMatch(node::has));
    }

    private static String text(JsonNode node, String key) {
        require(node.path(key).isTextual() && !node.path(key).textValue().isBlank());
        return node.path(key).textValue();
    }

    private static LocalDate date(JsonNode node, String key) {
        String raw = text(node, key);
        LocalDate parsed = LocalDate.parse(raw);
        require(parsed.toString().equals(raw));
        return parsed;
    }

    private static BigDecimal price(JsonNode node, String key) {
        BigDecimal price = decimal(node, key);
        require(price.signum() > 0 && price.scale() <= 2);
        return price;
    }

    private static BigDecimal decimal(JsonNode node, String key) {
        String raw = text(node, key);
        require(SrppDecimal.isCanonical(raw));
        return new BigDecimal(raw);
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException(INVALID);
    }
}
