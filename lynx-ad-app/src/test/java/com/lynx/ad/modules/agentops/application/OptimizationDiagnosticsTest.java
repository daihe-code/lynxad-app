package com.lynx.ad.modules.agentops.application;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;
import java.time.*;
import org.junit.jupiter.api.Test;

class OptimizationDiagnosticsTest {
    final ObjectMapper json=new ObjectMapper();
    final OptimizationRulesTest fixture=new OptimizationRulesTest();
    MonitoringStrategy.Parameters approved(){var s=MonitoringStrategy.Parameters.shadow();return new MonitoringStrategy.Parameters("approved-test",true,3,60,s.minSpend(),s.minImpressions(),s.minClicks(),s.minOrders(),s.declineRatio(),3,72,true);}
    ObjectNode report(String net){
        var d=fixture.data("120",net);fixture.mature(d,net);
        d.putObject("metric_fields").put("netGmv","net_pay_order_gmv");
        var context=d.putObject("diagnostic_context").put("complete",true).put("ledger_verified",false).put("budget_constrained",false);context.putArray("entities");
        var observations=(ArrayNode)d.path("observations");var old=observations.deepCopy();
        for(var row:old){var v=(ObjectNode)row;v.put("window_start",OffsetDateTime.parse(v.path("window_start").asText()).minusDays(1).toString());v.put("window_end",OffsetDateTime.parse(v.path("window_end").asText()).minusDays(1).toString());((ObjectNode)v.path("metrics")).put("net_revenue","200");observations.add(v);}
        for(var row:observations)((ObjectNode)row.path("metrics")).put("impressions","1000").put("clicks",row.path("window_start").asText().startsWith("2026-11-04")?"100":"30").put("orders","10");
        return d;
    }
    JsonNode evaluate(ObjectNode d,MonitoringStrategy.Parameters p)throws Exception{
        var previous=fixture.matureDelivery(d);
        return OptimizationRulesEvaluator.evaluate(json.writeValueAsString(d),previous,fixture.policy("CONFIRM"),p);
    }
    @Test void materialSuggestionsRequireMatureDeliveryAndEnoughTrafficInBothComparisonWindows() throws Exception {
        var input=report("240");
        for(var row:input.path("observations"))((ObjectNode)row.path("metrics")).put("clicks","100").put("net_revenue","240");
        var days=((ArrayNode)input.path("diagnostic_context").path("entities")).addObject()
            .put("kind","MATERIAL").put("eligible",true).put("id","1234").put("product_id","111").put("material_type","VIDEO").putArray("days");
        for(int day=1;day<=4;day++)days.addObject().put("date","2026-11-0"+day).putObject("metrics")
            .put("spend","60").put("net_revenue","300").put("impressions","1000").put("clicks","20").put("orders","2");
        assertFalse(evaluate(input,approved()).path("recommendations").toString().contains("GROWTH_CREATIVE"));
        for(var day:days)((ObjectNode)day.path("metrics")).put("clicks","50");
        assertTrue(evaluate(input,approved()).path("recommendations").toString().contains("GROWTH_CREATIVE"));
        assertFalse(OptimizationRulesEvaluator.evaluate(json.writeValueAsString(input),null,fixture.policy("CONFIRM"),approved())
            .path("recommendations").toString().contains("GROWTH_CREATIVE"));
    }
    @Test void candidateStrategyCannotCreateMerchantRoiAdviceOrEffectiveBusinessTime()throws Exception{
        var r=evaluate(report("100"),MonitoringStrategy.Parameters.shadow());assertFalse(r.path("business_ready").asBoolean());assertFalse(r.path("recommendations").toString().contains("ROI_PROTECTION"));assertFalse(r.path("recommendations").toString().contains("E4-"));assertTrue(r.path("diagnostics").size()>0);for(var f:r.path("diagnostics"))assertTrue(f.path("shadow").asBoolean());
    }
    @Test void approvedDiagnosticsExposeSameObjectEvidenceAndKeepPaidGrowthRestricted()throws Exception{
        var r=evaluate(report("100"),approved());assertTrue(r.path("diagnostics").toString().contains("E4-04"));assertTrue(r.path("diagnostics_ready").asBoolean());assertFalse(r.path("business_ready").asBoolean());assertFalse(r.path("recommendations").toString().contains("GROWTH_BUDGET"));assertTrue(r.path("recommendations").get(0).path("requires_confirmation").asBoolean());assertFalse(r.path("recommendations").get(0).path("execution_allowed").asBoolean());
    }
    @Test void highRoiDoesNotInventBudgetBottleneck()throws Exception{var d=report("240");for(var row:d.path("observations"))((ObjectNode)row.path("metrics")).put("clicks","100");var r=evaluate(d,approved());assertFalse(r.path("recommendations").toString().contains("GROWTH_BUDGET"));}
    @Test void confirmedBudgetConstraintProducesAnAdvisoryUntilTheLedgerIsVerified() throws Exception {
        var data=report("240").put("platform_status","PRE_OFFLINE_BUDGET").put("daily_budget","500");
        for(var row:data.path("observations"))((ObjectNode)row.path("metrics")).put("clicks","100");
        var context=(ObjectNode)data.path("diagnostic_context");
        context.put("budget_constrained",true).put("headroom","80").put("addition_committed","150");
        var advisory=evaluate(data,approved()).path("recommendations");
        assertEquals(1,advisory.size());
        assertEquals("BUDGET_CONSTRAINT",advisory.get(0).path("type").asText());
        assertFalse(advisory.get(0).has("action"));

        context.put("ledger_verified",true);
        var recommendations=evaluate(data,approved()).path("recommendations");
        assertEquals(1,recommendations.size());
        var proposal=recommendations.get(0);
        assertEquals("GROWTH_BUDGET",proposal.path("type").asText());
        assertEquals("550.00",proposal.path("action").path("target").asText());
        assertTrue(proposal.path("requires_confirmation").asBoolean());
        assertFalse(proposal.path("execution_allowed").asBoolean());
    }
    @Test void zeroKnownNetIsDifferentFromMissingNet()throws Exception{
        var known=evaluate(report("0"),approved());assertTrue(known.path("diagnostics").toString().contains("E4-03"));
        var missing=report("0");for(var row:missing.path("observations"))((ObjectNode)row.path("metrics")).remove("net_revenue");var r=evaluate(missing,approved());assertFalse(r.path("diagnostics").toString().contains("E4-03"));assertFalse(r.path("diagnostics_ready").asBoolean());
    }
    @Test void missingHourOrNegativeCorrectionCannotBecomeMatureEvidence()throws Exception{
        for(String mode:new String[]{"gap","negative"}){var d=report("100");var row=(ObjectNode)d.path("observations").get(1);if(mode.equals("gap"))row.put("window_start","2026-11-05T10:00:00+08:00");else((ObjectNode)row.path("metrics")).put("spend","-1");var r=evaluate(d,approved());assertFalse(r.path("diagnostics_ready").asBoolean());assertFalse(r.has("actual_net_roi"));}
    }
    @Test void spendAccelerationStillCreatesALeadWithNoRevenue()throws Exception{
        JsonNode previous=null;for(int minute=0;minute<=5;minute++){var d=fixture.data(String.valueOf(minute*22),null).put("observed_at",fixture.now.minusMinutes(5-minute).toString());previous=OptimizationRulesEvaluator.evaluate(json.writeValueAsString(d),previous,fixture.policy("CONFIRM"),approved());}
        assertTrue(previous.path("recommendations").toString().contains("RUNAWAY_CHECK"));assertFalse(previous.path("recommendations").toString().contains("RUNAWAY_RISK"));
    }
    @Test void strategyConfigRejectsUnapprovedRiskModelAndOutOfBoundsValues(){
        assertThrows(IllegalArgumentException.class,()->new MonitoringStrategy(json,"{bad"));
        var s=MonitoringStrategy.Parameters.shadow();assertThrows(IllegalArgumentException.class,()->new MonitoringStrategy.Parameters("test",false,3,60,BigDecimal.TEN,1000,50,3,s.declineRatio(),3,72,true));
    }
    @Test void completeLowSampleWindowsCountOnlyAsObservation() throws Exception {
        var d=report("0");
        ((ObjectNode)d.path("diagnostic_context")).put("ledger_verified",true);
        for(var row:d.path("observations"))((ObjectNode)row.path("metrics")).put("spend","1").put("orders","0");
        var previous=fixture.matureDelivery(d);
        var history=previous.putArray("rule_samples");
        for(int m=5;m>0;m--)history.addObject().put("at",fixture.now.minusMinutes(m).toString()).put("spend",120-m);
        var observation=OptimizationRulesEvaluator.evaluate(json.writeValueAsString(d),previous,fixture.policy("CONFIRM"),approved());
        assertTrue(observation.path("short_window_ready").asBoolean());
        assertTrue(observation.path("effective_monitoring").asBoolean());
        assertFalse(observation.path("growth_ready").asBoolean());
        assertFalse(observation.path("diagnostics_ready").asBoolean());
        assertFalse(observation.path("recommendations").toString().contains("ROI_PROTECTION"));
        ((ObjectNode)d.path("diagnostic_context")).put("ledger_verified",false);
        var limited=OptimizationRulesEvaluator.evaluate(json.writeValueAsString(d),previous,fixture.policy("CONFIRM"),approved());
        assertFalse(limited.path("effective_monitoring").asBoolean());
    }
}
