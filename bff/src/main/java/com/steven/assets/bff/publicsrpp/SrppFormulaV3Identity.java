package com.steven.assets.bff.publicsrpp;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Set;
import java.util.regex.Pattern;

/** Trusted build-time mirror; accepts only this release's complete source-bound V3 manifest. */
final class SrppFormulaV3Identity {
    static final String VERSION = "ASSET_MGMT_SRPP_V3";
    private static final String REPORT_SOURCES =
            "asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/";
    private static final Set<String> REQUIRED_DIVIDEND_SOURCES = Set.of(
            REPORT_SOURCES + "SrppDividendStabilization.java",
            REPORT_SOURCES + "SrppReportModuleCalculator.java",
            REPORT_SOURCES + "SrppReportTopupSizing.java",
            "SRPP/scripts/dividend_stabilization.py");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    static final String DIGEST = loadDigest();

    private SrppFormulaV3Identity() {}

    private static String loadDigest() {
        try (var input = SrppFormulaV3Identity.class.getResourceAsStream("/srpp/formula_manifest_v3.json")) {
            if (input == null) throw new IllegalStateException("V3_FORMULA_IDENTITY_MISSING");
            return digest(SrppDailyContextResponseValidator.parseStrict(input.readAllBytes()));
        } catch (Exception invalid) {
            throw new IllegalStateException("V3_FORMULA_IDENTITY_UNAVAILABLE", invalid);
        }
    }

    static String digest(JsonNode manifest) {
        JsonNode sources = manifest.path("calculations").path("dividendStabilization").path("sourceSha256");
        if (!VERSION.equals(manifest.path("formulaVersion").asText())
                || !"SRPP_FORMULA_MANIFEST_V3".equals(manifest.path("schema").asText())
                || !sources.isObject() || !REQUIRED_DIVIDEND_SOURCES.stream().allMatch(sources::has)) {
            throw new IllegalStateException("V3_FORMULA_IDENTITY_INVALID");
        }
        for (JsonNode digest : sources) {
            if (!digest.isTextual() || !SHA256.matcher(digest.textValue()).matches()) {
                throw new IllegalStateException("V3_FORMULA_IDENTITY_INVALID");
            }
        }
        return SrppJcs.sha256Hex(SrppJcs.canonicalize(manifest));
    }

}
