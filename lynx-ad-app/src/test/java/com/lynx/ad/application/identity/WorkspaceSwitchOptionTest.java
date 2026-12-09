package com.lynx.ad.application.identity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.billing.application.*;
import com.lynx.ad.modules.billing.application.EntitlementQueryService.WorkspacePlan;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.*;
import com.lynx.ad.modules.tenant.application.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

class WorkspaceSwitchOptionTest {
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void returnsPlanAndTeamCapacityOnlyForAccessibleMemberships(String mode) throws Exception {
        var jdbc = new AccountSystemPersistenceTest().fixture(mode).jdbc();
        jdbc.execute("ALTER TABLE sys_tenant ADD COLUMN workspace_kind VARCHAR(16)");
        jdbc.execute("CREATE TABLE billing_subscription(tenant_id VARCHAR(36), plan_code VARCHAR(32))");
        jdbc.update("UPDATE sys_tenant SET workspace_kind='TEAM' WHERE id='b'");
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status) VALUES('b','a','ADMIN','team-member','ACTIVE')");
        jdbc.update("INSERT INTO sys_tenant(id,name,status) VALUES('c','Hidden','ACTIVE'),('d','Disabled','INACTIVE')");
        jdbc.update("""
                INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status)
                VALUES('c','a','MEMBER','disabled-member','DISABLED'),('d','a','OWNER','inactive-service','ACTIVE')
                """);

        var entitlements = mock(EntitlementQueryService.class);
        when(entitlements.workspacePlan(new TenantId("a"))).thenReturn(new WorkspacePlan("个人专业版",2,0));
        when(entitlements.workspacePlan(new TenantId("b"))).thenReturn(new WorkspacePlan("团队高阶版",10,4));
        var query = new WorkspaceQueryService(jdbc,null,null,null,null,null,entitlements,null);
        ReflectionTestUtils.setField(query,"teams",new WorkspaceTeamIdentity(jdbc,mock(WorkspaceFoundation.class)));

        assertEquals(List.of("a","b"),query.list("a").stream().map(WorkspaceQueryService.Workspace::tenantId).toList());
        verifyNoInteractions(entitlements);
        var rows = query.switchOptions("a");
        assertEquals(2,rows.size());
        var personal = rows.getFirst();
        assertFalse(personal.isTeam());
        assertEquals("个人专业版",personal.displayPlanName());
        assertEquals(1,personal.memberLimit());
        assertEquals(2,personal.accountLimit());
        var team = rows.getLast();
        assertTrue(team.isTeam());
        assertEquals("ADMIN",team.role());
        assertEquals("团队高阶版",team.displayPlanName());
        assertEquals(5,team.memberLimit());
        assertEquals(10,team.accountLimit());
        verify(entitlements,never()).workspacePlan(new TenantId("c"));
        verify(entitlements,never()).workspacePlan(new TenantId("d"));
    }

    @Test
    void showsEffectiveContractLimitsAndNeverSettlesExpiredBillingWhileListing() {
        var repo = mock(SubscriptionRepository.class);
        var plans = mock(PlanRepository.class);
        var contracts = mock(PlanContractService.class);
        var service = new EntitlementQueryService(new SubscriptionSupport(repo),mock(BillingTrialService.class),plans);
        ReflectionTestUtils.setField(service,"contracts",contracts);
        var active = new TenantId("active");
        var expired = new TenantId("expired");
        var now=Instant.now();
        when(repo.findByTenant(active)).thenReturn(Optional.of(subscription(active,now.minusSeconds(60),now.plusSeconds(60))));
        when(repo.findByTenant(expired)).thenReturn(Optional.of(subscription(expired,now.minusSeconds(120),now.minusSeconds(60))));
        when(contracts.activeSku(active)).thenReturn(ContractCatalog.find(PlanCode.E2));

        assertEquals(new WorkspacePlan("团队高阶版",10,4),service.workspacePlan(active));
        assertEquals(new WorkspacePlan("无有效套餐",0,0),service.workspacePlan(expired));
        verify(repo,never()).save(any());
        verify(contracts,never()).activeSku(expired);
    }

    @Test
    void preservesConfiguredLegacyPlanLimits() {
        var repo = mock(SubscriptionRepository.class);
        var plans = mock(PlanRepository.class);
        var pricing = mock(WorkspacePricing.class);
        var plan = mock(BillingPlan.class);
        var service = new EntitlementQueryService(new SubscriptionSupport(repo),mock(BillingTrialService.class),plans);
        service.workspacePricing(pricing);
        var tenant = new TenantId("legacy");
        var now = Instant.now();
        when(repo.findByTenant(tenant)).thenReturn(Optional.of(new Subscription(tenant,PlanCode.PROFESSIONAL,
                SubStatus.ACTIVE,now.minusSeconds(60),now.plusSeconds(60),false,null,0,null,now)));
        when(plans.findByCode(PlanCode.PROFESSIONAL)).thenReturn(Optional.of(plan));
        when(plan.adAccountLimit()).thenReturn(2);
        when(pricing.seats("PROFESSIONAL")).thenReturn(4);
        assertEquals(new WorkspacePlan("专业版",2,4),service.workspacePlan(tenant));
        verify(repo,never()).save(any());
    }

    private Subscription subscription(TenantId id, Instant start, Instant end) {
        return new Subscription(id,PlanCode.E2,SubStatus.ACTIVE,start,end,false,null,0,null,start);
    }
}
