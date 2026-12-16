package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.srpp.report.CathayUsFundingPlanning;
import com.steven.assets.srpp.SrppDecimal;
import com.steven.assets.srpp.SrppJcs;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;

import static com.steven.assets.srpp.SrppDecimal.format;

/** Private input adapter for report-only D-186. It never queries broker orders or assumes an empty ledger. */
@Component
public final class UsTacticalAccountCapture implements UsTacticalAccountPort {
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final Set<String> CORE = Set.of("VOO", "VT", "SGOV");
    private static final String POSITIONS = "US_TACTICAL_POSITIONS", FUNDING = "CATHAY_TWD_US_TACTICAL";
    private static final String CATHAY = "國泰證券";
    private static final List<String> FEES = List.of("commissionEachSidePct", "minimumCommissionUsd",
            "platformFeeUsd", "taxOnGainPct", "sellLevyPct");
    private final String file;

    public UsTacticalAccountCapture(@Value("${SRPP_STRATEGY_ATTRIBUTIONS_FILE:}") String file) {
        this.file = file;
    }

    @Override
    public Frozen read(long owner) {
        ObjectNode input = UsTacticalPrivateEvidence.read(file, owner);
        return (requested, day, cutoff, assets, model, candidates, planning, reservations) -> {
            ObjectNode outputs = J.objectNode();
            if (owner <= 0 || requested != owner || !day.equals(cutoff.atZone(UsReportCalendar.NY).toLocalDate()))
                return outputs;
            Inventory inventory = inventory(owner, day, assets);
            ObjectNode positions = positions(owner, day, cutoff, inventory, input.path("positions"));
            for (JsonNode candidate : candidates) {
                String code = candidate.path("stock_code").asText("");
                if (code.isBlank()) continue;
                JsonNode stock = input.path("symbols").path(code);
                ObjectNode out = outputs.putObject(code);
                ObjectNode privateData = out.putObject("privateEvidence");
                for (String key : List.of("exitPlan", "crossCheck")) {
                    if (stock.has(key)) privateData.set(key, stock.path(key).deepCopy());
                }
                ObjectNode facts = out.putObject("accountEvidence");
                if (inventory.rows != null) facts.set("inventory", inventory.rows.deepCopy());
                positionTotals(out, code, positions);
                ObjectNode costs = out.putObject("costs");
                spread(candidate, day, cutoff, facts, costs);
                ObjectNode terms = terms(input.path("terms"), code, day, cutoff, inventory.cathay);
                ObjectNode route = settlement(stock.path("settlement"), code, day, cutoff, inventory.cathay);
                if (terms != null) facts.set("terms", terms);
                if (route != null) facts.set("settlement", route);
                boolean applicable = terms != null && (route == null || "BOTH".equals(terms.path("channel").asText())
                        || terms.path("channel").equals(route.path("channel")));
                costs.set("commission_each_side_pct", applicable ? terms.get("commissionEachSidePct") : null);
                costs.set("tax_on_gain_pct", applicable ? terms.get("taxOnGainPct") : null);
                costs.set("fx_spread_each_side_pct", route == null ? null : route.get("fxSpreadEachSidePct"));
                if (applicable && route != null) {
                    ObjectNode funding = funding(owner, day, model, planning, reservations, terms, route);
                    if (funding != null) out.set(FUNDING, funding);
                }
            }
            return outputs;
        };
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalArgumentException("US_TACTICAL_EVIDENCE_INVALID");
    }

    private static long id(JsonNode row, String key) {
        JsonNode value = row.path(key);
        check(value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0
                && value.longValue() <= 9_007_199_254_740_991L);
        return value.longValue();
    }

    private static String text(JsonNode row, String key) {
        JsonNode value = row.path(key);
        check(value.isTextual() && !value.textValue().isBlank());
        return value.textValue();
    }

    private static BigDecimal number(JsonNode row, String key) {
        var value = row.path(key);
        if (value.isNumber()) return value.decimalValue();
        check(SrppDecimal.isCanonical(value.textValue()));
        return new BigDecimal(value.textValue());
    }

