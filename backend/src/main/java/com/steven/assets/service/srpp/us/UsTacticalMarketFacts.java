package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.model.UsIndexDailyHistory;
import com.steven.assets.service.RadarCompletedPriceDrawdown;
import com.steven.assets.service.TradingRadarSessionCalendarPort;
import java.math.*;
import java.time.*;
import java.util.*;

import static com.steven.assets.service.srpp.us.UsCoreSellCalculator.n;
import static com.steven.assets.service.srpp.us.UsTacticalCalculator.digest;

/** Completed-session inputs only. A missing benchmark does not discard a verified stock history. */
record UsTacticalMarketFacts(LocalDate day, List<LocalDate> sessions, ArrayNode index) {
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final String US = "美股";

    static List<LocalDate> calendar(LocalDate day, TradingRadarSessionCalendarPort calendar) {
        List<LocalDate> dates = new ArrayList<>();
        LocalDate from = day.minusDays(14);
        for (LocalDate d = day.minusDays(1); !d.isBefore(from); d = d.minusDays(1)) {
            var result = calendar.resolve(US, d);
            if (result == null || !d.equals(result.date())
                    || result.status() == TradingRadarSessionCalendarPort.Status.UNKNOWN) return List.of();
            if (result.status() == TradingRadarSessionCalendarPort.Status.OPEN) {
                if (dates.isEmpty()) from = d.minusYears(2);
                dates.add(d);
            }
        }
        return List.copyOf(dates.reversed());
    }

    static UsTacticalMarketFacts capture(LocalDate day, List<LocalDate> sessions, List<UsIndexDailyHistory> prices) {
        ArrayNode index = J.arrayNode();
        if (sessions.size() == prices.size() && sessions.size() >= 201) {
            for (int i = 0; i < sessions.size(); i++) {
                var row = prices.get(i);
                if (row == null || !"SPX".equals(row.getIndexCode()) || !sessions.get(i).equals(row.getTradingDate())
                        || row.getClosePoint() == null || row.getClosePoint().signum() <= 0) {
                    index.removeAll();
                    break;
                }
                index.addObject().put("tradingDate", row.getTradingDate().toString()).put("close", row.getClosePoint());
            }
        }
        return new UsTacticalMarketFacts(day, sessions, index);
    }

    ObjectNode regime(JsonNode list, Instant cutoff) {
        JsonNode risk = list.path("usMarket");
        if (index.isEmpty() || !risk.path("dataComplete").equals(BooleanNode.TRUE)
                || !risk.path("stale").equals(BooleanNode.FALSE) || !"VERIFIED_CLOSE".equals(risk.path("quoteStatus").asText())
                || !sessions.getLast().toString().equals(risk.path("asOfDate").asText())) return null;
        String mode = switch (risk.path("regime").asText()) {
            case "RISK_ON", "RISK_OFF" -> risk.path("regime").asText();
            case "NEUTRAL" -> "NORMAL";
            default -> null;
        };
        if (mode == null) return null;
        try {
            Instant generated = UsCoreSellCalculator.instant(list.path("generatedAt").asText());
            if (!day.equals(generated.atZone(UsReportCalendar.NY).toLocalDate()) || generated.isAfter(cutoff)
                    || generated.isBefore(cutoff.minusSeconds(300))) return null;
        } catch (RuntimeException invalid) { return null; }

        BigDecimal peak = BigDecimal.ZERO, sum = BigDecimal.ZERO;
        String peakDate = null;
        for (int i = 0; i < index.size(); i++) {
            BigDecimal close = n(index.get(i).get("close"));
            if (close.compareTo(peak) >= 0) {
                peak = close;
                peakDate = index.get(i).path("tradingDate").asText();
            }
            if (i >= index.size() - 200) sum = sum.add(close);
        }
        BigDecimal last = n(index.get(index.size() - 1).get("close"));
        BigDecimal prior = sum.subtract(last).add(n(index.get(index.size() - 201).get("close")));
        return J.objectNode().put("market", "US").put("sessionDate", day.toString()).put("benchmark", "SPX")
                .put("riskMode", mode).put("riskSource", "market.radarList.usMarket")
                .put("completedAsOfDate", sessions.getLast().toString()).put("completedClose", last)
                .put("ma200", sum.divide(BigDecimal.valueOf(200))).put("priorMa200", prior.divide(BigDecimal.valueOf(200)))
                .put("peakDate", peakDate).put("peakClose", peak).put("seriesSha256", digest(index))
                .put("drawdownFraction", peak.subtract(last).divide(peak, MathContext.DECIMAL128));
    }

    record Peak(ObjectNode evidence, ArrayNode history) {}

