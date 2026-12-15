package com.steven.assets.service.srpp.us;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.repository.UsReportRepository;
import com.steven.assets.service.MarketDataService;
import com.steven.assets.service.srpp.report.*;
import com.steven.assets.srpp.SrppJcs;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfSystemProperty(named="srpp.d236.publisher.dir",matches=".+")
class SrppD236UsPublisherWireTest {
    static void ownerHash(JsonNode raw,String hash){if(raw.isObject()){ObjectNode o=(ObjectNode)raw;if(o.has("policyBundleSha256"))o.put("policyBundleSha256",hash);for(JsonNode child:o)ownerHash(child,hash);}else if(raw.isArray())for(JsonNode child:raw)ownerHash(child,hash);}
    @Test void completeUsPublisherExportsActualGenericModuleWithoutBreakingLegacyModules()throws Exception{
        var auth=SrppD236PublisherFixtures.authority();Path out=Path.of(System.getProperty("srpp.d236.publisher.dir"));Files.createDirectories(out);LocalDate day=LocalDate.parse("2026-11-30");Instant at=Instant.parse("2026-11-30T14:45:00Z");
        MarketDataService market=mock(MarketDataService.class);when(market.isTradingDayCachedOnly("美股",day)).thenReturn(Optional.of(true));UsReportCalendar calendar=new UsReportCalendar(market);
        for(boolean paused:List.of(false,true)){
            JsonNode wrapper=SrppReportFixtures.MAPPER.readTree(getClass().getResourceAsStream("/srpp/d236-complete-synthetic-us.json"));ObjectNode sources=(ObjectNode)wrapper.path("sources").deepCopy();ownerHash(sources,auth.supported().bundleHash());var p=auth.authority().decision().policy();sources.putObject("policy").put("rawModelBytes",auth.authority().decision().modelBytes()).put("rawManifestBytes",auth.authority().decision().manifestBytes()).put("bundleHash",p.bundleHash()).put("modelInputsSha256",p.modelHash()).put("policyManifestSha256",p.manifestHash()).put("watchPolicySha256",UsCoreSellCalculator.watchPolicyFingerprint(auth.authority().model().path("execution_policy").path("core_sell_guard_d174")));
            String swagger=new com.steven.assets.service.srpp.PublishedSwaggerIdentity().sha256().orElseThrow();sources.putObject("swagger").put("sha256",swagger);if(paused)((ObjectNode)sources.path("market").path("symbols").get(0).path("radar").path("stock")).put("week52Position","0.94");sources=(ObjectNode)SrppReportModuleCalculator.normalize(sources);ObjectNode vector=SrppD236PublisherFixtures.vector(sources,at);if(CathayUsFundingPlanning.enabled(auth.authority().model())) {
                var quote=new com.steven.assets.service.UsdTwdLiveRateService.LiveRate("USD/TWD","USD","TWD",day,
                        new java.math.BigDecimal("31"),new java.math.BigDecimal("32"),"MEGA_BANK",at.minusSeconds(1),at.minusSeconds(2),"ACTIVE","LIVE");
                var planning=CathayUsFundingPlanning.evaluate(7,day,at,sources.path("assets"),auth.authority().model(),CathayUsFundingPlanning.quote(quote));
                UsReportCaptureAdapter.source(sources,vector,CathayUsFundingPlanning.SOURCE,planning,at,
                        CathayUsFundingPlanning.coverage(planning),CathayUsFundingPlanning.validation(planning));
                if(CathayUsFundingPlanning.twdSettlement(auth.authority().model())){
                    ObjectNode reserved=sources.withObject("report-reservations").put("status","VERIFIED");
                    reserved.putArray("missing");
                    UsReportCaptureAdapter.source(sources,vector,"report-reservations",reserved,at,"COMPLETE","VERIFIED");
                    UsReportCaptureAdapter.source(sources,vector,"fx",planning.path("bankFx"),at,"COMPLETE","VERIFIED");
                }
            }
            var frozen=new UsReportCapturePort.Frozen(sources,vector,at);var state=UsReportFixtures.state(7,"Codex",false);var scope=new UsReportReadPort.Scope(7,"Codex","US",day,UsReportRequest.SLOT,p.bundleHash(),swagger,UsReportPublisher.VERSION);var publisher=new UsReportPublisher(mock(UsReportRepository.class),mock(UsReportCapturePort.class),auth.authority(),calendar);var saved=publisher.publish(scope,frozen,state,at);JsonNode wire=UsReportEnvelopeValidator.validate(saved.content());assertThat(wire.path("modules").size()).isEqualTo(3);JsonNode leg=wire.path("modules").get(2).path("data").path("legs").get(0);assertThat(leg.path("status").asText()).isEqualTo(paused?"BLOCKED":"ACTIONABLE_FOR_REPORT");assertThat(leg.path("units").asText()).isEqualTo(paused?"0":"300");Files.writeString(out.resolve(paused?"us-blocked.json":"us-actionable.json"),SrppJcs.canonicalize(wire)+"\n");
            if(CathayUsFundingPlanning.enabled(auth.authority().model())) {
                ObjectNode forged=wire.deepCopy();ObjectNode input=(ObjectNode)forged.path("inputBundle");
                String id=CathayUsFundingPlanning.SOURCE;ObjectNode planning=(ObjectNode)input.path("sources").path(id);
                planning.put("combinedTwdUpperBoundBeforeCommitments","999999999999999999");String digest=SrppJcs.hash(planning);
                ((ObjectNode)forged.path("sourceVector").path(id)).put("sha256",digest).put("revision",digest);
                forged.put("inputSnapshotSha256",SrppJcs.hash(input));forged.remove("contentSha256");forged.put("contentSha256",SrppJcs.hash(forged));
                assertThatThrownBy(()->UsReportEnvelopeValidator.validate(SrppJcs.canonicalize(forged))).isInstanceOf(UsReportProblem.class);
            }
        }
    }
}
