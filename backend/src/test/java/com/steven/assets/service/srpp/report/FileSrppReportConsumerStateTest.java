package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class FileSrppReportConsumerStateTest {
    @TempDir Path temp;
    static final Instant V1=Instant.parse("2026-12-07T01:06:00.012345Z"),V2=V1.plusSeconds(120);
    static final LocalDate DATE=LocalDate.parse("2026-12-07");
    static final DateTimeFormatter NAME=DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmssSSSSSS'Z'").withZone(ZoneOffset.UTC);
    static final JsonNodeFactory F=JsonNodeFactory.instance;
    static final String H="a".repeat(64),J="b".repeat(64);
    static final UUID RUN=UUID.fromString("a25cee97-dd20-47d7-8274-4fd7903ecaba");
    static final JsonNode POLICY=SrppReportFixtures.AUTHORITY.model().path("execution_policy").path("core_sell_guard_d174");
    Path dir;SrppReportRepository repo;FileSrppReportConsumerState reader;
    @BeforeEach void setup() throws Exception {
        dir=temp.toRealPath();Files.createDirectory(dir.resolve("Codex"));Files.createDirectory(dir.resolve("Claude"));
        repo=mock(SrppReportRepository.class);reader=new FileSrppReportConsumerState(dir.toString(),repo);
        when(repo.hasProjectionSource(eq(7L),anyString(),eq(LocalDate.parse("2026-12-04")),eq("12:00"),eq(RUN),
                eq(H),eq(H),eq(J),eq(11L),any())).thenReturn(true);
    }
    static ObjectNode observation(String symbol) {
        ObjectNode item=F.objectNode().put("stock_code",symbol).put("market","台股");
        item.putObject("state").put("stock_code",symbol).put("market","台股")
                .put("policy_sha256",SrppReportModuleCalculator.stableCoreWatchFingerprint(POLICY))
                .put("armed_date","2026-10-01").put("high_date","2026-12-03").put("basis_date","2026-12-04")
                .put("high_water","135.6").put("evidence_sha256",H);
        item.putObject("proof").put("kind","VERIFIED_HISTORICAL_BASELINE").put("observationDate","2026-12-04")
                .put("reportSlot","12:00").put("sourceAsOf","2026-12-04T12:07:00+08:00")
                .put("originalStateSha256",H).put("inputSha256",H).put("watchReceiptSha256",H).put("policyBundleSha256",H)
                .put("calculationRunId",RUN.toString()).put("packageContentSha256",H).put("packageInputSnapshotSha256",J)
                .put("assetSnapshotId",11);
        return item;
    }
    static ObjectNode version(long owner,String consumer,Instant time,String previous) {
        ObjectNode v=F.objectNode().put("schemaVersion",1).put("ownerUserId",owner).put("market","台股").put("consumer",consumer)
                .put("publishedAt",time.toString()).put("previousProjectionSha256",previous).put("ledgerSha256",H)
                .put("status","VERIFIED").putNull("reason");
        v.putArray("reportSlots").add("09:05").add("12:00");v.putArray("missingSymbols");v.putArray("items").add(observation("00999"));
        return v;
    }
    Path save(ObjectNode n) throws Exception { return save(n,n.path("consumer").asText()); }
    Path save(ObjectNode n,String track) throws Exception {
        String text=SrppJcs.canonicalize(n),hash=SrppJcs.sha256Hex(text);
        return Files.writeString(dir.resolve(track).resolve(NAME.format(Instant.parse(n.get("publishedAt").textValue()))+"-"+hash+".json"),text);
    }
    JsonNode read(String who,Instant at) {return reader.read(7,who,DATE,"09:05",at,POLICY);}
    static void unavailable(JsonNode n){assertThat(n.path("status").asText()).isEqualTo("UNAVAILABLE");assertThat(n.get("stateBefore").isNull()).isTrue();}
    @Test void currentPolicyMatchesTheStableFingerprintOfThePythonObservationWriter() {
        assertThat(SrppReportModuleCalculator.stableCoreWatchFingerprint(POLICY))
                .isEqualTo("167dd0095d9be9e576b476102800bcd17ef266fd6d8d932ce949af94e60e85ca");
    }
    @Test void picksAtMicrosecondCutoffAndSeparatesOwnersAndTracks() throws Exception {
        ObjectNode v=version(7,"Codex",V1,null);save(v);ObjectNode later=version(7,"Codex",V2,SrppJcs.hash(v));save(later);
        save(version(8,"Codex",V2.plusSeconds(2),null));save(version(7,"Claude",V2,null));
        unavailable(read("Codex",V1.minusNanos(1)));
        assertThat(read("Codex",V1).path("projectionSha256").asText()).isEqualTo(SrppJcs.hash(v));
        assertThat(read("Codex",V2.minusNanos(1)).path("projectionSha256").asText()).isEqualTo(SrppJcs.hash(v));
        assertThat(read("Codex",V2.plusSeconds(5)).path("projectionSha256").asText()).isEqualTo(SrppJcs.hash(later));
        unavailable(read("Claude",V1));assertThat(read("Claude",V2).path("status").asText()).isEqualTo("VERIFIED");
        unavailable(reader.read(7,"Codex",DATE,"11:40",V1,POLICY));
        unavailable(reader.read(8,"Codex",DATE,"09:05",V1,POLICY));
        verify(repo,never()).hasProjectionSource(eq(8L),anyString(),any(),anyString(),any(),anyString(),anyString(),anyString(),anyLong(),any());
    }
    @Test void laterPendingMarkerStopsFallbackAndUnknownPredecessorIsUnavailable() throws Exception {
        ObjectNode first=version(7,"Codex",V1,null);Path initial=save(first);
        ObjectNode pending=version(7,"Codex",V2,SrppJcs.hash(first));pending.put("status","UNAVAILABLE").put("reason","ROUND_NOT_VERIFIED");
        pending.withArray("items").removeAll();Path path=save(pending);
        assertThat(read("Codex",V2).path("reason").asText()).isEqualTo("ROUND_NOT_VERIFIED");
        assertThat(read("Codex",V2.minusNanos(1)).path("status").asText()).isEqualTo("VERIFIED");
        Files.delete(initial);
        assertThat(read("Codex",V2).path("reason").asText()).isEqualTo("CORE_WATCH_PROJECTION_UNVERIFIED");
        Files.delete(path);save(version(7,"Codex",V2,J));unavailable(read("Codex",V2));
    }
    @Test void corruptedLatestNeverFallsBackWhileOlderBaseIgnoresFutureFile() throws Exception {
        ObjectNode older=version(7,"Codex",V1,null);save(older);Path newer=save(version(7,"Codex",V2,SrppJcs.hash(older)));
        Files.writeString(newer," ",StandardOpenOption.APPEND);
        unavailable(read("Codex",V2));assertThat(read("Codex",V1).path("status").asText()).isEqualTo("VERIFIED");
        Files.delete(newer);Files.writeString(dir.resolve("Codex").resolve(NAME.format(V2)+"-bad-digest.json"),"{}");
        assertThat(read("Codex",V1).path("status").asText()).isEqualTo("VERIFIED");unavailable(read("Codex",V2));
    }
    @Test void tiesMalformedScopeAndNonCanonicalBytesFailClosed() throws Exception {
        ObjectNode first=version(7,"Codex",V1,null);save(first);
        ObjectNode tie=version(7,"Codex",V1,null).put("ledgerSha256",J);Path extra=save(tie);unavailable(read("Codex",V1));Files.delete(extra);
        ObjectNode wrong=version(7,"Codex",V2,SrppJcs.hash(first)).put("market","美股");Path file=save(wrong);unavailable(read("Codex",V2));Files.delete(file);
        wrong=version(7,"Claude",V2,null);file=save(wrong,"Codex");unavailable(read("Codex",V2));Files.delete(file);
        wrong=version(7,"Codex",V2,SrppJcs.hash(first));wrong.withArray("reportSlots").removeAll().add("12:00");file=save(wrong);unavailable(read("Codex",V2));Files.delete(file);
        String nonCanonical=" "+SrppJcs.canonicalize(version(7,"Codex",V2,SrppJcs.hash(first)));
        Files.writeString(dir.resolve("Codex").resolve(NAME.format(V2)+"-"+SrppJcs.sha256Hex(nonCanonical)+".json"),nonCanonical);
        unavailable(read("Codex",V2));
    }
    @Test void invalidSymbolProofTimeFingerprintOrInactiveCoverageOnlyRemoveThatSymbol() throws Exception {
        ObjectNode v=version(7,"Codex",V1,null);ArrayNode items=v.withArray("items");v.withArray("missingSymbols").add("00998").add("00997");
        items.add(observation("00998"));
        ObjectNode badPackage=observation("00996");badPackage.withObject("proof").put("assetSnapshotId",88);items.add(badPackage);
        ObjectNode badFingerprint=observation("00995");badFingerprint.withObject("state").put("policy_sha256",H);items.add(badFingerprint);
        ObjectNode future=observation("00994");future.withObject("proof").put("sourceAsOf","2026-12-08T12:00:00+08:00");items.add(future);
        ObjectNode badEvidence=observation("00993");badEvidence.withObject("state").put("evidence_sha256","x");items.add(badEvidence);
        save(v);JsonNode n=read("Codex",V1).path("stateBefore");
        assertThat(n.path("items").size()).isEqualTo(1);assertThat(n.at("/items/0/stock_code").asText()).isEqualTo("00999");
        assertThat(n.get("missingSymbols").toString()).isEqualTo("[\"00993\",\"00994\",\"00995\",\"00996\",\"00997\",\"00998\"]");
        verify(repo,times(1)).hasProjectionSource(7,"Codex",LocalDate.parse("2026-12-04"),"12:00",RUN,H,H,J,11,V1);
    }
    @Test void allUnprovedOrEmptyOrDuplicateCanNeverRepresentAnEmptySuccessfulWatch() throws Exception {
        ObjectNode v=version(7,"Codex",V1,null);v.withArray("items").removeAll();Path file=save(v);
        unavailable(read("Codex",V1));Files.delete(file);
        v.withArray("items").add(observation("00999")).add(observation("00999"));file=save(v);unavailable(read("Codex",V1));Files.delete(file);
        v.withArray("items").remove(1);v.withArray("missingSymbols").add("00999");save(v);unavailable(read("Codex",V1));
    }
    @Test void missingDirectorySymlinkWrongFilenameAndOversizedVersionCannotBeUsed() throws Exception {
        unavailable(read("Codex",V1));ObjectNode first=version(7,"Codex",V1,null);Path expected=save(first);
        Path outside=dir.resolve("detached.txt");Files.move(expected,outside);Files.createSymbolicLink(expected,outside);unavailable(read("Codex",V1));Files.delete(expected);
        Files.write(expected,new byte[524_289]);unavailable(read("Codex",V1));Files.delete(expected);
        Files.writeString(dir.resolve("Codex").resolve("unexpected.json"),"{}");unavailable(read("Codex",V1));
        Path actual=dir.resolve("actual");Files.move(dir.resolve("Claude"),actual);Files.createSymbolicLink(dir.resolve("Claude"),actual);unavailable(read("Claude",V1));
    }
}
