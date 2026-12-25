package com.lynx.ad.application.billing;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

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
class PaymentBillHistoryIT extends AbstractContainerIT {
    private static final String PATH="/api/v1/billing/bills/";
    private static final Instant MIDNIGHT=Instant.parse("2026-04-10T16:00:00Z");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtService jwt;

    @Test void identicalFiltersDrivePagesAndWholeExportWithoutInventingCash() throws Exception {
        String tenant=tenant();String owner=member(tenant,"13901009901",MemberRole.OWNER);
        String other=tenant();String outsider=member(other,"13901009902",MemberRole.OWNER);
        String legacy=order(tenant,"FIRST_SUBSCRIBE","PAID",1200,MIDNIGHT.minusSeconds(3600),MIDNIGHT);
        String before=order(tenant,"FIRST_SUBSCRIBE","PAID",1700,MIDNIGHT.minusSeconds(7200),MIDNIGHT.minusSeconds(1));
        String recharge=order(tenant,"POINT_RECHARGE","PAID",3250,MIDNIGHT.minusSeconds(3600),MIDNIGHT.plusSeconds(10));
        receipt(tenant,recharge,true,3250,"FULFILLED",MIDNIGHT.plusSeconds(10));
        receipt(tenant,recharge,false,3250,"REFUNDED",MIDNIGHT.plusSeconds(20));
        String upgrade=order(tenant,"UPGRADE","PAID",5000,MIDNIGHT.minusSeconds(20),MIDNIGHT.plusSeconds(40));
        receipt(tenant,upgrade,true,5000,"FULFILLED",MIDNIGHT.plusSeconds(40));
        receipt(tenant,upgrade,false,5000,"REFUND_REVIEW",MIDNIGHT.plusSeconds(41));
        String pending=order(tenant,"FIRST_SUBSCRIBE","PENDING_PAY",6000,MIDNIGHT.plusSeconds(50),null);
        String closed=order(tenant,"FIRST_SUBSCRIBE","CLOSED",9000,MIDNIGHT.plusSeconds(55),null);
        for(int i=0;i<8;i++)order(tenant,"FIRST_SUBSCRIBE","CLOSED",1000,MIDNIGHT.plusSeconds(60+i),null);
        String foreign=order(other,"FIRST_SUBSCRIBE","PAID",99000,MIDNIGHT,MIDNIGHT);

        String filter="from=2026-04-11&to=2026-04-11";
        JsonNode history=data(owner,"history?"+filter);
        assertEquals(10,history.path("items").size());
        assertEquals(13,history.at("/totals/count").asInt());
        assertEquals(17700,history.at("/totals/paidFen").asInt());
        assertEquals(3250,history.at("/totals/refundedFen").asInt());
        assertEquals(5000,history.at("/totals/refundPendingFen").asInt());
        assertEquals(14450,history.at("/totals/netFen").asInt());
        assertEquals(3,data(owner,"history?"+filter+"&page=2").path("items").size());
        var exported=data(owner,"export?"+filter);
        assertEquals(13,exported.size());
        assertEquals("PARTIAL_REFUND",find(exported,recharge).path("status").asText());
        assertEquals(6500,find(exported,recharge).path("paidFen").asInt()); // Primary counted once; duplicate actual receipt still visible.
        assertEquals("REFUND_PENDING",find(exported,upgrade).path("status").asText());
        assertEquals(1200,find(exported,legacy).path("paidFen").asInt());
        assertFalse(find(exported,pending).hasNonNull("paidFen"));
        assertFalse(find(exported,closed).path("paymentTime").asBoolean());
        assertEquals(6000,find(exported,pending).path("dueFen").asInt());
        assertTrue(find(exported,before).isMissingNode());
        assertTrue(find(exported,foreign).isMissingNode());
        assertEquals(foreign,data(outsider,"export?"+filter).get(0).path("id").asText());

        assertEquals(recharge,data(owner,"export?"+filter+"&project=POINT_RECHARGE&status=PARTIAL_REFUND").get(0).path("id").asText());
        assertEquals(pending,data(owner,"export?search="+pending).get(0).path("id").asText());
        assertEquals("PENDING_PAY",data(owner,"orders/"+pending).path("status").asText());
        assertEquals(1604,response(owner,"orders/"+foreign).path("code").asInt());
        assertEquals(0,data(owner,"export?search=%25").size()); // A typed percent is not a wildcard.
        assertEquals(1001,response(owner,"history?from=2026-04-12&to=2026-04-11").path("code").asInt());
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM billing_payment_receipt WHERE tenant_id=?",Integer.class,tenant));
        assertEquals("PENDING_PAY",jdbc.queryForObject("SELECT status FROM billing_order WHERE id=?",String.class,pending));
    }

