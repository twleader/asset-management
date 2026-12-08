package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.node.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.repository.SrppReportRepository.Scope;
import com.steven.assets.security.CurrentUserContext;
import com.steven.assets.service.MarketDataService;
import com.steven.assets.service.srpp.PublishedSwaggerIdentity;
import com.steven.assets.srpp.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.steven.assets.service.srpp.report.SrppReportFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** Real PostgreSQL atomicity, tenant FK, immutable trigger and serialized calculator invocation evidence. */
@Testcontainers
class SrppReportRepositoryPostgresTest {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("task489_test").withUsername("assets").withPassword("test-only");
    JdbcTemplate jdbc;DataSourceTransactionManager manager;SrppReportRepository repository;SrppReportPublisher publisher;SrppReportCalculationPort calculator;Scope scope;
    @BeforeEach void setup()throws Exception{
        var ds=new DriverManagerDataSource(DB.getJdbcUrl(),DB.getUsername(),DB.getPassword());jdbc=new JdbcTemplate(ds);manager=new DataSourceTransactionManager(ds);
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public; CREATE TABLE api_error_log_operation(source varchar(16),operation_key varchar(96),operation_label varchar(96),display_order int,PRIMARY KEY(source,operation_key)); CREATE TABLE app_user(id bigint PRIMARY KEY); INSERT INTO app_user VALUES(7),(8); CREATE TABLE srpp_policy_registry(policy_bundle_sha256 char(64) PRIMARY KEY); CREATE FUNCTION reject_srpp_immutable_update() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'immutable'; END $$;");jdbc.update("INSERT INTO srpp_policy_registry VALUES(?)",AUTHORITY.decision().policy().bundleHash());jdbc.execute(new ClassPathResource("db/changelog/changes/v1.150.0-srpp-report-calculations.sql").getContentAsString(StandardCharsets.UTF_8));
        repository=new SrppReportRepository(jdbc);calculator=spy(new PureSrppReportCalculations());publisher=new SrppReportPublisher(repository,AUTHORITY,calculator,MAPPER,manager,new SrppReportBuildIdentity());scope=new Scope(7,DATE,"09:05",supported().bundleHash(),SWAGGER,SrppReportModuleCalculator.VERSION);
    }
    @Test void repeatedSourceGapsPublishUniqueWireReasonsForBothConsumersAndKeepReplayImmutable() throws Exception {
        var original = frozen(7, AT, "09:05", "shared-topup-gap");
        ObjectNode input = original.input();
        input.withObject("sources").putObject("topup-state").put("status", "UNAVAILABLE");
        var refreshed = fixtureWithFreshVector(original, input);
        ObjectNode vector=refreshed.sourceVector();vector.withObject("topup-state").put("validation", "UNAVAILABLE").put("coverage", "NONE");
        var captured=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(refreshed.facts(),refreshed.input(),vector,refreshed.assetSnapshotId(),refreshed.assetGeneratedAt());
        var raw = new PureSrppReportCalculations().shared(captured, AUTHORITY.decision().policy(), AUTHORITY.model(), supported(), input.path("sources"));
        Set<String> affected = new HashSet<>();
        for (JsonNode module : raw) for (JsonNode leg : module.path("data").path("legs")) {
            if (!Set.of("NAMED_DEEP_DRAWDOWN_D215", "NAMED_CASH_BUY_D226", "NAMED_RADAR_ROTATION_D226").contains(leg.path("strategy").asText())) continue;
            affected.add(leg.path("strategy").asText());
            List<String> reasons = new ArrayList<>();leg.path("blockingReasons").forEach(r -> reasons.add(r.asText()));
            // D-239: buy legs no longer read topup-state for PENDING/FUNDING/RESERVATIONS/DEDUPLICATION, so only the 2881 sell leg still repeats the gap.
            boolean sell = "NAMED_RADAR_ROTATION_D226".equals(leg.path("strategy").asText());
            if (sell) assertThat(reasons.size()).isGreaterThan(new HashSet<>(reasons).size());
            long sourceReceipts = java.util.stream.StreamSupport.stream(leg.path("receipts").spliterator(),false)
                    .filter(r -> r.path("reason").asText().endsWith("SOURCE_UNAVAILABLE:topup-state"))
                    .peek(r -> assertThat(r.path("status").asText()).isEqualTo("UNAVAILABLE")).count();
            assertThat(sourceReceipts).isGreaterThanOrEqualTo(sell ? 3 : 1);
        }
        assertThat(affected).containsExactlyInAnyOrder("NAMED_DEEP_DRAWDOWN_D215", "NAMED_CASH_BUY_D226", "NAMED_RADAR_ROTATION_D226");
        var packages = publisher.publish(scope,captured,supported(),input.path("sources"),states(7,"09:05"),AT);
        assertThat(packages).hasSize(2);
        java.nio.file.Path output = java.nio.file.Path.of("target/blocking-reason-wire");java.nio.file.Files.createDirectories(output);
        for (var saved : packages) {
            JsonNode envelope = SrppReportEnvelopeValidator.validate(saved.content());
            for (JsonNode module : envelope.path("modules")) for (JsonNode leg : module.path("data").path("legs")) {
                List<String> reasons = new ArrayList<>();leg.path("blockingReasons").forEach(r -> reasons.add(r.asText()));
                assertThat(reasons).doesNotHaveDuplicates();
                if (!Set.of("NAMED_DEEP_DRAWDOWN_D215", "NAMED_CASH_BUY_D226", "NAMED_RADAR_ROTATION_D226").contains(leg.path("strategy").asText())) continue;
                assertThat(leg.path("status").asText()).isEqualTo("BLOCKED");
                assertThat(leg.path("lots").asLong(0)).isZero();assertThat(leg.path("units").asLong(0)).isZero();
                assertThat(leg.path("limitPrice").isNull()).isTrue();
                JsonNode originalLeg = null;
                for (JsonNode rawModule : raw) for (JsonNode candidate : rawModule.path("data").path("legs"))
                    if (leg.path("strategy").equals(candidate.path("strategy")) && leg.path("symbol").equals(candidate.path("symbol"))) originalLeg=candidate;
                assertThat(originalLeg).isNotNull();assertThat(leg.path("receipts")).isEqualTo(originalLeg.path("receipts"));
            }
            java.nio.file.Files.writeString(output.resolve(saved.consumer().toLowerCase(Locale.ROOT)+".json"),saved.content());
            assertThat(repository.byId(7,saved.id()).orElseThrow().content()).isEqualTo(saved.content());
        }
        var replay = publisher.publish(scope,captured,supported(),input.path("sources"),states(7,"09:05"),AT.plusSeconds(1));
        assertThat(replay).isEqualTo(packages);assertThat(count("srpp_report_calculation_base")).isEqualTo(1);assertThat(count("srpp_report_calculation_package")).isEqualTo(2);
        // A deployed artifact change creates a new base while the prior immutable bytes remain addressable.
        var nextBuild = new SrppReportPublisher(repository,AUTHORITY,calculator,MAPPER,manager,"synthetic-next-build");
        var newer=nextBuild.publish(scope,captured,supported(),input.path("sources"),states(7,"09:05"),AT.plusSeconds(2));
        assertThat(newer.getFirst().id()).isNotEqualTo(packages.getFirst().id());
        for(var old:packages)assertThat(repository.byId(7,old.id()).orElseThrow().content()).isEqualTo(old.content());
        assertThat(count("srpp_report_calculation_base")).isEqualTo(2);assertThat(count("srpp_report_calculation_package")).isEqualTo(4);
    }

