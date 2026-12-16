package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.model.AssetTransaction;
import com.steven.assets.repository.AssetTransactionRepository;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.repository.SrppReportRepository.Base;
import com.steven.assets.repository.SrppReportRepository.BaselineRef;
import com.steven.assets.srpp.SrppJcs;
import com.steven.assets.srpp.SrppTime;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static com.steven.assets.service.srpp.report.SrppStrategyAccountRules.*;

/** Evidence only. The consumer checks the index cycle, computes capacity and groups fills. */
final class SrppTwBearHistory {
    static final String KEY = "tw-bear-history";
    static final LocalDate OPEN = LocalDate.of(2026, 12, 16);
    private static final LocalDate LAST = LocalDate.of(2026, 10, 6).plusYears(2);
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final List<String> PROJECT = List.of(
            "assets", "classifications", "subaccounts", "report-reservations", "fx", "ledger");
    private static final Pattern COMMENT = Pattern.compile("\\(Codex 意見，[^()\\r\\n]*\\)\\z");

    private final AssetTransactionRepository trades;
    private final SrppReportRepository reports;
    private record Opening(List<BaselineRef> refs, Instant at, ObjectNode projection) {}
    private volatile Opening cached;

    SrppTwBearHistory(AssetTransactionRepository trades, SrppReportRepository reports) {
        this.trades = trades;
        this.reports = reports;
    }

    static boolean applies(LocalDate date) {
        return !date.isBefore(OPEN) && !date.isAfter(LAST);
    }

    ObjectNode capture(long owner, LocalDate date, String policy, Instant at) {
        check(owner > 0 && applies(date) && date.equals(at.atZone(SrppTime.TW_ZONE).toLocalDate())
                && policy.matches("[0-9a-f]{64}"));
        ObjectNode result = J.objectNode().put("ownerUserId", owner).put("market", "TW")
                .put("tradingDate", date.toString()).put("policyBundleSha256", policy)
                .put("openedOn", OPEN.toString()).put("tradeAuthorization", false).put("placesOrders", false);
        try {
            result.set("opening", opening(owner, at));
        } catch (RuntimeException unavailable) {
            result.put("openingReason", "TW_BEAR_OPENING_UNVERIFIED");
        }
        try {
            result.set("transactions", transactions(owner, date));
        } catch (RuntimeException unavailable) {
            result.put("transactionsReason", "TW_BEAR_TRADES_UNVERIFIED");
        }
        int parts = (result.has("opening") ? 1 : 0) + (result.has("transactions") ? 1 : 0);
        return result.put("coverage", parts == 2 ? "COMPLETE" : parts == 1 ? "PARTIAL" : "NONE");
    }

    private ObjectNode opening(long owner, Instant at) {
        List<BaselineRef> refs = List.copyOf(reports.openingBases(owner, OPEN));
        check(!refs.isEmpty() && refs.size() <= 10);
        Opening prior = cached;
        // Re-read the narrow identities every round. Never cache a missing or partial opening.
        if (prior != null && prior.refs().equals(refs) && !prior.at().isAfter(at)) {
            return prior.projection().deepCopy();
        }
        long snapshot = 0;
        for (BaselineRef ref : refs) {
            check(ref.owner() == owner && OPEN.equals(ref.date()));
            Base base = reports.baselineBody(ref).orElseThrow();
            check(snapshot == 0 || snapshot == base.snapshotId());
            snapshot = base.snapshotId();
            ObjectNode projection = project(ref, base, at);
            if (projection.path("sources").path("assets").path("targetPriceComplete").booleanValue()) {
                cached = new Opening(refs, Instant.parse(text(projection, "capturedAt")), projection.deepCopy());
                return projection;
            }
        }
        throw new IllegalArgumentException("TW_BEAR_OPENING_INCOMPLETE");
    }

