package com.lynx.ad.application.billing;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.billing.application.BillingExpiryReminders;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes=LynxAdApplication.class,properties={"lynx.ad.billing.expiry-reminder-initial-ms=3600000",
        "lynx.ad.billing.point-expiry-poll-ms=3600000","lynx.ad.billing.contract-poll-ms=3600000"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BillingExpiryReminderIT extends AbstractContainerIT {
    private static final String ROOT="/api/v1/tenant/notifications";
    private static final String PLAN=BillingExpiryReminders.PLAN_NOTICE,POINTS=BillingExpiryReminders.POINT_NOTICE;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtService jwt;
    @Autowired BillingExpiryReminders reminders;

    @Test void paidPlanAndAvailableExpiringLotsGetOneNoticeWithReadAndAccountIsolation() throws Exception {
        var now=Instant.now().atZone(ZoneId.of("Asia/Shanghai")).withHour(13).truncatedTo(ChronoUnit.HOURS).toInstant();var account=tenant();var other=tenant();
        var owner=member(account,"13901009501",MemberRole.OWNER);
        var outsider=member(other,"13901009504",MemberRole.OWNER);
        var end=now.plus(3,ChronoUnit.DAYS);legacy(account,now,end,false,5500);
        var monthEnd=now.plus(3,ChronoUnit.DAYS);String monthly=batch(account,"SUBSCRIPTION",monthEnd,"42.5000");
        String recharge=batch(account,"RECHARGE",now.plus(2,ChronoUnit.DAYS),"12.25");
        batch(account,"LEGACY",null,"100");batch(account,"RECHARGE",monthEnd,"0");
        batch(account,"SUBSCRIPTION",now.minusSeconds(1),"15");batch(account,"RECHARGE",monthEnd.plusSeconds(1),"19");
        var originalWallet=jdbc.queryForMap("SELECT * FROM point_wallet WHERE tenant_id=?",account);
        var originalSub=jdbc.queryForMap("SELECT * FROM billing_subscription WHERE tenant_id=?",account);
        var originalBatches=jdbc.queryForList("SELECT * FROM point_batch WHERE tenant_id=? ORDER BY id",account);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->reminders.scan(now));var b=pool.submit(()->reminders.scan(now));
            a.get(25,TimeUnit.SECONDS);b.get(25,TimeUnit.SECONDS);
        }
        reminders.scan(now);
        var messages=data(owner);
        assertEquals(3,messages.size());
        var plan=find(messages,PLAN,"legacy");var lot=find(messages,POINTS,monthly);var another=find(messages,POINTS,recharge);
        assertTrue(plan.path("body").asText().contains("手动续订"));
        assertTrue(plan.path("body").asText().contains(beijing(end)));
        assertTrue(lot.path("body").asText().contains("42.5 积分可用"));
        assertTrue(lot.path("body").asText().contains(beijing(monthEnd)));
        assertTrue(another.path("body").asText().contains("12.25 积分可用"));
        assertEquals(0,data(outsider).size());
        var planId=plan.path("id").asText();var lotId=lot.path("id").asText();
        assertEquals(1001,read(outsider,planId).path("code").asInt());
        assertEquals(1001,read(outsider,lotId).path("code").asInt());
        assertEquals(0,all(outsider).path("data").asInt());
        assertEquals(0,read(owner,lotId).path("code").asInt());
        assertEquals(0,read(owner,another.path("id").asText()).path("code").asInt());
        assertTrue(find(data(owner),PLAN,"legacy").path("unread").asBoolean());
        assertEquals(1,all(owner).path("data").asInt());
        assertEquals(originalWallet,jdbc.queryForMap("SELECT * FROM point_wallet WHERE tenant_id=?",account));
        assertEquals(originalSub,jdbc.queryForMap("SELECT * FROM billing_subscription WHERE tenant_id=?",account));
        assertEquals(originalBatches,jdbc.queryForList("SELECT * FROM point_batch WHERE tenant_id=? ORDER BY id",account));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_order WHERE tenant_id=?",Integer.class,account));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE tenant_id=?",Integer.class,account));
    }

    @Test void annualExpiryUsesContractEndAndPaidNextPeriodNeverPromptsAnotherPayment() throws Exception {
        var now=Instant.now().atZone(ZoneId.of("Asia/Shanghai")).withHour(13).truncatedTo(ChronoUnit.HOURS).toInstant();var ending=now.plus(2,ChronoUnit.DAYS);
        var a=tenant();var queued=tenant();var manualReview=tenant();var unpaid=tenant();var legacyAuto=tenant();
        var endingOwner=member(a,"13901009505",MemberRole.OWNER);var queuedOwner=member(queued,"13901009506",MemberRole.OWNER);
        var reviewOwner=member(manualReview,"13901009507",MemberRole.OWNER);var unpaidOwner=member(unpaid,"13901009508",MemberRole.OWNER);
        var autoOwner=member(legacyAuto,"13901009509",MemberRole.OWNER);
        String annual=contract(a,now.minus(360,ChronoUnit.DAYS),ending,"ACTIVE");
        contract(queued,now.minus(360,ChronoUnit.DAYS),ending,"ACTIVE");
        contract(queued,ending,ending.plus(365,ChronoUnit.DAYS),"BLOCKED_CAPACITY");
        contract(manualReview,now.minus(360,ChronoUnit.DAYS),ending,"ACTIVE");
        pendingReview(manualReview,ending);
        legacy(unpaid,now,ending,false,0);legacy(legacyAuto,now,ending,true,1000);
        reminders.scan(now);
        var notice=find(data(endingOwner),PLAN,annual);
        assertTrue(notice.path("body").asText().contains(beijing(ending)));
        assertEquals(0,data(queuedOwner).size());assertEquals(0,data(reviewOwner).size());
        assertEquals(0,data(unpaidOwner).size());assertEquals(0,data(autoOwner).size());
        assertEquals("ACTIVE",jdbc.queryForObject("SELECT status FROM billing_contract WHERE id=?",String.class,annual));
    }

    private String tenant(){String t=id();jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离到期提醒团队')",t);
        jdbc.update("INSERT INTO point_wallet(tenant_id,available) VALUES(?,1000)",t);return t;}
    private String member(String tenant,String phone,MemberRole role){String user=id();
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",user,phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,?)",tenant,user,id(),role.name());
        return jwt.issue(new UserId(user),Optional.of(new TenantId(tenant)),role,SysRole.USER);}
    private void legacy(String tenant,Instant now,Instant end,boolean auto,int paid){jdbc.update("""
            INSERT INTO billing_subscription(tenant_id,plan_code,status,period_start,period_end,auto_renew,pay_method,paid_fen_this_period)
            VALUES(?,'PROFESSIONAL','ACTIVE',?,?,?,'MOCK',?)
            """,tenant,Timestamp.from(now.minus(15,ChronoUnit.DAYS)),Timestamp.from(end),auto,paid);}
    private String batch(String tenant,String source,Instant end,String raw){String id=id();var amount=new java.math.BigDecimal(raw);
        jdbc.update("INSERT INTO point_batch(id,tenant_id,source_key,source_type,issued,available,expires_at) VALUES(?,?,?,?,?,?,?)",
                id,tenant,id,source,amount,amount,end==null?null:Timestamp.from(end));return id;}
    private String contract(String tenant,Instant start,Instant end,String state){String id=id();jdbc.update("""
            INSERT INTO billing_contract(id,tenant_id,sku_json,term,annual_bps,anchor_day,starts_at,ends_at,status,paid_fen,pay_method)
            VALUES(?,?,'{}','YEAR',0,1,?,?,?,1000,'MOCK')
            """,id,tenant,Timestamp.from(start),Timestamp.from(end),state);return id;}
    private void pendingReview(String tenant,Instant start){String id=id();var at=Timestamp.from(start);
        jdbc.update("""
                INSERT INTO billing_order(id,tenant_id,plan_code,type,status,list_price_fen,payable_fen,paid_at)
                VALUES(?,?,'P1','FIRST_SUBSCRIBE','PAID',1700,1700,?)
                """,id,tenant,Timestamp.from(start.minusSeconds(86400)));
        jdbc.update("""
                INSERT INTO billing_contract_quote(id,tenant_id,action,sku_json,term,amount_fen,bonus_points,source_fingerprint,coverage_start,status,created_at,expires_at)
                VALUES(?,?,'NEXT','{}','YEAR',1700,0,'test',?,'REVIEW_REQUIRED',?,?)
                """,id,tenant,at,at,at);
    }
    private JsonNode data(String token)throws Exception {var resp=json.readTree(mvc.perform(get(ROOT).header("Authorization","Bearer "+token))
            .andReturn().getResponse().getContentAsString());assertEquals(0,resp.path("code").asInt());return resp.path("data");}
    private JsonNode read(String token,String id)throws Exception {return json.readTree(mvc.perform(post(ROOT+"/"+id+"/read")
            .header("Authorization","Bearer "+token)).andReturn().getResponse().getContentAsString());}
    private JsonNode all(String token)throws Exception {return json.readTree(mvc.perform(post(ROOT+"/read-all")
            .header("Authorization","Bearer "+token)).andReturn().getResponse().getContentAsString());}
    private static JsonNode find(JsonNode rows,String type,String ref){for(var row:rows)if(type.equals(row.path("bizType").asText())&&ref.equals(row.path("bizId").asText()))return row;
        throw new AssertionError("Missing notice "+type+" "+ref+" in "+rows);}
    private static String id(){return UUID.randomUUID().toString();}
    private static String beijing(Instant at){return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai")).format(at);}
}
