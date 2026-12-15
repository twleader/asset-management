package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.srpp.decision.SrppD239;
import com.steven.assets.srpp.SrppDecimal;
import com.steven.assets.srpp.SrppJcs;

import java.math.BigDecimal;
import java.util.*;

import static com.steven.assets.srpp.SrppDecimal.format;

/** Pure owner/broker evidence shared by frozen capture and replay. No order or account authority. */
final class SrppStrategyAccountRules {
    static final String SCOPE = "D215_D226_REPORT_EVIDENCE";
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final String CATHAY = "國泰證券";

    private SrppStrategyAccountRules() {}

    static boolean enabled(JsonNode model) {
        return SrppD239.enabled(model) && CathayUsFundingPlanning.twdSettlement(model);
    }

    static void check(boolean valid) {
        if (!valid) throw new IllegalArgumentException("STRATEGY_EVIDENCE_UNVERIFIED");
    }

    static long id(JsonNode row, String key) {
        JsonNode value = row.path(key);
        check(value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0
                && value.longValue() <= 9_007_199_254_740_991L);
        return value.longValue();
    }

    static String text(JsonNode row, String key) {
        JsonNode value = row.path(key);
        check(value.isTextual() && !value.textValue().isBlank());
        return value.textValue();
    }

    private static BigDecimal shares(JsonNode row) {
        JsonNode value = row.path("shares");
        String raw = value.isNumber() ? format(value.decimalValue()) : value.asText();
        check(SrppDecimal.isCanonical(raw) && !raw.startsWith("-"));
        return new BigDecimal(raw);
    }

    record Key(String market, String symbol, long brokerId, String broker) {}
    record Holding(Key key, long id, BigDecimal shares, String currency) {}

    /** The owner is supplied by the same authenticated capture that froze assets. Verify both projections. */
    static List<Holding> holdings(long owner, JsonNode assets) {
        check(owner > 0 && (!assets.has("ownerUserId") || id(assets, "ownerUserId") == owner));
        JsonNode snapshot = assets.path("snapshot"), live = assets.path("liveAssets");
        for (JsonNode part : List.of(snapshot, live))
            check(!part.has("ownerUserId") || id(part, "ownerUserId") == owner);
        check(id(snapshot, "id") == id(live, "snapshotId") && snapshot.hasNonNull("snapshotDate")
                && snapshot.path("snapshotDate").equals(live.path("snapshotDate"))
                && snapshot.path("stocks").isArray() && live.path("stocks").isArray());
        Map<Long, JsonNode> remaining = new HashMap<>();
        for (JsonNode row : live.path("stocks")) check(remaining.put(id(row, "holdingId"), row) == null);
        List<Holding> out = new ArrayList<>();
        for (JsonNode row : snapshot.path("stocks")) {
            long holding = id(row, "id");
            JsonNode current = remaining.remove(holding);
            BigDecimal count = shares(row);
            String market = text(row, "market"), symbol = text(row, "stockCode");
            check(current != null && market.equals(text(current, "market"))
                    && symbol.equals(text(current, "stockCode")) && count.compareTo(shares(current)) == 0);
            out.add(new Holding(new Key(market, symbol, id(row, "brokerId"), text(row, "brokerDisplayName")),
                    holding, count, text(row, "currency")));
        }
        check(remaining.isEmpty());
        return List.copyOf(out);
    }

    static ObjectNode accounts(long owner, JsonNode assets) {
        List<Holding> rows = holdings(owner, assets);
        TreeSet<Long> brokers = new TreeSet<>();
        ArrayNode proof = J.arrayNode();
        for (Holding row : rows) {
            if (!CATHAY.equals(row.key.broker)) continue;
            brokers.add(row.key.brokerId);
            if (!"台股".equals(row.key.market) || row.shares.signum() == 0) continue;
            check("TWD".equals(row.currency));
            proof.addObject().put("holdingId", row.id).put("symbol", row.key.symbol)
                    .put("shares", format(row.shares));
        }
        check(brokers.size() == 1 && !proof.isEmpty());
        long broker = brokers.first();
        for (Holding row : rows) check(row.key.brokerId != broker || CATHAY.equals(row.key.broker));
        ObjectNode binding = J.objectNode().put("ownerUserId", owner).put("brokerId", broker)
                .put("broker", CATHAY).put("market", "台股").put("currency", "TWD")
                .put("scope", "REPORT_ONLY_OWNER_BROKER");
        String fingerprint = SrppJcs.hash(binding);
        ObjectNode result = J.objectNode();
        for (String sub : List.of("CORE_D215", "CORE_D226_BUY")) {
            ObjectNode account = binding.deepCopy().put("verified", true).put("subaccount", sub)
                    .put("accountFingerprint", fingerprint).put("snapshotId", id(assets.path("snapshot"), "id"))
                    .put("source_ref", "inputBundle.sources.assets").put("tradeAuthorization", false);
            account.set("holdings", proof.deepCopy());
            result.set(sub, account);
        }
        return result;
    }
}
