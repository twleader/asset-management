package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.model.AppUser;
import com.steven.assets.repository.*;
import com.steven.assets.repository.SrppReportRepository.Scope;
import com.steven.assets.service.MarketDataService;
import com.steven.assets.service.srpp.PublishedSwaggerIdentity;
import com.steven.assets.service.srpp.decision.*;
import com.steven.assets.service.srpp.decision.DecisionInputCapturePort.Frozen;
import com.steven.assets.srpp.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/** Every 60-second tick revisits the active half-open slot; a restart or late source needs no GET trigger. Missing same-day scopes can initialize diagnostic-only after close. */
@Component
public class SrppReportProducerScheduler {
    private static final Logger LOG=LoggerFactory.getLogger(SrppReportProducerScheduler.class);
    private final MarketDataService calendar;private final SrppPolicyRegistryService registry;private final PublishedSwaggerIdentity swagger;
    private final SrppReportAuthority authority;private final AppUserRepository users;private final AssetSnapshotRepository snapshots;
    private final DecisionInputCapturePort capture;private final SrppReportExtraCapturePort extras;private final SrppReportConsumerStatePort states;
    private final SrppReportReservationCapture reservations;private final SrppReportPublisher publisher;private final Clock clock;private final SrppReportRepository reportRepository;private final TransactionTemplate transaction;
    private final TransactionTemplate captureSnapshot;
    private SrppReportFubonCapturePort fubon;
    private SrppSatelliteBuildCapture satellite;
    private final Map<Scope,Integer> afterCloseAttempts=new HashMap<>();
    private static final int MAX_AFTER_CLOSE_ATTEMPTS=3;
    @Autowired
    public SrppReportProducerScheduler(MarketDataService calendar,SrppPolicyRegistryService registry,PublishedSwaggerIdentity swagger,
            SrppReportAuthority authority,AppUserRepository users,AssetSnapshotRepository snapshots,DecisionInputCapturePort capture,
            SrppReportExtraCapturePort extras,SrppReportConsumerStatePort states,SrppReportReservationCapture reservations,SrppReportPublisher publisher,SrppReportRepository reportRepository,PlatformTransactionManager manager,SrppReportFubonCapturePort fubon,SrppSatelliteBuildCapture satellite){
        this(calendar,registry,swagger,authority,users,snapshots,capture,extras,states,reservations,publisher,reportRepository,manager,fubon);this.satellite=satellite;
    }
    public SrppReportProducerScheduler(MarketDataService calendar,SrppPolicyRegistryService registry,PublishedSwaggerIdentity swagger,
            SrppReportAuthority authority,AppUserRepository users,AssetSnapshotRepository snapshots,DecisionInputCapturePort capture,
            SrppReportExtraCapturePort extras,SrppReportConsumerStatePort states,SrppReportReservationCapture reservations,SrppReportPublisher publisher,SrppReportRepository reportRepository,PlatformTransactionManager manager,SrppReportFubonCapturePort fubon){
        this(calendar,registry,swagger,authority,users,snapshots,capture,extras,states,reservations,publisher,reportRepository,manager,Clock.system(SrppTime.TW_ZONE));this.fubon=fubon;
    }
    /** Test seam: the clock-injected constructor plus the Task 623 satellite capture. */
    SrppReportProducerScheduler withSatelliteCapture(SrppSatelliteBuildCapture satellite){this.satellite=satellite;return this;}
    SrppReportProducerScheduler(MarketDataService calendar,SrppPolicyRegistryService registry,PublishedSwaggerIdentity swagger,
            SrppReportAuthority authority,AppUserRepository users,AssetSnapshotRepository snapshots,DecisionInputCapturePort capture,
            SrppReportExtraCapturePort extras,SrppReportConsumerStatePort states,SrppReportReservationCapture reservations,SrppReportPublisher publisher,SrppReportRepository reportRepository,PlatformTransactionManager manager,Clock clock){
        this.calendar=calendar;this.registry=registry;this.swagger=swagger;this.authority=authority;this.users=users;this.snapshots=snapshots;this.capture=capture;this.extras=extras;this.states=states;this.reservations=reservations;this.publisher=publisher;this.clock=clock;this.reportRepository=reportRepository;this.transaction=new TransactionTemplate(manager);
        captureSnapshot = new TransactionTemplate(manager);
        captureSnapshot.setReadOnly(true);
        captureSnapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        captureSnapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }
    @EventListener(ApplicationReadyEvent.class)
    public void restartTick(){produce();}
    @Scheduled(cron="${srpp.report-producer-cron:0 * * * * *}",zone="Asia/Taipei")
    public synchronized void produce(){
        ZonedDateTime now=ZonedDateTime.now(clock.withZone(SrppTime.TW_ZONE));Optional<Boolean> open;
        try{open=calendar.isTwTradingDayCachedOnly(now.toLocalDate());}catch(RuntimeException unavailable){return;}
        if(!Optional.of(true).equals(open))return;
        boolean afterClose=!now.toLocalTime().isBefore(LocalTime.of(14,0));
        String slot=afterClose?"12:00":slotFor(now.toLocalTime());if(slot==null)return;
        afterCloseAttempts.keySet().removeIf(key->!key.date().equals(now.toLocalDate()));
        Optional<String> swaggerHash=swagger.sha256();if(swaggerHash.isEmpty())return;
        Optional<SupportedPolicy> supported=registry.find(authority.decision().policy().bundleHash());if(supported.isEmpty()||!authority.matches(supported.get()))return;
        Set<Long> active=users.findByStatus(AppUser.STATUS_ACTIVE).stream().filter(AppUser::isActive).map(AppUser::getId).collect(Collectors.toSet());
        for(long owner:snapshots.findDistinctOwnerUserIds().stream().filter(active::contains).sorted().toList()){
            Scope scope=new Scope(owner,now.toLocalDate(),slot,supported.get().bundleHash(),swaggerHash.get(),SrppReportModuleCalculator.VERSION);
            try{
                if(afterClose&&(packagesReady(scope)||afterCloseAttempts.getOrDefault(scope,0)>=MAX_AFTER_CLOSE_ATTEMPTS))continue;
                transaction.executeWithoutResult(tx -> {
                reportRepository.lockOwnerDate(owner,now.toLocalDate());
                // Another process may have published while this one waited for the owner/date fence.
                if(afterClose){if(packagesReady(scope))return;afterCloseAttempts.merge(scope,1,Integer::sum);}
                // The outer transaction retains the fence. Start a fresh DB snapshot only after acquiring it.
                Captured frame = captureSnapshot.execute(read -> captureFrame(scope, afterClose));
                publisher.publishAtBase(scope, frame.frozen(), supported.get(), frame.extra(), states, clock.instant());
                });
            }catch(RuntimeException failure){LOG.warn("SRPP report producer skipped owner={} mode={} attempt={} reason={}",owner,afterClose?"AFTER_CLOSE_INITIALIZATION":"REGULAR_WINDOW",afterCloseAttempts.getOrDefault(scope,0),failure instanceof SrppReportProblem p?p.code():failure.getClass().getSimpleName());}
        }
    }
    private record Captured(Frozen frozen, ObjectNode extra) {}

