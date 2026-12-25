package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.infrastructure.adapter.MockPaymentAdapter;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(classes=LynxAdApplication.class,properties={"lynx.ad.billing.contract-poll-ms=3600000",
        "lynx.ad.billing.receipt-poll-ms=3600000","lynx.ad.billing.refund-poll-ms=3600000","lynx.ad.workspace-pricing.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FinancialReconciliationIT extends AbstractContainerIT {
    private static final String BILLING="/api/v1/billing", ADMIN="/api/v1/admin/financial-reconciliation";
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired AdminAccountStore admins;
    @Autowired MockPaymentAdapter paymentAdapter;
    @Autowired PaymentRefundWorker refunds;
    @MockitoSpyBean PaymentRefundGateway gateway;
    @MockitoSpyBean WorkspacePointOrders points;

    @Test void cleanContractAndRechargeReconcileAndNormalUsersCannotReadOrCreateCases() throws Exception {
        var f=owner("13900007501"); var token=admin("13900007511");
        var plan=activate(f);
        var recharge=checkout(f,recharge(f,"recon-normal"));
        complete(f,recharge);
        var before=snapshot(f);
        List<Map<String,?>> lines=List.of(capture(plan,79900),capture(recharge,12000));
        var request=new ArrayList<JsonNode>();
        request.add(call(get(ADMIN+"/cases"),null,null));
        request.add(call(get(ADMIN+"/cases"),f.token,null));
        request.add(call(post(ADMIN+"/scans"),f.token,statement(today(),false,lines)));
        for(var denied:request) assertNotEquals(0,denied.path("code").asInt());
        var report=scan(token,today(),false,lines);
        assertEquals(2,report.path("captures").asInt());
        assertEquals(0,report.path("issues").asInt());
        assertEquals(before,snapshot(f));
    }

    @Test void recordsUnfulfilledOrdersAndMissingCreditsWithoutFixingThemAndDeduplicatesCases() throws Exception {
        var f=owner("13900007502"); var token=admin("13900007512");
        activate(f);
        var goodId=recharge(f,"recon-gap-first"); var good=checkout(f,goodId);
        complete(f,good);
        // Deliberately corrupt the isolated fixture to represent a paid recharge with no ledger evidence.
        jdbc.update("DELETE FROM point_ledger WHERE tenant_id=? AND event_key=?",f.tenant,"recharge:"+goodId);
        var pendingId=recharge(f,"recon-gap-second"); var pending=checkout(f,pendingId);
        doThrow(new IllegalStateException("simulated credit failure")).when(points).settle(argThat(o->o!=null&&pendingId.equals(o.id())));
        complete(f,pending);
        jdbc.update("UPDATE billing_payment_receipt SET received_at=? WHERE payment_id=?",
                Timestamp.from(Instant.now().minusSeconds(3601)),id(pending));
        var before=snapshot(f);
        var missingPayment=UUID.randomUUID().toString();
        var lines=List.<Map<String,?>>of(capture(good,12000),capture(pending,12000),
                Map.of("kind","CAPTURE","paymentId",missingPayment,"originalTradeNo","test-orphan-"+missingPayment,"amountFen",100));
        var first=scan(token,today(),false,lines);
        assertEquals(3,first.path("issues").asInt());
        assertEquals(3,first.path("newCases").asInt());
        var oldCase=readCase(token,goodId);
        assertEquals("POINTS_NOT_POSTED",oldCase.path("issue").asText());
        assertEquals("FULFILLMENT_MISSING",readCase(token,pendingId).path("issue").asText());
        assertEquals("CAPTURE_NOT_RECORDED",readCase(token,missingPayment).path("issue").asText());
        var review=post(ADMIN+"/cases/"+oldCase.path("id").asText()+"/review");
        assertEquals("REVIEWED",ok(call(review,token,Map.of("version",1,"resolution","CONFIRMED_RECORDED","note","仅核实凭证，不补发"))).path("status").asText());
        var again=scan(token,today(),false,lines);
        assertEquals(0,again.path("newCases").asInt());
        assertEquals("REVIEWED",readCase(token,goodId).path("status").asText());
        assertEquals(before,snapshot(f));
        verify(gateway,never()).submit(eq(PayChannel.MOCK),argThat(r->r.paymentId().equals(id(pending))));
    }

    @Test void comparesChannelRefundToOriginalPaymentButOnlyExistingMockWorkerCanExecuteIt() throws Exception {
        var f=owner("13900007503"); var token=admin("13900007513");
        activate(f); String order=recharge(f,"recon-refund");
        var original=checkout(f,order);
        var duplicate=secondAttempt(f,order,12000);
        complete(f,original); complete(f,duplicate);
        String refundId=jdbc.queryForObject("SELECT refund_id FROM billing_payment_receipt WHERE payment_id=?",String.class,id(duplicate));
        var refund=Map.<String,Object>of("kind","REFUND","paymentId",id(duplicate),"originalTradeNo","mock_"+id(duplicate),
                "refundId",refundId,"refundReference",refundId,"amountFen",12000);
        var before=snapshot(f);
        assertEquals(1,scan(token,today(),false,List.of(refund)).path("newCases").asInt());
        assertEquals("REFUND_NOT_CONFIRMED",readCase(token,refundId).path("issue").asText());
        assertEquals(before,snapshot(f));
        verify(gateway,never()).submit(eq(PayChannel.MOCK),argThat(r->r.paymentId().equals(id(duplicate))));
        refunds.process(id(duplicate)); // Deliberate simulator only; reconciliation never calls this worker.
        before=snapshot(f);
        assertEquals(0,scan(token,today(),false,List.of(capture(original,12000),refund)).path("issues").asInt());
        assertEquals(before,snapshot(f));
        verify(gateway,times(1)).submit(eq(PayChannel.MOCK),argThat(r->r.paymentId().equals(id(duplicate))));
    }

    @Test void absenceIsOnlyEvidenceForACompletePastDayAndLegacyFactsAreNotReplayed() throws Exception {
        var f=owner("13900007504"); var token=admin("13900007514");
        var plan=activate(f);
        var yesterday=today().minusDays(1);
        var dated=Timestamp.from(yesterday.atTime(12,0).atZone(ZONE).toInstant());
        jdbc.update("UPDATE billing_payment_receipt SET paid_at=? WHERE payment_id=?",dated,id(plan));
        var before=snapshot(f);
        assertNotEquals(0,call(post(ADMIN+"/scans"),token,statement(today(),true,List.of())).path("code").asInt());
        var invalidMoney=Map.<String,Object>of("kind","CAPTURE","paymentId",id(plan),"originalTradeNo","mock_"+id(plan),"amountFen",79900.5);
        assertNotEquals(0,call(post(ADMIN+"/scans"),token,statement(yesterday,false,List.of(invalidMoney))).path("code").asInt());
        assertEquals(0,scan(token,yesterday,false,List.of(capture(plan,79900))).path("issues").asInt());
        assertEquals(1,scan(token,yesterday,true,List.of()).path("newCases").asInt());
        assertEquals("LOCAL_CAPTURE_NOT_IN_STATEMENT",readCase(token,id(plan)).path("issue").asText());
        assertEquals(before,snapshot(f));
        // Remove only the new-style receipt in the test fixture; the original verified payment still exists.
        jdbc.update("DELETE FROM billing_payment_receipt WHERE payment_id=?",id(plan));
        var legacy=snapshot(f);
        assertEquals(0,scan(token,yesterday,false,List.of(capture(plan,79900))).path("issues").asInt());
        assertEquals(legacy,snapshot(f));
    }

    @Test void changedEvidenceReopensTheSameCaseAndRefusesAnOutdatedReview() throws Exception {
        var f=owner("13900007505"); var token=admin("13900007515");
        var paid=activate(f);
        var before=snapshot(f);
        scan(token,today(),false,List.of(capture(paid,12000)));
        var item=readCase(token,id(paid));
        var id=item.path("id").asText();
        assertEquals("CAPTURE_AMOUNT_MISMATCH",item.path("issue").asText());
        var reviewed=ok(call(post(ADMIN+"/cases/"+id+"/review"),token,
                Map.of("version",item.path("version").asInt(),"resolution","CONFIRMED_RECORDED","note","已核查第一份账单")));
        int reviewedVersion=reviewed.path("version").asInt();
        assertEquals(item.path("version").asInt()+1,reviewedVersion);
        assertEquals(0,scan(token,today(),false,List.of(capture(paid,8900))).path("newCases").asInt());
        var updated=readCase(token,id(paid));
        assertEquals(id,updated.path("id").asText());
        assertEquals(reviewedVersion+1,updated.path("version").asInt());
        assertEquals("OPEN",updated.path("status").asText());
        assertEquals(409,call(post(ADMIN+"/cases/"+id+"/review"),token,
                Map.of("version",reviewedVersion,"resolution","CONFIRMED_RECORDED","note","尝试旧证据")).path("code").asInt());
        assertEquals(before,snapshot(f));
    }

    private record Fixture(String tenant,String token) {}
    private Fixture owner(String phone) {
        var tenant=new TenantId(UUID.randomUUID().toString()); var user=new UserId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离财务对账测试')",tenant.value());
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",user.value(),phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'OWNER')",
                tenant.value(),user.value(),UUID.randomUUID().toString());
        return new Fixture(tenant.value(),jwt.issue(user,Optional.of(tenant),MemberRole.OWNER,SysRole.USER));
    }
    private String admin(String phone) {
        var id=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO platform_admin_account(id,username,display_name,status,phone,can_manage_admins,created_at,updated_at)
                VALUES(?,?,'财务测试管理员','ACTIVE',?,FALSE,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """,id,"recon-"+id.substring(0,8),phone);
        var token=jwt.issue(new UserId(id),Optional.empty(),null,SysRole.ADMIN);
        var now=Instant.now();
        admins.login(admins.account(id).orElseThrow(),jwt.parse(token).sessionId().orElseThrow(),now.plusSeconds(1800),now);
        return token;
    }
    private JsonNode activate(Fixture f) throws Exception {
        var quote=ok(call(post(BILLING+"/contracts/quotes"),f.token,Map.of("planCode","P1","term","MONTH")));
        var order=ok(call(post(BILLING+"/contracts/quotes/"+quote.path("id").asText()+"/checkout"),f.token,
                Map.of("termsVersion",ContractCatalog.TERMS_VERSION)));
        var pay=checkout(f,order.path("orderId").asText());
        complete(f,pay);
        ok(call(post(BILLING+"/contracts/refresh"),f.token,null));
        return pay;
    }
    private String recharge(Fixture f,String key)throws Exception {
        return ok(call(post(BILLING+"/points/orders").header("Idempotency-Key",key),f.token,Map.of("code","TOPUP_120_V41"))).path("orderId").asText();
    }
    private JsonNode checkout(Fixture f,String order)throws Exception {
        var rules=ok(call(get(BILLING+"/checkout/rules").param("orderId",order),f.token,null));
        return ok(call(post(BILLING+"/checkout/orders/"+order+"/prepare"),f.token,Map.of("version",rules.path("version").asText()+":"+rules.path("digest").asText()))).path("payment");
    }
    private void complete(Fixture f,JsonNode payment)throws Exception {
        ok(call(post(BILLING+"/payments/"+id(payment)+"/mock-complete"),f.token,
                Map.of("nonce",payment.path("mockNonce").asText(),"success",true)));
    }
    private JsonNode secondAttempt(Fixture f,String order,int amount) {
        String id=UUID.randomUUID().toString(),nonce=paymentAdapter.expectedNonce(id,amount,f.tenant);
        jdbc.update("INSERT INTO billing_payment(id,tenant_id,order_id,channel,status,amount_fen,mock_nonce) VALUES(?,?,?,'MOCK','CREATED',?,?)",
                id,f.tenant,order,amount,nonce);
        return json.valueToTree(Map.of("paymentId",id,"mockNonce",nonce));
    }
    private static LocalDate today(){return LocalDate.now(ZONE);}
    private static String id(JsonNode pay){return pay.path("paymentId").asText();}
    private static Map<String,?> capture(JsonNode pay,int fen) {
        return Map.of("kind","CAPTURE","paymentId",id(pay),"originalTradeNo","mock_"+id(pay),"amountFen",fen);
    }
    private static Map<String,?> statement(LocalDate day,boolean complete,List<Map<String,?>> lines) {
        return Map.of("channel","MOCK","day",day.toString(),"source","隔离模拟商户的对账单","completeCaptures",complete,"lines",lines);
    }
    private JsonNode scan(String admin,LocalDate day,boolean complete,List<Map<String,?>> lines)throws Exception {
        return ok(call(post(ADMIN+"/scans"),admin,statement(day,complete,lines)));
    }
    private JsonNode readCase(String admin,String ref)throws Exception {
        var rows=ok(call(get(ADMIN+"/cases").param("reference",ref),admin,null)).path("records");
        assertEquals(1,rows.size(),rows.toString()); return rows.get(0);
    }
    private List<Object> snapshot(Fixture f) {
        var s=new ArrayList<>();
        var tables=Map.of("billing_order","id","billing_payment","id","billing_payment_receipt","payment_id",
                "billing_contract_quote","id","billing_contract","id","workspace_point_order","order_id","point_wallet","tenant_id",
                "point_batch","id","point_ledger","id","billing_subscription","tenant_id");
        tables.forEach((table,column)->s.add(jdbc.queryForList("SELECT * FROM "+table+" WHERE tenant_id=? ORDER BY "+column,f.tenant)));
        return s;
    }
    private JsonNode call(MockHttpServletRequestBuilder req,String token,Object body)throws Exception {
        if(token!=null)req.header("Authorization","Bearer "+token);
        if(body!=null)req.contentType("application/json").content(json.writeValueAsBytes(body));
        return json.readTree(mvc.perform(req).andReturn().getResponse().getContentAsString());
    }
    private JsonNode ok(JsonNode result){assertEquals(0,result.path("code").asInt(),result.path("message").asText());return result.path("data");}
}