    private static BigDecimal amount(JsonNode row, String key, boolean positive) {
        BigDecimal value = number(row, key);
        check(value.signum() >= (positive ? 1 : 0));
        return value;
    }

    private static Instant observed(JsonNode section, Instant cutoff) {
        Instant at = OffsetDateTime.parse(text(section, "asOf")).toInstant();
        check(!at.isAfter(cutoff));
        return at;
    }

    private static ObjectNode identity(long owner, LocalDate day) {
        return J.objectNode().put("ownerUserId", owner).put("sessionDate", day.toString());
    }

    private record Inventory(ArrayNode rows, Long cathay) {}

    /** Reconcile the two owner projections by holding ID. IDs change on a new snapshot, so the
     * stable assignment key uses the original purchase date, broker, units and both cost bases. */
    private static Inventory inventory(long owner, LocalDate day, JsonNode assets) {
        try {
            JsonNode saved = assets.path("snapshot"), live = assets.path("liveAssets");
            for (JsonNode part : List.of(assets, saved, live))
                check(!part.has("ownerUserId") || id(part, "ownerUserId") == owner);
            check(id(saved, "id") == id(live, "snapshotId")
                    && text(saved, "snapshotDate").equals(text(live, "snapshotDate"))
                    && saved.path("stocks").isArray() && live.path("stocks").isArray());
            Map<Long, JsonNode> byId = new HashMap<>();
            for (JsonNode row : live.path("stocks")) check(byId.put(id(row, "holdingId"), row) == null);
            Map<Long, String> brokers = new HashMap<>();
            Set<Long> cathay = new HashSet<>();
            ArrayNode inventory = J.arrayNode();
            for (JsonNode row : saved.path("stocks")) {
                JsonNode current = byId.remove(id(row, "id"));
                BigDecimal count = amount(row, "shares", false);
                check(current != null && text(row, "market").equals(text(current, "market"))
                        && text(row, "stockCode").equals(text(current, "stockCode"))
                        && count.compareTo(amount(current, "shares", false)) == 0);
                if (!"美股".equals(row.path("market").asText()) || count.signum() == 0) continue;
                long broker = id(row, "brokerId");
                String name = text(row, "brokerDisplayName");
                check(name.equals(brokers.computeIfAbsent(broker, ignored -> name)));
                if (CATHAY.equals(name)) cathay.add(broker);
                if (!CORE.contains(row.path("stockCode").asText())) inventory.add(key(row, "stockCode", day));
            }
            check(byId.isEmpty());
            return new Inventory(inventory, cathay.size() == 1 ? cathay.iterator().next() : null);
        } catch (RuntimeException invalid) {
            return new Inventory(null, null);
        }
    }

    private static ObjectNode key(JsonNode row, String codeField, LocalDate day) {
        String currency = text(row, "currency");
        LocalDate trade = LocalDate.parse(text(row, "transactionDate"));
        check(Set.of("TWD", "USD").contains(currency) && !trade.isAfter(day));
        ObjectNode key = J.objectNode().put("symbol", text(row, codeField)).put("brokerId", id(row, "brokerId"))
                .put("currency", currency).put("transactionDate", trade.toString());
        for (String field : List.of("shares", "investmentCost", "investmentCostTwd")) {
            if ("symbol".equals(codeField)) check(row.path(field).isTextual());
            key.put(field, format(amount(row, field, true)));
        }
        return key;
    }

    private static final class Trade {
        private final String symbol;
        private final Set<String> batches = new HashSet<>();
        private final ArrayNode fills = J.arrayNode();
        private BigDecimal cost = BigDecimal.ZERO, shares = BigDecimal.ZERO;
        private LocalDate opened;

        Trade(String symbol) { this.symbol = symbol; }

