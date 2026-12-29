package com.lynx.ad.application.identity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.*;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.*;
import com.lynx.ad.modules.tenant.application.*;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    @ParameterizedTest
    @CsvSource({"PostgreSQL,BASIC,1,P1,5", "PostgreSQL,PROFESSIONAL,3,P2,10", "PostgreSQL,FLAGSHIP,10,P3,20",
                "MySQL,BASIC,1,P1,5", "MySQL,PROFESSIONAL,3,P2,10", "MySQL,FLAGSHIP,10,P3,20"})
    void legacyOverviewAndBindingUseTheSameCapacityAsTheCurrentTier(
            String mode, PlanCode legacy, int oldLimit, PlanCode tier, int expected) throws Exception {
        var accounts = new AccountSystemPersistenceTest();
        var f = accounts.fixture(mode);
        var tenant = new TenantId("a");
        var now = Instant.now();
        var repo = mock(SubscriptionRepository.class);
        var sub = new Subscription(tenant,legacy,SubStatus.ACTIVE,now.minusSeconds(60),now.plusSeconds(600),
                false,"MOCK",79900,null,now);
        when(repo.findByTenant(tenant)).thenReturn(Optional.of(sub));
        var plans = mock(PlanRepository.class);
        var plan = new BillingPlan(legacy,legacy.displayName(),79900,oldLimit,1,
                java.util.List.of(oldLimit+" 个广告账户","原有权益"),"");
        when(plans.findByCode(legacy)).thenReturn(Optional.of(plan));
        when(plans.findAll()).thenReturn(java.util.List.of(plan));
        var support = new SubscriptionSupport(repo);
        var service = new EntitlementQueryService(support,null,plans);
        ReflectionTestUtils.setField(f.bindings(),"entitlements",service);
        var access = spy(new WorkspaceAccess(f.jdbc()));
        doReturn(access.member("a","a")).when(access).current();
        var overview = new WorkspaceQueryService(f.jdbc(),access,new WorkspaceFoundation(f.jdbc()),service,f.points());
        ReflectionTestUtils.setField(overview,"bindingRegistry",f.bindings());
        var query = new SubscriptionQueryService(plans,null,null,repo,support,null,null,new WorkspacePricing());
        var item = query.listPlans(tenant).items().getFirst();
        assertEquals(expected, ContractCatalog.find(tier).accounts());
        assertEquals(expected, item.adAccountLimit());
        assertEquals(java.util.List.of(expected+" 个广告账户","原有权益","商品组合推荐（可跳过）"),item.benefits());
        assertEquals(expected, service.requireAuthorization(tenant));
        for(int i=1;i<=expected;i++) {
            accounts.bind(f,"a","slot"+i,"ad"+i,"ACTIVE","a","grant"+i);
            if(i==1) {
                var data=overview.overview();
                assertEquals(1,data.get("accountsUsed"));
                assertEquals(expected,data.get("accountLimit"));
            }
        }
        accounts.bind(f,"a","slot1","ad1","ACTIVE","a","renewal");
        assertEquals(1206,assertThrows(BizException.class,()->accounts.bind(
                f,"a","extra","overflow","ACTIVE","a","extra-grant")).code());
        assertEquals(expected,overview.overview().get("accountsUsed"));
        verify(repo,never()).save(any());
    }

    @Test
    void doesNotReduceAHigherExistingLimit() {
        var repo = mock(SubscriptionRepository.class);
        var plans = mock(PlanRepository.class);
        var plan = mock(BillingPlan.class);
        var service = new EntitlementQueryService(new SubscriptionSupport(repo),mock(BillingTrialService.class),plans);
        var tenant = new TenantId("legacy");
        var now = Instant.now();
        when(repo.findByTenant(tenant)).thenReturn(Optional.of(new Subscription(tenant,PlanCode.PROFESSIONAL,
                SubStatus.ACTIVE,now.minusSeconds(60),now.plusSeconds(60),false,null,0,null,now)));
        when(plans.findByCode(PlanCode.PROFESSIONAL)).thenReturn(Optional.of(plan));
        when(plan.adAccountLimit()).thenReturn(12);
        assertEquals(12,service.adAccountLimit(tenant));
        verify(repo,never()).save(any());
    }

    private Subscription subscription(TenantId id, Instant start, Instant end) {
        return new Subscription(id,PlanCode.P2,SubStatus.ACTIVE,start,end,false,null,0,null,start);
    }
}
