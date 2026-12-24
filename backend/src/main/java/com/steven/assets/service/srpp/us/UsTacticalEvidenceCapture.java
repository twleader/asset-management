package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.UsIndexDailyHistory;
import com.steven.assets.repository.UsIndexDailyHistoryRepository;
import com.steven.assets.service.TradingRadarSessionCalendarPort;
import com.steven.assets.service.srpp.report.CathayUsFundingPlanning;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static com.steven.assets.service.srpp.us.UsCoreSellCalculator.n;
import static com.steven.assets.service.srpp.us.UsTacticalCalculator.digest;

/** Both consumers share one pre-capture read. Everything after the cutoff is pure projection. */
@Component
public class UsTacticalEvidenceCapture {
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private static final String POSITIONS = "US_TACTICAL_POSITIONS", FUNDING = "CATHAY_TWD_US_TACTICAL";
    private final UsIndexDailyHistoryRepository indices;
    private final TradingRadarSessionCalendarPort calendar;
    private final UsTacticalAccountPort accounts;

    public UsTacticalEvidenceCapture(UsIndexDailyHistoryRepository indices, TradingRadarSessionCalendarPort calendar,
                                     UsTacticalAccountPort accounts) {
        this.indices = indices;
        this.calendar = calendar;
        this.accounts = accounts;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Snapshot read(long owner, LocalDate date) {
        List<LocalDate> days;
        try { days = UsTacticalMarketFacts.calendar(date, calendar); }
        catch (RuntimeException unavailable) { days = List.of(); }
        List<UsIndexDailyHistory> series = List.of();
        if (!days.isEmpty()) {
            try {
                series = indices.findByIndexCodeAndTradingDateBetweenOrderByTradingDateAsc(
                        "SPX", days.getFirst(), days.getLast());
            } catch (RuntimeException unavailable) { series = List.of(); }
        }
        UsTacticalAccountPort.Frozen account;
        try { account = accounts.read(owner); }
        catch (RuntimeException unavailable) { account = null; }
        return new Snapshot(owner, date, UsTacticalMarketFacts.capture(date, days, series), account);
    }

    record Snapshot(long owner, LocalDate day, UsTacticalMarketFacts facts, UsTacticalAccountPort.Frozen account) {
        UsReportCapturePort.Frozen bind(UsReportCapturePort.Frozen frozen, JsonNode model) {
            ObjectNode sources = frozen.sources().deepCopy(), vector = frozen.sourceVector().deepCopy();
            ObjectNode tactical = (ObjectNode) sources.path("us-tactical");
            JsonNode candidates = tactical.path("candidates");
            if (candidates.isEmpty()) return frozen;
            Instant at = frozen.capturedAt();
            if (!day.equals(at.atZone(UsReportCalendar.NY).toLocalDate())
                    || !day.toString().equals(tactical.path("trading_date").asText())) throw new UsReportProblem("UPSTREAM_INVALID");
            JsonNode records = NullNode.instance;
            if (account != null) {
                try {
                    records = account.capture(owner, day, at, sources.path("assets"), model, candidates,
                            sources.path(CathayUsFundingPlanning.SOURCE), sources.path("report-reservations"));
                } catch (RuntimeException unavailable) { records = NullNode.instance; }
            }
            ObjectNode market = (ObjectNode) sources.path("market");
            Map<String, JsonNode> symbols = new HashMap<>();
            for (JsonNode row : market.path("symbols")) symbols.put(row.path("stockCode").asText(), row);
            ObjectNode regime = facts.regime(market.path("radarList"), at);
            if (regime != null) tactical.set("spxCompletedCloses", facts.index());
            boolean valued = "VERIFIED".equals(vector.at("/assets/validation").asText())
                    && "COMPLETE".equals(vector.at("/assets/coverage").asText());
            for (JsonNode candidate : candidates) {
                String code = candidate.path("stock_code").asText();
                JsonNode symbol = symbols.get(code);
                if (symbol == null) throw new UsReportProblem("UPSTREAM_INVALID");
                bindCandidate((ObjectNode)candidate, code, symbol, records.path(code), regime,
                        tactical.get("total_assets_twd"), valued, at, model);
            }
            JsonNode coverage = UsTacticalCalculator.calculate(tactical, model, market).path("coverage");
            boolean complete = valued && "COMPLETE".equals(coverage.asText()) && tactical.path("reasonCodes").isEmpty();
            UsReportCaptureAdapter.source(sources, vector, "us-tactical", tactical, at,
                    complete ? "COMPLETE" : "PARTIAL", complete ? "VERIFIED" : "UNAVAILABLE");
            UsReportCaptureAdapter.source(sources, vector, "market", market, at,
                    vector.at("/market/coverage").asText(), vector.at("/market/validation").asText());
            return new UsReportCapturePort.Frozen(sources, vector, at);
        }

        private void bindCandidate(ObjectNode item, String code, JsonNode row, JsonNode accountData, ObjectNode regime,
                                   JsonNode total, boolean valued, Instant at, JsonNode model) {
            ObjectNode formal = item.putObject("formalSources");
            JsonNode positions = owned(accountData.get(POSITIONS));
            JsonNode funding = valued ? owned(accountData.get(FUNDING)) : null;
            if (positions != null) {
                for (String field : List.of("existing_company_cost_twd", "open_tactical_total_twd"))
                    item.set(field, accountData.get(field));
                if (valued) item.put("proposed_notional_twd", budget(item, total, model));
            }
            if (accountData.path("costs").isObject()) item.set("costs", accountData.get("costs"));
            JsonNode privateData = accountData.path("privateEvidence");
            var peak = facts.peak(code, row);
            ObjectNode dip = facts.dip(code, peak, row, item.path("session"), at);
            ObjectNode exit = positions == null ? null : UsTacticalPlanEvidence.exitPlan(owner, day, at, code,
                    positions.path("positions"), privateData.path("exitPlan"));
            JsonNode review = privateData.path("crossCheck");
            ObjectNode comparison = UsTacticalPlanEvidence.compare(code, day, at, item.path("session"), row.path("quote"), review);
            ObjectNode cross = UsTacticalPlanEvidence.crossCheck(at, row.path("quote"), review, comparison);
            if (cross != null && row.path("reasonCodes") instanceof ArrayNode reasons) {
                for (int i = reasons.size() - 1; i >= 0; i--) {
                    if ("US_QUOTE_CROSSCHECK_CANONICAL_SOURCE_UNAVAILABLE".equals(reasons.get(i).asText())) reasons.remove(i);
                }
            }

            ObjectNode body = J.objectNode().put("ownerUserId", owner).put("sessionDate", day.toString())
                    .put("evidenceVersion", UsTacticalCalculator.CAPTURE_VERSION);
            body.set("totalAssetsTwd", total);
            body.set("accountEvidence", accountData.get("accountEvidence"));
            body.set("quoteComparison", comparison);
            body.set("targetEvidence", target(item, peak, exit));
            if (exit != null) {
                body.set("thesisStillValid", exit.get("thesisStillValid"));
                body.set("notAveragingDown", exit.get("notAveragingDown"));
            }
            JsonNode financial = row.at("/radar/stock/fundamental");
            if (code.equals(row.at("/radar/stock/stockCode").asText()) && financial.isObject()) {
                // This is a pointer to the frozen radar evidence, never an assertion that guidance was reviewed.
                body.put("fundamentalSourceSha256", digest(financial));
            }
            for (String key : List.of("stock_code", "qualification_path", "quote", "target_price", "target_price_basis",
                    "costs", "existing_company_cost_twd", "open_tactical_total_twd", "proposed_notional_twd",
                    "proposed_limit_price", "fallback_evidence")) if (item.has(key)) body.set(key, item.get(key));

            seal(formal, "D186_CANDIDATE", "FROZEN_MARKET_ASSETS_AND_POLICY", body, at);
            seal(formal, "US_MARKET_REGIME", "SPX_COMPLETED_AND_US_RADAR", regime, at);
            seal(formal, "US_TACTICAL_BULL_DIP", "FROZEN_COMPLETED_HISTORY_AND_LIVE_TRADE", dip, at);
            seal(formal, POSITIONS, "OWNER_ATTRIBUTION_AND_FROZEN_INVENTORY", positions, at);
            seal(formal, FUNDING, "CATHAY_ACCOUNT_AND_VERIFIED_SETTLEMENT", funding, at);
            seal(formal, "US_TACTICAL_EXIT_PLAN", "OWNER_THESIS_AND_EXIT_REVIEW", exit, at);
            seal(formal, "US_QUOTE_CROSSCHECK", row.at("/quote/source").asText() + "_AND_CBOE_PRICE_AND_VOLUME_REVIEW", cross, at);
        }

        private JsonNode owned(JsonNode body) {
            return body != null && body.path("ownerUserId").isIntegralNumber() && body.path("ownerUserId").asLong() == owner
                    && day.toString().equals(body.path("sessionDate").asText()) ? body : null;
        }
    }

    private static JsonNode target(ObjectNode item, UsTacticalMarketFacts.Peak peak, ObjectNode exit) {
        if (exit != null && exit.path("thesisStillValid").asBoolean()) {
            item.set("target_price", exit.get("fairPriceUsd"));
            item.put("target_price_basis", "VERIFIED_12M_FAIR_VALUE");
            return exit.deepCopy().retain("symbol", "asOf", "expiresOn", "fairPriceUsd", "thesisEvidenceSha256");
        }
        if (peak != null) {
            item.set("target_price", peak.evidence().get("high"));
            item.put("target_price_basis", "STORED_52_WEEK_HIGH");
            return peak.evidence();
        }
        return NullNode.instance;
    }

    private static BigDecimal budget(JsonNode item, JsonNode total, JsonNode model) {
        JsonNode policy = model.at("/execution_policy/us_megacap_tactical_policy_d133/order_check_d186");
        try {
            BigDecimal value = n(total), company = n(item.get("existing_company_cost_twd")), sleeve = n(item.get("open_tactical_total_twd"));
            if (value.signum() <= 0 || company.signum() < 0 || sleeve.compareTo(company) < 0) return null;
            return value.multiply(n(policy.get("batch_cap")))
                    .min(value.multiply(n(policy.get("company_cap"))).subtract(company))
                    .min(value.multiply(n(policy.get("tactical_total_cap"))).subtract(sleeve)).max(BigDecimal.ZERO);
        } catch (RuntimeException missing) { return null; }
    }

    private static void seal(ObjectNode formal, String key, String provenance, JsonNode body, Instant at) {
        if (body != null) formal.putObject(key).put("sourceId", key).put("source", provenance)
                .put("capturedAt", at.toString()).put("sha256", digest(body)).set("body", body);
    }
}
