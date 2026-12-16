package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.AssetTransaction;
import com.steven.assets.repository.AssetTransactionRepository;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.repository.SrppReportRepository.BaselineRef;
import com.steven.assets.srpp.SrppJcs;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

import static com.steven.assets.service.srpp.report.SrppStrategyAccountRules.*;
import static com.steven.assets.srpp.SrppDecimal.format;

/** Report evidence only. Reuse the owner's frozen L0 and read the owner's ledger, never broker orders. */
@Component
public final class SrppStrategyAccountCapture {
    static final LocalDate START = LocalDate.of(2026, 11, 18), BASELINE = LocalDate.of(2026, 11, 26);
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final String PLAN = SrppNamedCashBuyBudget.PLAN_ID;
    private static final int MAX_FILE_BYTES = 512 * 1024;
    private final AssetTransactionRepository ledger;
    private final SrppReportRepository reports;
    private final String file;
    private final TransactionTemplate read;
    private volatile Baseline cached;
    private final SrppTwBearHistory history;

    public SrppStrategyAccountCapture(AssetTransactionRepository ledger, SrppReportRepository reports,
            PlatformTransactionManager manager, @Value("${SRPP_STRATEGY_ATTRIBUTIONS_FILE:}") String file) {
        this.ledger = ledger;
        this.reports = reports;
        this.file = file;
        this.history = new SrppTwBearHistory(ledger, reports);
        // Catch outside the independent transaction so a source failure cannot poison the report.
        this.read = new TransactionTemplate(manager);
        read.setReadOnly(true);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    ObjectNode bearHistory(long owner, LocalDate date, String bundle, java.time.Instant capturedAt) {
        // Join the producer's repeatable-read snapshot, unlike independent optional lookups.
        return history.capture(owner, date, bundle, capturedAt);
    }

    private static ObjectNode identity(long owner, LocalDate date, String hash) {
        return J.objectNode().put("ownerUserId", owner).put("tradingDate", date.toString())
                .put("policyBundleSha256", hash).put("tradeAuthorization", false).put("placesOrders", false);
    }

    ObjectNode topup(long owner, LocalDate date, JsonNode assets, String policyHash) {
        ObjectNode result = identity(owner, date, policyHash).put("scope", SCOPE);
        try {
            result.set("executionAccounts", accounts(owner, assets));
        } catch (RuntimeException missing) {
            result.put("accountReason", "D215_CATHAY_HOLDING_IDENTITY_UNAVAILABLE");
        }
        try {
            check(owner > 0 && !date.isBefore(START));
            List<AssetTransaction> rows = read.execute(tx -> ledger.findSatelliteBuildRows(owner, List.of("00881"), START, date));
            result.set("namedCashRotation", plan(owner, date, rows));
        } catch (IOException | RuntimeException missing) {
            result.putObject("namedCashRotation").put("verified", false).put("coverage", "NONE")
                    .put("planId", PLAN).put("reason", "D223_FILL_LEDGER_OR_ATTRIBUTION_UNAVAILABLE");
        }
        boolean accounts = result.has("executionAccounts"), budget = result.path("namedCashRotation").path("verified").asBoolean();
        return result.put("verified", accounts && budget)
                .put("coverage", accounts && budget ? "COMPLETE" : accounts || budget ? "PARTIAL" : "NONE")
                .put("status", accounts && budget ? "VERIFIED" : accounts || budget ? "PARTIAL" : "UNAVAILABLE");
    }

    private static void keys(JsonNode node, String... expected) {
        check(node.isObject() && node.size() == expected.length);
        for (String key : expected) check(node.hasNonNull(key));
    }

    private Map<Long, JsonNode> attributions(long owner, ObjectNode plan) throws IOException {
        Map<Long, JsonNode> entries = new HashMap<>();
        if (file.isBlank()) return entries;
        Path path = Path.of(file);
        check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS));
        byte[] raw;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            raw = input.readNBytes(MAX_FILE_BYTES + 1);
        }
        check(raw.length <= MAX_FILE_BYTES);
        JsonNode root = SrppJcs.parseStrict(StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(raw)).toString());
        keys(root, "schemaVersion", "ownerUserId", "planId", "rows");
        check(id(root, "schemaVersion") == 1 && id(root, "ownerUserId") == owner
                && PLAN.equals(text(root, "planId")) && root.path("rows").isArray());
        for (JsonNode entry : root.path("rows")) {
            keys(entry, "id", "tradeDate", "channel", "shares", "price", "amount", "fee", "source", "attribution");
            check(entries.put(id(entry, "id"), entry) == null);
        }
        plan.put("attributionSha256", SrppJcs.hash(root));
        return entries;
    }

    private static void sameDecimal(JsonNode entry, String name, BigDecimal expected) {
        String value = text(entry, name);
        check(value.matches("(0|[1-9][0-9]{0,19})([.][0-9]{1,10})?") && expected.compareTo(new BigDecimal(value)) == 0);
    }

    private static String attribution(AssetTransaction row, JsonNode entry) {
        String notes = Objects.toString(row.getNotes(), "");
        String tag = switch (notes) {
            case "[SRPP:D223_PLAN]" -> "D223_PLAN";
            case "[SRPP:OTHER_ALLOCATION]" -> "OTHER_ALLOCATION";
            default -> { check(!notes.contains("[SRPP:")); yield null; }
        };
        if (entry == null) {
            check(tag != null);
            return tag;
        }
        check(tag == null && row.getTradeDate().toString().equals(text(entry, "tradeDate"))
                && row.getChannel().equals(text(entry, "channel")) && row.getSource().equals(text(entry, "source")));
        sameDecimal(entry, "shares", row.getShares());
        sameDecimal(entry, "price", row.getPrice());
        sameDecimal(entry, "amount", row.getAmount());
        sameDecimal(entry, "fee", row.getFee());
        String value = text(entry, "attribution");
        check(Set.of("D223_PLAN", "OTHER_ALLOCATION").contains(value));
        return value;
    }

    static ObjectNode trade(AssetTransaction row, long owner, LocalDate from, LocalDate date) {
        check(row.getId() != null && row.getId() > 0 && Objects.equals(row.getOwnerUserId(), owner)
                && !row.getTradeDate().isBefore(from) && !row.getTradeDate().isAfter(date)
                && "股票".equals(row.getAssetType()) && Set.of("買", "賣").contains(row.getTransactionType())
                && Set.of("台股", "美股").contains(row.getMarket())
                && ("台股".equals(row.getMarket()) ? "TWD".equals(row.getCurrency()) : Set.of("USD", "TWD").contains(row.getCurrency()))
                && !row.getChannel().isBlank() && !row.getSource().isBlank()
                && row.getShares().signum() > 0 && row.getPrice().signum() > 0
                && row.getAmount().signum() > 0 && row.getFee().signum() >= 0);
        return J.objectNode().put("id", row.getId()).put("tradeDate", row.getTradeDate().toString())
                .put("market", row.getMarket()).put("symbol", row.getAssetCode()).put("currency", row.getCurrency())
                .put("channel", row.getChannel()).put("source", row.getSource())
                .put("side", "買".equals(row.getTransactionType()) ? "BUY" : "SELL")
                .put("shares", format(row.getShares())).put("price", format(row.getPrice()))
                .put("amount", format(row.getAmount())).put("fee", format(row.getFee()))
                .put("source_ref", "asset_transaction:" + row.getId());
    }

    private ObjectNode plan(long owner, LocalDate date, List<AssetTransaction> rows) throws IOException {
        ObjectNode plan = J.objectNode().put("planId", PLAN).put("source_ref", "asset_transaction:00881");
        Map<Long, JsonNode> assigned = attributions(owner, plan);
        ArrayNode evidence = plan.putArray("attributedBuys");
        ArrayNode fills = plan.putObject("fills").put("verified", true).put("coverage", "COMPLETE")
                .put("startDate", START.toString()).put("endDate", date.toString()).putArray("rows");
        Set<Long> seen = new HashSet<>();
        for (AssetTransaction row : rows) {
            check(seen.add(row.getId()) && "00881".equals(row.getAssetCode()) && "台股".equals(row.getMarket())
                    && Objects.equals(row.getOwnerUserId(), owner) && !row.getTradeDate().isBefore(START)
                    && !row.getTradeDate().isAfter(date) && "股票".equals(row.getAssetType()));
            if ("賣".equals(row.getTransactionType())) continue; // No sale replenishes the buy budget.
            ObjectNode buy = trade(row, owner, START, date);
            check(row.getShares().multiply(row.getPrice()).compareTo(row.getAmount()) == 0);
            JsonNode entry = assigned.remove(row.getId());
            String category = attribution(row, entry);
            evidence.add(buy.put("attribution", category).put("attributionSource", entry == null ? "NOTES_TAG" : "FILE"));
            if ("D223_PLAN".equals(category)) fills.add(buy.deepCopy().put("fillId", row.getId().toString())
                    .put("planId", PLAN).put("confirmed", true).put("fees", format(row.getFee())));
        }
        check(assigned.isEmpty()); // deleted, changed or out-of-window trades invalidate their attribution
        return plan.put("verified", true).put("coverage", "COMPLETE");
    }

    private record Baseline(BaselineRef ref, long snapshotId, List<Holding> holdings) {}

    /** Cache only the immutable holding projection. Re-read the narrow reference on every capture. */
    private Baseline baseline(long owner) {
        BaselineRef ref = reports.firstBase(owner, BASELINE).orElseThrow();
        check(ref.owner() == owner && BASELINE.equals(ref.date()));
        Baseline prior = cached;
        if (prior != null && ref.equals(prior.ref)) return prior;
        var body = reports.baselineBody(ref).orElseThrow();
        check(ref.id().equals(body.id()) && ref.hash().equals(body.hash()) && body.scope().owner() == owner
                && BASELINE.equals(body.scope().date()));
        ObjectNode input = (ObjectNode) SrppJcs.parseStrict(body.input());
        ObjectNode vector = (ObjectNode) SrppJcs.parseStrict(body.vector());
        ObjectNode seal = J.objectNode();
        seal.set("input", input);
        seal.set("sourceVector", vector);
        seal.set("modules", SrppJcs.parseStrict(body.modules()));
        check(ref.hash().equals(SrppJcs.hash(seal)) && body.fingerprint().equals(SrppReportFingerprint.hash(input, vector))
                && owner == id(input, "ownerUserId") && BASELINE.toString().equals(text(input, "tradingDate")));
        JsonNode assets = input.path("sources").path("assets"), proof = vector.path("assets");
        check("assets".equals(text(proof, "sourceId")) && "VERIFIED".equals(text(proof, "validation"))
                && "COMPLETE".equals(text(proof, "coverage")) && SrppJcs.hash(assets).equals(text(proof, "sha256"))
                && body.snapshotId() == id(assets.path("snapshot"), "id")
                && BASELINE.toString().equals(text(assets.path("snapshot"), "snapshotDate")));
        Baseline verified = new Baseline(ref, body.snapshotId(), holdings(owner, assets));
        cached = verified;
        return verified;
    }

    private static final class Position {
        BigDecimal opening, current;
        BigDecimal buys = BigDecimal.ZERO, sells = BigDecimal.ZERO;
        int sellCount;
        LocalDate lastSell;
        boolean ambiguous;
        final ArrayNode fills = J.arrayNode();

        void add(Holding row, boolean baseline) {
            if (baseline) opening = opening == null ? row.shares() : opening.add(row.shares());
            else current = current == null ? row.shares() : current.add(row.shares());
        }

        void apply(AssetTransaction row, long owner, LocalDate date) {
            ObjectNode evidence = trade(row, owner, BASELINE, date);
            fills.add(evidence);
            // Trade dates have no intraday timestamp. A fill on the opening date may predate the base.
            if (BASELINE.equals(row.getTradeDate())) ambiguous = true;
            if ("BUY".equals(evidence.path("side").asText())) buys = buys.add(row.getShares());
            else {
                sells = sells.add(row.getShares());
                sellCount++;
                if (lastSell == null || row.getTradeDate().isAfter(lastSell)) lastSell = row.getTradeDate();
            }
            if (opening != null && opening.add(buys).compareTo(sells) < 0) ambiguous = true;
        }

        ObjectNode evidence(Key key) {
            boolean matched = !ambiguous && opening != null && current != null
                    && opening.add(buys).subtract(sells).compareTo(current) == 0;
            ObjectNode out = J.objectNode().put("symbol", key.symbol()).put("market", key.market())
                    .put("brokerId", key.brokerId()).put("broker", key.broker())
                    .put("baselineShares", opening == null ? null : format(opening))
                    .put("currentShares", current == null ? null : format(current))
                    .put("ledgerReconciled", matched).put("batchStatus", "UNVERIFIED");
            out.set("fills", fills);
            if (matched) {
                out.put("boughtShares", format(buys)).put("soldShares", format(sells)).put("sellCount", sellCount)
                        .put("lastSellDate", lastSell == null ? null : lastSell.toString());
            } else {
                out.put("reason", ambiguous ? "D236_LEDGER_AMBIGUOUS" : "D236_LEDGER_NOT_RECONCILED");
                for (String keyName : List.of("boughtShares", "soldShares", "sellCount", "lastSellDate")) out.putNull(keyName);
            }
            return out;
        }
    }

    /** This is the physical inventory ledger only. No sellable/core quantities or formal batches inferred. */
    public ObjectNode exitState(long owner, LocalDate date, JsonNode model, JsonNode assets, String policyHash) {
        ObjectNode state = identity(owner, date, policyHash).put("verified", false)
                .put("status", "UNAVAILABLE").put("coverage", "NONE")
                .put("reason", "D236_ZERO_TARGET_EXIT_STATE_CANONICAL_SOURCE_UNAVAILABLE");
        try {
            JsonNode policy = model.path("execution_policy").path("zero_target_high_zone_exit_d236");
            check(enabled(model) && policy.path("enabled").asBoolean()
                    && BASELINE.toString().equals(text(policy, "effective_date")) && !date.isBefore(BASELINE));
            Set<String> symbols = new TreeSet<>();
            for (JsonNode code : model.path("zero_target_do_not_rebuy").path("zero_target"))
                check(code.isTextual() && !code.asText().isBlank() && symbols.add(code.asText()));
            check(!symbols.isEmpty() && symbols.size() <= 128);
            Map<Key, Position> positions = new LinkedHashMap<>();
            for (Holding row : holdings(owner, assets)) if (symbols.contains(row.key().symbol()))
                positions.computeIfAbsent(row.key(), k -> new Position()).add(row, false);
            state.put("status", "PARTIAL").put("coverage", "PARTIAL")
                    .put("source_ref", "inputBundle.sources.assets")
                    .put("reason", "D236_BASELINE_OR_LEDGER_UNAVAILABLE");
            ArrayNode observations = state.putArray("positions");
            try {
                Baseline start = read.execute(tx -> baseline(owner));
                state.put("baselineBaseId", start.ref.id().toString()).put("baselineBaseSha256", start.ref.hash())
                        .put("baselineSnapshotId", start.snapshotId).put("baselineDate", BASELINE.toString())
                        .put("source_ref", "srpp_report_calculation_base:" + start.ref.id() + "+asset_transaction+assets");
                for (Holding row : start.holdings) if (symbols.contains(row.key().symbol()))
                    positions.computeIfAbsent(row.key(), k -> new Position()).add(row, true);
                List<AssetTransaction> trades = read.execute(tx -> ledger.findSatelliteBuildRows(owner, symbols, BASELINE, date));
                Set<Long> seen = new HashSet<>();
                for (AssetTransaction row : trades) {
                    check(symbols.contains(row.getAssetCode()) && seen.add(row.getId()));
                    List<Key> keys = positions.keySet().stream()
                            .filter(k -> k.symbol().equals(row.getAssetCode()) && k.market().equals(row.getMarket())
                                    && k.broker().equals(row.getChannel())).toList();
                    if (keys.size() != 1) {
                        positions.forEach((k, p) -> { if (k.symbol().equals(row.getAssetCode())) p.ambiguous = true; });
                        continue;
                    }
                    Position position = positions.get(keys.getFirst());
                    try {
                        position.apply(row, owner, date);
                    } catch (RuntimeException badTrade) {
                        position.ambiguous = true;
                    }
                }
                state.put("reason", "D236_OFFICIAL_SELLABLE_AND_PROTECTION_UNAVAILABLE");
            } catch (RuntimeException missingLedger) {
                positions.values().forEach(p -> p.ambiguous = true);
            }
            positions.forEach((key, position) -> observations.add(position.evidence(key)));
        } catch (RuntimeException unavailable) {
            // Missing current identity cannot establish even the observed position.
        }
        return state;
    }
}
