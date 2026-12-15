package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.repository.UsReportRepository;
import com.steven.assets.service.UsdTwdLiveRateService.LiveRate;
import com.steven.assets.service.srpp.decision.DecisionFacts;
import com.steven.assets.service.srpp.decision.DecisionPolicyAuthority;
import com.steven.assets.service.srpp.report.*;
import com.steven.assets.srpp.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static com.steven.assets.service.srpp.us.UsReportFixtures.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class UsSharedTwdEvidenceTest {
    private final SrppReportReservationCapture reservations=mock(SrppReportReservationCapture.class);
    private final SrppStrategyAccountCapture accounts=mock(SrppStrategyAccountCapture.class);
    private final UsReportCapturePort capture=mock(UsReportCapturePort.class);
    private final SupportedPolicy supported=mock(SupportedPolicy.class);
    private final UsReportPublisher publisher;
    private final String hash;
    private final ObjectNode reserved;

    UsSharedTwdEvidenceTest(){
        var frozen=frozen(false);
        var sources=frozen.sources();var vector=frozen.sourceVector();
        ObjectNode model=AUTHORITY.model().deepCopy();
        model.withObject("/execution_policy/cathay_us_funding_planning").put("enabled",true)
                .put("settlement_currency","TWD").put("report_candidates_are_reservations",false);
        ObjectNode policy=sources.withObject("policy");
        ObjectNode manifest=(ObjectNode)SrppJcs.parseStrict(policy.path("rawManifestBytes").asText());
        manifest.remove("POLICY_BUNDLE_SHA256");
        String modelHash=SrppJcs.sha256Hex(model.toString());
        manifest.withObject("files").put("assumptions/model_inputs.json",modelHash);
        hash=SrppJcs.hash(manifest);manifest.put("POLICY_BUNDLE_SHA256",hash);
        policy.put("bundleHash",hash).put("rawModelBytes",model.toString()).put("rawManifestBytes",manifest.toString())
                .put("modelInputsSha256",modelHash).put("policyManifestSha256",SrppJcs.sha256Hex(manifest.toString()));
        UsReportCaptureAdapter.source(sources,vector,"policy",policy,AT,"COMPLETE","VERIFIED");
        for(String id:List.of("report-reservations","fx")){
            var missing=sources.withObject(id).put("policyBundleSha256",hash);
            UsReportCaptureAdapter.source(sources,vector,id,missing,AT,"NONE","UNAVAILABLE");
        }
        var fx=CathayUsFundingPlanning.quote(new LiveRate("USD/TWD","USD","TWD",DAY,
                new BigDecimal("31.5"),new BigDecimal("32.1"),"BANK_OF_TAIWAN",AT.minusSeconds(1),null,"ACTIVE","LIVE"));
        var planning=CathayUsFundingPlanning.evaluate(7,DAY,AT,sources.path("assets"),model,fx);
        UsReportCaptureAdapter.source(sources,vector,CathayUsFundingPlanning.SOURCE,planning,AT,"COMPLETE","VERIFIED");
        var repository=mock(UsReportRepository.class);
        for(String consumer:List.of("Codex","Claude")){
            var state=state(7,consumer,false);
            when(repository.state(7,consumer)).thenReturn(state);
        }
        var authority=mock(SrppReportAuthority.class);
        var decision=mock(DecisionPolicyAuthority.class);
        var facts=mock(DecisionFacts.Policy.class);
        when(facts.bundleHash()).thenReturn(hash);when(decision.policy()).thenReturn(facts);
        when(supported.bundleHash()).thenReturn(hash);
        when(authority.model()).thenReturn(model);when(authority.decision()).thenReturn(decision);
        when(authority.matches(supported)).thenReturn(true);
        when(capture.capture(eq(7L),eq(DAY),anySet(),isNull())).thenReturn(frozen);
        reserved=SrppReportFixtures.reportReservations(7).put("policyBundleSha256",hash).put("tradingDate",DAY.toString());
        reserved.putArray("missing");
        reserved.withArray("rows").addObject().put("reservationId","1".repeat(64)).put("policyBundleSha256","a".repeat(64))
                .put("origin","REPORT").put("reportSlot","12:00").put("tradingDate",DAY.toString()).put("status","ACTIVE")
                .put("action","BUY").put("market","台股").put("currency","TWD").put("amount","123456").put("fees","175.93");
        var partial=reserved.objectNode().put("verified",false).put("coverage","PARTIAL").put("status","PARTIAL")
                .put("ownerUserId",7).put("tradingDate",DAY.toString()).put("policyBundleSha256",hash);
        when(accounts.exitState(eq(7L),eq(DAY),eq(model),any(),eq(hash))).thenReturn(partial);
        publisher=new UsReportPublisher(repository,capture,authority,calendar(),reservations,accounts);
    }

    @Test void bothConsumersShareOneReservationReadAndOneBankQuoteWithNoTradingAuthority(){
        when(reservations.readUsReportSource(7,DAY,hash)).thenReturn(reserved);
        var packages=publisher.publishOwner(7,DAY,supported,SWAGGER);
        var order=inOrder(reservations,capture);
        order.verify(reservations).readUsReportSource(7,DAY,hash);
        order.verify(capture).capture(eq(7L),eq(DAY),anySet(),isNull());
        verifyNoMoreInteractions(reservations,capture);
        assertThat(packages).hasSize(2);
        for(var saved:packages){
            JsonNode wire=UsReportEnvelopeValidator.validate(saved.content());
            JsonNode sources=wire.at("/inputBundle/sources");
            assertThat(sources.at("/report-reservations/rows/0/fees").asText()).isEqualTo("175.93");
            assertThat(sources.path("fx")).isEqualTo(sources.at("/cathay-funding-planning/bankFx"));
            assertThat(sources.path("fx").path("sellRate").asText()).isEqualTo("32.1");
            assertThat(wire.at("/sourceVector/zero-target-exit-state/coverage").asText()).isEqualTo("PARTIAL");
            assertThat(wire.at("/sourceVector/zero-target-exit-state/validation").asText()).isEqualTo("UNAVAILABLE");
            assertThat(wire.path("tradeAuthorization").booleanValue()).isFalse();
            assertThat(sources.at("/cathay-funding-planning/executableBuyCapacity").isNull()).isTrue();
        }
        ObjectNode wire=(ObjectNode)SrppJcs.parseStrict(packages.getFirst().content());
        ObjectNode changed=wire.withObject("/inputBundle/sources/fx").put("sellRate","32.2");
        String digest=SrppJcs.hash(changed);
        wire.withObject("/sourceVector/fx").put("sha256",digest).put("revision",digest);
        wire.put("inputSnapshotSha256",SrppJcs.hash(wire.path("inputBundle")));wire.remove("contentSha256");wire.put("contentSha256",SrppJcs.hash(wire));
        assertThatThrownBy(()->UsReportEnvelopeValidator.validate(SrppJcs.canonicalize(wire))).isInstanceOf(UsReportProblem.class);
    }

    @Test void missingReadIsNotAnEmptyVerifiedList(){
        when(reservations.readUsReportSource(7,DAY,hash)).thenThrow(new IllegalStateException("synthetic failure"));
        for(var saved:publisher.publishOwner(7,DAY,supported,SWAGGER)){
            JsonNode wire=UsReportEnvelopeValidator.validate(saved.content());
            assertThat(wire.at("/sourceVector/report-reservations/validation").asText()).isEqualTo("UNAVAILABLE");
            assertThat(wire.at("/inputBundle/sources/report-reservations").has("rows")).isFalse();
            assertThat(wire.at("/inputBundle/sources/cathay-funding-planning/twdUpperBoundBeforeCommitments").isTextual()).isTrue();
        }
    }

    @Test void duplicateOrWrongOwnerCannotBePromotedToVerified(){
        when(reservations.readUsReportSource(7,DAY,hash)).thenReturn(reserved);
        reserved.put("ownerUserId",8);
        assertThatThrownBy(()->publisher.publishOwner(7,DAY,supported,SWAGGER)).isInstanceOf(UsReportProblem.class);
        reserved.put("ownerUserId",7).withArray("rows").add(reserved.at("/rows/0").deepCopy());
        assertThatThrownBy(()->publisher.publishOwner(7,DAY,supported,SWAGGER)).isInstanceOf(UsReportProblem.class);
    }
}