    @Test void sixteenConcurrentProducersComputeSharedOnceAndPublishTwoIsolatedPackages()throws Exception{
        ExecutorService pool=Executors.newFixedThreadPool(16);CountDownLatch ready=new CountDownLatch(16),go=new CountDownLatch(1);List<Future<List<com.steven.assets.repository.SrppReportRepository.Package>>> futures=new ArrayList<>();
        for(int i=0;i<16;i++)futures.add(pool.submit(()->{ready.countDown();go.await();return publisher.publish(scope,frozen(7,AT,"09:05","same-source"),supported(),extras(),states(7,"09:05"),AT);}));assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();go.countDown();Set<UUID> runs=new HashSet<>(),bases=new HashSet<>();try{for(var f:futures)for(var p:f.get(30,TimeUnit.SECONDS)){runs.add(p.id());bases.add(p.sharedId());SrppReportEnvelopeValidator.validate(p.content());}}finally{pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);}
        assertThat(runs).hasSize(2);assertThat(bases).hasSize(1);verify(calculator,times(1)).shared(any(),any(),any(),any(),any());verify(calculator,times(2)).core(any(),any(),any(),any());assertThat(count("srpp_report_calculation_base")).isEqualTo(1);assertThat(count("srpp_report_calculation_package")).isEqualTo(2);
    }
    @Test void postgresTimestampRoundingCannotExposeAFutureMicrosecondOnReplay() {
        Instant next=AT.plusSeconds(120), cutoff=next.minusNanos(300);
        List<Instant> selected=new ArrayList<>();
        SrppReportConsumerStatePort evidence=(owner,consumer,date,slot,time,policy)->{
            selected.add(time);
            return new UnavailableSrppReportConsumerState().read(owner,consumer,date,slot)
                    .put("reason",time.isBefore(next)?"EARLIER_CUTOFF":"FUTURE_MICROSECOND");
        };
        var first=publisher.publishAtBase(scope,frozen(7,cutoff,"09:05","same"),supported(),extras(),evidence,cutoff);
        var again=publisher.publishAtBase(scope,frozen(7,next.plusSeconds(70),"09:05","same"),supported(),extras(),evidence,next.plusSeconds(70));
        assertThat(again.stream().map(com.steven.assets.repository.SrppReportRepository.Package::id).toList())
                .isEqualTo(first.stream().map(com.steven.assets.repository.SrppReportRepository.Package::id).toList());
        assertThat(selected).containsExactly(cutoff,cutoff,cutoff,cutoff);
    }
    @Test void observationVersionsJoinRealFinalAndFollowOriginalBaseCutoffOnReplay(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws Exception {
        // Source FINAL at 09:05. V1 publishes at 09:06. An independent 09:07 base gets it. V2 publishes at 09:08.
        var original=publisher.publish(scope,frozen(7,AT,"09:05","original"),supported(),extras(),states(7,"09:05"),AT);
        var source=original.getFirst();Instant v1=AT.plusSeconds(60),baseAt=AT.plusSeconds(120),v2=AT.plusSeconds(180);
        assertThat(repository.hasProjectionSource(7,"Codex",DATE,"09:05",source.id(),scope.policy(),source.contentHash(),source.inputHash(),9,v1)).isTrue();
        assertThat(repository.hasProjectionSource(8,"Codex",DATE,"09:05",source.id(),scope.policy(),source.contentHash(),source.inputHash(),9,v1)).isFalse();
        assertThat(repository.hasProjectionSource(7,"Claude",DATE,"09:05",source.id(),scope.policy(),source.contentHash(),source.inputHash(),9,v1)).isFalse();
        assertThat(repository.hasProjectionSource(7,"Codex",DATE,"12:00",source.id(),scope.policy(),source.contentHash(),source.inputHash(),9,v1)).isFalse();
        assertThat(repository.hasProjectionSource(7,"Codex",DATE,"09:05",source.id(),scope.policy(),source.contentHash(),source.inputHash(),10,v1)).isFalse();
        assertThat(repository.hasProjectionSource(7,"Codex",DATE,"09:05",source.id(),scope.policy(),source.contentHash(),source.inputHash(),9,AT.minusSeconds(1))).isFalse();
        var dir=tmp.toRealPath();java.nio.file.Files.createDirectory(dir.resolve("Codex"));
        ObjectNode first=FileSrppReportConsumerStateTest.version(7,"Codex",v1,null);
        ObjectNode item=(ObjectNode)first.path("items").path(0);
        item.withObject("state").put("armed_date",DATE.minusDays(5).toString()).put("high_date",DATE.minusDays(1).toString()).put("basis_date",DATE.toString());
        item.withObject("proof").put("kind","FROZEN_ROUND").put("observationDate",DATE.toString()).put("reportSlot","09:05")
                .put("sourceAsOf",AT.toString()).put("calculationRunId",source.id().toString()).put("policyBundleSha256",scope.policy())
                .put("packageContentSha256",source.contentHash()).put("packageInputSnapshotSha256",source.inputHash()).put("assetSnapshotId",9);
        first.withArray("missingSymbols").add("00998");
        String h1=SrppJcs.hash(first);
        java.nio.file.Files.writeString(dir.resolve("Codex").resolve(FileSrppReportConsumerStateTest.NAME.format(v1)+"-"+h1+".json"),SrppJcs.canonicalize(first));
        var reader=new FileSrppReportConsumerState(dir.toString(),repository);
        var published=publisher.publishAtBase(scope,withObservationSnapshot(baseAt,"second",10),supported(),extras(),reader,baseAt);
        JsonNode codex=SrppReportEnvelopeValidator.validate(published.getFirst().content());
        assertThat(codex.at("/inputSnapshot/sourceVector/core-state/coverage").asText()).isEqualTo("COMPLETE");
        assertThat(codex.at("/inputSnapshot/assetSnapshotId").asLong()).isEqualTo(10);
        JsonNode captured=SrppJcs.parseStrict(codex.at("/inputSnapshot/inputBundleJcs").asText());
        assertThat(captured.at("/stateBefore/projectionSha256").asText()).isEqualTo(h1);
        assertThat(captured.at("/stateBefore/stateBefore/items/0/proof/assetSnapshotId").asLong()).isEqualTo(9);
        assertThat(captured.at("/sources/assets/snapshot/id").asLong()).isEqualTo(10);
        JsonNode core=java.util.stream.StreamSupport.stream(codex.path("modules").spliterator(),false)
                .filter(m->"CORE_SELL_GUARD".equals(m.path("moduleId").asText())).findFirst().orElseThrow();
        assertThat(core.path("missing").toString()).contains("CORE_WATCH_OBSERVATION_UNAVAILABLE:00998","CORE_EXACT_OWNER_HOLDING_UNVERIFIED:00999");
        assertThat(core.path("inputRefs").toString()).doesNotContain("market:台股:00999");
        assertThat(codex.path("tradeAuthorization").booleanValue()).isFalse();
        assertThat(SrppReportEnvelopeValidator.validate(published.getLast().content()).at("/inputSnapshot/sourceVector/core-state/coverage").asText()).isEqualTo("NONE");
        ObjectNode later=FileSrppReportConsumerStateTest.version(7,"Codex",v2,h1).put("status","UNAVAILABLE").put("reason","ROUND_PENDING");
        later.withArray("items").removeAll();String h2=SrppJcs.hash(later);
        java.nio.file.Files.writeString(dir.resolve("Codex").resolve(FileSrppReportConsumerStateTest.NAME.format(v2)+"-"+h2+".json"),SrppJcs.canonicalize(later));
        Instant now=AT.plusSeconds(240);
        var replay=publisher.publishAtBase(scope,withObservationSnapshot(now,"second",10),supported(),extras(),reader,now);
        assertThat(replay).isEqualTo(published);
        var fresh=publisher.publishAtBase(scope,withObservationSnapshot(now,"third",10),supported(),extras(),reader,now);
        JsonNode newEnvelope=SrppReportEnvelopeValidator.validate(fresh.getFirst().content());
        assertThat(SrppJcs.parseStrict(newEnvelope.at("/inputSnapshot/inputBundleJcs").asText()).at("/stateBefore/reason").asText()).isEqualTo("ROUND_PENDING");
        assertThat(repository.byId(7,source.id()).orElseThrow().content()).isEqualTo(source.content());
        assertThat(repository.byId(7,published.getFirst().id()).orElseThrow().content()).isEqualTo(published.getFirst().content());
    }
    private static com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen withObservationSnapshot(
            Instant at,String revision,long snapshotId) {
        var before=frozen(7,at,"09:05",revision);ObjectNode input=before.input();
        ((ObjectNode)input.at("/sources/assets/snapshot")).put("id",snapshotId);
        ((ObjectNode)input.at("/sources/assets/liveAssets")).put("snapshotId",snapshotId);
        ObjectNode vector=before.sourceVector();
        ((ObjectNode)vector.path("assets")).put("sha256",SrppJcs.hash(input.at("/sources/assets")));
        return new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(before.facts(),input,
                vector,snapshotId,before.assetGeneratedAt());
    }
    @Test void transportClocksDoNotRecalculateButRealSourceChangeCreatesNewImmutableIds()throws Exception{
        var first=publisher.publish(scope,frozen(7,AT,"09:05","stable-source"),supported(),extras(),states(7,"09:05"),AT);var same=publisher.publish(scope,frozen(7,AT.plusSeconds(60),"09:05","stable-source"),supported(),extras(),states(7,"09:05"),AT.plusSeconds(60));assertThat(same).isEqualTo(first);verify(calculator,times(1)).shared(any(),any(),any(),any(),any());
        var changed=publisher.publish(scope,frozen(7,AT.plusSeconds(120),"09:05","new-canonical-revision"),supported(),extras(),states(7,"09:05"),AT.plusSeconds(120));assertThat(changed.getFirst().sharedId()).isNotEqualTo(first.getFirst().sharedId());assertThat(repository.byId(7,first.getFirst().id()).orElseThrow().content()).isEqualTo(first.getFirst().content());assertThat(repository.latest(scope,"Codex").orElseThrow().id()).isEqualTo(changed.getFirst().id());assertThatThrownBy(()->jdbc.update("UPDATE srpp_report_calculation_package SET consumer='Claude' WHERE id=?",first.getFirst().id())).isInstanceOf(RuntimeException.class);assertThatThrownBy(()->jdbc.update("UPDATE srpp_report_calculation_base SET report_slot='12:00' WHERE id=?",first.getFirst().sharedId())).isInstanceOf(RuntimeException.class);
        java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/task489-report-positive.json"),first.getFirst().content());
    }
    @Test void failedSecondConsumerRollsBackBaseAndFirstConsumerAtomically(){
        doThrow(new IllegalStateException("injected second consumer failure")).when(calculator).core(any(),any(),any(),eq("Claude"));assertThatThrownBy(()->publisher.publish(scope,frozen(7,AT,"09:05","v1"),supported(),extras(),states(7,"09:05"),AT)).isInstanceOf(IllegalStateException.class);assertThat(count("srpp_report_calculation_base")).isZero();assertThat(count("srpp_report_calculation_package")).isZero();
    }
    @Test void migrationReplayPreservesPublishedRowsAndImmutableTriggers()throws Exception{
        var saved=publisher.publish(scope,frozen(7,AT,"09:05","v1"),supported(),extras(),states(7,"09:05"),AT).getFirst();
        jdbc.execute(new ClassPathResource("db/changelog/changes/v1.150.0-srpp-report-calculations.sql").getContentAsString(StandardCharsets.UTF_8));
        assertThat(count("srpp_report_calculation_base")).isEqualTo(1);assertThat(count("srpp_report_calculation_package")).isEqualTo(2);assertThat(count("api_error_log_operation")).isEqualTo(1);
        assertThat(repository.byId(7,saved.id()).orElseThrow().content()).isEqualTo(saved.content());
        assertThatThrownBy(()->jdbc.update("DELETE FROM srpp_report_calculation_package WHERE id=?",saved.id())).isInstanceOf(RuntimeException.class);
    }
    @Test void ownersAndConsumerStatesCannotReuseOtherTenantBase(){
        var first=publisher.publish(scope,frozen(7,AT,"09:05","v1"),supported(),extras(),states(7,"09:05"),AT);var otherScope=new Scope(8,DATE,"09:05",scope.policy(),scope.swagger(),scope.calculator());var other=publisher.publish(otherScope,frozen(8,AT,"09:05","v1"),supported(),extras(),states(8,"09:05"),AT);assertThat(other.getFirst().sharedId()).isNotEqualTo(first.getFirst().sharedId());assertThat(repository.byId(8,first.getFirst().id())).isEmpty();
        var state=states(7,"09:05");state.get("Codex").put("revision","new-state");var later=publisher.publish(scope,frozen(7,AT,"09:05","v1"),supported(),extras(),state,AT.plusSeconds(1));assertThat(later.getFirst().id()).isNotEqualTo(first.getFirst().id());assertThat(later.getLast().id()).isEqualTo(first.getLast().id());verify(calculator,times(2)).shared(any(),any(),any(),any(),any());
        assertThatThrownBy(()->jdbc.update("INSERT INTO srpp_report_calculation_package SELECT gen_random_uuid(),shared_calculation_id,8,consumer,trading_date,report_slot,policy_bundle_sha256,swagger_sha256,calculator_version,repeat('a',64),status,input_snapshot_sha256,content_jcs,content_sha256,published_at FROM srpp_report_calculation_package WHERE id=?",first.getFirst().id())).isInstanceOf(RuntimeException.class);
    }
    @Test void getReadbackIsByteIdenticalReadOnlyAndRunMetadataMismatchIs409(){
        var saved=publisher.publish(scope,frozen(7,AT,"09:05","v1"),supported(),extras(),states(7,"09:05"),AT).getFirst();var owner=mock(CurrentUserContext.class);when(owner.hasUser()).thenReturn(true);when(owner.getStatus()).thenReturn("ACTIVE");when(owner.getEffectiveUserId()).thenReturn(7L);var calendar=mock(MarketDataService.class);when(calendar.isTwTradingDayCachedOnly(DATE)).thenReturn(Optional.of(true));var registry=mock(SrppPolicyRegistryService.class);when(registry.find(scope.policy())).thenReturn(Optional.of(supported()));var swagger=mock(PublishedSwaggerIdentity.class);when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));var service=new SrppReportReadService(owner,calendar,registry,swagger,AUTHORITY,repository,mock(SrppReportAssetRevision.class),Clock.fixed(AT.plusSeconds(1),ZoneOffset.UTC));var query=query("Codex");query.add("calculationRunId",saved.id().toString());TransactionTemplate read=new TransactionTemplate(manager);read.setReadOnly(true);String readback=read.execute(t->service.read(query));assertThat(readback).isEqualTo(saved.content());assertThat(count("srpp_report_calculation_package")).isEqualTo(2);query.set("consumer","Claude");assertThatThrownBy(()->service.read(query)).isInstanceOfSatisfying(SrppReportProblem.class,p->assertThat(p.code()).isEqualTo("CONTEXT_IDENTITY_MISMATCH"));when(owner.getEffectiveUserId()).thenReturn(8L);assertThatThrownBy(()->service.read(query)).isInstanceOfSatisfying(SrppReportProblem.class,p->assertThat(p.code()).isEqualTo("CALCULATION_NOT_FOUND"));
    }
    @Test void earlierActionableBaseRemainsReservedWhenLaterSameSlotSourceBecomesBlocked()throws Exception{
        var first=publisher.publish(scope,qualified("09:05",AT,true),supported(),extras(),states(7,"09:05"),AT);
        var payload=SrppJcs.parseStrict(first.getFirst().content());assertThat(payload.path("modules").get(5).path("data").path("legs").get(0).path("lots").asInt()).isEqualTo(2);
        java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/task489-report-actionable.json"),first.getFirst().content());
        var blocked=publisher.publish(scope,blockedLater(AT.plusSeconds(60)),supported(),extras(),states(7,"09:05"),AT.plusSeconds(60));
        assertThat(SrppJcs.parseStrict(blocked.getFirst().content()).path("modules").get(5).path("data").path("legs")).allSatisfy(leg->assertThat(leg.path("lots").asInt()).isZero());
        var decisions=mock(com.steven.assets.repository.SrppDecisionRepository.class);var capture=new SrppReportReservationCapture(decisions,repository);var prior=readTransaction(()->capture.read(7,DATE,"12:00"));assertThat(prior).hasSize(2);int lots=0;for(var run:prior)for(var c:run.path("decision").path("candidates"))lots+=c.path("lots").asInt();assertThat(lots).isEqualTo(4);
    }
    @Test void databaseMicrosecondStorageCannotChangeOriginalNanosecondWireWhenConsumerStateChanges(){
        Instant at=AT.plusNanos(123456789);var first=publisher.publish(scope,frozen(7,at,"09:05","v1"),supported(),extras(),states(7,"09:05"),at);var nextState=states(7,"09:05");nextState.get("Codex").put("revision","different-core-source");var second=publisher.publish(scope,frozen(7,at,"09:05","v1"),supported(),extras(),nextState,at.plusSeconds(1));assertThat(second.getFirst().sharedId()).isEqualTo(first.getFirst().sharedId());assertThat(SrppJcs.parseStrict(second.getFirst().content()).path("inputSnapshot").path("capturedAt").asText()).isEqualTo(at.toString());assertThatThrownBy(()->jdbc.update("DELETE FROM srpp_report_calculation_package WHERE id=?",first.getFirst().id())).isInstanceOf(RuntimeException.class);
    }
    @Test void optionalTradabilityAndBearGapsPreserveD130ActionableAmountsForConsumerValidation()throws Exception{
        var original=qualified("09:05",AT,true);ObjectNode input=original.input(),vector=original.sourceVector(),facts=input.withObject("facts");
        facts.path("symbols").forEach(symbol->{((ObjectNode)symbol.path("tradability")).put("status","UNAVAILABLE").put("reason","TRADABILITY_SOURCE_UNAVAILABLE");});
        ((ObjectNode)facts.path("bearWindow")).put("status","UNAVAILABLE").put("reason","RESERVED_BEAR_WINDOW_SOURCE_UNAVAILABLE");
        for(String key:List.of("tradability:00865B","tradability:00719B","tradability:00697B","bear-window")){ObjectNode body=input.withObject("sources").putObject(key);body.put("status","UNAVAILABLE");body.put("reason",key.equals("bear-window")?"RESERVED_BEAR_WINDOW_SOURCE_UNAVAILABLE":"TRADABILITY_SOURCE_UNAVAILABLE");((ObjectNode)vector.path(key)).put("sha256",SrppJcs.hash(body)).put("coverage","NONE").put("validation","UNAVAILABLE");}
        var frozen=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(MAPPER.convertValue(facts,com.steven.assets.service.srpp.decision.DecisionFacts.Input.class),input,vector,original.assetSnapshotId(),original.assetGeneratedAt());
        var saved=publisher.publish(scope,frozen,supported(),extras(),states(7,"09:05"),AT).getFirst();var bond=SrppJcs.parseStrict(saved.content()).path("modules").get(5);assertThat(bond.path("data").path("legs").get(0).path("lots").asInt()).isEqualTo(2);assertThat(bond.path("data").path("legs").get(3).path("lots").asInt()).isEqualTo(2);java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/task489-report-actionable-optional.json"),saved.content());
    }
    @Test void oneLiveHoldingPriceChangeCreatesNewValuationCaptureAndKeepsStaticSnapshot()throws Exception{
        var first=publisher.publish(scope,qualified("09:05",AT,true),supported(),extras(),states(7,"09:05"),AT).getFirst();var original=qualified("09:05",AT.plusSeconds(60),true);ObjectNode input=original.input(),vector=original.sourceVector();ObjectNode live=(ObjectNode)input.path("sources").path("assets").path("liveAssets");((ObjectNode)live.path("stocks").get(0)).put("liveValue","15000100");live.put("liveStockValue","15000100").put("liveTotalAssets","20000100");input.withObject("facts").put("totalAssets","20000100");((ObjectNode)vector.path("assets")).put("sha256",SrppJcs.hash(input.path("sources").path("assets")));
        var changed=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(MAPPER.convertValue(input.path("facts"),com.steven.assets.service.srpp.decision.DecisionFacts.Input.class),input,vector,original.assetSnapshotId(),original.assetGeneratedAt());var second=publisher.publish(scope,changed,supported(),extras(),states(7,"09:05"),AT.plusSeconds(60)).getFirst();assertThat(second.sharedId()).isNotEqualTo(first.sharedId());var before=SrppJcs.parseStrict(first.content()).path("inputSnapshot");var after=SrppJcs.parseStrict(second.content()).path("inputSnapshot");assertThat(after.path("valuationCaptureId")).isNotEqualTo(before.path("valuationCaptureId"));var oldInput=SrppJcs.parseStrict(before.path("inputBundleJcs").asText());var newInput=SrppJcs.parseStrict(after.path("inputBundleJcs").asText());assertThat(newInput.path("sources").path("assets").path("snapshot")).isEqualTo(oldInput.path("sources").path("assets").path("snapshot"));assertThat(repository.byId(7,first.id()).orElseThrow().content()).isEqualTo(first.content());
    }
    @Test void allModuleReservationsDeduplicateConsumersAndRemainAcrossPolicyAndWeekChanges()throws Exception{
        var saved=publisher.publish(scope,qualified("09:05",AT,true),supported(),extras(),states(7,"09:05"),AT).getFirst();
        var source=readTransaction(()->new SrppReportReservationCapture(mock(com.steven.assets.repository.SrppDecisionRepository.class),repository).readReportSource(7,DATE.plusWeeks(2),"12:00","a".repeat(64)));
        assertThat(source.path("status").asText()).isEqualTo("VERIFIED");assertThat(source.path("rows")).hasSize(2);assertThat(source.path("policyBundleSha256").asText()).isEqualTo("a".repeat(64));
        for(var row:source.path("rows")){assertThat(row.path("policyBundleSha256").asText()).isEqualTo(scope.policy());assertThat(row.path("sharedCalculationId").asText()).isEqualTo(saved.sharedId().toString());assertThat(row.path("linkedOrderId").isNull()).isTrue();assertThat(row.path("linkedFillId").isNull()).isTrue();assertThat(row.path("fees").isTextual()).isTrue();}
        assertThat(readTransaction(()->new SrppReportReservationCapture(mock(com.steven.assets.repository.SrppDecisionRepository.class),repository).readReportSource(7,DATE,"09:05",scope.policy())).path("rows")).isEmpty();
        assertThat(readTransaction(()->new SrppReportReservationCapture(mock(com.steven.assets.repository.SrppDecisionRepository.class),repository).readReportSource(8,DATE.plusWeeks(2),"12:00",scope.policy())).path("rows")).isEmpty();
    }
    @Test void substitutedRawAuthorityAndUnverifiedConsumerStateCannotPublish(){
        var original=frozen(7,AT,"09:05","v1");ObjectNode input=original.input();((ObjectNode)input.path("sources").path("policy")).put("rawModelBytes","{}");
        var substituted=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(original.facts(),input,original.sourceVector(),original.assetSnapshotId(),original.assetGeneratedAt());
        assertThatThrownBy(()->publisher.publish(scope,substituted,supported(),extras(),states(7,"09:05"),AT)).isInstanceOfSatisfying(SrppReportProblem.class,p->assertThat(p.code()).isEqualTo("UPSTREAM_INVALID"));
        var state=states(7,"09:05");state.get("Codex").put("status","CONFIRMED");assertThatThrownBy(()->publisher.publish(scope,original,supported(),extras(),state,AT)).isInstanceOf(SrppReportProblem.class);assertThat(count("srpp_report_calculation_base")).isZero();assertThat(count("srpp_report_calculation_package")).isZero();
    }
    @Test void fullTopupIncomePayrollWirePublishesTwoConsumersFromOneImmutableBase()throws Exception{
        var full=SrppReportStateTopupCalculatorTest.fullFixture();var original=full.frozen();var facts=original.facts();ObjectNode input=original.input();input.put("schemaVersion",1).put("ownerUserId",7).put("tradingDate",facts.date().toString()).put("slot",facts.slot()).put("capturedAt",facts.capturedAt().toString());input.set("facts",SrppReportModuleCalculator.normalize(MAPPER.valueToTree(facts)));ObjectNode sources=input.withObject("sources");sources.putObject("swagger").put("sha256",SWAGGER);completeFixtureSources(sources);
        var frozen=fixtureWithFreshVector(original,input);var state=new LinkedHashMap<String,ObjectNode>();var unavailable=new UnavailableSrppReportConsumerState();for(String consumer:List.of("Codex","Claude"))state.put(consumer,unavailable.read(7,consumer,facts.date(),facts.slot()));
        var fullScope=new Scope(7,facts.date(),facts.slot(),scope.policy(),scope.swagger(),scope.calculator());var packages=publisher.publish(fullScope,frozen,supported(),sources,state,facts.capturedAt());
        assertThat(packages.getFirst().sharedId()).isEqualTo(packages.getLast().sharedId());assertThat(packages.getFirst().id()).isNotEqualTo(packages.getLast().id());assertThat(packages.getFirst().inputHash()).isNotEqualTo(packages.getLast().inputHash());verify(calculator,times(1)).shared(any(),any(),any(),any(),any());
        for(var saved:packages){var n=SrppReportEnvelopeValidator.validate(saved.content());assertThat(n.path("modules").get(3).path("status").asText()).isEqualTo("COMPLETE");assertThat(n.path("modules").get(4).path("status").asText()).isEqualTo("PARTIAL");assertThat(n.path("modules").get(6).path("data").path("legs")).anySatisfy(leg->{assertThat(leg.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(leg.path("lots").asInt()).isEqualTo(3);});java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/task489-report-full-"+saved.consumer().toLowerCase(Locale.ROOT)+".json"),saved.content());}
    }
    @Test void fullTaiwanShortBuyAndSellPublishWithUnavailableUsHorizonAndActualBookFields()throws Exception{
        for(boolean exit:List.of(false,true)){
            var full=SrppReportStateTopupCalculatorTest.fullShortFixture(exit);var original=full.frozen();var facts=original.facts();ObjectNode input=original.input();input.put("schemaVersion",1).put("ownerUserId",7).put("tradingDate",facts.date().toString()).put("slot",facts.slot()).put("capturedAt",facts.capturedAt().toString());input.set("facts",SrppReportModuleCalculator.normalize(MAPPER.valueToTree(facts)));ObjectNode sources=input.withObject("sources");((ObjectNode)sources.path("assets")).put("generatedAt",original.assetGeneratedAt());for(JsonNode bundle:sources.path("short-sleeve").path("bundles"))((ObjectNode)bundle).set("assets",sources.path("assets").deepCopy());sources.putObject("swagger").put("sha256",SWAGGER);completeFixtureSources(sources);completeShortFixtureTargetSelection(sources,facts.date(),facts.capturedAt());var frozen=fixtureWithFreshVector(original,input);ObjectNode targetVector=frozen.sourceVector();for(String ref:List.of("market:美股:VOO","market:台股:0050","market:台股:00881"))targetVector.withObject(ref).put("coverage","COMPLETE").put("validation","VERIFIED");frozen=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(facts,frozen.input(),targetVector,original.assetSnapshotId(),original.assetGeneratedAt());assertThat(SrppReportMediumDipCalculator.targets(frozen,AUTHORITY.model()).ready()).as("synthetic short fixture supplies all three independent D222 target facts").isTrue();
            var states=new LinkedHashMap<String,ObjectNode>();var port=new UnavailableSrppReportConsumerState();for(String c:List.of("Codex","Claude"))states.put(c,port.read(7,c,facts.date(),facts.slot()));var packets=publisher.publish(new Scope(7,facts.date(),facts.slot(),scope.policy(),scope.swagger(),scope.calculator()),frozen,supported(),sources,states,facts.capturedAt());
            for(var saved:packets){var n=SrppReportEnvelopeValidator.validate(saved.content());var shortModule=n.path("modules").get(11);assertThat(shortModule.path("status").asText()).isEqualTo("COMPLETE");assertThat(shortModule.path("inputRefs").toString()).doesNotContain("us-tactical");assertThat(n.path("inputSnapshot").path("sourceVector").path("us-tactical").path("validation").asText()).isEqualTo("UNAVAILABLE");assertThat(shortModule.path("data").path("legs")).anySatisfy(leg->{assertThat(leg.path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");assertThat(leg.path("action").asText()).isEqualTo(exit?"SELL":"BUY");assertThat(new java.math.BigDecimal(leg.path("units").asText())).isPositive();});java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/task489-report-short-"+(exit?"sell":"buy")+"-"+saved.consumer().toLowerCase(Locale.ROOT)+".json"),saved.content());}
        }
    }
    /** Supplies selection-only range/direction facts; never supplies an execution PASS. */
    private static void completeShortFixtureTargetSelection(ObjectNode sources,LocalDate date,Instant at){
        ObjectNode original=(ObjectNode)sources.path("market:台股:00881");
        for(String code:List.of("VOO","0050","00881")){
            boolean us=code.equals("VOO");String market=us?"美股":"台股",price=us?"190":"50",low=us?"100":"20",high=us?"200":"100";
            ObjectNode body=code.equals("00881")?original:original.deepCopy();body.put("symbol",code).put("market",market).put("calendarVerified",true).put("adjustedBasisStatus","AVAILABLE");
            ArrayNode sessions=body.putArray("completedSessions"),daily=body.putArray("adjustedDaily");
            for(LocalDate day=date.minusDays(540);day.isBefore(date);day=day.plusDays(1)){if(day.getDayOfWeek().getValue()>5)continue;sessions.add(day.toString());daily.addObject().put("stockCode",code).put("market",market).put("tradingDate",day.toString()).put("trusted",true).put("highPrice",high).put("lowPrice",low).put("closePrice",price);}
            body.putArray("dividends").addObject().put("stockCode",code).put("market",market).put("exDividendDate",date.minusDays(300).toString()).put("cashDividend","0").put("stockDividend","0").put("source","ISOLATED_TARGET_FIXTURE");
            if(!code.equals("00881")){String quoteDay=us?sessions.get(sessions.size()-1).asText():date.toString();body.withObject("quote").put("stockCode",code).put("market",market).put("price",price).put("tradingDate",quoteDay).put("quoteStatus",us?"VERIFIED_CLOSE":"LIVE").put("closed",us).put("updatedAt",at.toString());body.withObject("/radar/stock").put("stockCode",code).put("market",market).put("price",price).put("asOfDate",quoteDay).put("action","HOLD");}
            sources.set("market:"+market+":"+code,body);
        }
    }
    @Test
    @EnabledIfSystemProperty(named="srpp.report.size-probe",matches="true")
    void existingReadOnlyCanonicalMarketFrameFitsActualEscapedWireLimit()throws Exception{
        ObjectNode frame=(ObjectNode)MAPPER.readTree(java.nio.file.Files.readString(java.nio.file.Path.of("/tmp/task489-size-real-source-frame.json")));ObjectNode sources=(ObjectNode)frame.path("sources");LocalDate date=LocalDate.parse(frame.path("tradingDate").asText());long owner=frame.path("ownerUserId").asLong();Instant at=Instant.now();int symbols=0,daily=0,points=0;
        var histories=mock(com.steven.assets.repository.StockPriceHistoryRepository.class);var price=mock(com.steven.assets.service.PriceQueryService.class,CALLS_REAL_METHODS);var indicator=new com.steven.assets.service.TechnicalIndicatorService(histories,price,mock(com.steven.assets.repository.TwseIndexDailyHistoryRepository.class),mock(com.steven.assets.repository.UsIndexDailyHistoryRepository.class));
        for(var entry:sources.properties())if(entry.getKey().startsWith("market:")){symbols++;ObjectNode body=(ObjectNode)entry.getValue();String market=body.path("market").asText(),code=body.path("symbol").asText();List<com.steven.assets.model.StockPriceHistory> rows=new ArrayList<>();for(var row:frame.path("__indicatorHistory").path(market+":"+code))rows.add(MAPPER.treeToValue(row,com.steven.assets.model.StockPriceHistory.class));when(histories.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(eq(code),eq(market),any(),any())).thenAnswer(call->{LocalDate from=call.getArgument(2),through=call.getArgument(3);return rows.stream().filter(r->!r.getTradingDate().isBefore(from)&&!r.getTradingDate().isAfter(through)).toList();});for(var row:body.path("daily"))((ObjectNode)row).put("trusted",price.isTrustedClose(MAPPER.treeToValue(row,com.steven.assets.model.StockPriceHistory.class)));daily+=body.path("daily").size();var calculated=indicator.indicatorSeries(code,market,date.minusDays(730),date.minusDays(1));points+=calculated.size();body.set("indicators",SrppReportModuleCalculator.normalize(MAPPER.valueToTree(calculated)));}
        assertThat(symbols).isGreaterThanOrEqualTo(17);assertThat(daily).isGreaterThan(10000);assertThat(points).isEqualTo(daily);completeFixtureSources(sources);sources.putObject("policy").put("rawModelBytes",AUTHORITY.decision().modelBytes()).put("rawManifestBytes",AUTHORITY.decision().manifestBytes()).put("bundleHash",scope.policy());sources.putObject("swagger").put("sha256",SWAGGER);sources.putArray("reservations");sources.putArray("ledger");sources.putObject("classifications").put("status","UNAVAILABLE");
        var unknown=new com.steven.assets.service.srpp.decision.DecisionFacts.Evidence("UNAVAILABLE","SIZE_PROBE_NO_QUALIFICATION");var assets=sources.path("assets");var facts=new com.steven.assets.service.srpp.decision.DecisionFacts.Input(date,"12:00",at,List.of(),new java.math.BigDecimal(assets.path("liveAssets").path("liveTotalAssets").asText()),new java.math.BigDecimal(assets.path("liveAssets").path("totalDeposit").asText()),java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO,null,unknown,unknown,Map.of(),new com.steven.assets.service.srpp.decision.DecisionFacts.Budget(0,0,0,false,java.math.BigDecimal.ZERO,Map.of(),java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO),unknown,null);
        ObjectNode input=JsonNodeFactory.instance.objectNode().put("schemaVersion",1).put("ownerUserId",owner).put("tradingDate",date.toString()).put("slot","12:00").put("capturedAt",at.toString());input.set("sources",sources);input.set("facts",SrppReportModuleCalculator.normalize(MAPPER.valueToTree(facts)));var original=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(facts,input,JsonNodeFactory.instance.objectNode(),assets.path("snapshot").path("id").asLong(),assets.path("generatedAt").asText());var frozen=fixtureWithFreshVector(original,input);ObjectNode v=frozen.sourceVector();v.fields().forEachRemaining(e->{if(!Set.of("assets","policy","swagger").contains(e.getKey()))((ObjectNode)e.getValue()).put("coverage","PARTIAL").put("validation","UNAVAILABLE");});frozen=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(facts,input,v,original.assetSnapshotId(),original.assetGeneratedAt());jdbc.update("INSERT INTO app_user(id) VALUES(?) ON CONFLICT DO NOTHING",owner);
        Map<String,ObjectNode> states=new LinkedHashMap<>();var port=new UnavailableSrppReportConsumerState();for(String c:List.of("Codex","Claude"))states.put(c,port.read(owner,c,date,"12:00"));var saved=publisher.publish(new Scope(owner,date,"12:00",scope.policy(),scope.swagger(),scope.calculator()),frozen,supported(),sources,states,at).getFirst();var envelope=SrppReportEnvelopeValidator.validate(saved.content());int wireBytes=saved.content().getBytes(StandardCharsets.UTF_8).length,inputBytes=envelope.path("inputSnapshot").path("inputBundleJcs").asText().getBytes(StandardCharsets.UTF_8).length;assertThat(wireBytes).isLessThanOrEqualTo(16*1024*1024);
        ObjectNode metrics=JsonNodeFactory.instance.objectNode().put("actualUniverseSymbols",symbols).put("actualDailyRows",daily).put("actualIndicatorPoints",points).put("assetHoldingRows",assets.path("snapshot").path("stocks").size()).put("canonicalInputBytes",inputBytes).put("escapedWirePackageBytes",wireBytes).put("payloadLimitBytes",16*1024*1024).put("fits",true).put("brokerIo",false).put("productionPackageWrites",false).put("qualification","NOT_ASSERTED_CACHE_ONLY_SIZE_MEASUREMENT");java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/task489-actual-source-size-metrics.json"),SrppJcs.canonicalize(metrics));
    }

    @Test void afterCloseInitializationPublishesRealBlockedSnapshotAndGetReplayIsPureAndByteIdentical(){
        Instant at=DATE.atTime(23,15).atZone(SrppTime.TW_ZONE).toInstant();var closeScope=new Scope(7,DATE,"12:00",scope.policy(),SWAGGER,scope.calculator());
        var input=SrppReportProducerScheduler.withAfterCloseContext(frozen(7,at,"12:00","real-close"));
        var saved=publisher.publish(closeScope,input,supported(),extras(),states(7,"12:00"),at).getFirst();var envelope=SrppReportEnvelopeValidator.validate(saved.content());
        assertThat(envelope.path("inputSnapshot").path("capturedAt").asText()).isEqualTo(at.toString());assertThat(envelope.path("coverage").path("completeCount").asInt()).isLessThan(12);
        var frozen=SrppJcs.parseStrict(envelope.path("inputSnapshot").path("inputBundleJcs").asText());assertThat(frozen.path("sources").path("publication-context").path("mode").asText()).isEqualTo("AFTER_CLOSE_INITIALIZATION");
        assertThat(saved.content()).doesNotContain("ACTIONABLE_FOR_REPORT");
        var owner=mock(CurrentUserContext.class);when(owner.hasUser()).thenReturn(true);when(owner.getStatus()).thenReturn("ACTIVE");when(owner.getEffectiveUserId()).thenReturn(7L);
        var calendar=mock(MarketDataService.class);when(calendar.isTwTradingDayCachedOnly(DATE)).thenReturn(Optional.of(true));var registry=mock(SrppPolicyRegistryService.class);when(registry.find(scope.policy())).thenReturn(Optional.of(supported()));var swagger=mock(PublishedSwaggerIdentity.class);when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));
        var currentAssets=mock(SrppReportAssetRevision.class);when(currentAssets.matches(eq(7L),any())).thenReturn(true);var service=new SrppReportReadService(owner,calendar,registry,swagger,AUTHORITY,repository,currentAssets,Clock.fixed(at.plusSeconds(1),ZoneOffset.UTC));var query=query("Codex");query.set("reportSlot","12:00");TransactionTemplate read=new TransactionTemplate(manager);read.setReadOnly(true);
        clearInvocations(calculator);for(int i=0;i<2;i++){String readback=read.execute(t->service.read(query));assertThat(readback).isEqualTo(saved.content());}verifyNoInteractions(calculator);assertThat(count("srpp_report_calculation_base")).isEqualTo(1);assertThat(count("srpp_report_calculation_package")).isEqualTo(2);
    }
    @Test void afterCloseExistingQuoteAgeAndClosedFlagsRemainBlockedWithoutOutputRewriting()throws Exception{
        Instant sourceAt=DATE.atTime(13,0).atZone(SrppTime.TW_ZONE).toInstant(),at=DATE.atTime(23,15).atZone(SrppTime.TW_ZONE).toInstant();
        var closeScope=new Scope(7,DATE,"12:00",scope.policy(),SWAGGER,scope.calculator());
        for(boolean closed:List.of(false,true)){
            var original=qualified("12:00",sourceAt,true);ObjectNode input=original.input();
            if(closed)input.path("facts").path("symbols").forEach(symbol->((ObjectNode)symbol.path("quote")).put("closed",true));
            var revised=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(MAPPER.convertValue(input.path("facts"),com.steven.assets.service.srpp.decision.DecisionFacts.Input.class),input,original.sourceVector(),original.assetSnapshotId(),original.assetGeneratedAt());
            var captured=SrppReportProducerScheduler.finishCapture(revised,JsonNodeFactory.instance.objectNode(),JsonNodeFactory.instance.objectNode(),at);
            var marked=SrppReportProducerScheduler.withAfterCloseContext(captured);var saved=publisher.publish(closeScope,marked,supported(),extras(),states(7,"12:00"),at).getFirst();
            var envelope=SrppReportEnvelopeValidator.validate(saved.content());assertThat(saved.content()).doesNotContain("ACTIONABLE_FOR_REPORT");
            assertThat(envelope.path("modules").get(5).path("data").path("legs")).allSatisfy(leg->assertThat(leg.path("lots").asInt()).isZero());
            assertThat(envelope.path("inputSnapshot").path("capturedAt").asText()).isEqualTo(at.toString());
        }
    }
    @Test void afterCloseActionableAndPositiveValuesWithoutStatusRollBackWholePublication(){
        Instant at=DATE.atTime(23,15).atZone(SrppTime.TW_ZONE).toInstant();var closeScope=new Scope(7,DATE,"12:00",scope.policy(),SWAGGER,scope.calculator());
        for(String key:List.of("status","lots","units","limitPrice","amount")){
            doAnswer(call->{ArrayNode modules=(ArrayNode)call.callRealMethod();ObjectNode leg=((ObjectNode)modules.get(0).path("data")).withArray("legs").addObject();leg.put(key,key.equals("status")?"ACTIONABLE_FOR_REPORT":"1");return modules;}).when(calculator).shared(any(),any(),any(),any(),any());
            var input=SrppReportProducerScheduler.withAfterCloseContext(frozen(7,at,"12:00","invalid-"+key));
            assertThatThrownBy(()->publisher.publish(closeScope,input,supported(),extras(),states(7,"12:00"),at)).isInstanceOf(SrppReportProblem.class);
            assertThat(count("srpp_report_calculation_base")).isZero();assertThat(count("srpp_report_calculation_package")).isZero();
        }
    }
    @Test void afterCloseMarkerCannotLieAboutCaptureClockOrIncludeUnknownFields(){
        Instant at=DATE.atTime(23,15).atZone(SrppTime.TW_ZONE).toInstant();var closeScope=new Scope(7,DATE,"12:00",scope.policy(),SWAGGER,scope.calculator());
        for(String mutation:List.of("clock","extra")){
            var original=SrppReportProducerScheduler.withAfterCloseContext(frozen(7,at,"12:00","bad-context"));ObjectNode input=original.input();ObjectNode context=(ObjectNode)input.path("sources").path("publication-context");
            if(mutation.equals("clock"))context.put("capturedAt",at.minusSeconds(1).toString());else context.put("pretendLive",true);
            var changed=fixtureWithFreshVector(original,input);assertThatThrownBy(()->publisher.publish(closeScope,changed,supported(),extras(),states(7,"12:00"),at)).isInstanceOf(SrppReportProblem.class);
            assertThat(count("srpp_report_calculation_base")).isZero();assertThat(count("srpp_report_calculation_package")).isZero();
        }
    }
    @Test void reservationCursorUsesOneRowFetchInsideTransactionVisitsAllHistoryAndClosesAfterFailure()throws Exception{
        for(int i=0;i<3;i++)publisher.publish(scope,frozen(7,AT.plusSeconds(i),"09:05","cursor-"+i),supported(),extras(),states(7,"09:05"),AT.plusSeconds(i));
        List<java.sql.Statement> opened=new ArrayList<>();
        JdbcTemplate observed=new JdbcTemplate(jdbc.getDataSource()){
            @Override protected void applyStatementSettings(java.sql.Statement statement)throws java.sql.SQLException{
                super.applyStatementSettings(statement);assertThat(statement.getFetchSize()).isEqualTo(1);assertThat(statement.getConnection().getAutoCommit()).isFalse();opened.add(statement);
            }
        };
        var cursor=new SrppReportRepository(observed);List<String> prior=new ArrayList<>(),all=new ArrayList<>();
        readTransaction(()->{cursor.visitPriorReportReservations(7,DATE,DATE,"12:00",prior::add);cursor.visitUnlinkedReportReservations(7,DATE.plusWeeks(2),"12:00",all::add);return true;});
        assertThat(prior).hasSize(3);assertThat(all).containsExactlyElementsOf(prior);
        List<String> other=new ArrayList<>();readTransaction(()->{cursor.visitUnlinkedReportReservations(8,DATE.plusWeeks(2),"12:00",other::add);return true;});assertThat(other).isEmpty();
        AtomicInteger visited=new AtomicInteger();assertThatThrownBy(()->readTransaction(()->{cursor.visitUnlinkedReportReservations(7,DATE.plusWeeks(2),"12:00",raw->{if(visited.incrementAndGet()==2)throw new IllegalStateException("callback failure");});return true;})).isInstanceOf(IllegalStateException.class).hasMessage("callback failure");
        assertThat(visited).hasValue(2);for(var statement:opened)assertThat(statement.isClosed()).isTrue();
        assertThatThrownBy(()->cursor.visitUnlinkedReportReservations(7,DATE.plusWeeks(2),"12:00",raw->{})).isInstanceOf(IllegalStateException.class).hasMessage("REPORT_RESERVATION_TRANSACTION_REQUIRED");
        assertThat(count("srpp_report_calculation_package")).isEqualTo(6);
    }
    @Test void reservationCaptureRejectsInvalidLaterCursorRowInsteadOfReturningPartialProof()throws Exception{
        var first=publisher.publish(scope,qualified("09:05",AT,true),supported(),extras(),states(7,"09:05"),AT).getFirst();
        var capture=new SrppReportReservationCapture(mock(com.steven.assets.repository.SrppDecisionRepository.class),repository);
        var complete=readTransaction(()->capture.readReportSource(7,DATE.plusWeeks(2),"12:00",scope.policy()));assertThat(complete.path("status").asText()).isEqualTo("VERIFIED");assertThat(complete.path("rows")).isNotEmpty();
        String fingerprint=jdbc.queryForObject("SELECT source_fingerprint_sha256 FROM srpp_report_calculation_base WHERE id=?",String.class,first.sharedId());var original=repository.base(scope,fingerprint).orElseThrow();
        UUID badId=UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");repository.insert(new SrppReportRepository.Base(badId,scope,"f".repeat(64),original.capturedAt(),original.assetGeneratedAt(),original.snapshotId(),original.valuationId(),original.input(),original.vector(),original.modules(),original.hash(),original.createdAt()));
        repository.insert(new SrppReportRepository.Package(UUID.randomUUID(),badId,scope,"Codex","d".repeat(64),"a".repeat(64),"{\"bad\":true}","e".repeat(64),AT));
        var delegate=spy(repository);AtomicInteger visited=new AtomicInteger();
        doAnswer(call->{java.util.function.Consumer<SrppReportRepository.ReservationRef> visitor=call.getArgument(3);repository.visitUnlinkedReportReservationMetadata(call.getArgument(0),call.getArgument(1),call.getArgument(2),ref->{visited.incrementAndGet();visitor.accept(ref);});return null;}).when(delegate).visitUnlinkedReportReservationMetadata(anyLong(),any(),any(),any());
        var checked=new SrppReportReservationCapture(mock(com.steven.assets.repository.SrppDecisionRepository.class),delegate);
        assertThatThrownBy(()->readTransaction(()->checked.readReportSource(7,DATE.plusWeeks(2),"12:00",scope.policy()))).isInstanceOf(SrppReportProblem.class);
        assertThat(visited).hasValue(2);assertThat(repository.byId(7,first.id())).isPresent();
        List<String> reread=new ArrayList<>();readTransaction(()->{repository.visitUnlinkedReportReservations(7,DATE.plusWeeks(2),"12:00",reread::add);return true;});assertThat(reread).hasSize(2);
    }
    // ---- Task 623 ----
    @Test void satelliteBuildNativeQueryScopesByExplicitOwnerCodesAndDates()throws Exception{
        jdbc.execute("CREATE TABLE asset_transaction(id bigint PRIMARY KEY, owner_user_id bigint NOT NULL, asset_code varchar(20), trade_date date NOT NULL)");
        Object[][] rows={{5L,7L,"VT","2026-11-24"},{4L,7L,"009826","2026-11-24"},{3L,7L,"009826","2026-11-02"},{6L,8L,"VT","2026-11-24"},{7L,7L,"0050","2026-11-24"},{8L,7L,"VT","2026-10-31"},{9L,7L,"VT","2026-11-25"}};
        for(Object[] r:rows)jdbc.update("INSERT INTO asset_transaction VALUES(?,?,?,?)",r[0],r[1],r[2],java.sql.Date.valueOf(r[3].toString()));
        String sql=com.steven.assets.repository.AssetTransactionRepository.class.getMethod("findSatelliteBuildRows",Long.class,java.util.Collection.class,LocalDate.class,LocalDate.class).getAnnotation(org.springframework.data.jpa.repository.Query.class).value();
        var params=new org.springframework.jdbc.core.namedparam.MapSqlParameterSource().addValue("ownerUserId",7L).addValue("codes",List.of("009826","VT")).addValue("start",LocalDate.parse("2026-11-01")).addValue("end",LocalDate.parse("2026-11-24"));
        List<Long> ids=new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).query(sql,params,(rs,i)->rs.getLong("id"));
        assertThat(ids).containsExactly(3L,4L,5L);
        params.addValue("ownerUserId",8L);assertThat(new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).query(sql,params,(rs,i)->rs.getLong("id"))).containsExactly(6L);
    }
    @Test void satelliteLegsPublishedEveryDayAndSlotNeverAccumulateAsReservations()throws Exception{
        var model=SrppSatelliteBuildFixtures.enabledModel();
        SrppReportCalculationPort port=new SrppReportCalculationPort(){final PureSrppReportCalculations pure=new PureSrppReportCalculations();
            public ArrayNode shared(com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen in,com.steven.assets.service.srpp.decision.DecisionFacts.Policy p,JsonNode m,com.steven.assets.srpp.SupportedPolicy s,JsonNode e){return pure.shared(in,p,model,s,e);}
            public ObjectNode core(com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen in,JsonNode m,JsonNode st,String c){return pure.core(in,model,st,c);}
            public ArrayNode compose(ArrayNode sh,ObjectNode c){return pure.compose(sh,c);}};
        var satellitePublisher=new SrppReportPublisher(repository,AUTHORITY,port,MAPPER,manager,new SrppReportBuildIdentity());
        var capture=new SrppReportReservationCapture(mock(com.steven.assets.repository.SrppDecisionRepository.class),repository);
        Map<String,String> reservedAfter=new LinkedHashMap<>();
        for(LocalDate day:List.of(LocalDate.parse("2026-10-08"),LocalDate.parse("2026-10-09"),LocalDate.parse("2026-10-12")))for(String slot:List.of("09:05","12:00")){
            ObjectNode rows=readTransaction(()->capture.readReportSource(7,day,slot,scope.policy()));
            var frame=datedSatelliteFrame(day,slot,rows);
            var dayStates=new LinkedHashMap<String,ObjectNode>();var port2=new UnavailableSrppReportConsumerState();for(String c:List.of("Codex","Claude"))dayStates.put(c,port2.read(7,c,day,slot));
            var saved=satellitePublisher.publish(new Scope(7,day,slot,scope.policy(),SWAGGER,scope.calculator()),frame,supported(),datedExtras(day),dayStates,frame.facts().capturedAt()).getFirst();
            var envelope=SrppReportEnvelopeValidator.validate(saved.content());var pace=SrppSatelliteBuildFixtures.module(envelope,"GLOBAL_EQUITY_PACE");
            for(String code:List.of("009826","VT"))assertThat(SrppSatelliteBuildFixtures.leg(pace,code).path("status").asText()).as(day+" "+slot+" "+code).isEqualTo("ACTIONABLE_FOR_REPORT");
            var funding=SrppSatelliteBuildFixtures.module(envelope,"FUNDING_CAPACITY");reservedAfter.put(day+" "+slot,reserved(funding,"TWD")+"/"+reserved(funding,"USD"));
            assertThat(SrppSatelliteBuildFixtures.module(envelope,"DIVIDEND_TOPUP").path("missing").toString()).doesNotContain("ALL_STRATEGY_REPORT_RESERVATIONS_UNAVAILABLE");
        }
        LocalDate later=LocalDate.parse("2026-10-13");ObjectNode rows=readTransaction(()->capture.readReportSource(7,later,"09:05",scope.policy()));
        assertThat(rows.path("status").asText()).isEqualTo("VERIFIED");
        java.math.BigDecimal twd=java.math.BigDecimal.ZERO;for(JsonNode row:rows.path("rows")){assertThat(row.path("strategy").asText()).doesNotStartWith("SATELLITE_BUILD_");assertThat(row.path("currency").asText()).isEqualTo("TWD");twd=twd.add(new java.math.BigDecimal(row.path("amount").asText())).add(new java.math.BigDecimal(row.path("fees").asText()));}
        var laterFrame=datedSatelliteFrame(later,"09:05",rows);
        assertThat(laterFrame.input().path("sources").path("classifications").path("resolvedStockClasses").has("VT:美股")).isFalse();
        var modules=SrppReportModuleCalculator.calculateShared(laterFrame,AUTHORITY.decision().policy(),model,supported(),datedExtras(later));
        JsonNode funding=SrppSatelliteBuildFixtures.module(JsonNodeFactory.instance.objectNode().set("modules",modules),"FUNDING_CAPACITY");
        assertThat(new java.math.BigDecimal(reserved(funding,"TWD"))).isEqualByComparingTo(twd);assertThat(reserved(funding,"USD")).isIn("0","absent");
        assertThat(new HashSet<>(reservedAfter.values())).as("satellite proposals never accumulate in the pool").hasSize(1);
        assertThat(SrppSatelliteBuildFixtures.module(JsonNodeFactory.instance.objectNode().set("modules",modules),"DIVIDEND_TOPUP").path("missing").toString()).doesNotContain("ALL_STRATEGY_REPORT_RESERVATIONS_UNAVAILABLE");
    }
    static JsonNode datedExtras(LocalDate day){return SrppJcs.parseStrict(SrppJcs.canonicalize(extras()).replace(DATE.toString(),day.toString()));}
    static String reserved(JsonNode funding,String currency){for(JsonNode f:funding.path("data").path("facts"))if("reservedFunds".equals(f.path("name").asText())&&currency.equals(f.path("subject").asText()))return f.path("value").asText();return "absent";}
    /** The DATE-bound frozen() fixture moved to another trading date/slot, with TWD term capacity and the positive satellite sources. */
    static com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen datedSatelliteFrame(LocalDate day,String slot,ObjectNode reportReservations){
        Instant at=day.atTime(slot.equals("09:05")?LocalTime.of(9,5):LocalTime.NOON).atZone(SrppTime.TW_ZONE).toInstant();var base=frozen(7,AT,"09:05","multi-day");
        ObjectNode input=base.input();ObjectNode sources=(ObjectNode)input.path("sources");
        java.util.function.UnaryOperator<JsonNode> move=n->SrppJcs.parseStrict(SrppJcs.canonicalize(n).replace(AT.toString(),at.toString()).replace(DATE.toString(),day.toString()));
        List<String> ids=new ArrayList<>();sources.fieldNames().forEachRemaining(ids::add);for(String id:ids)if(!Set.of("policy","swagger").contains(id))sources.set(id,move.apply(sources.path(id)));
        sources.set("report-reservations",reportReservations);
        ObjectNode facts=(ObjectNode)move.apply(input.path("facts"));facts.put("slot",slot).put("termDeposits","10000000");input.set("facts",facts);input.put("tradingDate",day.toString()).put("slot",slot).put("capturedAt",at.toString());
        ObjectNode vector=JsonNodeFactory.instance.objectNode();sources.fields().forEachRemaining(e->vector.putObject(e.getKey()).put("sourceId",e.getKey()).put("revision","multi-day").put("capturedAt",at.toString()).put("sha256",SrppJcs.hash(e.getValue())).put("coverage","COMPLETE").put("validation","VERIFIED"));
        var moved=new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(MAPPER.convertValue(facts,com.steven.assets.service.srpp.decision.DecisionFacts.Input.class),input,vector,base.assetSnapshotId(),at.toString());
        return SrppSatelliteBuildFixtures.withSatellite(moved,at);
    }
    <T> T readTransaction(java.util.function.Supplier<T> work){TransactionTemplate read=new TransactionTemplate(manager);read.setReadOnly(true);return read.execute(tx->work.get());}
    static void completeFixtureSources(ObjectNode sources){sources.remove("symbols");if(!sources.has("report-reservations"))sources.putObject("report-reservations").put("status","UNAVAILABLE");extras().fields().forEachRemaining(e->{if(!e.getKey().equals("symbols")&&!sources.has(e.getKey()))sources.set(e.getKey(),e.getValue());});for(String k:List.of("calendar","ledger","reservations","classifications","fx","bear-window","subaccounts"))if(!sources.has(k))sources.putObject(k).put("status","UNAVAILABLE");for(var c:AUTHORITY.decision().policy().symbols())for(String prefix:List.of("quote","book","radar","daily","dividends","pending","tradability","minute")){String k=prefix+":"+c;if(!sources.has(k))sources.putObject(k).put("status","UNAVAILABLE");}}
    static com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen fixtureWithFreshVector(com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen original,ObjectNode input){ObjectNode vector=JsonNodeFactory.instance.objectNode();input.path("sources").fields().forEachRemaining(e->{JsonNode prior=original.sourceVector().path(e.getKey());boolean unavailable="UNAVAILABLE".equals(e.getValue().path("status").asText());ObjectNode v=vector.putObject(e.getKey());v.put("sourceId",e.getKey()).put("revision",SrppJcs.hash(e.getValue())).put("sha256",SrppJcs.hash(e.getValue())).put("capturedAt",original.facts().capturedAt().toString()).put("coverage",prior.has("coverage")?prior.path("coverage").asText():unavailable?"NONE":"COMPLETE").put("validation",prior.has("validation")?prior.path("validation").asText():unavailable?"UNAVAILABLE":"VERIFIED");});return SrppSatelliteBuildFixtures.producerSatelliteSources(new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(original.facts(),input,vector,original.assetSnapshotId(),original.assetGeneratedAt()),AUTHORITY.model());}
    static LinkedMultiValueMap<String,String> query(String consumer){var q=new LinkedMultiValueMap<String,String>();q.add("consumer",consumer);q.add("tradingDate",DATE.toString());q.add("reportSlot","09:05");q.add("policyBundleSha256",supported().bundleHash());q.add("swaggerSha256",SWAGGER);return q;}
    int count(String table){return jdbc.queryForObject("SELECT count(*) FROM "+table,Integer.class);}

    @Test void changedCompleteStaticSnapshotWithSameIdCreatesNewBaseAndPreservesOldImmutablePackage(){
        var old=frozen(7,AT,"09:05","same-static-id");var first=publisher.publish(scope,old,supported(),extras(),states(7,"09:05"),AT);
        var fresh=frozen(7,AT.plusSeconds(60),"09:05","same-static-id");ObjectNode input=fresh.input();((ObjectNode)input.path("sources").path("assets").path("snapshot")).put("notes","STATIC_CONTENT_CHANGED_SAME_SNAPSHOT_ID");
        var updated=fixtureWithFreshVector(fresh,input);var second=publisher.publish(scope,updated,supported(),extras(),states(7,"09:05"),AT.plusSeconds(60));
        assertThat(updated.assetSnapshotId()).isEqualTo(old.assetSnapshotId());assertThat(second.getFirst().sharedId()).isNotEqualTo(first.getFirst().sharedId());assertThat(repository.latest(scope,"Codex").orElseThrow().id()).isEqualTo(second.getFirst().id());assertThat(repository.byId(7,first.getFirst().id()).orElseThrow().content()).isEqualTo(first.getFirst().content());
        assertThat(count("srpp_report_calculation_base")).isEqualTo(2);assertThat(count("srpp_report_calculation_package")).isEqualTo(4);
    }
    /** Pending is self-managed under D-238; use its unchanged explicit tradability hard gate for a blocked later base. */
    static com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen blockedLater(Instant at)throws Exception{
        var original=qualified("09:05",at,false);var input=original.input();
        var facts=(com.fasterxml.jackson.databind.node.ObjectNode)SrppReportModuleCalculator.normalize(MAPPER.valueToTree(original.facts()));
        // D-239: unverified broker orders no longer block; block every bond symbol by a verified tradability ban instead.
        var vector=original.sourceVector();
        for(String code:java.util.List.of("00865B","00719B","00697B")){
            var tradability=(com.fasterxml.jackson.databind.node.ObjectNode)facts.path("symbols").path(code).path("tradability");
            if(tradability.isMissingNode())continue;
            tradability.put("status","BLOCK").put("reason","EXPLICIT_TRADABILITY_BLOCK_FIXTURE");
            input.withObject("sources").set("tradability:"+code,tradability.deepCopy());
            var receipt=vector.withObject("tradability:"+code);
            receipt.put("revision",SrppJcs.hash(tradability)).put("sha256",SrppJcs.hash(tradability));
        }
        input.set("facts",facts);
        return new com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen(MAPPER.convertValue(facts,com.steven.assets.service.srpp.decision.DecisionFacts.Input.class),input,vector,original.assetSnapshotId(),original.assetGeneratedAt());
    }

}
