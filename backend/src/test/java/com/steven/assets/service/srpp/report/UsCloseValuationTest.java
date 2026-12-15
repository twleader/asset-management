package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen;
import com.steven.assets.srpp.SrppJcs;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class UsCloseValuationTest {
    private static final Instant AT = Instant.parse("2026-10-08T04:00:00Z");
    private static final String DAY = "2026-10-07";

    @Test void onlyAnExactClosedUsHoldingMayUseADatedNasdaqSnapshot() {
        var assets = JsonNodeFactory.instance.objectNode();
        var market = assets.putObject("marketStatus").put("usMarketOpen", false).put("usTradingDate", DAY);
        var live = assets.putObject("liveAssets").put("usMarketOpen", false);
        var row = fallback(live.putArray("stocks").addObject());
        assertThat(valid(row, assets)).isTrue();
        assertThat(valid(row.deepCopy().put("source", "DB-close"), assets)).isFalse();
        assertThat(valid(row.deepCopy().put("market", "台股"), assets)).isFalse();
        assertThat(valid(row.deepCopy().put("closed", false), assets)).isFalse();
        assertThat(valid(row.deepCopy().put("updatedAt", "2026-10-07T19:58:00Z"), assets)).isFalse();
        assertThat(valid(row.deepCopy().put("updatedAt", AT.toString()), assets)).isFalse();
        assertThat(valid(row.deepCopy().put("tradingDate", "2026-10-06"), assets)).isFalse();
        assertThat(valid(row.deepCopy().put("targetTradingDate", "2026-10-08"), assets)).isFalse();
        assertThat(SrppReportModuleCalculator.holdingValuationQuote(row, assets,
                Instant.parse("2026-10-07T21:59:59Z"))).isFalse();
        market.put("usTradingDate", "2026-10-08");
        assertThat(valid(row, assets)).isFalse();
        market.put("usTradingDate", DAY).put("usMarketOpen", true);
        assertThat(valid(row, assets)).isFalse();
        market.put("usMarketOpen", false);
        live.put("usMarketOpen", true);
        assertThat(valid(row, assets)).isFalse();
    }

    @Test void recordedClosePassesTheValuationReceiptWhereStaleLiveStillFails() throws Exception {
        var base = SrppReportModuleCalculatorTest.fixture();
        var input = base.frozen().input();
        var sources = input.path("sources");
        var assets = (ObjectNode) sources.path("assets");
        assets.putObject("marketStatus").put("usMarketOpen", false).put("usTradingDate", DAY);
        var live = (ObjectNode) assets.path("liveAssets");
        live.put("usMarketOpen", false);
        var row = fallback((ObjectNode) live.path("stocks").get(0));
        ((ObjectNode) assets.path("snapshot").path("stocks").get(0)).put("market", "美股").put("stockCode", "VOO");
        ((ObjectNode) sources.path("classifications").path("resolvedStockClasses")).put("VOO:美股", "STOCK");
        var model = SrppReportModuleCalculatorTest.model();
        for (String status : new String[]{"CLOSE_FALLBACK", "LIVE"}) {
            row.put("quoteStatus", status);
            var vector = base.frozen().sourceVector();
            for (String id : new String[]{"assets", "classifications"}) {
                ((ObjectNode) vector.path(id)).put("sha256", SrppJcs.hash(sources.path(id)));
            }
            var frame = new Frozen(base.frozen().facts(), input, vector,
                    base.frozen().assetSnapshotId(), base.frozen().assetGeneratedAt());
            var modules = SrppReportModuleCalculator.calculateSharedBeforeCapacity(
                    frame, base.policy(), model, base.registered(), sources);
            var valuation = modules.get(0);
            assertThat(valuation.path("moduleId").asText()).isEqualTo("ASSET_RECONCILIATION");
            assertThat(valuation.path("receipts")).anyMatch(r ->
                    "CURRENT_VALUATION_BASIS".equals(r.path("ruleId").asText())
                    && ("LIVE".equals(status) ? "UNAVAILABLE" : "PASS").equals(r.path("status").asText()));
        }
    }

    private static ObjectNode fallback(ObjectNode row) {
        return row.put("market", "美股").put("stockCode", "VOO").put("currentPrice", "500")
                .put("tradingDate", DAY).put("targetTradingDate", DAY).put("valuationSource", "TARGET_SESSION_PRICE")
                .put("closed", true).put("quoteStatus", "CLOSE_FALLBACK").put("source", "NASDAQ_REDIS_CLOSE")
                .put("updatedAt", "2026-10-07T20:00:00Z");
    }

    private static boolean valid(ObjectNode row, ObjectNode assets) {
        return SrppReportModuleCalculator.holdingValuationQuote(row, assets, AT);
    }
}
