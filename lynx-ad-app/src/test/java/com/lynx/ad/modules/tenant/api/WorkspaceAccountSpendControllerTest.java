package com.lynx.ad.modules.tenant.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.delivery.application.PlanStatisticsService;
import com.lynx.ad.modules.delivery.infrastructure.persistence.BindingUsageStore;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WorkspaceAccountSpendControllerTest {
    private final WorkspaceAccess access=mock(WorkspaceAccess.class);
    private final PlanStatisticsService statistics=mock(PlanStatisticsService.class);
    private final WorkspaceAccountSpendController controller=new WorkspaceAccountSpendController(access,statistics);

    @Test void otherMemberCannotTriggerAnyReportWithoutAccountScope() {
        var actor=new WorkspaceAccess.Membership("self","team","self",MemberRole.MEMBER,1);
        when(access.current()).thenReturn(actor);
        when(access.requireAccountSummary(actor,"other-binding")).thenThrow(new BizException(403,"forbidden"));
        assertThrows(BizException.class,()->controller.spend("other-binding","2026-01-01","2026-01-01"));
        verifyNoInteractions(statistics);
    }

    @Test void managerSeesVerifiedArchivedCostAndNoProviderRefresh() {
        var actor=new WorkspaceAccess.Membership("admin","team","admin",MemberRole.ADMIN,1);
        var binding=new WorkspaceAccess.ReportBinding("another-user",2,"ACTIVE");
        var window=new BindingUsageStore.Window("binding",Instant.EPOCH,null,true,true);
        when(access.current()).thenReturn(actor);
        when(access.requireAccountSummary(actor,"binding")).thenReturn(binding);
        var report=new PlanStatisticsService.Snapshot(Map.of("plan",
                new PlanStatisticsService.Metrics(new BigDecimal("1.25"),null,null,null)),Instant.EPOCH,Set.of(),true,"仅有部分同步数据");
        when(statistics.accountSummaryArchive(eq(new TenantId("team")),eq("binding"),any()))
                .thenReturn(new PlanStatisticsService.ArchivedBinding(window,report));
        var response=controller.spend("binding","2026-01-01","2026-01-01");
        assertEquals(new BigDecimal("1.25"),response.getBody().data().cost());
        assertEquals("仅有部分同步数据",response.getBody().data().warning());
        assertEquals("no-store",response.getHeaders().getCacheControl());
        verify(statistics,never()).report(any(),anyString(),any(),anyBoolean());
        verify(statistics,never()).usageWindow(any(),anyString());
    }

    @Test void bindingVersionChangeDiscardsInFlightResult() {
        var actor=new WorkspaceAccess.Membership("owner","team","owner",MemberRole.OWNER,1);
        when(access.current()).thenReturn(actor);
        when(access.requireAccountSummary(actor,"binding")).thenReturn(
                new WorkspaceAccess.ReportBinding("owner",1,"ACTIVE"),
                new WorkspaceAccess.ReportBinding("another-user",2,"ACTIVE"));
        assertThrows(BizException.class,()->controller.spend("binding","2026-01-01","2026-01-01"));
    }
}
