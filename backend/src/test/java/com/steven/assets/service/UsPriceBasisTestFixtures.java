package com.steven.assets.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt;
import com.steven.assets.srpp.SrppJcs;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Component;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Dividend;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.DividendSnapshot;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Source;
import com.steven.assets.service.port.UsCompletedPriceBasisReadPort;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Synthetic two-year fixture that passes through the production verifier. */
public final class UsPriceBasisTestFixtures {
    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final MarketDataService MARKET = new MarketDataService(null, null, null);
    static final TradingRadarSessionCalendarPort CALENDAR = new MarketDataTradingCalendarAdapter(MARKET);
    private UsPriceBasisTestFixtures() {}

    public static ObjectNode body(String symbol, LocalDate completedDate) {
        var root = JsonNodeFactory.instance.objectNode().put("symbol", symbol).put("market", "美股")
                .put("completedDate", completedDate.toString()).put("status", "VERIFIED")
                .put("attemptId", UUID.nameUUIDFromBytes((symbol + completedDate).getBytes(StandardCharsets.UTF_8)).toString())
                .put("capturedAt", completedDate.atTime(18, 2).atZone(NY).toInstant().toString())
                .put("verificationMaxDiff", new BigDecimal("4.268660399378514138468327239E-7").toPlainString());
        var rows = root.putArray("rows");
        for (LocalDate day = completedDate.minusYears(2); !day.isAfter(completedDate); day = day.plusDays(1)) {
            if (!MARKET.isUsTradingDay(day)) continue;
            int i = rows.size();
            int close = 100 + (i % 9);
            rows.addObject().put("date", day.toString()).put("open", Integer.toString(close - 1))
                    .put("high", Integer.toString(close + 3)).put("low", Integer.toString(close - 3))
                    .put("close", Integer.toString(close)).put("volume", Integer.toString(1000 + i));
        }
        root.put("officialClose", rows.get(rows.size() - 1).path("close").asText());
        root.putArray("appliedCashEvents").addObject().put("exDate", rows.get(rows.size() - 6).path("date").asText())
                .put("cash", "5").put("source", "NASDAQ.stocks");
        return rebindSources(root);
    }

    public static ObjectNode rebindSources(ObjectNode root) {
        List<Source> sources = sources(root);
        root.putArray("officialCloseReceiptSha256").add(sources.get(0).hash()).add(sources.get(1).hash());
        return root.put("chartReceiptSha256", sources.get(2).hash()).put("chartSnapshotSha256", sources.get(2).responseSha256());
    }

    public static UsPriceBasisReceipt receipt(ObjectNode body) {
        String json = SrppJcs.canonicalize(body);
        return new UsPriceBasisReceipt(SrppJcs.sha256Hex(json), json, UUID.fromString(body.path("attemptId").asText()),
                Instant.parse(body.path("capturedAt").asText()), body.path("status").asText());
    }

    public static UsCompletedPriceBasis.Snapshot snapshot(String symbol, LocalDate date) {
        return snapshot(body(symbol, date));
    }

    public static UsCompletedPriceBasis.Snapshot snapshot(ObjectNode root) {
        var store = new Store(root);
        var result = new UsCompletedPriceBasis(store, CALENDAR).find(root.path("symbol").asText(),
                LocalDate.parse(root.path("completedDate").asText()), store.receipt.capturedAt());
        if (!result.available()) throw new AssertionError(result.reason());
        return result.snapshot();
    }

    static final class Store implements UsCompletedPriceBasisReadPort {
        UsPriceBasisReceipt receipt;
        String chartBody;
        List<Source> sources;
        List<Dividend> dividends;

        Store(ObjectNode body) {
            receipt = receipt(body);
            sources = UsPriceBasisTestFixtures.sources(body);
            dividends = new ArrayList<>();
            for (var event : body.path("appliedCashEvents")) {
                var date = LocalDate.parse(event.path("exDate").asText());
                var cash = new BigDecimal(event.path("cash").asText());
                var source = event.path("source").asText();
                long id = dividends.size() + 1;
                var header = new DividendSnapshot(id, body.path("symbol").asText(), "美股", source, date, date,
                        receipt.capturedAt(), "a".repeat(64), 2, "NOMINAL_PER_EX_DATE", true);
                var component = new Component(id, date, null, cash, BigDecimal.ZERO, null);
                dividends.add(new Dividend(id, date, date, null, cash, BigDecimal.ZERO, "RESOLVED", source, id, header, component));
            }
        }

        public Optional<UsPriceBasisReceipt> latest(String symbol, LocalDate date, Instant cutoff) {
            return Optional.ofNullable(receipt);
        }
        public List<Source> sources(String finmindHash, String nasdaqHash, String yahooHash) { return sources; }
        public String yahooChart(String hash) { return sources.get(2).hash().equals(hash) ? chartBody : null; }
        public List<Dividend> activeDividends(String symbol, LocalDate after, LocalDate through) { return dividends; }
    }

    static List<Source> sources(ObjectNode body) {
        String symbol = body.path("symbol").asText();
        LocalDate day = LocalDate.parse(body.path("completedDate").asText());
        LocalDate start = day.minusYears(2);
        return new ArrayList<>(List.of(
                source(body, "FINMIND", day, "https://api.finmindtrade.com/api/v4/data?dataset=USStockPrice&data_id="
                        + symbol + "&start_date=" + day + "&end_date=" + day),
                source(body, "NASDAQ", day.minusDays(1), "https://api.nasdaq.com/api/quote/" + symbol
                        + "/historical?assetclass=stocks&fromdate=" + day.minusDays(1) + "&todate=" + day + "&limit=10"),
                source(body, "YAHOO", start, "https://query2.finance.yahoo.com/v8/finance/chart/" + symbol
                        + "?period1=" + start.atStartOfDay(NY).toEpochSecond()
                        + "&period2=" + day.plusDays(1).atStartOfDay(NY).toEpochSecond()
                        + "&interval=1d&events=div%2Csplits%2CcapitalGains&includeAdjustedClose=true")));
    }

    static String raw(String provider) {
        return "{\"fixture\":\"" + provider + "\"}";
    }

    private static Source source(ObjectNode body, String provider, LocalDate start, String url) {
        String response = raw(provider);
        var json = JsonNodeFactory.instance.objectNode().put("provider", provider).put("url", url)
                .put("responseSha256", SrppJcs.sha256Hex(response)).put("requestStart", start.toString())
                .put("requestEnd", body.path("completedDate").asText());
        for (String key : List.of("symbol", "completedDate", "attemptId", "capturedAt")) json.set(key, body.get(key));
        if ("YAHOO".equals(provider)) json.put("reason", "VERIFIED");
        else {
            String price = body.path("officialClose").asText();
            json.put("currency", "USD").put("reason", "AVAILABLE").put("sourceCloseText", price).put("normalizedClose", price);
        }
        return sourceRecord(json);
    }

    static Source sourceRecord(ObjectNode json) {
        return new Source(SrppJcs.hash(json), SrppJcs.canonicalize(json), UUID.fromString(json.path("attemptId").asText()),
                json.path("symbol").asText(), LocalDate.parse(json.path("completedDate").asText()), json.path("provider").asText(),
                Instant.parse(json.path("capturedAt").asText()), json.path("responseSha256").asText(),
                raw(json.path("provider").asText()).length());
    }
}
