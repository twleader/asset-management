package com.steven.assets.integration.fubon;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import com.steven.assets.service.MarketDataService;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.model.BrokerEntity;
import com.steven.assets.service.fubon.*;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class FubonSrppSourceSchedulerTest {
    static final LocalDate DATE=LocalDate.of(2026,8,21);static final Instant AT=DATE.atTime(10,0).atZone(ZoneId.of("Asia/Taipei")).toInstant();
    MarketDataService calendar;FubonConfigState config;FubonSyncOwnerPort owners;BrokerRepository brokers;FubonSrppObservationPort adapter;FubonSrppSourceWriter writer;
    @BeforeEach void setup(){calendar=mock(MarketDataService.class);config=mock(FubonConfigState.class);owners=mock(FubonSyncOwnerPort.class);brokers=mock(BrokerRepository.class);adapter=mock(FubonSrppObservationPort.class);writer=mock(FubonSrppSourceWriter.class);when(calendar.isTwTradingDayCachedOnly(DATE)).thenReturn(Optional.of(true));when(config.snapshot()).thenReturn(new FubonConfigState.Snapshot(FubonConfigState.State.READY,"test-token",null));when(owners.preflight()).thenReturn(new FubonSyncOwnerPort.Decision(7L,null));BrokerEntity b=mock(BrokerEntity.class);when(b.getActive()).thenReturn(true);when(brokers.findByCode("fubon")).thenReturn(Optional.of(b));}
    FubonSrppSourceScheduler at(Instant time){return new FubonSrppSourceScheduler(calendar,config,owners,brokers,adapter,writer,Clock.fixed(time,ZoneOffset.UTC));}
    ObjectNode known()throws Exception{return (ObjectNode)SrppJcs.parseStrict(new ClassPathResource("srpp/fubon-source-knownzero.json").getContentAsString(java.nio.charset.StandardCharsets.UTF_8));}
    @Test void nonTradingUnknownAndOutsideWindowPerformZeroSecretOrBrokerWork(){
        at(DATE.atTime(8,59).atZone(ZoneId.of("Asia/Taipei")).toInstant()).observe();at(DATE.atTime(14,0).atZone(ZoneId.of("Asia/Taipei")).toInstant()).observe();verifyNoInteractions(calendar,config,owners,brokers,adapter,writer);
        when(calendar.isTwTradingDayCachedOnly(DATE)).thenReturn(Optional.of(false));at(AT).observe();when(calendar.isTwTradingDayCachedOnly(DATE)).thenReturn(Optional.empty());at(AT).observe();verifyNoInteractions(config,owners,brokers,adapter,writer);
    }
    @Test void d239NeverQueriesBrokerOrders(){
        // D-239: no calendar, owner, config, broker or SDK work at all while order queries are not authorized.
        new FubonSrppSourceScheduler(calendar,config,owners,brokers,adapter,writer,Clock.fixed(AT,ZoneOffset.UTC),()->false).observe();
        verifyNoInteractions(calendar,config,owners,brokers,adapter,writer);
    }
    @Test void embeddedBundleDisablesOrderQueries(){
        var authority=new com.steven.assets.service.srpp.decision.DecisionPolicyAuthority();
        assertThat(com.steven.assets.service.srpp.decision.SrppD239.enabledRaw(authority.modelBytes())).isTrue();
    }
    @Test void ownerAndFeatureGatesNeverQuerySdkOrAppend(){
        when(owners.preflight()).thenReturn(new FubonSyncOwnerPort.Decision(null,FubonSyncOwnerPort.Denial.NO_OWNER));at(AT).observe();verifyNoInteractions(config,brokers,adapter,writer);
        when(owners.preflight()).thenReturn(new FubonSyncOwnerPort.Decision(7L,null));when(config.snapshot()).thenReturn(new FubonConfigState.Snapshot(FubonConfigState.State.DISABLED,null,"DISABLED"));at(AT).observe();verifyNoInteractions(adapter,writer);
    }
    @Test void appendSuccessAndCaptureFailureExplicitlyNeverReuseSuccess()throws Exception{
        when(adapter.observe()).thenReturn(known()).thenThrow(new IllegalStateException("permission denied"));var worker=at(AT);worker.observe();worker.observe();var c=org.mockito.ArgumentCaptor.forClass(FubonSrppSourceStore.Observation.class);verify(writer,times(2)).append(c.capture());assertThat(c.getAllValues().getFirst().status()).isEqualTo("VERIFIED");assertThat(c.getAllValues().getLast().status()).isEqualTo("UNAVAILABLE");assertThat(c.getAllValues().getLast().payload().path("verifiedZero").asBoolean()).isFalse();assertThat(c.getAllValues().getLast().payload().path("reason").asText()).isEqualTo("FUBON_OFFICIAL_CAPTURE_FAILED");
    }
    @Test void remoteClassificationReachesFailOnlyObservationWithoutResponseDetails() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var method = new java.util.concurrent.atomic.AtomicReference<String>();
        var requestBodyLength = new java.util.concurrent.atomic.AtomicInteger(-1);
        server.createContext("/internal/orders/read", exchange -> {
            method.set(exchange.getRequestMethod());
            requestBodyLength.set(exchange.getRequestBody().readAllBytes().length);
            byte[] body = """
                    {"detail":{"reason":"ORDER_PORTFOLIO_ACCOUNT_MISMATCH","account":"synthetic-private"}}""".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(503, body.length);
            try (var response = exchange.getResponseBody()) {
                response.write(body);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var client = new FubonSrppObservationAdapter(
                    "http://127.0.0.1:" + server.getAddress().getPort(), config, Duration.ofSeconds(5));
            when(adapter.observe()).thenAnswer(unused -> client.observe());
            at(AT).observe();
        } finally {
            server.stop(0);
        }
        assertThat(method.get()).isEqualTo("POST");
        assertThat(requestBodyLength.get()).isZero();
        var capture = org.mockito.ArgumentCaptor.forClass(FubonSrppSourceStore.Observation.class);
        verify(writer).append(capture.capture());
        var row = capture.getValue();
        var payload = row.payload();
        assertThat(row.status()).isEqualTo("UNAVAILABLE");
        assertThat(row.accountFingerprint()).isNull();
        assertThat(payload.path("reason").asText()).isEqualTo("FUBON_OFFICIAL_CAPTURE_FAILED");
        assertThat(payload.path("failureCode").asText()).isEqualTo("UPSTREAM_ACCOUNT_UNVERIFIED");
        assertThat(payload.path("complete").asBoolean()).isFalse();
        assertThat(payload.path("verifiedZero").asBoolean()).isFalse();
        assertThat(payload.toString()).doesNotContain("synthetic-private", "orders", "accountFingerprint", "detail");
        String revision = payload.remove("revision").asText();
        assertThat(revision).isEqualTo(SrppJcs.hash(payload));
    }

    @Test void remoteClassificationsAllowOnlyExactStructuredCodes() {
        assertThat(classify(401, "{\"detail\":{\"reason\":\"ORDER_RESULTS_TIMEOUT\"}}")).isEqualTo(
                FubonSrppObservationPort.FailureCode.UPSTREAM_AUTHORIZATION_DENIED);
        assertThat(classify(403, "")).isEqualTo(FubonSrppObservationPort.FailureCode.UPSTREAM_AUTHORIZATION_DENIED);
        assertThat(classify(504, "")).isEqualTo(FubonSrppObservationPort.FailureCode.UPSTREAM_TIMEOUT);
        assertThat(classify(503, "{\"detail\":{\"reason\":\"AUTH_SESSION_INVALID\"}}")).isEqualTo(
                FubonSrppObservationPort.FailureCode.UPSTREAM_SESSION_UNAVAILABLE);
        assertThat(classify(503, "{\"detail\":{\"reason\":\"ORDER_RESULTS_DATA_INVALID\"}}")).isEqualTo(
                FubonSrppObservationPort.FailureCode.UPSTREAM_ORDER_RESPONSE_INVALID);
        assertThat(classify(503, "{\"detail\":{\"reason\":\"STALE_SOURCE_DATE\"}}")).isEqualTo(
                FubonSrppObservationPort.FailureCode.UPSTREAM_SOURCE_STALE);
        assertThat(classify(503, "{\"detail\":{\"reason\":\"INVALID_SOURCE_DATE\"}}")).isEqualTo(
                FubonSrppObservationPort.FailureCode.UPSTREAM_SOURCE_DATE_INVALID);
        assertThat(classify(503, "{\"detail\":{\"reason\":\"AUTH_SESSION_INVALID synthetic-private\"}}")).isEqualTo(
                FubonSrppObservationPort.FailureCode.UPSTREAM_UNAVAILABLE);
        assertThat(classify(503, "{\"reason\":\"AUTH_SESSION_INVALID\"}")).isEqualTo(
                FubonSrppObservationPort.FailureCode.UPSTREAM_UNAVAILABLE);
        assertThat(classify(503, "{\"detail\":{\"reason\":\"SDK_LOGIN_FAILED\",\"reason\":\"AUTH_SESSION_INVALID\"}}"))
                .isEqualTo(FubonSrppObservationPort.FailureCode.UPSTREAM_UNAVAILABLE);
        assertThat(FubonSrppObservationAdapter.classify(new IllegalStateException(new TimeoutException("private"))))
                .isEqualTo(FubonSrppObservationPort.FailureCode.UPSTREAM_TIMEOUT);
        assertThat(FubonSrppObservationAdapter.classify(new IllegalStateException("permission denied private")))
                .isEqualTo(FubonSrppObservationPort.FailureCode.UPSTREAM_UNAVAILABLE);
    }

    private FubonSrppObservationPort.FailureCode classify(int status, String body) {
        return FubonSrppObservationAdapter.classify(WebClientResponseException.create(
                status, "test", null, body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }

    @Test void successfulTransportWithInvalidSourceRecordsLocalValidationFailure() throws Exception {
        var invalid = known().put("complete", false).put("accountFingerprint", "synthetic-private");
        when(adapter.observe()).thenReturn(invalid);
        at(AT).observe();
        var capture = org.mockito.ArgumentCaptor.forClass(FubonSrppSourceStore.Observation.class);
        verify(writer).append(capture.capture());
        var row = capture.getValue();
        assertThat(row.status()).isEqualTo("UNAVAILABLE");
        assertThat(row.payload().path("failureCode").asText()).isEqualTo("LOCAL_VALIDATION_FAILED");
        assertThat(row.payload().toString()).doesNotContain("synthetic-private", "orders", "accountFingerprint");
    }

    @Test void singleFlightBlocksOverlappingTickAndResumesAfterCompletion()throws Exception{
        CountDownLatch entered=new CountDownLatch(1),finish=new CountDownLatch(1);when(adapter.observe()).thenAnswer(inv->{entered.countDown();finish.await(5,TimeUnit.SECONDS);return known();});var worker=at(AT);var pool=Executors.newSingleThreadExecutor();try{var future=pool.submit(worker::observe);assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();worker.observe();verify(adapter,times(1)).observe();finish.countDown();future.get(5,TimeUnit.SECONDS);worker.observe();verify(adapter,times(2)).observe();}finally{pool.shutdownNow();}
    }
    @Test void cronDefaultAndZoneMatchCatalog()throws Exception{var schedule=FubonSrppSourceScheduler.class.getMethod("observe").getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);assertThat(schedule.cron()).isEqualTo("${fubon.srpp-source-cron:0 * * * * *}");assertThat(schedule.zone()).isEqualTo("Asia/Taipei");}
}