        void append(ObjectNode row, JsonNode input, Set<String> allFills) {
            check(symbol.equals(text(row, "symbol")));
            String batch = SrppJcs.sha256Hex(text(input, "batchId"));
            batches.add(batch);
            row.put("batchId", batch);
            JsonNode ids = input.path("confirmedFillIds");
            check(ids.isArray() && !ids.isEmpty());
            ArrayNode rowFills = row.putArray("confirmedFillIds");
            for (JsonNode value : ids) {
                check(value.isTextual() && !value.textValue().isBlank());
                String fill = SrppJcs.sha256Hex(value.textValue());
                check(allFills.add(fill));
                fills.add(fill);
                rowFills.add(fill);
            }
            cost = cost.add(amount(row, "investmentCostTwd", true));
            shares = shares.add(amount(row, "shares", true));
            LocalDate date = LocalDate.parse(text(row, "transactionDate"));
            if (opened == null || date.isBefore(opened)) opened = date;
        }

        ObjectNode body(String trade) {
            return J.objectNode().put("symbol", symbol).put("tradeId", trade).put("batchCount", batches.size())
                    .put("openedDate", opened.toString()).put("remainingCostTwd", format(cost))
                    .put("remainingShares", format(shares)).set("confirmedFillIds", fills);
        }
    }