    private Captured captureFrame(Scope scope, boolean afterClose) {
        long owner = scope.owner();
        LocalDate date = scope.date();
        String slot = scope.slot();
        ObjectNode reportReservations = reservations.readReportSource(owner, date, slot, scope.policy());
        Frozen original = capture.capture(owner, new DecisionRequest(null, date, slot, scope.policy(), scope.swagger()),
                reservations.read(owner, date, slot));
        original = withReportReservations(original, reportReservations);
        JsonNode model = authority.model();
        // Only the D-234 bundle freezes satellite sources.
        if (satellite != null && SrppSatelliteBuildPolicy.enabled(model)) {
            var built = satellite.capture(owner, date, scope.policy());
            original = withSatelliteBuildSources(original, built.fills(), built.mids());
        }
        if (fubon != null) {
            original = SrppReportFubonOverlay.apply(original, fubon.capture(owner, date, original.facts().capturedAt()));
        }
        JsonNode sources = original.input().path("sources");
        var extra = extras.capture(owner, date, slot, original.facts().capturedAt(), model, sources.path("assets"), sources);
        ObjectNode bodies = extra.sources();
        Frozen completed = finishCapture(original, bodies, extra.sourceVector(), clock.instant());
        return new Captured(afterClose ? withAfterCloseContext(completed) : completed, bodies);
    }

