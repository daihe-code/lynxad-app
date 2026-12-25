package com.lynx.ad.application.tenant;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes=LynxAdApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountClosurePreviewIT extends AbstractContainerIT {
    private static final String PREVIEW="/api/v1/tenant/account/closure-preview";
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test void authenticatedPreviewUsesAllOwnRelationshipsButDoesNotRevealOtherTeamFinancesOrChangeState() throws Exception {
        var self=user("13900009909");
        var other=user("13900009910");
        var personal=tenant("本人个人服务");
        var owned=tenant("本人负责团队");
        var joined=tenant("本人参与团队");
        var detached=tenant("已退出团队");
        var unrelated=tenant("无关团队");
        membership(personal,self,"OWNER","ACTIVE");
        membership(owned,self,"OWNER","ACTIVE");
        membership(owned,other,"MEMBER","ACTIVE");
        membership(joined,other,"OWNER","ACTIVE");
        membership(joined,self,"ADMIN","ACTIVE");
        membership(detached,self,"MEMBER","REMOVED");
        membership(unrelated,other,"OWNER","ACTIVE");
        subscription(personal,"BASIC");
        subscription(joined,"FLAGSHIP");
        jdbc.update("INSERT INTO point_wallet(tenant_id,available,debt,frozen) VALUES(?,40,7,3),(?,999999,0,0)",personal.value(),joined.value());
        String held=binding(joined,self,"MEMBER_SUSPENDED");
        binding(joined,other,"ACTIVE");
        binding(detached,self,"RELEASING");
        String token=jwt.issue(self,Optional.of(personal),MemberRole.OWNER,SysRole.USER);

        var body=json.readTree(mvc.perform(get(PREVIEW).header("Authorization","Bearer "+token)
                        .param("userId",other.value()).param("tenantId",unrelated.value()))
                .andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsString());
        assertEquals(0,body.path("code").asInt(),body.toString());
        var data=body.path("data");
        assertEquals("139****9909",data.path("maskedPhone").asText());
        assertEquals(1,data.path("detachedBindings").asInt());
        assertFalse(data.path("automaticallyPausesAds").asBoolean(true));
        Map<String,JsonNode> scopes=new HashMap<>();
        data.path("services").forEach(s->scopes.put(s.path("tenantId").asText(),s));
        assertEquals(3,scopes.size());
        assertEquals("PERSONAL",scopes.get(personal.value()).path("kind").asText());
        var ownBill=scopes.get(personal.value()).path("personalBilling");
        assertEquals("BASIC",ownBill.path("planCode").asText());
        assertTrue(ownBill.path("effective").asBoolean());
        assertEquals(33,ownBill.path("availablePoints").asInt());
        assertEquals(3,ownBill.path("frozenPoints").asInt());
        assertTrue(scopes.get(owned.value()).path("requiresOwnerDisposition").asBoolean());
        assertEquals(1,scopes.get(owned.value()).path("activeColleagues").asInt());
        var member=scopes.get(joined.value());
        assertEquals("JOINED_TEAM",member.path("kind").asText());
        assertFalse(member.path("requiresOwnerDisposition").asBoolean(true));
        assertEquals(1,member.path("ownBindings").asInt());
        assertFalse(member.path("personalBilling").isObject());
        assertFalse(body.toString().contains("999999"));
        assertEquals("ACTIVE",jdbc.queryForObject("SELECT status FROM sys_user WHERE id=?",String.class,self.value()));
        assertEquals("MEMBER_SUSPENDED",jdbc.queryForObject("SELECT status FROM ad_account_binding WHERE id=?",String.class,held));
        assertEquals(7,jdbc.queryForObject("SELECT debt FROM point_wallet WHERE tenant_id=?",Integer.class,personal.value()));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_event WHERE actor_user_id=?",Integer.class,self.value()));
    }

    @Test void unpurchasedOwnerDoesNotGetAnInventedSubscriptionAndAnonymousOrPlatformAdminsCannotPreview() throws Exception {
        var self=user("13900009911");
        var personal=tenant("未购买个人服务");
        membership(personal,self,"OWNER","ACTIVE");
        jdbc.update("INSERT INTO point_wallet(tenant_id) VALUES(?)",personal.value());
        var own=read(jwt.issue(self,Optional.of(personal),MemberRole.OWNER,SysRole.USER));
        assertEquals(0,own.path("code").asInt(),own.toString());
        assertEquals(1,own.path("data").path("services").size());
        assertFalse(own.path("data").path("services").get(0).path("personalBilling").isObject());
        assertEquals(401,read(null).path("code").asInt());
        assertEquals(403,read(jwt.issue(self,Optional.empty(),null,SysRole.ADMIN)).path("code").asInt());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_subscription WHERE tenant_id=?",Integer.class,personal.value()));
    }

    private JsonNode read(String token) throws Exception {
        var request=get(PREVIEW);
        if (token!=null) request.header("Authorization","Bearer "+token);
        return json.readTree(mvc.perform(request).andReturn().getResponse().getContentAsString());
    }
    private UserId user(String phone) {
        var id=new UserId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_user(id,phone,status) VALUES(?,?,'ACTIVE')",id.value(),phone);
        return id;
    }
    private TenantId tenant(String name) {
        var id=new TenantId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_tenant(id,name,status) VALUES(?,?,'ACTIVE')",id.value(),name);
        return id;
    }
    private void membership(TenantId tenant,UserId user,String role,String status) {
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status) VALUES(?,?,?,?,?)",tenant.value(),user.value(),role,UUID.randomUUID().toString(),status);
    }
    private void subscription(TenantId tenant,String plan) {
        Instant now=Instant.now();
        jdbc.update("INSERT INTO billing_subscription(tenant_id,plan_code,status,period_start,period_end,pay_method,paid_fen_this_period) VALUES(?,?,'ACTIVE',?,?,'ALIPAY',1000)",
                tenant.value(),plan,Timestamp.from(now.minus(5,ChronoUnit.DAYS)),Timestamp.from(now.plus(7,ChronoUnit.DAYS)));
    }
    private String binding(TenantId tenant,UserId user,String status) {
        var real=UUID.randomUUID().toString();
        var id=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO real_ad_account(id,platform,id_namespace,advertiser_id) VALUES(?,'QIANCHUAN','advertiser',?)",real,real);
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,real_account_id,bound_user_id,status) VALUES(?,?,?,?,?)",id,tenant.value(),real,user.value(),status);
        return id;
    }
}