    private static ObjectNode positions(long owner, LocalDate day, Instant cutoff, Inventory inventory, JsonNode source) {
        if (inventory.rows == null || !source.path("rows").isArray()) return null;
        try {
            Instant observed = observed(source, cutoff);
            Set<String> required = new HashSet<>(), allFills = new HashSet<>();
            for (JsonNode row : inventory.rows) check(required.add(SrppJcs.canonicalize(row)));
            ObjectNode out = identity(owner, day).put("asOf", text(source, "asOf"))
                    .put("evidenceSha256", text(source, "evidenceSha256"));
            ArrayNode rows = out.putArray("rows");
            Map<String, Trade> trades = new LinkedHashMap<>();
            Map<String, String> bySymbol = new HashMap<>();
            for (JsonNode input : source.path("rows")) {
                ObjectNode row = key(input, "symbol", observed.atZone(UsReportCalendar.NY).toLocalDate());
                check(required.remove(SrppJcs.canonicalize(row)));
                String allocation = text(input, "attribution");
                row.put("attribution", allocation);
                rows.add(row);
                if ("OTHER_ALLOCATION".equals(allocation)) {
                    check(input.size() == row.size());
                    continue;
                }
                check("US_TACTICAL".equals(allocation) && inventory.cathay != null
                        && inventory.cathay == id(row, "brokerId") && input.size() == row.size() + 3);
                String trade = text(input, "tradeId"), symbol = text(input, "symbol");
                check(trade.matches("[a-zA-Z0-9_.:-]{1,96}") && trade.equals(bySymbol.computeIfAbsent(symbol, k -> trade)));
                row.put("tradeId", trade);
                trades.computeIfAbsent(trade, k -> new Trade(symbol)).append(row, input, allFills);
            }
            check(required.isEmpty());
            ArrayNode verified = out.putArray("positions");
            trades.forEach((trade, position) -> verified.add(position.body(trade)));
            return out;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static void positionTotals(ObjectNode result, String code, ObjectNode positions) {
        if (positions == null) {
            result.putNull("existing_company_cost_twd").putNull("open_tactical_total_twd");
            return;
        }
        result.set(POSITIONS, positions.deepCopy());
        BigDecimal company = BigDecimal.ZERO, all = BigDecimal.ZERO;
        for (JsonNode position : positions.path("positions")) {
            BigDecimal cost = number(position, "remainingCostTwd");
            all = all.add(cost);
            if (UsNamedDrawdownD215.sameCompany(code, text(position, "symbol"))) company = company.add(cost);
        }
        result.put("existing_company_cost_twd", format(company)).put("open_tactical_total_twd", format(all));
    }

    private static void spread(JsonNode item, LocalDate day, Instant cutoff, ObjectNode facts, ObjectNode costs) {
        costs.putNull("spread_each_side_pct");
        try {
            ObjectNode quote = item.path("quote").deepCopy();
            check(text(item, "stock_code").equals(text(quote, "stockCode")) && "USD".equals(text(quote, "currency")));
            quote.set("updatedAt", quote.get("asOf"));
            quote.set("price", quote.get("last"));
            String slot = day.atTime(9, 45).atZone(UsReportCalendar.NY).withZoneSameInstant(UsReportCalendar.TPE)
                    .toLocalTime().toString();
            UsCoreSellCalculator.quoteFreshness(quote, day.toString(), cutoff, slot, item.path("session"));
            Instant time = UsCoreSellCalculator.instant(quote.path("asOf").asText());
            check(!time.isAfter(cutoff) && Duration.between(time, cutoff).compareTo(Duration.ofMinutes(5)) <= 0);
            BigDecimal ask = amount(quote, "ask", true), bid = amount(quote, "bid", true);
            check(ask.compareTo(bid) >= 0);
            String half = format(ask.subtract(bid).movePointRight(2).divide(ask.add(bid), 10, RoundingMode.HALF_UP));
            facts.put("spreadEachSidePct", half);
            costs.put("spread_each_side_pct", half);
        } catch (RuntimeException missing) {
            // Last alone is valid for a limit but cannot establish the bid/ask spread.
        }
    }

    private static ObjectNode terms(JsonNode terms, String code, LocalDate day, Instant cutoff, Long broker) {
        if (broker == null || !terms.isObject()) return null;
        try {
            observed(terms, cutoff);
            check(broker == id(terms, "brokerId") && !day.isBefore(LocalDate.parse(text(terms, "validFrom")))
                    && !day.isAfter(LocalDate.parse(text(terms, "validThrough"))));
            String channel = text(terms, "channel");
            check(Set.of("ONLINE", "MANUAL", "BOTH").contains(channel));
            Set<String> symbols = new HashSet<>();
            check(terms.path("coveredSymbols").isArray());
            for (JsonNode symbol : terms.path("coveredSymbols")) check(symbol.isTextual()
                    && symbol.textValue().matches("[A-Z][A-Z0-9.-]{0,14}") && symbols.add(symbol.textValue()));
            check(symbols.contains(code));
            ObjectNode out = terms.<ObjectNode>deepCopy().retain("asOf", "evidenceSha256", "brokerId",
                    "validFrom", "validThrough", "coveredSymbols", "channel");
            for (String fee : FEES) {
                if ("BOTH".equals(channel) && fee.equals("minimumCommissionUsd")) continue;
                JsonNode value = terms.path(fee);
                if (!value.isTextual() || !SrppDecimal.isCanonical(value.textValue())) continue;
                BigDecimal n = new BigDecimal(value.textValue());
                if (n.signum() >= 0 && (!fee.endsWith("Pct") || n.compareTo(BigDecimal.valueOf(100)) <= 0))
                    out.put(fee, format(n));
            }
            return out;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static ObjectNode settlement(JsonNode route, String code, LocalDate day, Instant cutoff, Long broker) {
        if (broker == null || !route.isObject()) return null;
        try {
            Instant at = observed(route, cutoff);
            check(broker == id(route, "brokerId") && code.equals(text(route, "symbol"))
                    && day.equals(at.atZone(UsReportCalendar.NY).toLocalDate())
                    && !at.isBefore(day.atTime(9, 30).atZone(UsReportCalendar.NY).toInstant())
                    && Duration.between(at, cutoff).compareTo(Duration.ofMinutes(5)) <= 0
                    && day.toString().equals(text(route, "sessionDate"))
                    && !LocalDate.parse(text(route, "settlementDate")).isBefore(day)
                    && Set.of("USD", "TWD").contains(text(route, "currency"))
                    && Set.of("ONLINE", "MANUAL").contains(text(route, "channel")));
            ObjectNode out = route.<ObjectNode>deepCopy().retain("asOf", "sessionDate", "evidenceSha256", "symbol",
                    "brokerId", "channel", "currency", "settlementDate");
            for (String key : List.of("brokerFxTwdPerUsd", "fxSpreadEachSidePct", "available")) {
                check(route.path(key).isTextual());
                out.put(key, format(amount(route, key, "brokerFxTwdPerUsd".equals(key))));
            }
            return out;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static BigDecimal reserved(long owner, LocalDate day, JsonNode source, String currency) {
        check(owner == id(source, "ownerUserId") && day.toString().equals(text(source, "tradingDate"))
                && "VERIFIED".equals(text(source, "status")) && "COMPLETE".equals(text(source, "coverage"))
                && source.path("verified").isBoolean() && source.path("verified").booleanValue()
                && source.path("missing").isArray() && source.path("missing").isEmpty() && source.path("rows").isArray());
        Set<String> seen = new HashSet<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode row : source.path("rows")) {
            check(seen.add(text(row, "reservationId")) && "ACTIVE".equals(text(row, "status"))
                    && Set.of("台股", "美股").contains(text(row, "market")));
            if ("SELL".equals(text(row, "action"))) continue;
            String unit = text(row, "currency");
            check("BUY".equals(text(row, "action")) && (unit.equals("TWD")
                    || unit.equals("USD") && text(row, "market").equals("美股")));
            BigDecimal debit = amount(row, "amount", true).add(amount(row, "fees", false));
            if (currency.equals(unit)) sum = sum.add(debit);
        }
        return sum;
    }

    private static ObjectNode funding(long owner, LocalDate day, JsonNode model, JsonNode plan, JsonNode reservations,
                                      ObjectNode terms, ObjectNode route) {
        try {
            check(CathayUsFundingPlanning.twdSettlement(model) && terms.path("channel").equals(route.path("channel"))
                    && id(plan, "ownerUserId") == owner && text(plan, "sessionDate").equals(day.toString())
                    && "CATHAY_SECURITIES".equals(text(plan, "broker"))
                    && !plan.path("reasonCodes").toString().contains("CATHAY_KNOWN_PAYABLES_NOT_COVERED"));
            String currency = text(route, "currency");
            boolean usd = currency.equals("USD");
            check(!usd || "TWD_OR_USD".equals(model.at("/execution_policy/cathay_us_funding_planning/settlement_currency").asText()));
            BigDecimal committed = reserved(owner, day, reservations, currency);
            BigDecimal ceiling = amount(plan, (usd ? "usd" : "twd") + "UpperBoundBeforeCommitments", false);
            BigDecimal available = ceiling.subtract(committed).max(BigDecimal.ZERO).min(amount(route, "available", false));
            ObjectNode binding = J.objectNode().put("ownerUserId", owner).put("brokerId", id(route, "brokerId"))
                    .put("market", "美股").put("currency", currency).put("bucket", FUNDING);
            ObjectNode out = identity(owner, day).put("bucket", FUNDING).put("broker", "國泰")
                    .put("account", SrppJcs.hash(binding)).put("currency", currency)
                    .put("channel", text(route, "channel")).put("settlementDate", text(route, "settlementDate"))
                    .put("brokerFxTwdPerUsd", text(route, "brokerFxTwdPerUsd"))
                    .put("minimumCommissionUsd", text(terms, "minimumCommissionUsd"))
                    .put("platformFeeUsd", text(terms, "platformFeeUsd")).put("sellLevyPct", text(terms, "sellLevyPct"));
            if (usd) return out.put("availableUsd", format(available));
            BigDecimal deposits = amount(plan, "settledTwd", false).add(number(plan, "knownPayablesTwd")).subtract(committed);
            return out.put("availableTwd", format(available)).put("termTwd", format(amount(plan, "termDepositsTwd", false)))
                    .put("totalDepositsTwd", format(deposits.max(BigDecimal.ZERO)));
        } catch (RuntimeException invalid) {
            return null;
        }
    }
}
