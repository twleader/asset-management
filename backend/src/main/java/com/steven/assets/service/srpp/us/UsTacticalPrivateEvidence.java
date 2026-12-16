package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.srpp.SrppJcs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Fixed files in the read-only strategy mount. Raw supporting documents stay private. */
final class UsTacticalPrivateEvidence {
    private static final int MAX_JSON = 512 * 1024, MAX_PROOF = 2 * 1024 * 1024;
    private static final Set<String> KEYS = Set.of("schemaVersion", "ownerUserId", "positions", "terms", "symbols");
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    private final Path directory;
    private final Map<String, Boolean> checked = new HashMap<>();
    private int remaining = 16 * 1024 * 1024;

    private UsTacticalPrivateEvidence(Path directory) {
        this.directory = directory;
    }

    static ObjectNode read(String strategyFile, long owner) {
        if (owner <= 0 || strategyFile == null || strategyFile.isBlank()) return J.objectNode();
        try {
            Path path = Path.of(strategyFile);
            if (path.isAbsolute() && path.getParent() != null
                    && Files.isDirectory(path.getParent(), LinkOption.NOFOLLOW_LINKS)) {
                return new UsTacticalPrivateEvidence(path.getParent()).verifiedSections(owner);
            }
        } catch (IOException | RuntimeException invalid) {
            // An unavailable private input must not take market evidence or another owner down with it.
        }
        return J.objectNode();
    }

    private ObjectNode verifiedSections(long owner) throws IOException {
        byte[] raw = bytes("us-tactical.json", MAX_JSON);
        JsonNode root = SrppJcs.parseStrict(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString());
        ObjectNode out = J.objectNode();
        if (!root.isObject() || !KEYS.containsAll(root.properties().stream().map(Map.Entry::getKey).toList())
                || !root.path("schemaVersion").isIntegralNumber() || !"1".equals(root.path("schemaVersion").asText())
                || !root.path("ownerUserId").isIntegralNumber() || !Long.toString(owner).equals(root.path("ownerUserId").asText()))
            return out;
        for (String key : List.of("positions", "terms")) {
            JsonNode part = root.path(key);
            if (verified(part.path("evidenceSha256"))) out.set(key, part);
        }
        ObjectNode symbols = out.putObject("symbols");
        for (var entry : root.path("symbols").properties()) {
            if (!entry.getKey().matches("[A-Z][A-Z0-9.-]{0,14}") || !entry.getValue().isObject()) continue;
            ObjectNode checkedSymbol = symbols.putObject(entry.getKey());
            for (String key : List.of("settlement", "exitPlan", "crossCheck")) {
                JsonNode part = entry.getValue().path(key);
                if (!part.isObject()) continue;
                if (!verified(part.path("evidenceSha256"))) {
                    // A raw Cboe observation can show comparability, never certify price/volume approval.
                    if ("crossCheck".equals(key) && !part.has("evidenceSha256") && part.has("cboe")) {
                        checkedSymbol.set(key, part.<ObjectNode>deepCopy().retain("symbol", "sessionDate", "cboe"));
                    }
                    continue;
                }
                ObjectNode safe = part.deepCopy();
                if ("exitPlan".equals(key) && safe.has("extension")
                        && !verified(safe.path("extension").path("decisionSourceSha256"))) safe.remove("extension");
                checkedSymbol.set(key, safe);
            }
        }
        return out;
    }

    private boolean verified(JsonNode value) {
        if (!value.isTextual() || !value.textValue().matches("[0-9a-f]{64}")) return false;
        String hash = value.textValue();
        if (checked.containsKey(hash)) return checked.get(hash);
        if (checked.size() >= 64 || remaining <= 0) return false;
        boolean valid = false;
        try {
            byte[] proof = bytes("us-tactical-" + hash + ".bin", Math.min(MAX_PROOF, remaining));
            remaining -= proof.length;
            valid = MessageDigest.isEqual(HexFormat.of().parseHex(hash), MessageDigest.getInstance("SHA-256").digest(proof));
        } catch (IOException | NoSuchAlgorithmException | RuntimeException invalid) {
            // Isolate an absent, oversize or damaged proof to the sections that used it.
        }
        checked.put(hash, valid);
        return valid;
    }

    private byte[] bytes(String name, int maximum) throws IOException {
        Path path = directory.resolve(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > maximum)
            throw new IOException("US_TACTICAL_SOURCE_UNAVAILABLE");
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(maximum + 1);
            if (data.length == 0 || data.length > maximum) throw new IOException("US_TACTICAL_SOURCE_SIZE_INVALID");
            return data;
        }
    }
}
