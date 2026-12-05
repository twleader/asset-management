package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.srpp.SrppJcs;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Read-only consumer of versions committed by the single TW observation writer. The dedicated mount trusts
 * that writer to retain immutable commits. A missing predecessor or visible pending version fails closed.
 * Physical deletion of the tail and all evidence of it is not detectable by a backward hash chain alone.
 */
@Component
public final class FileSrppReportConsumerState implements SrppReportConsumerStatePort {
    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final List<String> SLOTS = List.of("09:05", "12:00");
    private static final Set<String> CONSUMERS = Set.of("Codex", "Claude");
    private static final Pattern SHA = Pattern.compile("[a-f0-9]{64}");
    private static final Pattern NAME = Pattern.compile("([0-9]{8}T[0-9]{12}Z)-([a-f0-9]{64})\\.json");
    private static final Pattern TIME_PREFIX = Pattern.compile("([0-9]{8}T[0-9]{12}Z)-.*");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmssSSSSSS'Z'", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT).withZone(ZoneOffset.UTC);
    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private static final int MAX_BYTES = 256 * 1024, MAX_FILES = 32_768, MAX_ITEMS = 256;
    private static final long MAX_SAFE = 9_007_199_254_740_991L;
    private static final Set<String> ROOT = Set.of("schemaVersion","ownerUserId","market","consumer","publishedAt","reportSlots",
            "previousProjectionSha256","ledgerSha256","status","reason","missingSymbols","items");
    private static final Set<String> STATE = Set.of("stock_code","market","policy_sha256","armed_date","high_date","basis_date",
            "high_water","evidence_sha256");
    private static final Set<String> PROOF = Set.of("kind","observationDate","reportSlot","sourceAsOf","originalStateSha256",
            "inputSha256","watchReceiptSha256","policyBundleSha256","calculationRunId","packageContentSha256",
            "packageInputSnapshotSha256","assetSnapshotId");
    private final String configured;
    private final SrppReportRepository repository;

    public FileSrppReportConsumerState(@Value("${srpp.tw-core-watch-projection-dir:}") String configured,
                                       SrppReportRepository repository) {
        this.configured=configured;this.repository=repository;
    }

    private record Version(Path file, Instant time, String hash) {}
    private record Candidate(Version version, JsonNode payload) {}
    private record PackageSource(LocalDate day, String slot, UUID run, String policy, String contentHash, String inputHash, long asset) {}

