package com.steven.assets.service.srpp.report;
import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.service.srpp.decision.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class D238FubonOverlayTest {
 DecisionInputCapturePort.Frozen original(boolean enabled) throws Exception {var f=SrppReportFixtures.qualified("09:05",SrppReportFixtures.AT,false);var input=f.input();var model=JsonNodeFactory.instance.objectNode();model.putObject("execution_policy").putObject("self_managed_funding_d238").put("enabled",enabled).put("d218_stage_budget_required",false);input.withObject("sources").withObject("policy").put("rawModelBytes",model.toString());return new DecisionInputCapturePort.Frozen(f.facts(),input,f.sourceVector(),f.assetSnapshotId(),f.assetGeneratedAt());}
 SrppReportFubonCapturePort.Capture active(DecisionInputCapturePort.Frozen f){var s=JsonNodeFactory.instance.objectNode().put("ownerUserId",7).put("tradingDate",f.facts().date().toString()).put("activeCount",1);s.putArray("orders");return new SrppReportFubonCapturePort.Capture(s,true);}
 @Test void d238KeepsOriginalBudgetButBlocksOtherSymbolsAndDoesNotForgePendingSource() throws Exception {var f=original(true);var r=SrppReportFubonOverlay.apply(f,active(f));assertThat(r.facts().budget()).isEqualTo(f.facts().budget());assertThat(r.facts().symbols().get("00865B").pending().reason()).isEqualTo("D238_SELF_MANAGED_PENDING");assertThat(r.facts().symbols().get("00719B").pending().verified()).isFalse();assertThat(r.sourceVector().path("pending:00865B").path("validation").asText()).isEqualTo("UNAVAILABLE");assertThat(r.input().path("sources").path("pending:00865B").path("status").asText()).isEqualTo("UNAVAILABLE");}
 @Test void oldPolicyStillBlocksWholeBudget() throws Exception {var f=original(false);var r=SrppReportFubonOverlay.apply(f,active(f));assertThat(r.facts().budget().verified()).isFalse();assertThat(r.facts().symbols().get("00865B").pending().verified()).isFalse();}
}
