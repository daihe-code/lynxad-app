package com.lynx.ad.modules.delivery.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.modules.delivery.domain.model.PlanStatisticsRange;
import com.lynx.ad.modules.delivery.domain.port.AdManagementPort;
import com.lynx.ad.modules.delivery.infrastructure.persistence.BindingUsageStore;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import com.lynx.ad.modules.identity.application.QianchuanCredentialFacade;
import com.lynx.ad.modules.identity.domain.model.*;
import com.lynx.ad.modules.identity.domain.port.OauthAccountRepository;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(classes=LynxAdApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BindingUsageAttributionIT extends AbstractContainerIT {
    private static final String ADVERTISER="701230001";
    private static final String PLAN="809001",ZERO="809002",UNSYNCED="809003";
    private static final String LIST="/api/v1/delivery/plans";
    private static final String WORKSPACE="/api/v1/tenant/workspaces/current";
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired OauthAccountRepository accounts;
    @Autowired AccountBindingRegistry bindings;
    @Autowired BindingUsageStore usage;
    @Autowired PlanStatisticsService statistics;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean AdManagementPort provider;
    @MockitoBean QianchuanCredentialFacade credentials;

    @Test void verifiedCrossTeamRebindSeparatesExportRowsAndDoesNotChangeExistingAds() throws Exception {
        var old=team("13900009801");var next=team("13900009802");
        var oldGrant=grant(old,Instant.now().minus(Duration.ofDays(15)));
        var newGrant=grant(next,Instant.now());
        var oldAccount=uuid();var newAccount=uuid();
        accounts.save(account(old,oldAccount,oldGrant.id,"ACTIVE"));
        var today=LocalDate.now(BindingUsageStore.ZONE);
        var prior=today.minusDays(5);var cutoffDay=prior.plusDays(1);var reboundDay=cutoffDay.plusDays(1);
        var cutoff=at(cutoffDay,10,30);var rebound=at(reboundDay,10,30);
        jdbc.update("UPDATE ad_account_binding SET usage_started_at=? WHERE id=?",ts(at(prior.minusDays(1),0,0)),oldAccount);
        String originalPlan=plan(old,oldAccount,PLAN);
        var active=usage.window(old.tenant,oldAccount);
        usage.rememberDay(old.tenant,active,prior,Map.of(PLAN,values(120)),at(cutoffDay,8,0));
        usage.rememberHours(old.tenant,active,List.of(
                new BindingUsageStore.Hour(PLAN,at(cutoffDay,9,0),values(20),at(cutoffDay,10,15)),
                new BindingUsageStore.Hour(PLAN,at(cutoffDay,10,0),values(99),at(cutoffDay,10,15))));
        assertEquals(1211,assertThrows(BizException.class,()->rebind(next,newAccount,newGrant)).code());
        var handoff=handoff(old,WORKSPACE+"/accounts/"+oldAccount+"/cross-team-handoff",
                Map.of("receivingTeamId",next.tenant.value())).path("id").asText();
        assertFalse(handoff.isBlank());
        var membership=jdbc.queryForObject("SELECT membership_id FROM tenant_member WHERE tenant_id=? AND user_id=?",
                String.class,next.tenant.value(),next.user.value());
        handoff(next,WORKSPACE+"/cross-team-handoffs/"+handoff+"/accept",Map.of("membershipId",membership));
        assertEquals("HANDOFF_PENDING",bindings.find(old.tenant.value(),oldAccount).orElseThrow().status());
        assertThrows(BizException.class,()->bindings.executionScope(old.tenant.value(),oldAccount,old.user.value()));
        linkHandoff(newGrant,oldAccount);
        assertEquals(1211,assertThrows(BizException.class,()->rebind(next,newAccount,newGrant)).code());
        // Age only the test timestamps, after exercising the real acceptance and protection checks.
        jdbc.update("UPDATE workspace_cross_team_handoff SET accepted_at=?,reusable_at=?,recipient_assigned_at=? WHERE id=?",
                ts(cutoff),ts(rebound),ts(cutoff),handoff);
        jdbc.update("UPDATE ad_account_binding SET usage_ended_at=?,reusable_at=?,requires_grant_after=? WHERE id=?",
                ts(cutoff),ts(rebound),ts(cutoff),oldAccount);
        var stale=grant(next,rebound.minusSeconds(60));
        linkHandoff(stale,oldAccount);
        assertEquals(1211,assertThrows(BizException.class,()->rebind(next,newAccount,stale)).code());
        assertEquals(1211,assertThrows(BizException.class,()->rebind(next,newAccount,grant(next,Instant.now()))).code());
        rebind(next,newAccount,newGrant);
        jdbc.update("UPDATE ad_account_binding SET usage_started_at=? WHERE id=?",ts(rebound),newAccount);
        assertEquals("COMPLETED",jdbc.queryForObject("SELECT status FROM workspace_cross_team_handoff WHERE id=?",String.class,handoff));
        assertEquals("RELEASED",bindings.find(old.tenant.value(),oldAccount).orElseThrow().status());
        assertEquals(next.user.value(),bindings.executionScope(next.tenant.value(),newAccount,next.user.value()).actorUserId());
        assertThrows(BizException.class,()->bindings.executionScope(old.tenant.value(),oldAccount,old.user.value()));
        assertEquals(cutoff,usage.window(old.tenant,oldAccount).endedAt());
        assertEquals(rebound,usage.window(next.tenant,newAccount).startedAt());

        String successorPlan=plan(next,newAccount,PLAN);plan(next,newAccount,ZERO);plan(next,newAccount,UNSYNCED);
        var credential=new Credential("test-only",new AdvertiserId(ADVERTISER),newAccount);
        when(credentials.getUsableCredential(next.tenant,new AccountId(newAccount))).thenReturn(credential);
        var full=reboundDay.plusDays(1);
        when(provider.report(eq(credential),any(LocalDate.class),any(LocalDate.class)))
                .thenAnswer(a->full.equals(a.getArgument(1))&&full.equals(a.getArgument(2))
                        ?List.of(row(PLAN,null,50),row(ZERO,null,0)):List.of());
        when(provider.planTrendReport(eq(credential),eq(reboundDay),eq(reboundDay),anyBoolean(),eq(false)))
                .thenReturn(new AdManagementPort.TrendReport(List.of(hour(PLAN,reboundDay,9,400),hour(PLAN,reboundDay,10,300),
                        hour(PLAN,reboundDay,11,30),hour(ZERO,reboundDay,11,0)),Map.of("cost","stat_cost"),"stat_time_hour",null));
        var fullRow=(com.fasterxml.jackson.databind.node.ObjectNode)row(PLAN,null,50);
        ((com.fasterxml.jackson.databind.node.ObjectNode)fullRow.path("dimensions")).put("stat_time_day",full.toString());
        when(provider.netReport(credential,full,full)).thenReturn(new AdManagementPort.MetricReport(List.of(fullRow),Map.of()));
        when(provider.planTrendReport(eq(credential),eq(full),eq(full),anyBoolean(),eq(true)))
                .thenReturn(new AdManagementPort.TrendReport(List.of(fullRow),Map.of("cost","stat_cost"),"stat_time_day",null));

        var original=list(old,prior,full,null);
        assertEquals(140,entry(original,PLAN).path("costYuan").intValue()); // 120 archived daily + 20 archived before the boundary.
        assertEquals(140,original.at("/summary/cost").intValue());
        assertEquals(oldAccount,entry(original,PLAN).path("accountId").asText());
        assertEquals(cutoff,Instant.parse(original.path("bindingPeriods").path(oldAccount).path("endedAt").asText()));
        assertFalse(entry(list(old,reboundDay,full,null),PLAN).hasNonNull("costYuan"));

        var received=list(next,prior,full,null);
        assertEquals(80,entry(received,PLAN).path("costYuan").intValue()); // 30 after handoff plus 50 on the next full day.
        assertEquals(0,entry(received,ZERO).path("costYuan").decimalValue().signum()); // A proved zero, not missing.
        assertFalse(entry(received,UNSYNCED).hasNonNull("costYuan"));
        assertEquals(rebound,Instant.parse(received.path("bindingPeriods").path(newAccount).path("startedAt").asText()));
        assertFalse(entry(list(next,prior,cutoffDay,null),PLAN).hasNonNull("costYuan"));
        assertEquals(0,list(next,prior,full,oldAccount).path("total").asInt());
        assertEquals(0,list(old,prior,full,newAccount).path("total").asInt());
        var legacy=request(old,"/api/v1/insight/reports?dim=account&from="+prior+"&to="+full);
        assertEquals(140,legacy.at("/data/0/cost").intValue());
        var historicDetail=request(old,LIST+"/"+originalPlan+"/insights/data?startDate="+prior+"&endDate="+full);
        assertEquals(140,historicDetail.at("/data/summary/cost").intValue());
        var newDetail=request(next,LIST+"/"+successorPlan+"/insights/data?startDate="+prior+"&endDate="+full);
        assertEquals(80,newDetail.at("/data/summary/cost").intValue());
        assertEquals(30,newDetail.at("/data/trend/0/metrics/cost").intValue());
        assertEquals(reboundDay.toString(),newDetail.at("/data/trend/0/time").asText());

        // The paginated export consumes the same authenticated query and includes the binding ID per row.
        var exportPage=list(next,prior,full,newAccount);
        assertEquals(received.path("bindingPeriods"),exportPage.path("bindingPeriods"));
        assertEquals(entry(received,PLAN).path("costYuan"),entry(exportPage,PLAN).path("costYuan"));
        assertEquals(1405,request(old,LIST+"/"+successorPlan).path("code").asInt());
        assertEquals("DELIVERING",jdbc.queryForObject("SELECT status FROM ad_plan WHERE id=?",String.class,originalPlan));
        assertEquals("DELIVERING",jdbc.queryForObject("SELECT status FROM ad_plan WHERE id=?",String.class,successorPlan));
        verify(provider,never()).report(eq(credential),eq(prior),any(LocalDate.class));
        verify(provider,never()).settings(any(),anyString(),any(),any(),any());
    }

    @Test void aDailyOnlyProviderCannotAssignAnOverlappingDayToTheRecipient() throws Exception {
        var f=team("13900009811");var grant=grant(f,Instant.now().minusSeconds(1));
        var id=uuid();accounts.save(account(f,id,grant.id,"ACTIVE","701230002"));
        var day=LocalDate.now(BindingUsageStore.ZONE).minusDays(1);
        jdbc.update("UPDATE ad_account_binding SET usage_started_at=? WHERE id=?",ts(at(day,14,37)),id);
        plan(f,id,PLAN);
        var cred=new Credential("test-only",new AdvertiserId("701230002"),id);
        when(credentials.getUsableCredential(f.tenant,new AccountId(id))).thenReturn(cred);
        when(provider.planTrendReport(cred,day,day,false,false)).thenReturn(new AdManagementPort.TrendReport(
                List.of(row(PLAN,day.toString(),999)),Map.of("cost","stat_cost"),"stat_time_day",null));
        var result=list(f,day,day,id);
        assertFalse(entry(result,PLAN).hasNonNull("costYuan"));
        assertFalse(result.path("summary").hasNonNull("cost"));
        verify(provider,never()).report(eq(cred),any(LocalDate.class),any(LocalDate.class));
    }

    @Test void completedSparseReportShowsZeroForAnOmittedPausedPlanButNotForMissingMetrics() throws Exception {
        var f=team("13900009841");var grant=grant(f,Instant.now().minusSeconds(1));var id=uuid();
        accounts.save(account(f,id,grant.id,"ACTIVE","701230005"));
        var day=LocalDate.now(BindingUsageStore.ZONE);
        jdbc.update("UPDATE ad_account_binding SET usage_started_at=? WHERE id=?",ts(at(day.minusDays(2),0,0)),id);
        plan(f,id,PLAN);
        var paused=plan(f,id,ZERO);
        jdbc.update("UPDATE ad_plan SET status='PAUSED' WHERE id=?",paused);
        plan(f,id,UNSYNCED);
        var cred=new Credential("test-only",new AdvertiserId("701230005"),id);
        when(credentials.getUsableCredential(f.tenant,new AccountId(id))).thenReturn(cred);
        var missing=json.createObjectNode();missing.putObject("dimensions").put("ad_id",UNSYNCED);
        missing.putObject("metrics").put("total_pay_order_count_for_roi2",0);
        when(provider.report(cred,day,day)).thenReturn(List.of(row(PLAN,null,52),missing));
        when(provider.report(cred,day.minusDays(1),day.minusDays(1))).thenReturn(List.of(row(ZERO,null,10)));

        var result=list(f,day,day,id);
        assertEquals(52,entry(result,PLAN).path("costYuan").intValue());
        var inactive=entry(result,ZERO);
        assertEquals("PAUSED",inactive.path("status").asText());
        assertTrue(inactive.hasNonNull("costYuan"));
        assertEquals(0,inactive.path("costYuan").decimalValue().signum());
        assertEquals(0,inactive.path("convert").asInt(-1));
        assertEquals(10,inactive.at("/comparison/previous/cost").asInt());
        assertFalse(entry(result,UNSYNCED).hasNonNull("costYuan"));
        assertTrue(result.path("incompleteBindings").isEmpty());
        assertEquals(52,result.at("/summary/cost").asInt());

        when(provider.report(cred,day,day)).thenThrow(new BizException(1406,"报表暂不可用"));
        var failed=list(f,day,day,id,true);
        assertEquals(id,failed.path("incompleteBindings").get(0).asText());
        assertFalse(entry(failed,ZERO).hasNonNull("costYuan"));
    }

    @Test void releaseBetweenFetchAndResponseDoesNotReuseTheLiveResult() throws Exception {
        var f=team("13900009821");var grant=grant(f,Instant.now().minusSeconds(1));var id=uuid();
        accounts.save(account(f,id,grant.id,"ACTIVE","701230003"));
        var day=LocalDate.now(BindingUsageStore.ZONE);
        jdbc.update("UPDATE ad_account_binding SET usage_started_at=? WHERE id=?",ts(at(day.minusDays(1),0,0)),id);
        plan(f,id,PLAN);
        var cred=new Credential("test-only",new AdvertiserId("701230003"),id);
        when(credentials.getUsableCredential(f.tenant,new AccountId(id))).thenReturn(cred);
        when(provider.report(cred,day,day)).thenAnswer(a->{
            accounts.save(account(f,id,grant.id,"UNBOUND","701230003"));
            return List.of(row(PLAN,null,1000));
        });
        assertFalse(entry(list(f,day,day,id),PLAN).hasNonNull("costYuan"));
        assertEquals("RELEASING",bindings.find(f.tenant.value(),id).orElseThrow().status());
    }

    @Test void scheduledCaptureRetainsCompletedHoursWithoutAReportPageVisit() throws Exception {
        var f=team("13900009831");var grant=grant(f,Instant.now().minusSeconds(1));var id=uuid();
        accounts.save(account(f,id,grant.id,"ACTIVE","701230004"));
        var day=LocalDate.now(BindingUsageStore.ZONE).minusDays(1);
        jdbc.update("UPDATE ad_account_binding SET usage_started_at=? WHERE id=?",ts(at(day,10,30)),id);
        plan(f,id,PLAN);
        var cred=new Credential("test-only",new AdvertiserId("701230004"),id);
        when(provider.planTrendReport(cred,day,day,false,false)).thenReturn(new AdManagementPort.TrendReport(
                List.of(hour(PLAN,day,10,999),hour(PLAN,day,11,21)),Map.of("cost","stat_cost"),"stat_time_hour",null));
        var window=usage.window(f.tenant,id);
        statistics.captureSyncedHours(f.tenant,window,day,cred);
        statistics.captureSyncedHours(f.tenant,window,day,cred);
        accounts.save(account(f,id,grant.id,"UNBOUND","701230004"));
        assertEquals(21,entry(list(f,day,day,id),PLAN).path("costYuan").intValue());
        verify(provider,times(1)).planTrendReport(cred,day,day,false,false);
        verify(provider,never()).report(eq(cred),any(LocalDate.class),any(LocalDate.class));
    }

    private record Team(TenantId tenant,UserId user,String token) {}
    private record Grant(String id,String session) {}
    private Team team(String phone) {
        var tenant=new TenantId(uuid());var user=new UserId(uuid());
        jdbc.update("INSERT INTO sys_tenant(id,name,workspace_kind) VALUES(?,'隔离用量归属测试团队','TEAM')",tenant.value());
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",user.value(),phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'OWNER')",tenant.value(),user.value(),uuid());
        jdbc.update("""
                INSERT INTO billing_subscription(tenant_id,plan_code,status,period_start,period_end,paid_fen_this_period,pay_method)
                VALUES(?,'PROFESSIONAL','ACTIVE',?,?,79900,'MOCK')
                """,tenant.value(),ts(Instant.now().minusSeconds(120)),ts(Instant.now().plusSeconds(86400)));
        return new Team(tenant,user,jwt.issue(user,Optional.of(tenant),MemberRole.OWNER,SysRole.USER));
    }
    private Grant grant(Team team,Instant when) {
        String id=uuid(),session=uuid();
        jdbc.update("""
                INSERT INTO oauth_grant(id,tenant_id,application_id,platform,access_token_enc,token_expires_at,status,created_at)
                VALUES(?,?,'test-app','QIANCHUAN','test-only',?,'ACTIVE',?)
                """,id,team.tenant.value(),ts(Instant.now().plusSeconds(7200)),ts(when));
        jdbc.update("""
                INSERT INTO oauth_authorization_session(id,tenant_id,user_id,application_id,state_hash,grant_id,status,return_path,expires_at,created_at)
                VALUES(?,?,?,'test-app',?,?,'SELECTING','/accounts',?,?)
                """,session,team.tenant.value(),team.user.value(),uuid(),id,ts(Instant.now().plusSeconds(7200)),ts(when));
        return new Grant(id,session);
    }
    private void rebind(Team team,String id,Grant grant) {
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            assertNull(bindings.prepareLiveBinding(team.tenant.value(),ADVERTISER,team.user.value(),grant.id,grant.session));
            accounts.save(account(team,id,grant.id,"ACTIVE"));
        });
    }
    private void linkHandoff(Grant grant,String oldAccount) {
        jdbc.update("UPDATE oauth_authorization_session SET handoff_binding_id=? WHERE id=?",oldAccount,grant.session());
    }
    private JsonNode handoff(Team team,String path,Object body)throws Exception {
        var response=json.readTree(mvc.perform(post(path).header("Authorization","Bearer "+team.token())
                .contentType("application/json").content(json.writeValueAsBytes(body))).andReturn().getResponse().getContentAsString());
        assertEquals(0,response.path("code").asInt(-1),response.path("message").asText());
        return response.path("data");
    }
    private OauthAccount account(Team f,String id,String grant,String status) {
        return account(f,id,grant,status,ADVERTISER);
    }
    private OauthAccount account(Team f,String id,String grant,String status,String advertiser) {
        return new OauthAccount(new AccountId(id),f.tenant,Platform.QIANCHUAN,new AdvertiserId(advertiser),"用量隔离测试广告主",
                new EncryptedToken("test-only"),new EncryptedToken("test-only"),Instant.now().plusSeconds(7200),
                Instant.now().plusSeconds(7200),status,List.of(),f.user.value())
                .withAuthorizedAt(Instant.now()).withAuthorizationBinding(grant,"test-app",null);
    }
    private String plan(Team f,String binding,String providerId) {
        String id=uuid();
        jdbc.update("""
                INSERT INTO ad_plan(id,tenant_id,oauth_account_id,aweme_id,name,status,qc_plan_id)
                VALUES(?,?,?,'801',?,'DELIVERING',?)
                """,id,f.tenant.value(),binding,"隔离测试广告-"+id,providerId);
        return id;
    }
    private JsonNode list(Team f,LocalDate start,LocalDate end,String binding)throws Exception {
        return list(f,start,end,binding,false);
    }
    private JsonNode list(Team f,LocalDate start,LocalDate end,String binding,boolean refresh)throws Exception {
        var request=get(LIST).param("startDate",start.toString()).param("endDate",end.toString()).param("pageSize","100")
                .param("refreshStatistics",Boolean.toString(refresh));
        if(binding!=null)request.param("accountId",binding);
        var result=json.readTree(mvc.perform(request.header("Authorization","Bearer "+f.token)).andReturn().getResponse().getContentAsString());
        assertEquals(0,result.path("code").asInt(),result.path("message").asText());
        return result.path("data");
    }
    private JsonNode request(Team f,String path)throws Exception {
        return json.readTree(mvc.perform(get(path).header("Authorization","Bearer "+f.token)).andReturn().getResponse().getContentAsString());
    }
    private JsonNode entry(JsonNode page,String plan) {
        for(var r:page.path("records"))if(plan.equals(r.path("qcPlanId").asText()))return r;
        throw new AssertionError("Missing plan "+plan+" in "+page);
    }
    private JsonNode hour(String plan,LocalDate day,int hour,int cost){return row(plan,day+String.format(" %02d:00:00",hour),cost);}
    private JsonNode row(String plan,String time,int cost) {
        var r=json.createObjectNode();var dim=r.putObject("dimensions").put("ad_id",plan);
        if(time!=null)dim.put("stat_time_hour",time);
        r.set("metrics",values(cost));return r;
    }
    private JsonNode values(int cost){return json.createObjectNode().put("stat_cost",cost)
            .put("total_pay_order_count_for_roi2",0).put("total_pay_order_gmv_include_coupon_for_roi2",0);}
    private static Instant at(LocalDate day,int hour,int minute){return day.atTime(hour,minute).atZone(BindingUsageStore.ZONE).toInstant();}
    private static Timestamp ts(Instant when){return Timestamp.from(when);}
    private static String uuid(){return UUID.randomUUID().toString();}
}
