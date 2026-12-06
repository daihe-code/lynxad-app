package com.lynx.ad.application.billing;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.billing.application.PointWalletService;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes=LynxAdApplication.class,properties="lynx.ad.billing.point-expiry-poll-ms=3600000")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PointBatchDetailsIT extends AbstractContainerIT {
    private static final String ROOT="/api/v1/tenant/workspaces/current/points";
    @Autowired JdbcTemplate jdbc;
    @Autowired PointWalletService wallet;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test void groupsIssuedLotsAndOnlyShowsCurrentHoldAndOriginalBillableLots() throws Exception {
        var tenant=tenant();var owner=member(tenant,"13901009601",MemberRole.OWNER);
        var author=member(tenant,"13901009602",MemberRole.MEMBER);
        var finance=member(tenant,"13901009603",MemberRole.FINANCE);
        var outsider=member(tenant(),"13901009604",MemberRole.OWNER);
        var now=Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var monthExpiry=now.plusSeconds(3600);var rechargeExpiry=now.plusSeconds(7200);
        wallet.credit(tenant,"migration:old",p(20));
        wallet.creditServiceMonth(tenant,"subscription:current",p(40),monthExpiry,now);
        wallet.creditRecharge(tenant,"recharge:test-large",p(35),owner.id,rechargeExpiry);
        var key=quote(tenant);
        var held=wallet.reserve(tenant,key,null,author.id,p(65));
        var page=data(owner,"/batches");
        assertEquals(3,page.path("batches").size());
        assertEquals("30",page.path("available").asText());
        assertEquals("65",page.path("held").asText());
        assertEquals("0",page.path("heldWithoutBatch").asText());
        assertEquals("40",bySource(page,"SUBSCRIPTION").path("held").asText());
        assertEquals(monthExpiry,Instant.parse(bySource(page,"SUBSCRIPTION").path("expiresAt").asText()));
        assertEquals("10",bySource(page,"RECHARGE").path("available").asText());
        assertEquals("25",bySource(page,"RECHARGE").path("held").asText());
        assertEquals("20",bySource(page,"LEGACY").path("available").asText());
        assertFalse(bySource(page,"LEGACY").hasNonNull("expiresAt"));
        assertEquals(page,data(finance,"/batches"));
        assertEquals(403,body(author,"/batches").path("code").asInt());
        assertEquals(404,body(finance,task(held.id())).path("code").asInt());
        assertEquals(404,body(outsider,task(held.id())).path("code").asInt());
        var inFlight=data(author,task(held.id()));
        assertEquals("65",inFlight.path("held").asText());
        assertFalse(inFlight.hasNonNull("charged"));
        assertFalse(bySource(inFlight,"RECHARGE").has("available")); // Own-task detail doesn't expose the shared lot balance.

        wallet.settle(tenant,key,p(55));
        var settled=data(author,task(held.id()));
        assertEquals(settled,data(owner,task(held.id())));
        assertEquals("55",settled.path("charged").asText());
        assertEquals("0",settled.path("held").asText());
        assertEquals("40",bySource(settled,"SUBSCRIPTION").path("charged").asText());
        assertEquals("15",bySource(settled,"RECHARGE").path("charged").asText());

        var later=quote(tenant);wallet.reserve(tenant,later,null,author.id,p(5));
        jdbc.update("UPDATE point_batch SET expires_at=? WHERE tenant_id=? AND source_type='RECHARGE'",Timestamp.from(now.minusSeconds(2)),tenant);
        var rawBefore=jdbc.queryForMap("SELECT available,expired FROM point_batch WHERE tenant_id=? AND source_type='RECHARGE'",tenant);
        var versionBefore=wallet.balance(tenant);var ledgerBefore=ledger(tenant);
        var expired=data(owner,"/batches");
        assertEquals("20",expired.path("available").asText());
        assertEquals("0",bySource(expired,"RECHARGE").path("available").asText());
        assertEquals("5",bySource(expired,"RECHARGE").path("held").asText());
        assertTrue(bySource(expired,"RECHARGE").path("expired").asBoolean());
        assertEquals(rawBefore,jdbc.queryForMap("SELECT available,expired FROM point_batch WHERE tenant_id=? AND source_type='RECHARGE'",tenant));
        assertEquals(versionBefore,wallet.balance(tenant));assertEquals(ledgerBefore,ledger(tenant));
        jdbc.update("UPDATE tenant_member SET status='REMOVED' WHERE tenant_id=? AND user_id=?",tenant,author.id);
        assertEquals(401,body(author,task(held.id())).path("code").asInt());
    }

    @Test void debtRepaymentAndMissingLegacyMetadataStaySeparateFromOriginalSpending() throws Exception {
        var tenant=tenant();var owner=member(tenant,"13901009605",MemberRole.OWNER);
        var now=Instant.now();
        wallet.credit(tenant,"migration:old",p(20));
        wallet.creditServiceMonth(tenant,"subscription:will-end",p(10),now.plusSeconds(3600),now);
        var key=quote(tenant);var reserved=wallet.reserve(tenant,key,null,owner.id,p(10));
        jdbc.update("UPDATE point_batch SET expires_at=? WHERE tenant_id=? AND source_type='SUBSCRIPTION'",Timestamp.from(now.minusSeconds(1)),tenant);
        wallet.settleActualVideo(tenant,key,p(17));
        var owed=data(owner,task(reserved.id()));
        assertEquals("7",owed.path("debt").asText());assertEquals("0",owed.path("chargedWithoutBatch").asText());
        assertEquals("10",bySource(owed,"SUBSCRIPTION").path("charged").asText());
        wallet.creditRecharge(tenant,"recharge:after-overage",p(12),owner.id,now.plusSeconds(7200));
        var paid=data(owner,task(reserved.id()));
        assertEquals("0",paid.path("debt").asText());
        assertEquals("7",bySource(paid,"RECHARGE").path("charged").asText());
        assertTrue(bySource(paid,"RECHARGE").path("repayment").asBoolean());

        // A real old reservation had accounting totals, but no batch allocation rows to reconstruct.
        var legacy=quote(tenant);var oldId=id();
        jdbc.update("""
                INSERT INTO point_reservation(id,tenant_id,task_key,actor_user_id,amount,settled,status)
                VALUES(?,?,?,?,9,8,'SETTLED')
                """,oldId,tenant,legacy,owner.id);
        var old=data(owner,task(oldId));
        assertTrue(old.path("legacy").asBoolean());
        assertEquals("8",old.path("chargedWithoutBatch").asText());
        assertTrue(old.path("batches").isEmpty());
        wallet.refund(tenant,key);
        var refunded=data(owner,task(reserved.id()));
        assertEquals("REFUNDED",refunded.path("state").asText());
        assertEquals("17",refunded.path("charged").asText());
        assertEquals("10",bySource(refunded,"SUBSCRIPTION").path("expiredReturn").asText());
    }

    private record User(String id,String token) {}
    private String tenant(){var id=id();jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离积分批次团队')",id);
        jdbc.update("INSERT INTO point_wallet(tenant_id) VALUES(?)",id);return id;}
    private User member(String tenant,String phone,MemberRole role){
        String id=id();jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",id,phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,?)",tenant,id,id(),role.name());
        return new User(id,jwt.issue(new UserId(id),Optional.of(new TenantId(tenant)),role,SysRole.USER));
    }
    private String quote(String tenant){String task="initial:"+id()+":1";
        jdbc.update("INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json) VALUES(?,?,'{}')",tenant,task);return task;}
    private int ledger(String tenant){return jdbc.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE tenant_id=?",Integer.class,tenant);}
    private JsonNode body(User user,String path) throws Exception {return json.readTree(mvc.perform(get(ROOT+path)
            .header("Authorization","Bearer "+user.token)).andReturn().getResponse().getContentAsString());}
    private JsonNode data(User user,String path) throws Exception {var body=body(user,path);assertEquals(0,body.path("code").asInt(),body.path("message").asText());return body.path("data");}
    private static JsonNode bySource(JsonNode body,String source){for(var row:body.path("batches"))if(source.equals(row.path("source").asText()))return row;
        throw new AssertionError("Missing batch source: "+source);}
    private static String id(){return UUID.randomUUID().toString();}
    private static String task(String id){return "/tasks/"+id+"/batches";}
    private static BigDecimal p(long n){return BigDecimal.valueOf(n);}
}
