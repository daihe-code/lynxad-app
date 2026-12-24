package com.lynx.ad.modules.agentops.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.agentops.infrastructure.*;
import com.lynx.ad.modules.identity.domain.port.OauthAccountRepository;
import org.junit.jupiter.api.Test;

class OptimizationRuleDetailsTest {
    @Test void ownershipIsCheckedBeforeAnyMetricsOrWorkHistoryRead(){
        var monitor=mock(OptimizationMonitoringService.class);var journal=mock(OptimizationAutomationStore.class);var metrics=mock(OptimizationRuleMetricsStore.class);var accounts=mock(OauthAccountRepository.class);
        var tenant=new TenantId("foreign");var id=new PlanId("plan");when(monitor.rulesView(tenant,id)).thenThrow(new BizException(1405,"计划不存在"));
        assertThrows(BizException.class,()->new OptimizationRuleDetailsService(monitor,journal,metrics,accounts).details(tenant,id,false,"ALL",7,1,20));
        verifyNoInteractions(journal,metrics,accounts);
    }
    @Test void aFailedSummaryStaysUnknownAndDoesNotHideOtherSectionsOrGrantWrites(){
        var monitor=mock(OptimizationMonitoringService.class);
        var journal=mock(OptimizationAutomationStore.class);
        var metrics=mock(OptimizationRuleMetricsStore.class);
        var accounts=mock(OauthAccountRepository.class);
        var tenant=new TenantId("tenant");var id=new PlanId("plan");
        var view=mock(OptimizationMonitoringService.View.class);
        when(view.policy()).thenReturn(OptimizationPolicy.defaults());
        when(view.accountId()).thenReturn("acct");
        when(monitor.rulesView(tenant,id)).thenReturn(view);
        when(journal.ruleSummary("tenant","plan",true)).thenThrow(new org.springframework.dao.DataRetrievalFailureException("unavailable"));
        when(metrics.seconds("tenant","plan",true)).thenReturn(60L);
        when(metrics.breakdown("tenant","plan",true)).thenReturn(java.util.List.of(
            new OptimizationRuleMetricsStore.Day("2026-12-23",60,null,8726)));
        var snapshot=new OptimizationRuleDetailsService(monitor,journal,metrics,accounts).details(tenant,id,true,"ALL",7,1,20);
        assertNull(snapshot.summary());
        assertEquals(60L,snapshot.effectiveSeconds());
        assertEquals(8726L,snapshot.monitoredSeconds());
        assertEquals(java.util.List.of("成效统计"),snapshot.unreadable());
        assertFalse(snapshot.operations().configure());
        assertFalse(snapshot.operations().decide());
        verify(journal).ruleHistory("tenant","plan","ALL",7,1,20);
    }

    @Test void oldNoticeDoesNotHideConcurrentServiceAndAccountRestrictions(){
        var monitor=mock(OptimizationMonitoringService.class);
        var tenant=new TenantId("tenant");var id=new PlanId("plan");
        var view=mock(OptimizationMonitoringService.View.class);
        when(view.policy()).thenReturn(OptimizationPolicy.defaults());
        when(view.accountId()).thenReturn("acct");
        when(view.holdReason()).thenReturn(OptimizationStore.SERVICE_HOLD);
        when(view.available()).thenReturn(true);
        when(monitor.rulesView(tenant,id)).thenReturn(view);
        var service=new OptimizationRuleDetailsService(monitor,mock(OptimizationAutomationStore.class),
            mock(OptimizationRuleMetricsStore.class),mock(OauthAccountRepository.class));
        var details=service.details(tenant,id,false,"KEY",30,1,20);
        assertTrue(details.limitations().containsAll(java.util.List.of("服务已停止","授权不可用")));
        assertFalse(details.operations().decide());
        assertFalse(details.operations().manage());
        assertTrue(details.actions().isEmpty());
    }

    @Test void aTransferredPlanRetainsConfigurationRightsButCannotDispatchAsAnActivePlan(){
        var monitor=mock(OptimizationMonitoringService.class);
        var tenant=new TenantId("tenant");var id=new PlanId("plan");
        var view=mock(OptimizationMonitoringService.View.class);
        when(view.policy()).thenReturn(OptimizationPolicy.defaults());
        when(view.accountId()).thenReturn("acct");
        when(view.qcStatus()).thenReturn("TRANSFER_ARCHIVED");
        when(view.available()).thenReturn(true);
        when(monitor.rulesView(tenant,id)).thenReturn(view);
        when(monitor.canManageRules(tenant,id)).thenReturn(true);
        var service=new OptimizationRuleDetailsService(monitor,mock(OptimizationAutomationStore.class),
            mock(OptimizationRuleMetricsStore.class),mock(OauthAccountRepository.class));
        var snapshot=service.details(tenant,id,false,"KEY",7,1,20);
        assertTrue(snapshot.operations().configure());
        assertFalse(snapshot.operations().decide());
        when(view.unavailableReason()).thenReturn("计划已结束");
        assertFalse(service.details(tenant,id,false,"KEY",7,1,20).operations().manage());
    }
}