    private boolean packagesReady(Scope scope){
        boolean codex=reportRepository.latest(scope,"Codex").isPresent();
        boolean claude=reportRepository.latest(scope,"Claude").isPresent();return codex&&claude;
    }
    static Frozen withAfterCloseContext(Frozen original){
        Instant at=original.facts().capturedAt();ZonedDateTime local=at.atZone(SrppTime.TW_ZONE);
        if(!"12:00".equals(original.facts().slot())||!local.toLocalDate().equals(original.facts().date())||local.toLocalTime().isBefore(LocalTime.of(14,0)))throw new SrppReportProblem("UPSTREAM_INVALID");
        ObjectNode input=original.input(),vector=original.sourceVector();ObjectNode context=input.withObject("sources").putObject("publication-context");
        context.put("mode","AFTER_CLOSE_INITIALIZATION").put("tradingDate",original.facts().date().toString()).put("reportSlot","12:00").put("capturedAt",at.toString());
        String hash=SrppJcs.hash(context);vector.putObject("publication-context").put("sourceId","publication-context").put("revision",hash).put("capturedAt",at.toString()).put("sha256",hash).put("coverage","COMPLETE").put("validation","VERIFIED");
        return new Frozen(original.facts(),input,vector,original.assetSnapshotId(),original.assetGeneratedAt());
    }
    static String slotFor(LocalTime time){if(time.isBefore(LocalTime.of(9,5))||!time.isBefore(LocalTime.of(14,0)))return null;return time.isBefore(LocalTime.NOON)?"09:05":"12:00";}
    static Frozen withReportReservations(Frozen original,ObjectNode reservations){
        if(reservations==null)throw new SrppReportProblem("UPSTREAM_INVALID");ObjectNode input=original.input(),vector=original.sourceVector();
        if(!reservations.path("ownerUserId").equals(input.path("ownerUserId"))||!reservations.path("tradingDate").equals(input.path("tradingDate"))||!reservations.path("policyBundleSha256").equals(input.path("sources").path("policy").path("bundleHash")))throw new SrppReportProblem("UPSTREAM_INVALID");
        input.withObject("sources").set("report-reservations",reservations);
        String hash=SrppJcs.hash(reservations);ObjectNode receipt=vector.putObject("report-reservations");receipt.put("sourceId","report-reservations");receipt.put("revision",hash);receipt.put("capturedAt",original.facts().capturedAt().toString());receipt.put("sha256",hash);receipt.put("coverage",reservations.path("coverage").asText());receipt.put("validation","VERIFIED".equals(reservations.path("status").asText())?"VERIFIED":"UNAVAILABLE");
        return new Frozen(original.facts(),input,vector,original.assetSnapshotId(),original.assetGeneratedAt());
    }
    static Frozen withSatelliteBuildSources(Frozen original,ObjectNode fills,ObjectNode mids){
        if(fills==null||mids==null)throw new SrppReportProblem("UPSTREAM_INVALID");ObjectNode input=original.input(),vector=original.sourceVector();
        if(!fills.path("ownerUserId").isIntegralNumber()||!input.path("ownerUserId").isIntegralNumber()||fills.path("ownerUserId").asLong()!=input.path("ownerUserId").asLong()||!fills.path("tradingDate").equals(input.path("tradingDate"))||!fills.path("policyBundleSha256").equals(input.path("sources").path("policy").path("bundleHash")))throw new SrppReportProblem("UPSTREAM_INVALID");
        ObjectNode sources=input.withObject("sources");String at=original.facts().capturedAt().toString();
        for(var entry:List.of(Map.entry(SrppSatelliteBuildCapture.FILLS,fills),Map.entry(SrppSatelliteBuildCapture.MIDS,mids))){
            ObjectNode body=entry.getValue();boolean verified="VERIFIED".equals(body.path("status").asText());String hash=SrppJcs.hash(body);
            sources.set(entry.getKey(),body);ObjectNode receipt=vector.putObject(entry.getKey());receipt.put("sourceId",entry.getKey());receipt.put("revision",hash);receipt.put("capturedAt",at);receipt.put("sha256",hash);
            receipt.put("coverage",entry.getKey().equals(SrppSatelliteBuildCapture.FILLS)?body.path("coverage").asText():verified?"COMPLETE":"NONE");receipt.put("validation",verified?"VERIFIED":"UNAVAILABLE");
        }
        return new Frozen(original.facts(),input,vector,original.assetSnapshotId(),original.assetGeneratedAt());
    }
    static Frozen finishCapture(Frozen original,ObjectNode extra,ObjectNode extraVector,Instant at){
        if(at.isBefore(original.facts().capturedAt()))throw new SrppReportProblem("UPSTREAM_INVALID");
        ObjectNode input=original.input(),vector=original.sourceVector(),sources=input.withObject("sources");
        extra.fields().forEachRemaining(e->{if(sources.has(e.getKey())&&!sources.path(e.getKey()).equals(e.getValue()))throw new SrppReportProblem("UPSTREAM_INVALID");sources.set(e.getKey(),e.getValue());});
        extraVector.fields().forEachRemaining(e->{if(vector.has(e.getKey())&&!vector.path(e.getKey()).equals(e.getValue()))throw new SrppReportProblem("UPSTREAM_INVALID");vector.set(e.getKey(),e.getValue());});
        sources.fields().forEachRemaining(e->{if(!vector.has(e.getKey())){ObjectNode receipt=vector.putObject(e.getKey());receipt.put("sourceId",e.getKey());receipt.put("revision",SrppJcs.hash(e.getValue()));receipt.put("capturedAt",at.toString());receipt.put("sha256",SrppJcs.hash(e.getValue()));receipt.put("coverage","COMPLETE");receipt.put("validation","VERIFIED");}});
        vector.forEach(v->{if(!v.isObject()||!v.path("capturedAt").isTextual()||Instant.parse(v.path("capturedAt").asText()).isAfter(at))throw new SrppReportProblem("UPSTREAM_INVALID");ObjectNode r=(ObjectNode)v;String validation=r.path("validation").asText();r.put("validation",Set.of("VERIFIED","PASS","CONFIRMED").contains(validation)?"VERIFIED":"UNAVAILABLE");String coverage=r.path("coverage").asText();if(!Set.of("COMPLETE","PARTIAL","NONE").contains(coverage))throw new SrppReportProblem("UPSTREAM_INVALID");});
        var old=original.facts();DecisionFacts.Input facts=new DecisionFacts.Input(old.date(),old.slot(),at,old.sessions(),old.totalAssets(),old.totalDeposits(),old.termDeposits(),old.bondValue(),old.fx(),old.fxEvidence(),old.bearWindow(),old.symbols(),old.budget(),old.subaccounts(),old.emergencyValue());
        input.put("capturedAt",at.toString());input.withObject("facts").put("capturedAt",at.toString());return new Frozen(facts,input,vector,original.assetSnapshotId(),original.assetGeneratedAt());
    }
}