    Peak peak(String code, JsonNode market) {
        if (sessions.isEmpty() || !market.path("historyTrusted").equals(BooleanNode.TRUE)
                || !code.equals(market.path("stockCode").asText())) return null;
        JsonNode bars = market.path("priceHistory");
        JsonNode chart = market.at("/quote/marketData/chart/series/daily");
        if (!bars.isArray() || bars.isEmpty() || chart.path("dates").size() != bars.size()) return null;
        LocalDate completed = sessions.getLast(), from = completed.minusWeeks(52);
        List<StockPriceHistory> rows = new ArrayList<>();
        ArrayNode history = J.arrayNode();
        try {
            for (int i = bars.size() - 1, j = sessions.size() - 1; i >= 0 && j >= 0; i--, j--) {
                JsonNode bar = bars.get(i);
                LocalDate d = sessions.get(j);
                if (!code.equals(bar.path("symbol").asText()) || !US.equals(bar.path("market").asText())
                        || !d.toString().equals(bar.path("tradingDate").asText())
                        || !bar.path("tradingDate").equals(chart.path("dates").get(i))
                        || !bar.path("closeSource").isTextual() || bar.path("closeSource").asText().isBlank()) return null;
                BigDecimal high = n(bar.get("high")), close = n(bar.get("close"));
                if (close.signum() <= 0 || high.compareTo(close) < 0
                        || high.compareTo(n(chart.path("highs").get(i))) != 0
                        || close.compareTo(n(chart.path("closes").get(i))) != 0) return null;
                rows.add(StockPriceHistory.builder().market(US).stockCode(code).tradingDate(d)
                        .highPrice(high).closePrice(close).build());
                history.addObject().put("tradingDate", d.toString()).put("high", high).put("close", close);
                if (!d.isAfter(from)) break;
            }
        } catch (RuntimeException invalid) { return null; }
        // The reference passed to the common peak routine is not an entry price. The live dip uses only quote.last.
        var high = RadarCompletedPriceDrawdown.evaluate(code, US, rows, 0, rows.getFirst().getClosePrice(),
                RadarCompletedPriceDrawdown.PriceBasis.STORED_PRICE_ONLY, Set.of(), false);
        if (high.status() != RadarCompletedPriceDrawdown.Status.AVAILABLE) return null;
        return new Peak(J.objectNode().put("symbol", code).put("market", US).put("priceBasis", high.priceBasis().name())
                .put("windowStart", from.toString()).put("completedAsOfDate", completed.toString())
                .put("highDate", high.highDate().toString()).put("high", high.high())
                .put("priceHistorySha256", digest(bars)), history);
    }

    static boolean fresh(String code, LocalDate day, JsonNode marketQuote, JsonNode session, Instant at) {
        if (!code.equals(marketQuote.path("stockCode").asText()) || !"USD".equals(marketQuote.path("currency").asText())) return false;
        try {
            String slot = day.atTime(9, 45).atZone(UsReportCalendar.NY).withZoneSameInstant(UsReportCalendar.TPE)
                    .toLocalTime().toString();
            UsCoreSellCalculator.quoteFreshness(marketQuote, day.toString(), at, slot, session);
            return true;
        } catch (RuntimeException invalid) { return false; }
    }

    ObjectNode dip(String code, Peak peak, JsonNode market, JsonNode session, Instant at) {
        JsonNode quote = market.path("quote");
        if (peak == null || !fresh(code, day, quote, session, at)
                || !sessions.getLast().toString().equals(market.at("/radar/stock/dailyCandle/asOfDate").asText())) return null;
        BigDecimal current = n(quote.get("price")), completed = n(peak.history().get(0).get("close"));
        BigDecimal previous = n(peak.history().get(1).get("close"));
        ObjectNode dip = J.objectNode().put("symbol", code).put("sessionDate", day.toString())
                .put("currentPrice", current).put("recentHigh", n(peak.evidence().get("high")))
                .put("completedClose", completed).put("priorClose", previous)
                .put("priceHistorySha256", peak.evidence().path("priceHistorySha256").asText());
        ArrayNode evidence = dip.putArray("stabilizationEvidence");
        if (completed.compareTo(previous) > 0 && current.compareTo(completed) >= 0)
            evidence.add("COMPLETED_CLOSE_RISE_HELD_BY_LIVE_TRADE");
        if (RadarCompletedPriceDrawdown.selected(code, US)) {
            ObjectNode fact = peak.evidence().deepCopy();
            fact.remove("symbol");
            fact.put("status", "AVAILABLE").put("stockCode", code).put("horizon", "MEDIUM")
                    .put("referencePrice", current).put("droppedUndated", false).putArray("droppedDates");
            fact.set("completedPriceHistory", peak.history());
            dip.set("namedDeepDrawdownD215", fact);
        }
        return dip;
    }
}
