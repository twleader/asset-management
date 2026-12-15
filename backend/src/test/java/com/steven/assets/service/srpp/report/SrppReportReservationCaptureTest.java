package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.repository.*;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SrppReportReservationCaptureTest {
    static final LocalDate DATE=LocalDate.of(2026,10,8);
    @Test void legacyOnlyPriorWeekAndPolicyRecommendationsAreReservedOnceWithExactSavedFeeRate(){
        var legacy=mock(SrppDecisionRepository.class);var reports=mock(SrppReportRepository.class);var run=legacyRun(true);
        when(legacy.unlinkedReservations(7,DATE,"12:00")).thenReturn(List.of(run));var source=new SrppReportReservationCapture(legacy,reports).readReportSource(7,DATE,"12:00","b".repeat(64));
        assertThat(source.path("status").asText()).isEqualTo("VERIFIED");assertThat(source.path("rows")).hasSize(1);var row=source.path("rows").get(0);
        assertThat(row.path("origin").asText()).isEqualTo("DAILY_DECISION");assertThat(row.path("decisionRunId").asText()).isEqualTo(run.id().toString());assertThat(row.path("policyBundleSha256").asText()).isEqualTo("a".repeat(64));assertThat(row.path("tradingDate").asText()).isEqualTo(DATE.minusWeeks(2).toString());assertThat(row.path("amount").asText()).isEqualTo("10000");assertThat(row.path("fees").asText()).isEqualTo("14.25");assertThat(row.path("linkedFillId").isNull()).isTrue();
        verify(legacy,never()).reservations(anyLong(),any(),any());
    }
    @Test void missingOriginalFeeAuthorityKeepsUnlinkedPrincipalButBlocksVerifiedCapacity(){
        var legacy=mock(SrppDecisionRepository.class);when(legacy.unlinkedReservations(7,DATE,"12:00")).thenReturn(List.of(legacyRun(false)));var source=new SrppReportReservationCapture(legacy,mock(SrppReportRepository.class)).readReportSource(7,DATE,"12:00","b".repeat(64));
        assertThat(source.path("status").asText()).isEqualTo("UNAVAILABLE");assertThat(source.path("rows")).hasSize(1);assertThat(source.path("rows").get(0).path("amount").asText()).isEqualTo("10000");assertThat(source.path("rows").get(0).path("fees").isNull()).isTrue();assertThat(source.path("missing")).hasSize(1);
    }
    @Test void satelliteBuildLegsNeverBecomeCrossPackageReservationsAndOtherLegIdsAreUnchanged()throws Exception{
        var frame=SrppSatelliteBuildFixtures.withSatellite(SrppReportFixtures.qualified("09:05",SrppReportFixtures.AT,true),SrppReportFixtures.AT);
        String content=SrppSatelliteBuildFixtures.content(frame,"09:05",SrppSatelliteBuildFixtures.enabledModel());var report=SrppJcs.parseStrict(content);
        var pace=SrppSatelliteBuildFixtures.module(report,"GLOBAL_EQUITY_PACE");
        for(String code:List.of("009826","VT"))assertThat(SrppSatelliteBuildFixtures.leg(pace,code).path("status").asText()).isEqualTo("ACTIONABLE_FOR_REPORT");
        Set<String> expected=new TreeSet<>();
        for(var module:report.path("modules")){int index=0;for(var leg:module.path("data").path("legs")){int legIndex=index++;if(!"ACTIONABLE_FOR_REPORT".equals(leg.path("status").asText())||leg.path("strategy").asText().startsWith("SATELLITE_BUILD_"))continue;expected.add(SrppJcs.sha256Hex("REPORT/"+report.path("sharedCalculationId").asText()+"/"+module.path("moduleId").asText()+"/"+legIndex));}}
        assertThat(expected).isNotEmpty();
        var reports=mock(SrppReportRepository.class);
        var ref=SrppReportReservationCacheTest.refForBody(content);
        doAnswer(call->{java.util.function.Consumer<SrppReportRepository.ReservationRef> visitor=call.getArgument(3);visitor.accept(ref);return null;}).when(reports).visitUnlinkedReportReservationMetadata(eq(7L),any(),any(),any());
        when(reports.reservationBody(ref)).thenReturn(Optional.of(content));
        var source=new SrppReportReservationCapture(mock(SrppDecisionRepository.class),reports).readReportSource(7,SrppReportFixtures.DATE.plusDays(1),"09:05",SrppReportFixtures.supported().bundleHash());
        assertThat(source.path("status").asText()).isEqualTo("VERIFIED");Set<String> actual=new TreeSet<>();
        for(var row:source.path("rows")){assertThat(row.path("strategy").asText()).doesNotStartWith("SATELLITE_BUILD_");assertThat(row.path("moduleId").asText()).isNotEqualTo("GLOBAL_EQUITY_PACE");actual.add(row.path("reservationId").asText());}
        assertThat(actual).isEqualTo(expected);
        assertThat(source.path("rows")).anySatisfy(row->assertThat(row.path("moduleId").asText()).isEqualTo("BOND_D130_D195"));
    }
    @Test void usReadUsesTheSessionDayAndBothPriorTaiwanSlotsAndRetainsLegacyFees(){
        var legacy=mock(SrppDecisionRepository.class);
        var reports=mock(SrppReportRepository.class);
        when(legacy.unlinkedReservations(7,DATE,"22:00")).thenReturn(List.of(legacyRun(true)));
        var source=new SrppReportReservationCapture(legacy,reports).readUsReportSource(7,DATE,"d".repeat(64));
        verify(reports).visitUnlinkedReportReservationMetadata(eq(7L),eq(DATE),eq("22:00"),any());
        assertThat(source.at("/rows/0/fees").asText()).isEqualTo("14.25");
        assertThat(source.path("tradingDate").asText()).isEqualTo(DATE.toString());
    }
    @Test void onlyExactNewPolicySizingCandidatesAreExemptAndOtherStrategiesRemainReserved()throws Exception{
        var frame=SrppSatelliteBuildFixtures.withSatellite(SrppReportFixtures.qualified("09:05",SrppReportFixtures.AT,true),SrppReportFixtures.AT);
        var original=SrppSatelliteBuildFixtures.publish(frame,"09:05",SrppSatelliteBuildFixtures.enabledModel());
        for(String mode:List.of("legacy","wrongType","reserve","twd")){
            ObjectNode report=original.deepCopy();
            var legs=(ArrayNode)SrppSatelliteBuildFixtures.module(report,"STRATEGIC_BUY_GATES").at("/data/legs");
            legs.removeAll();
            for(String symbol:List.of("0050","00881"))for(String strategy:List.of(SrppReportMediumDipCalculator.STRATEGY,SrppReportMediumDipCalculator.PLAN_STRATEGY)){
                legs.addObject().put("symbol",symbol).put("market","台股").put("strategy",strategy).put("action","BUY")
                        .put("currency","TWD").put("amount","100000").put("fees","142.5").put("lots",1).putNull("units")
                        .put("status","ACTIONABLE_FOR_REPORT").putArray("receipts");
            }
            ObjectNode snapshot=report.withObject("inputSnapshot");
            ObjectNode input=(ObjectNode)SrppJcs.parseStrict(snapshot.path("inputBundleJcs").asText());
            ObjectNode policy=input.withObject("/sources/policy");
            ObjectNode model=(ObjectNode)SrppJcs.parseStrict(policy.path("rawModelBytes").asText());
            var config=model.withObject("/execution_policy/cathay_us_funding_planning").put("enabled",true);
            config.remove(List.of("settlement_currency","report_candidates_are_reservations"));
            if(!"legacy".equals(mode))config.put("settlement_currency","TWD").put("report_candidates_are_reservations","reserve".equals(mode));
            if("wrongType".equals(mode))config.put("report_candidates_are_reservations","false");
            String modelHash=SrppJcs.sha256Hex(model.toString());
            var manifest=JsonNodeFactory.instance.objectNode();
            manifest.putObject("files").put("assumptions/model_inputs.json",modelHash);
            String bundle=SrppJcs.hash(manifest);manifest.put("POLICY_BUNDLE_SHA256",bundle);
            policy.put("bundleHash",bundle).put("rawModelBytes",model.toString()).put("rawManifestBytes",manifest.toString());
            var revision=report.withObject("authorityRevision").put("modelInputsSha256",modelHash)
                    .put("policyManifestSha256",SrppJcs.sha256Hex(manifest.toString()));
            input.set("authority",revision);
            snapshot.withObject("/sourceVector/policy").put("sha256",SrppJcs.hash(policy));
            snapshot.put("inputBundleJcs",SrppJcs.canonicalize(input)).put("inputSnapshotSha256",SrppJcs.hash(input));
            report.withObject("identity").put("policyBundleSha256",bundle);
            report.remove("contentSha256");report.put("contentSha256",SrppJcs.hash(report));
            String content=SrppJcs.canonicalize(report);
            var ref=SrppReportReservationCacheTest.refForBody(content);
            var reports=mock(SrppReportRepository.class);
            doAnswer(call->{java.util.function.Consumer<SrppReportRepository.ReservationRef> visitor=call.getArgument(3);visitor.accept(ref);return null;})
                    .when(reports).visitUnlinkedReportReservationMetadata(eq(7L),any(),any(),any());
            when(reports.reservationBody(ref)).thenReturn(Optional.of(content));
            var capture=new SrppReportReservationCapture(mock(SrppDecisionRepository.class),reports);
            var rows=capture.readUsReportSource(7,DATE,"e".repeat(64)).path("rows");
            assertThat(rows).anySatisfy(row->assertThat(row.path("moduleId").asText()).isEqualTo("BOND_D130_D195"));
            List<String> named=new ArrayList<>();
            for(var row:rows)if("STRATEGIC_BUY_GATES".equals(row.path("moduleId").asText()))
                named.add(row.path("symbol").asText()+":"+row.path("strategy").asText());
            if("twd".equals(mode))assertThat(named).containsExactly("0050:"+SrppReportMediumDipCalculator.PLAN_STRATEGY);
            else assertThat(named).as(mode).hasSize(4);
        }
    }
    static SrppDecisionRepository.Run legacyRun(boolean feeAvailable){
        UUID id=UUID.randomUUID();LocalDate date=DATE.minusWeeks(2);ObjectNode input=JsonNodeFactory.instance.objectNode().put("ownerUserId",7).put("tradingDate",date.toString()).put("slot","09:05");ObjectNode policy=input.putObject("sources").putObject("policy").put("bundleHash","a".repeat(64));if(feeAvailable)policy.putObject("typedPolicy").put("feeRate","0.001425");String inputJcs=SrppJcs.canonicalize(input),inputHash=SrppJcs.sha256Hex(inputJcs);
        ObjectNode content=JsonNodeFactory.instance.objectNode().put("status","FINAL").put("decisionRunId",id.toString());content.putObject("identity").put("ownerUserId",7).put("tradingDate",date.toString()).put("slot","09:05").put("policyBundleSha256","a".repeat(64)).put("swaggerSha256","c".repeat(64));content.putObject("inputSnapshot").put("inputBundleJcs",inputJcs).put("inputSnapshotSha256",inputHash);content.putObject("decision").putArray("candidates").addObject().put("status","ACTIONABLE_FOR_REPORT").put("symbol","00719B").put("strategy","STRATEGIC_FUBON").put("action","BUY").put("lots",1).put("amountTwd","10000");String contentHash=SrppJcs.hash(content);content.put("decisionContentSha256",contentHash);
        return new SrppDecisionRepository.Run(id,7,date,"09:05","a".repeat(64),"c".repeat(64),inputJcs,inputHash,SrppJcs.canonicalize(content),contentHash,Instant.EPOCH,Instant.EPOCH);
    }
}
