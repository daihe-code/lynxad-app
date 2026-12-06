package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(classes=LynxAdApplication.class,properties={"lynx.ad.billing.contract-poll-ms=3600000",
        "lynx.ad.billing.point-expiry-poll-ms=3600000","lynx.ad.billing.legacy-order-creation=false","lynx.ad.workspace-pricing.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PlanContractIT extends AbstractContainerIT {
    private static final String BASE="/api/v1/billing";
    private static final String ROOT=BASE+"/contracts";
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PlanContractService contracts;
    @Autowired PointWalletService wallet;
    @Autowired WorkspacePointOrders legacyGrants;
    @Autowired EntitlementQueryService limits;

    @Test void annualUsesOnePaymentAndExactlyTwelveMonthlyGrants() throws Exception {
        var team=fixture("13900009601");
        assertEquals(7,ok(request(get(ROOT+"/catalog"),team.token,null)).size());
        assertEquals(1607,request(post(BASE+"/orders"),team.token,Map.of("planCode","BASIC")).path("code").asInt());
        var q=quote(team,"P2","YEAR");
        assertEquals(2848860,q.path("amountFen").asInt());
        var id=q.path("id").asText();
        assertEquals(400,request(post(ROOT+"/quotes/"+id+"/checkout"),team.token,Map.of("termsVersion","invalid")).path("code").asInt());
        assertEquals(id,checkout(team,q));
        assertEquals(id,checkout(team,q));
        assertEquals(0,points(team));
        var payment=payment(team,id);
        complete(team,payment);complete(team,payment);
        assertEquals("PAYMENT_RECORDED",orderStatus(team,id));
        assertEquals(0,points(team));
        refresh(team);
        var active=contracts.state(team.tenant,true).current();
        assertEquals("FULFILLED",orderStatus(team,id));
        assertEquals(200000,points(team));
        assertEquals(1,active.monthsGranted());
        assertEquals(2,limits.adAccountLimit(team.tenant));
        assertEquals(0,limits.childAccountLimit(team.tenant));
        legacyGrants.ensureCurrentGrant(team.tenant.value());
        assertEquals(200000,points(team));
        int anchor=ContractCatalog.anchor(active.startsAt());
        for(int month=1;month<12;month++) {
            Instant boundary=ContractCatalog.monthBoundary(active.startsAt(),anchor,month);
            contracts.fulfill(team.tenant,boundary.minusSeconds(1));
            assertEquals(200000,points(team));
            contracts.fulfill(team.tenant,boundary);
            contracts.fulfill(team.tenant,boundary.plusSeconds(2));
            assertEquals(200000,points(team));
        }
        contracts.fulfill(team.tenant,active.endsAt().plusSeconds(20));
        assertEquals(0,points(team));
        assertEquals(12,count("SELECT COUNT(*) FROM point_batch WHERE tenant_id=? AND source_type='SUBSCRIPTION' AND expired=issued",team));
        assertEquals(12,count("SELECT COUNT(*) FROM point_ledger WHERE tenant_id=? AND event_key LIKE 'contract-month:%'",team));
        assertEquals(1,count("SELECT COUNT(*) FROM billing_order WHERE tenant_id=?",team));
        assertEquals(1,count("SELECT COUNT(*) FROM billing_payment WHERE tenant_id=?",team));
    }

    @Test void annualUpgradeSettlesOnlyTheQuoteBonusAndKeepsItsAnchorAndOldPayment() throws Exception {
        var team=fixture("13900009611");
        String first=paid(team,"P2","YEAR");
        refresh(team);
        var before=contracts.state(team.tenant,true).current();
        var upgrade=quote(team,"P3","YEAR");
        assertEquals("UPGRADE",upgrade.path("action").asText());
        int amount=upgrade.path("amountFen").asInt();
        long bonus=upgrade.path("bonusPoints").asLong();
        assertTrue(amount>=5129900&&amount<=5130000);
        assertTrue(bonus>399950&&bonus<=400000);
        String upgradeId=checkout(team,upgrade);
        complete(team,payment(team,upgradeId));
        refresh(team);refresh(team);
        var active=contracts.state(team.tenant,true).current();
        assertEquals("P3",active.sku().code().name());
        assertEquals(before.startsAt(),active.startsAt());
        assertEquals(before.endsAt(),active.endsAt());
        assertEquals(200000+bonus,points(team));
        assertEquals(2848860,jdbc.queryForObject("SELECT payable_fen FROM billing_order WHERE id=?",Integer.class,first));
        assertEquals(amount,jdbc.queryForObject("SELECT payable_fen FROM billing_order WHERE id=?",Integer.class,upgradeId));
        contracts.fulfill(team.tenant,active.nextGrantAt());
        assertEquals(600000,points(team));
        assertEquals(5,limits.adAccountLimit(team.tenant));
    }

    @Test void monthlyUpgradeChargesOnlyTheLockedDifferenceAndDoesNotStartAnotherMonth() throws Exception {
        var team=fixture("13900009612");
        String first=paid(team,"P2","MONTH");refresh(team);
        var original=contracts.state(team.tenant,true).current();
        var upgrade=quote(team,"P3","MONTH");
        assertEquals("UPGRADE",upgrade.path("action").asText());
        int amount=upgrade.path("amountFen").asInt();
        assertTrue(amount>=449900&&amount<=450000);
        String id=checkout(team,upgrade);complete(team,payment(team,id));refresh(team);
        var current=contracts.state(team.tenant,true).current();
        assertEquals(original.startsAt(),current.startsAt());
        assertEquals(original.endsAt(),current.endsAt());
        assertEquals(1,current.monthsGranted());
        assertEquals(200000+upgrade.path("bonusPoints").asLong(),points(team));
        assertEquals(249900,jdbc.queryForObject("SELECT payable_fen FROM billing_order WHERE id=?",Integer.class,first));
    }

    @Test void monthlyToAnnualAndLowerCapacityPlansWaitForExpirationAndCapacityRecheck() throws Exception {
        var team=fixture("13900009621");
        String first=paid(team,"E2","MONTH");
        refresh(team);
        var original=contracts.state(team.tenant,true).current();
        assertEquals(450000,points(team));
        var next=quote(team,"E1","YEAR");
        assertEquals("NEXT",next.path("action").asText());
        assertEquals(original.endsAt(),Instant.parse(next.path("startsAt").asText()));
        String nextId=checkout(team,next);
        complete(team,payment(team,nextId));
        refresh(team);
        assertEquals("SCHEDULED",orderStatus(team,nextId));
        assertEquals(450000,points(team));
        assertEquals(649900,jdbc.queryForObject("SELECT payable_fen FROM billing_order WHERE id=?",Integer.class,first));
        assertEquals(4,limits.childAccountLimit(team.tenant));
        for(int i=0;i<3;i++)addMember(team,"1390000962"+(i+2));
        contracts.fulfill(team.tenant,original.endsAt());
        assertEquals("BLOCKED_CAPACITY",orderStatus(team,nextId));
        assertEquals(0,points(team));
        assertEquals(4,count("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND status='ACTIVE'",team));
        jdbc.update("UPDATE tenant_member SET status='DISABLED' WHERE tenant_id=? AND user_id=(SELECT id FROM sys_user WHERE phone='13900009624')",team.tenant.value());
        Instant recovered=original.endsAt().plusSeconds(3600);
        contracts.fulfill(team.tenant,recovered);
        assertEquals("FULFILLED",orderStatus(team,nextId));
        assertEquals(250000,points(team));
        assertEquals(recovered,jdbc.queryForObject("SELECT starts_at FROM billing_contract WHERE id=?",Timestamp.class,nextId).toInstant());
        assertEquals(ContractCatalog.monthBoundary(recovered,ContractCatalog.anchor(recovered),12),
                jdbc.queryForObject("SELECT ends_at FROM billing_contract WHERE id=?",Timestamp.class,nextId).toInstant());
    }

    @Test void paidLegacyContractIsNotRepricedAndCannotBeOverlapped() throws Exception {
        var team=fixture("13900009631");
        Instant base=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS), end=base.plusSeconds(86400);
        String historical=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO billing_subscription(tenant_id,plan_code,status,period_start,period_end,pay_method,paid_fen_this_period)
                VALUES(?,'PROFESSIONAL','ACTIVE',?,?,'MOCK',79900)
                """,team.tenant.value(),Timestamp.from(base.minusSeconds(86400)),Timestamp.from(end));
        jdbc.update("""
                INSERT INTO billing_order(id,tenant_id,plan_code,type,status,list_price_fen,payable_fen,paid_at)
                VALUES(?,?,'PROFESSIONAL','FIRST_SUBSCRIBE','PAID',79900,79900,?)
                """,historical,team.tenant.value(),Timestamp.from(base.minusSeconds(86400)));
        wallet.credit(team.tenant.value(),"existing-contract-points",BigDecimal.valueOf(9000));
        var q=quote(team,"E1","MONTH");
        assertEquals("NEXT",q.path("action").asText());
        assertEquals(349900,q.path("amountFen").asInt());
        String id=checkout(team,q);
        complete(team,payment(team,id));
        refresh(team);
        assertEquals("PROFESSIONAL",currentCode(team));
        assertEquals(9000,points(team));
        assertEquals(end,jdbc.queryForObject("SELECT period_end FROM billing_subscription WHERE tenant_id=?",Timestamp.class,team.tenant.value()).toInstant());
        assertEquals(79900,jdbc.queryForObject("SELECT payable_fen FROM billing_order WHERE id=?",Integer.class,historical));
        contracts.fulfill(team.tenant,end);
        assertEquals("E1",currentCode(team));
        assertEquals(259000,points(team));
        assertEquals(79900,jdbc.queryForObject("SELECT list_price_fen FROM billing_order WHERE id=?",Integer.class,historical));
    }

    @Test void crossMonthKeepsTheOriginalReservationAndRechargeRepaysOverageExactlyOnce() throws Exception {
        var f=fixture("13900009661");
        var tenant=f.tenant.value();
        String id=paid(f,"P2","YEAR");
        refresh(f);
        var active=contracts.state(f.tenant,true).current();
        wallet.credit(tenant,"historical-points",BigDecimal.valueOf(12));
        var shortfall=assertThrows(com.lynx.ad.common.exception.BizException.class,()->wallet.admitPlanned(tenant,"too-expensive",BigDecimal.valueOf(200013)));
        assertEquals(1903,shortfall.code());
        assertTrue(shortfall.getMessage().contains("还差 1 积分"));
        assertEquals(0,count("SELECT COUNT(*) FROM workspace_generation_admission WHERE tenant_id=?",f));
        wallet.admitPlanned(tenant,"accepted",BigDecimal.valueOf(90));
        var task=wallet.reserveAdmittedPlanned(tenant,"accepted","cross-month",null,null,BigDecimal.valueOf(100));
        var cancelled=wallet.reserve(tenant,"cancelled",null,null,BigDecimal.valueOf(50));
        var partial=wallet.reserve(tenant,"partial",null,null,BigDecimal.valueOf(40));
        assertEquals(190,wallet.balance(tenant).frozen().longValueExact());
        // Roll over the paid service month without waiting in real time.
        var first="contract-month:"+id+":1";
        jdbc.update("UPDATE point_batch SET expires_at=? WHERE tenant_id=? AND source_key=?",
                Timestamp.from(Instant.now().minusSeconds(1)),tenant,first);
        contracts.fulfill(f.tenant,active.nextGrantAt());
        var second="contract-month:"+id+":2";
        wallet.settleActualVideo(tenant,"cross-month",BigDecimal.valueOf(205000));
        wallet.settleActualVideo(tenant,"cross-month",BigDecimal.valueOf(205000));
        wallet.release(tenant,"cancelled");
        wallet.release(tenant,"cancelled");
        wallet.settle(tenant,"partial",BigDecimal.valueOf(25));
        assertEquals(200000,lotAmount(tenant,second,"available"));
        assertEquals(12,lotAmount(tenant,"historical-points","available"));
        assertEquals(199875,lotAmount(tenant,first,"expired"));
        assertEquals(100,jdbc.queryForObject("""
                SELECT charged FROM point_batch_allocation a JOIN point_batch b ON b.id=a.batch_id
                WHERE a.reservation_id=? AND b.source_key=?
                """,Long.class,task.id(),first));
        assertEquals(50,jdbc.queryForObject("SELECT expired_return FROM point_batch_allocation WHERE reservation_id=?",Long.class,cancelled.id()));
        assertEquals(15,jdbc.queryForObject("SELECT expired_return FROM point_batch_allocation WHERE reservation_id=?",Long.class,partial.id()));
        assertEquals(0,wallet.balance(tenant).frozen().longValueExact());
        assertEquals(-4888,points(f));
        assertEquals("-4888.0000",ok(request(get(BASE+"/points/generation-access"),f.token,null)).path("availablePoints").decimalValue().setScale(4).toPlainString());
        assertEquals(204900,wallet.reservation(tenant,"cross-month").orElseThrow().openDebt().longValueExact());

        var small=recharge(f,9900,"recharge-small");
        assertEquals(0,lotAmount(tenant,"recharge:"+small,"available"));
        assertEquals(1,count("SELECT COUNT(*) FROM point_batch WHERE tenant_id=? AND source_type='RECHARGE' AND expires_at IS NOT NULL",f));
        var large=recharge(f,2_000_000,"recharge-large");
        long restored=lotAmount(tenant,"recharge:"+small,"issued")+lotAmount(tenant,"recharge:"+large,"issued")-204900;
        assertTrue(restored>0);
        assertEquals(restored,lotAmount(tenant,"recharge:"+large,"available"));
        assertEquals(200012+restored,points(f));
        assertEquals(0,wallet.reservation(tenant,"cross-month").orElseThrow().openDebt().signum());
        assertEquals(2,count("SELECT COUNT(*) FROM point_batch WHERE tenant_id=? AND source_type='RECHARGE'",f));
        assertEquals(1,count("SELECT COUNT(*) FROM point_ledger WHERE tenant_id=? AND event_type='EXPIRE'",f));

        // A refund cannot revive the expired monthly lot; any repaid debt goes back to its recharge lots.
        wallet.refund(tenant,"cross-month");
        assertEquals(199975,lotAmount(tenant,first,"expired"));
        assertEquals(205025-205000,wallet.balance(tenant).consumed().longValueExact());
        assertEquals(lotAmount(tenant,"recharge:"+large,"issued"),lotAmount(tenant,"recharge:"+large,"available"));
    }

    @Test void preExistingAnnualQuoteRetainsOriginalUnexpiredCreditsAcrossThePaidTerm() throws Exception {
        var f=fixture("13900009662");
        var q=quote(f,"P2","YEAR");
        String id=q.path("id").asText();
        jdbc.update("UPDATE billing_contract_quote SET monthly_point_batches=FALSE WHERE id=?",id);
        checkout(f,q);
        complete(f,payment(f,id));
        refresh(f);
        var active=contracts.state(f.tenant,true).current();
        contracts.fulfill(f.tenant,active.nextGrantAt());
        assertEquals(400000,points(f));
        assertEquals(2,count("SELECT COUNT(*) FROM point_batch WHERE tenant_id=? AND source_type='LEGACY' AND expires_at IS NULL",f));
        assertEquals(2848860,jdbc.queryForObject("SELECT payable_fen FROM billing_order WHERE id=?",Integer.class,id));
    }

    @Test void rechargeOrderedBeforeCutoverKeepsItsPurchasedPointsAndOriginalValidity() throws Exception {
        var f=fixture("13900009663");
        paid(f,"P0","MONTH");
        refresh(f);
        String id=ok(request(post(BASE+"/points/orders").header("Idempotency-Key","old-recharge"),f.token,Map.of("code","fen-9900")))
                .path("orderId").asText();
        jdbc.update("UPDATE workspace_point_order SET validity_months=NULL WHERE order_id=?",id);
        long purchased=jdbc.queryForObject("SELECT points FROM workspace_point_order WHERE order_id=?",Long.class,id);
        var pay=payment(f,id);
        complete(f,pay);
        complete(f,pay);
        assertEquals(purchased,lotAmount(f.tenant.value(),"recharge:"+id,"available"));
        assertEquals(1,count("SELECT COUNT(*) FROM point_batch WHERE tenant_id=? AND source_type='RECHARGE' AND expires_at IS NULL",f));
        assertEquals(9900,jdbc.queryForObject("SELECT payable_fen FROM billing_order WHERE id=?",Integer.class,id));
    }

    private String recharge(Fixture f,int fen,String key)throws Exception {
        String id=ok(request(post(BASE+"/points/orders").header("Idempotency-Key",key),f.token,Map.of("code","fen-"+fen)))
                .path("orderId").asText();
        var pay=payment(f,id);
        complete(f,pay);
        complete(f,pay);
        return id;
    }
    private long lotAmount(String tenant,String source,String field) {
        return jdbc.queryForObject("SELECT "+field+" FROM point_batch WHERE tenant_id=? AND source_key=?",Long.class,tenant,source);
    }

    @Test void expiredPaidQuoteStaysRecordedWithoutGivingPointsAndOtherWorkspacesCannotPayIt() throws Exception {
        var team=fixture("13900009641");
        var other=fixture("13900009642");
        var q=quote(team,"P0","MONTH");
        String id=q.path("id").asText();
        assertEquals(1604,request(post(ROOT+"/quotes/"+id+"/checkout"),other.token,Map.of("termsVersion",ContractCatalog.TERMS_VERSION)).path("code").asInt());
        checkout(team,q);
        var payment=payment(team,id);
        jdbc.update("UPDATE billing_contract_quote SET expires_at=CURRENT_TIMESTAMP-interval '1 second' WHERE id=?",id);
        complete(team,payment);refresh(team);
        assertEquals("REVIEW_REQUIRED",orderStatus(team,id));
        assertEquals("PAID",jdbc.queryForObject("SELECT status FROM billing_order WHERE id=?",String.class,id));
        assertEquals(0,points(team));
        assertEquals(409,request(post(ROOT+"/quotes"),team.token,Map.of("planCode","P1","term","MONTH")).path("code").asInt());
    }

    @Test void moneyArrivingAfterCloseIsRecordedButDoesNotReopenEntitlements() throws Exception {
        var team=fixture("13900009651");
        String id=checkout(team,quote(team,"P1","MONTH"));
        var pay=payment(team,id);
        assertEquals("CLOSED",ok(request(post(BASE+"/orders/"+id+"/close"),team.token,Map.of())).path("status").asText());
        complete(team,pay);complete(team,pay);
        refresh(team);
        assertEquals("REVIEW_REQUIRED",orderStatus(team,id));
        assertEquals(0,points(team));
        assertEquals(0,count("SELECT COUNT(*) FROM billing_contract WHERE tenant_id=?",team));
        assertEquals(1,count("SELECT COUNT(*) FROM billing_payment WHERE tenant_id=? AND status='SUCCEEDED'",team));
    }

    private record Fixture(TenantId tenant,String token){}
    private Fixture fixture(String phone) {
        var tenant=new TenantId(UUID.randomUUID().toString());var owner=new UserId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离订阅履约测试')",tenant.value());
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",owner.value(),phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'OWNER')",tenant.value(),owner.value(),UUID.randomUUID().toString());
        return new Fixture(tenant,jwt.issue(owner,Optional.of(tenant),MemberRole.OWNER,SysRole.USER));
    }
    private void addMember(Fixture team,String phone) {
        var user=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",user,phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'MEMBER')",team.tenant.value(),user,UUID.randomUUID().toString());
    }
    private String paid(Fixture f,String sku,String term) throws Exception{
        var id=checkout(f,quote(f,sku,term));complete(f,payment(f,id));return id;
    }
    private String currentCode(Fixture f){return jdbc.queryForObject("SELECT plan_code FROM billing_subscription WHERE tenant_id=?",String.class,f.tenant.value());}
    private long points(Fixture f){return wallet.balance(f.tenant.value()).available().longValueExact();}
    private int count(String sql,Fixture f){return jdbc.queryForObject(sql,Integer.class,f.tenant.value());}
    private void refresh(Fixture f) throws Exception {ok(request(post(ROOT+"/refresh"),f.token,null));}
    private JsonNode quote(Fixture f,String code,String term)throws Exception{return ok(request(post(ROOT+"/quotes"),f.token,Map.of("planCode",code,"term",term)));}
    private String checkout(Fixture f,JsonNode quote)throws Exception{return ok(request(post(ROOT+"/quotes/"+quote.path("id").asText()+"/checkout"),f.token,Map.of("termsVersion",ContractCatalog.TERMS_VERSION))).path("orderId").asText();}
    private JsonNode payment(Fixture f,String id)throws Exception{return ok(request(post(BASE+"/payments"),f.token,Map.of("orderId",id)));}
    private void complete(Fixture f,JsonNode payment)throws Exception{
        ok(request(post(BASE+"/payments/"+payment.path("paymentId").asText()+"/mock-complete"),f.token,
                Map.of("success",true,"nonce",payment.path("mockNonce").asText())));
    }
    private String orderStatus(Fixture f,String id)throws Exception{return ok(request(get(ROOT+"/orders/"+id),f.token,null)).path("status").asText();}
    private JsonNode request(MockHttpServletRequestBuilder req,String token,Object body)throws Exception{
        req.header("Authorization","Bearer "+token);
        if(body!=null)req.contentType("application/json").content(json.writeValueAsBytes(body));
        return json.readTree(mvc.perform(req).andReturn().getResponse().getContentAsString());
    }
    private JsonNode ok(JsonNode response){assertEquals(0,response.path("code").asInt(),response.path("message").asText());return response.path("data");}
}
