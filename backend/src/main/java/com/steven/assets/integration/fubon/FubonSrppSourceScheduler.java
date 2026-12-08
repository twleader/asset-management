package com.steven.assets.integration.fubon;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.MarketDataService;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.service.fubon.*;
import com.steven.assets.service.fubon.FubonSrppObservationPort.FailureCode;
import com.steven.assets.service.fubon.FubonSrppObservationPort.Unavailable;
import com.steven.assets.srpp.SrppJcs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
/** Calendar/window first. One background observer; latest failed attempt is never a stale success. */
@Component
public class FubonSrppSourceScheduler {
    private static final ZoneId TAIPEI=ZoneId.of("Asia/Taipei");
    private final MarketDataService calendar;private final FubonConfigState config;private final FubonSyncOwnerPort owners;
    private final BrokerRepository brokers;private final FubonSrppObservationPort adapter;private final FubonSrppSourceWriter writer;
    private final Clock clock;private final AtomicBoolean inFlight=new AtomicBoolean();private final java.util.function.BooleanSupplier orderQueryAllowed;
    /** D-239: Steven has not authorized broker order queries; the order observer never runs while the embedded bundle enables D-239. */
    @Autowired public FubonSrppSourceScheduler(MarketDataService calendar,FubonConfigState config,FubonSyncOwnerPort owners,BrokerRepository brokers,FubonSrppObservationPort adapter,FubonSrppSourceWriter writer,com.steven.assets.service.srpp.decision.DecisionPolicyAuthority authority){this(calendar,config,owners,brokers,adapter,writer,Clock.systemUTC(),()->!com.steven.assets.service.srpp.decision.SrppD239.enabledRaw(authority.modelBytes()));}
    FubonSrppSourceScheduler(MarketDataService calendar,FubonConfigState config,FubonSyncOwnerPort owners,BrokerRepository brokers,FubonSrppObservationPort adapter,FubonSrppSourceWriter writer,Clock clock){this(calendar,config,owners,brokers,adapter,writer,clock,()->true);}
    FubonSrppSourceScheduler(MarketDataService calendar,FubonConfigState config,FubonSyncOwnerPort owners,BrokerRepository brokers,FubonSrppObservationPort adapter,FubonSrppSourceWriter writer,Clock clock,java.util.function.BooleanSupplier orderQueryAllowed){this.calendar=calendar;this.config=config;this.owners=owners;this.brokers=brokers;this.adapter=adapter;this.writer=writer;this.clock=clock;this.orderQueryAllowed=orderQueryAllowed;}
    @Scheduled(cron="${fubon.srpp-source-cron:0 * * * * *}",zone="Asia/Taipei")
    @FubonScheduleSwitched("srpp-order-source")
    public void observe(){
        if(!orderQueryAllowed.getAsBoolean())return;
        ZonedDateTime now=ZonedDateTime.now(clock.withZone(TAIPEI));if(now.toLocalTime().isBefore(LocalTime.of(9,0))||!now.toLocalTime().isBefore(LocalTime.of(14,0)))return;
        try{if(!Optional.of(true).equals(calendar.isTwTradingDayCachedOnly(now.toLocalDate())))return;}catch(RuntimeException noCalendar){return;}
        var owner=owners.preflight();if(!owner.allowed())return;
        if(config.snapshot().state()!=FubonConfigState.State.READY)return;
        if(brokers.findByCode("fubon").filter(b->Boolean.TRUE.equals(b.getActive())).isEmpty())return;
        if(!inFlight.compareAndSet(false,true))return;
        try{
            ObjectNode payload = capture(now.toLocalDate());
            boolean verified = payload.path("complete").booleanValue();
            writer.append(new FubonSrppSourceStore.Observation(UUID.randomUUID(), owner.ownerId(), now.toLocalDate(),
                    verified ? payload.path("accountFingerprint").asText() : null,
                    Instant.parse(payload.path("capturedAt").asText()), verified ? "VERIFIED" : "UNAVAILABLE",
                    payload.path("revision").asText(), payload));
        } finally {
            inFlight.set(false);
        }
    }

    private ObjectNode capture(LocalDate date) {
        ObjectNode payload;
        try {
            payload = adapter.observe();
        } catch (Unavailable unavailable) {
            return failedCapture(date, unavailable.code());
        } catch (RuntimeException unexpected) {
            return failedCapture(date, FailureCode.UPSTREAM_UNAVAILABLE);
        }
        try {
            validate(payload, date, clock.instant());
            return payload;
        } catch (RuntimeException invalid) {
            return failedCapture(date, FailureCode.LOCAL_VALIDATION_FAILED);
        }
    }

    private ObjectNode failedCapture(LocalDate date, FailureCode code) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode();
        payload.put("schemaVersion", 1).put("broker", "fubon").put("queryDate", date.toString())
                .put("capturedAt", clock.instant().toString()).put("complete", false).put("verifiedZero", false)
                .put("reason", "FUBON_OFFICIAL_CAPTURE_FAILED").put("failureCode", code.name());
        payload.put("revision", SrppJcs.hash(payload));
        return payload;
    }

    static void validate(ObjectNode payload,LocalDate date,Instant now){FubonSrppSourceContract.validate(payload,date,now);}
}