    @Override public ObjectNode read(long owner, String consumer, LocalDate date, String slot, Instant cutoff, JsonNode policy) {
        ObjectNode gap = new UnavailableSrppReportConsumerState().read(owner,consumer,date,slot);
        if (configured==null || configured.isBlank() || cutoff==null || !CONSUMERS.contains(consumer)
                || !SLOTS.contains(slot) || owner<=0 || owner>MAX_SAFE) return gap;
        try {
            Path root=Path.of(configured);
            require(root.isAbsolute() && root.equals(root.normalize()));
            Path dir=root.resolve(consumer);
            // Parent symlinks (not just the leaf) must never redirect this dedicated mount.
            for(Path p=dir;p!=null;p=p.getParent()) require(!Files.isSymbolicLink(p));
            if(!Files.exists(dir, NOFOLLOW_LINKS)) return gap;
            require(Files.isDirectory(dir, NOFOLLOW_LINKS));
            List<Version> versions=new ArrayList<>();
            try (DirectoryStream<Path> files=Files.newDirectoryStream(dir)) {
                int count=0;
                for (Path file:files) {
                    require(++count<=MAX_FILES);
                    String name=file.getFileName().toString();
                    // The writer publishes by atomic link from a temporary name without the .json suffix.
                    if(!name.endsWith(".json")) continue;
                    Matcher stamp=TIME_PREFIX.matcher(name); require(stamp.matches());
                    Instant time=LocalDateTime.parse(stamp.group(1),STAMP).toInstant(ZoneOffset.UTC);
                    if(time.isAfter(cutoff)) continue;
                    Matcher m=NAME.matcher(name);
                    versions.add(new Version(file,time,m.matches()?m.group(2):""));
                }
            }
            versions.sort(Comparator.comparing(Version::time).thenComparing(Version::hash).reversed());
            Candidate latest=null;
            boolean linked=false;
            for (Version version:versions) {
                JsonNode current=load(version,consumer);
                if(current.path("ownerUserId").longValue()!=owner) continue;
                validateCollection(current);
                if(latest==null) { latest=new Candidate(version,current);continue; }
                require(version.time().isBefore(latest.version.time())
                        && version.hash().equals(latest.payload.path("previousProjectionSha256").textValue()));
                linked=true; break;
            }
            if(latest==null) return gap;
            require(linked || latest.payload.get("previousProjectionSha256").isNull());
            JsonNode rootPayload=latest.payload;
            // This immutable version is authoritative for its publication interval, including a pending marker.
            gap.put("projectionSha256",latest.version.hash());
            gap.put("projectionPublishedAt",rootPayload.get("publishedAt").textValue());
            if(rootPayload.get("status").textValue().equals("UNAVAILABLE")) {
                gap.put("reason",rootPayload.get("reason").textValue());
                if(!rootPayload.path("missingSymbols").isEmpty()) gap.set("missingSymbols",rootPayload.get("missingSymbols"));
                return gap;
            }
            String stable=SrppReportModuleCalculator.stableCoreWatchFingerprint(policy);
            require(stable!=null);
            SortedSet<String> missing=new TreeSet<>();Set<String> codes=new HashSet<>();
            for (JsonNode n:rootPayload.get("missingSymbols")) require(missing.add(code(n)));
            ArrayNode verified=F.arrayNode();
            Map<PackageSource,Boolean> packages=new HashMap<>();
            for (JsonNode item:rootPayload.get("items")) {
                String symbol=code(item.path("stock_code"));
                require(codes.add(symbol));
                // A bad symbol cannot be used. Other independently proved rows keep their own coverage.
                try {
                    PackageSource source=validateItem(item,symbol,stable,date,latest.version.time());
                    Instant published=latest.version.time();
                    boolean found=packages.computeIfAbsent(source, k -> repository.hasProjectionSource(owner,consumer,
                            k.day,k.slot,k.run,k.policy,k.contentHash,k.inputHash,k.asset,published));
                    if(found && !missing.contains(symbol)) verified.add(item);
                    else missing.add(symbol);
                } catch(IllegalArgumentException | DateTimeException badItem) {
                    missing.add(symbol);
                }
            }
            if(verified.isEmpty()) {
                gap.put("reason","CORE_WATCH_OBSERVATIONS_UNVERIFIED");
                ArrayNode uncovered=gap.putArray("missingSymbols");missing.forEach(uncovered::add);
                return gap;
            }
            ObjectNode out=gap.deepCopy();out.put("status","VERIFIED");out.putNull("reason");
            ObjectNode before=out.putObject("stateBefore");
            before.put("projectionSha256",latest.version.hash());before.put("publishedAt",rootPayload.get("publishedAt").textValue());
            before.put("ledgerSha256",rootPayload.get("ledgerSha256").textValue());
            before.set("previousProjectionSha256",rootPayload.get("previousProjectionSha256"));
            before.set("items",verified);ArrayNode uncovered=before.putArray("missingSymbols");missing.forEach(uncovered::add);
            return out;
        } catch(IOException | RuntimeException unusable) {
            gap.put("reason","CORE_WATCH_PROJECTION_UNVERIFIED");return gap;
        }
    }
    private static JsonNode load(Version v,String consumer) throws IOException {
        require(Files.isRegularFile(v.file,NOFOLLOW_LINKS) && Files.size(v.file)<=MAX_BYTES);
        byte[] raw;
        try(InputStream input=Files.newInputStream(v.file,NOFOLLOW_LINKS)) { raw=input.readNBytes(MAX_BYTES+1); }
        require(raw.length>0 && raw.length<=MAX_BYTES);
        String text=new String(raw,StandardCharsets.UTF_8);
        require(Arrays.equals(raw,text.getBytes(StandardCharsets.UTF_8)) && SrppJcs.sha256Hex(text).equals(v.hash));
        JsonNode n=SrppJcs.parseStrict(text);require(SrppJcs.canonicalize(n).equals(text));fields(n,ROOT);
        require(n.get("schemaVersion").isIntegralNumber() && n.get("schemaVersion").longValue()==1);
        id(n.get("ownerUserId")); require("台股".equals(n.get("market").textValue()) && consumer.equals(n.get("consumer").textValue()));
        JsonNode slots=n.get("reportSlots");require(slots.isArray() && slots.size()==SLOTS.size()
                && SLOTS.get(0).equals(slots.get(0).textValue()) && SLOTS.get(1).equals(slots.get(1).textValue()));
        String timestamp=str(n.get("publishedAt"));require(timestamp.endsWith("Z") && Instant.parse(timestamp).equals(v.time));
        sha(n.get("ledgerSha256"));if(!n.get("previousProjectionSha256").isNull())sha(n.get("previousProjectionSha256"));
        return n;
    }
    private static void validateCollection(JsonNode root) {
        JsonNode items=root.get("items"),missing=root.get("missingSymbols"),reason=root.get("reason");
        require(items.isArray() && items.size()<=MAX_ITEMS && missing.isArray() && missing.size()<=MAX_ITEMS);
        Set<String> symbols=new HashSet<>();for(JsonNode n:missing) require(symbols.add(code(n)));
        switch(str(root.get("status"))) {
            case "VERIFIED" -> require(reason.isNull() && !items.isEmpty());
            case "UNAVAILABLE" -> require(items.isEmpty() && reason.isTextual() && !reason.textValue().isBlank()
                    && reason.textValue().length()<=256 && reason.textValue().chars().noneMatch(Character::isISOControl));
            default -> throw new IllegalArgumentException();
        }
    }
    private static PackageSource validateItem(JsonNode item,String symbol,String stable,LocalDate targetDay,Instant published) {
        fields(item,Set.of("stock_code","market","state","proof"));
        require("台股".equals(item.get("market").textValue()));
        JsonNode state=item.get("state"),proof=item.get("proof");fields(state,STATE);fields(proof,PROOF);
        require(symbol.equals(state.get("stock_code").textValue()) && "台股".equals(state.get("market").textValue())
                && stable.equals(sha(state.get("policy_sha256"))));
        sha(state.get("evidence_sha256"));
        String value=str(state.get("high_water"));
        require(value.length()<=64 && value.matches("(0|[1-9][0-9]*)(\\.[0-9]+)?") && new BigDecimal(value).signum()>0);
        LocalDate armed=day(state.get("armed_date")), high=day(state.get("high_date")), basis=day(state.get("basis_date"));
        require(!armed.isAfter(high) && !high.isAfter(basis) && !basis.isAfter(targetDay));
        require(Set.of("FROZEN_ROUND","VERIFIED_HISTORICAL_BASELINE").contains(str(proof.get("kind")))
                && basis.equals(day(proof.get("observationDate"))) && SLOTS.contains(str(proof.get("reportSlot"))));
        Instant observed=OffsetDateTime.parse(str(proof.get("sourceAsOf"))).toInstant();
        require(!observed.isAfter(published) && observed.atZone(TAIPEI).toLocalDate().equals(basis));
        sha(proof.get("originalStateSha256"));sha(proof.get("inputSha256"));sha(proof.get("watchReceiptSha256"));
        String run=str(proof.get("calculationRunId"));UUID uuid=UUID.fromString(run);require(run.equals(uuid.toString()));
        return new PackageSource(basis,str(proof.get("reportSlot")),uuid,sha(proof.get("policyBundleSha256")),
                sha(proof.get("packageContentSha256")),sha(proof.get("packageInputSnapshotSha256")),id(proof.get("assetSnapshotId")));
    }
    private static LocalDate day(JsonNode n) { String s=str(n);require(s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"));return LocalDate.parse(s); }
    private static String str(JsonNode n) { require(n!=null && n.isTextual());return n.textValue(); }
    private static String code(JsonNode n) { String s=str(n);require(s.matches("[0-9A-Z]{2,10}"));return s; }
    private static String sha(JsonNode n) { String s=str(n);require(SHA.matcher(s).matches());return s; }
    private static long id(JsonNode n) { require(n.isIntegralNumber() && n.canConvertToLong() && n.longValue()>0 && n.longValue()<=MAX_SAFE);return n.longValue(); }
    private static void fields(JsonNode n,Set<String> keys) { require(n!=null && n.isObject() && n.size()==keys.size());for(String key:keys)require(n.has(key)); }
    private static void require(boolean ok) { if(!ok) throw new IllegalArgumentException("CORE_WATCH_PROJECTION_UNVERIFIED"); }
}