    private static ObjectNode project(BaselineRef ref, Base base, Instant at) {
        var scope = base.scope();
        check(ref.id().equals(base.id()) && ref.hash().equals(base.hash()) && scope.owner() == ref.owner()
                && OPEN.equals(scope.date()) && "09:05".equals(scope.slot()));
        ObjectNode input = (ObjectNode) SrppJcs.parseStrict(base.input());
        ObjectNode vector = (ObjectNode) SrppJcs.parseStrict(base.vector());
        ObjectNode seal = J.objectNode();
        seal.set("input", input);
        seal.set("sourceVector", vector);
        seal.set("modules", SrppJcs.parseStrict(base.modules()));
        check(base.hash().equals(SrppJcs.hash(seal))
                && base.fingerprint().equals(SrppReportFingerprint.hash(input, vector))
                && id(input, "ownerUserId") == ref.owner() && OPEN.toString().equals(text(input, "tradingDate"))
                && scope.slot().equals(text(input, "slot")));
        Instant captured = Instant.parse(text(input, "capturedAt"));
        var local = captured.atZone(SrppTime.TW_ZONE);
        JsonNode sources = input.path("sources");
        check(OPEN.equals(local.toLocalDate()) && local.getHour() == 9 && !local.toLocalTime().isBefore(LocalTime.of(9, 5))
                && !captured.isAfter(at) && sameMicros(base.capturedAt(), captured)
                && !sources.has("publication-context"));
        for (String key : PROJECT) verifySource(sources, vector, key, captured);
        verifySource(sources, vector, "policy", captured);
        verifySource(sources, vector, "swagger", captured);
        JsonNode assets = sources.path("assets");
        Instant generated = Instant.parse(text(assets, "generatedAt"));
        check(sameMicros(base.assetGeneratedAt(), generated) && !generated.isAfter(captured)
                && OPEN.equals(generated.atZone(SrppTime.TW_ZONE).toLocalDate())
                && base.snapshotId() == id(assets.path("snapshot"), "id")
                && OPEN.toString().equals(text(assets.path("snapshot"), "snapshotDate"))
                && assets.path("targetPriceComplete").isBoolean());
        holdings(ref.owner(), assets);
        JsonNode reservations = sources.path("report-reservations");
        check(ref.owner() == id(reservations, "ownerUserId") && OPEN.toString().equals(text(reservations, "tradingDate"))
                && scope.policy().equals(text(reservations, "policyBundleSha256")));
        JsonNode policy = sources.path("policy"), authority = input.path("authority");
        String model = text(policy, "rawModelBytes"), manifest = text(policy, "rawManifestBytes");
        ObjectNode parsed = (ObjectNode) SrppJcs.parseStrict(manifest);
        check(scope.policy().equals(text(policy, "bundleHash")) && scope.policy().equals(text(parsed, "POLICY_BUNDLE_SHA256"))
                && scope.swagger().equals(text(sources.path("swagger"), "sha256"))
                && scope.calculator().equals(text(authority, "calculatorVersion"))
                && SrppJcs.sha256Hex(model).equals(text(authority, "modelInputsSha256"))
                && SrppJcs.sha256Hex(manifest).equals(text(authority, "policyManifestSha256"))
                && text(authority, "modelInputsSha256").equals(text(parsed.path("files"), "assumptions/model_inputs.json")));
        parsed.remove("POLICY_BUNDLE_SHA256");
        check(scope.policy().equals(SrppJcs.hash(parsed)));
        ObjectNode result = J.objectNode().put("baseId", base.id().toString()).put("sharedContentSha256", base.hash())
                .put("ownerUserId", scope.owner()).put("tradingDate", OPEN.toString()).put("reportSlot", scope.slot())
                .put("capturedAt", text(input, "capturedAt")).put("policyBundleSha256", scope.policy())
                .put("modelInputsSha256", text(authority, "modelInputsSha256"))
                .put("policyManifestSha256", text(authority, "policyManifestSha256"))
                .put("rawModelBytes", model).put("rawManifestBytes", manifest);
        ObjectNode projected = result.putObject("sources"), receipts = result.putObject("sourceVector");
        for (String key : PROJECT) {
            projected.set(key, sources.get(key));
            receipts.set(key, vector.get(key));
        }
        return result;
    }

    // PostgreSQL timestamps have microsecond precision; use the sealed nanosecond clock for all decisions.
    private static boolean sameMicros(Instant db, Instant sealed) {
        return Duration.between(db, sealed).abs().compareTo(Duration.ofNanos(1000)) < 0;
    }

    private static void verifySource(JsonNode sources, JsonNode vector, String key, Instant at) {
        JsonNode proof = vector.path(key);
        Instant observed = Instant.parse(text(proof, "capturedAt"));
        check(key.equals(text(proof, "sourceId")) && !observed.isAfter(at)
                && OPEN.equals(observed.atZone(SrppTime.TW_ZONE).toLocalDate())
                && text(proof, "sha256").equals(SrppJcs.hash(sources.path(key))));
        if (!"fx".equals(key) && !"ledger".equals(key)) {
            check("COMPLETE".equals(text(proof, "coverage")) && "VERIFIED".equals(text(proof, "validation")));
        }
    }

    private record TradeKey(String channel, LocalDate date, String fillId) {}

    private ObjectNode transactions(long owner, LocalDate date) {
        ObjectNode book = J.objectNode().put("ownerUserId", owner).put("start", OPEN.toString())
                .put("end", date.toString()).put("coverage", "COMPLETE");
        var rows = book.putArray("rows");
        Set<Long> ids = new HashSet<>();
        Set<TradeKey> fills = new HashSet<>();
        for (AssetTransaction row : trades.findTwBearTrades(owner, OPEN, date)) {
            String fill = row.getBrokerFilledNo();
            check("台股".equals(row.getMarket()) && !row.getAssetCode().isBlank() && ids.add(row.getId())
                    && (fill == null || !fill.isBlank() && fills.add(new TradeKey(row.getChannel(), row.getTradeDate(), fill))));
            ObjectNode entry = SrppStrategyAccountCapture.trade(row, owner, OPEN, date);
            entry.remove(List.of("source_ref", "side", "source", "market", "currency"));
            rows.add(entry.put("direction", row.getTransactionType()).put("fillId", fill).put("tag", tag(row.getNotes())));
        }
        return book.put("count", rows.size());
    }

    static String tag(String notes) {
        // Appended assistant commentary is not a user strategy instruction.
        String intent = COMMENT.matcher(Objects.toString(notes, "")).replaceFirst("").strip().toUpperCase(Locale.ROOT);
        boolean bear = intent.contains("熊市") || intent.contains("TACTICAL_BEAR") || intent.contains("[SRPP:BEAR]");
        boolean dca = intent.contains("定期") || intent.contains("定額") || intent.contains("DCA");
        boolean shortTerm = intent.contains("短線") || intent.contains("當沖") || intent.contains("SHORT");
        boolean other = intent.contains("其他配置") || intent.contains("其他用途") || intent.contains("換股")
                || intent.contains("OTHER_ALLOCATION") || intent.contains("D223_PLAN") || intent.contains("D-215");
        int matches = (bear ? 1 : 0) + (dca ? 1 : 0) + (shortTerm ? 1 : 0) + (other ? 1 : 0);
        if (matches > 1 || intent.contains("非熊市") || intent.contains("不占") || intent.contains("CODEX 意見")
                || (matches == 0 && intent.contains("[SRPP:"))) return "AMBIGUOUS";
        return bear ? "BEAR" : dca ? "DCA" : shortTerm ? "SHORT" : other ? "OTHER" : "STANDARD";
    }
}
