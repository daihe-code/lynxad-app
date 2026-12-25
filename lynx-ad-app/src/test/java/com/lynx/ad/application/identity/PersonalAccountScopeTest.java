package com.lynx.ad.application.identity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.billing.application.*;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.*;
import com.lynx.ad.modules.tenant.application.*;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

class PersonalAccountScopeTest {
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void deniesOldOwnersAndMembersEvenWhenTheirSessionStillExists(String mode) throws Exception {
        var jdbc = new AccountSystemPersistenceTest().fixture(mode).jdbc();
        var access=new com.lynx.ad.modules.tenant.application.WorkspaceAccess(jdbc);
        var owner=access.member("a","a");
        access.requirePersonal(owner);
        jdbc.update("UPDATE sys_tenant SET workspace_kind='TEAM' WHERE id='a'");
        assertThrows(com.lynx.ad.common.exception.BizException.class,()->access.requirePersonal(owner));
        jdbc.update("UPDATE sys_tenant SET workspace_kind=NULL WHERE id='a'");
        jdbc.update("INSERT INTO billing_subscription VALUES('a','E2')");
        assertThrows(com.lynx.ad.common.exception.BizException.class,()->access.requirePersonal(owner));
        jdbc.update("DELETE FROM billing_subscription");
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status) VALUES('a','b','OWNER','second','ACTIVE')");
        assertThrows(com.lynx.ad.common.exception.BizException.class,()->access.requirePersonal(owner));
        jdbc.update("DELETE FROM tenant_member WHERE membership_id='second'");
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status) VALUES('a','b','MEMBER','old','DISABLED')");
        assertThrows(com.lynx.ad.common.exception.BizException.class,()->access.requirePersonal(owner));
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
        when(contracts.activeSku(active)).thenReturn(ContractCatalog.find(PlanCode.P2));

        assertEquals(10,service.adAccountLimit(active));
        assertEquals(0,service.adAccountLimit(expired));
        verify(repo,never()).save(any());
        verify(contracts,never()).activeSku(expired);
    }

    @Test
    void preservesConfiguredLegacyPlanLimits() {
        var repo = mock(SubscriptionRepository.class);
        var plans = mock(PlanRepository.class);
        var plan = mock(BillingPlan.class);
        var service = new EntitlementQueryService(new SubscriptionSupport(repo),mock(BillingTrialService.class),plans);
        var tenant = new TenantId("legacy");
        var now = Instant.now();
        when(repo.findByTenant(tenant)).thenReturn(Optional.of(new Subscription(tenant,PlanCode.PROFESSIONAL,
                SubStatus.ACTIVE,now.minusSeconds(60),now.plusSeconds(60),false,null,0,null,now)));
        when(plans.findByCode(PlanCode.PROFESSIONAL)).thenReturn(Optional.of(plan));
        when(plan.adAccountLimit()).thenReturn(2);
        assertEquals(2,service.adAccountLimit(tenant));
        verify(repo,never()).save(any());
    }

    private Subscription subscription(TenantId id, Instant start, Instant end) {
        return new Subscription(id,PlanCode.P2,SubStatus.ACTIVE,start,end,false,null,0,null,start);
    }
}