    @Test void ownerCanReadAfterSimulatedPayAndOldPermissionsDoNotAuthorizeExport() throws Exception {
        String tenant=tenant();String owner=member(tenant,"13901009903",MemberRole.OWNER);
        var payment=BillingFlowHelper.subscribeAndPay(mvc,json,owner,"PROFESSIONAL");
        assertEquals(0,payment.path("code").asInt(),payment.path("message").asText());
        var rows=data(owner,"history").path("items");
        assertEquals(1,rows.size());
        assertEquals("PAID",rows.get(0).path("status").asText());
        assertEquals("MOCK",rows.get(0).path("method").asText());
        // Adding a non-owner invalidates every session for this previously personal account.
        String finance=member(tenant,"13901009904",MemberRole.FINANCE);
        String operator=member(tenant,"13901009905",MemberRole.OPERATOR);
        assertEquals(401,response(finance,"export").path("code").asInt());
        assertEquals(401,response(operator,"history").path("code").asInt());
        jdbc.update("UPDATE tenant_member SET member_role='FINANCE' WHERE tenant_id=? AND member_role='OWNER'",tenant);
        assertEquals(401,response(owner,"history").path("code").asInt());
        assertEquals(401,response(owner,"export").path("code").asInt());
    }

    @Test void separatesRenewalQuotesFromPurchasesInHistoryAndExport() throws Exception {
        String tenant=tenant(),owner=member(tenant,"13901009906",MemberRole.OWNER);
        String purchase=order(tenant,"FIRST_SUBSCRIBE","PAID",79900,MIDNIGHT,MIDNIGHT);
        String renewal=order(tenant,"FIRST_SUBSCRIBE","PAID",89900,MIDNIGHT,MIDNIGHT.plusSeconds(1));
        jdbc.update("""
                INSERT INTO billing_contract_quote(id,tenant_id,action,sku_json,term,amount_fen,bonus_points,
                    source_fingerprint,status,created_at,expires_at)
                VALUES(?,?,'NEXT','{}','MONTH',89900,0,'example','FULFILLED',NOW(),NOW())
                """,renewal,tenant);
        var history=data(owner,"history?project=RENEWAL");
        assertEquals(1,history.path("totals").path("count").asInt());
        assertEquals(89900,history.path("totals").path("netFen").asInt());
        assertEquals(renewal,history.path("items").get(0).path("id").asText());
        assertEquals(renewal,data(owner,"export?project=RENEWAL").get(0).path("id").asText());
        assertEquals(purchase,data(owner,"history?project=PURCHASE").path("items").get(0).path("id").asText());
        assertEquals(2,data(owner,"export?project=SUBSCRIPTION").size());
    }

    private JsonNode response(String token,String request) throws Exception {
        // URI templates are built from test-owned values; use a URI to preserve a literal percent escape.
        var result=mvc.perform(get(java.net.URI.create(PATH+request)).header("Authorization","Bearer "+token)).andReturn().getResponse();
        return json.readTree(result.getContentAsString());
    }
    private JsonNode data(String token,String request) throws Exception {
        var result=response(token,request);
        assertEquals(0,result.path("code").asInt(),result.path("message").asText());
        return result.path("data");
    }
    private static JsonNode find(JsonNode rows,String id){for(var row:rows)if(id.equals(row.path("id").asText()))return row;
        return com.fasterxml.jackson.databind.node.MissingNode.getInstance();}
    private String tenant(){String id=id();jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离账单团队')",id);return id;}
    private String member(String tenant,String phone,MemberRole role){
        String id=id();jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",id,phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,?)",tenant,id,id(),role.name());
        return jwt.issue(new UserId(id),Optional.of(new TenantId(tenant)),role,SysRole.USER);
    }
    private String order(String tenant,String type,String state,int fen,Instant created,Instant paid) {
        String id=id();jdbc.update("""
                INSERT INTO billing_order(id,tenant_id,type,plan_code,status,list_price_fen,payable_fen,created_at,paid_at)
                VALUES(?,?,?,'PROFESSIONAL',?,?,?,?,?)
                """,id,tenant,type,state,fen,fen,Timestamp.from(created),paid==null?null:Timestamp.from(paid));return id;
    }
    private void receipt(String tenant,String order,boolean primary,int fen,String status,Instant paid) {
        jdbc.update("""
                INSERT INTO billing_payment_receipt(payment_id,tenant_id,order_id,primary_order_id,channel,trade_no,amount_fen,kind,status,paid_at,received_at,refunded_at)
                VALUES(?,?,?,?,'MOCK',?,?,?,?,?,?,?)
                """,id(),tenant,order,primary?order:null,id(),fen,primary?"UNFULFILLED":"DUPLICATE",status,Timestamp.from(paid),Timestamp.from(paid),
                "REFUNDED".equals(status)?Timestamp.from(paid.plusSeconds(300)):null);
    }
    private static String id(){return UUID.randomUUID().toString();}
}
