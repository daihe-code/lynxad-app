package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import com.lynx.ad.modules.billing.infrastructure.adapter.MockPaymentAdapter;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(classes=LynxAdApplication.class,properties={"lynx.ad.billing.contract-poll-ms=3600000",
        "lynx.ad.billing.receipt-poll-ms=3600000","lynx.ad.billing.refund-poll-ms=3600000","lynx.ad.workspace-pricing.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentAfterSalesIT extends AbstractContainerIT {
    private static final String ROOT="/api/v1/billing";
    @Autowired JdbcTemplate jdbc;
    @Autowired PointWalletService wallet;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired MockPaymentAdapter mockPayment;
    @Autowired PaymentRefundWorker refunds;
    @MockitoSpyBean WorkspacePointOrders points;
    @MockitoSpyBean PaymentRefundGateway gateway;

    @Test void receiptSurvivesGrantFailureAndReconcileCreditsOnlyTheOriginalRecharge() throws Exception {
        var f=owner("13900009701");
        activate(f,"P1");
        long before=balance(f);
        var order=recharge(f,"unfulfilled");
        int originalFen=12000;
        var payment=checkout(f,order);
        doThrow(new IllegalStateException("simulated wallet unavailable")).doCallRealMethod().when(points)
                .settle(argThat(o->o!=null&&order.equals(o.id())));
        complete(f,payment);
        assertEquals("PAID",orderStatus(order));
        assertEquals(before,balance(f));
        assertEquals("RECORDED",details(f,order).path("fulfillment").asText());
        assertFalse(details(f,order).at("/cases/0/canRequestRefund").asBoolean());
        var originalState=ok(prepare(f,order));
        assertEquals("PAID",originalState.at("/order/status").asText());
        assertFalse(originalState.hasNonNull("payment"));
        var other=recharge(f,"second-new-order");
        assertEquals(1603,prepare(f,other).path("code").asInt());
        assertEquals("FULFILLED",reconcile(f,order).path("fulfillment").asText());
        assertEquals("FULFILLED",reconcile(f,order).path("fulfillment").asText());
        complete(f,payment);
        assertEquals(before+9600,balance(f));
        assertEquals(1,scalar("SELECT COUNT(*) FROM point_ledger WHERE event_key=?","recharge:"+order));
        assertEquals(originalFen,scalar("SELECT payable_fen FROM billing_order WHERE id=?",order));
        assertEquals(1,scalar("SELECT COUNT(*) FROM billing_payment_receipt WHERE order_id=?",order));
    }

    @Test void duplicateCapturedPaymentIsRefundedOnceEvenIfSubmitTimesOutAfterSending() throws Exception {
        var f=owner("13900009711");
        activate(f,"P1");
        var order=recharge(f,"duplicate-case");
        var first=checkout(f,order);
        var extra=seedIssuedAttempt(f,order,12000);
        complete(f,first);
        var afterFirst=balance(f);
        complete(f,first);
        complete(f,extra);
        complete(f,extra);
        var cases=details(f,order);
        assertEquals("FULFILLED",cases.path("fulfillment").asText());
        assertEquals("DUPLICATE",cases.at("/cases/0/kind").asText());
        assertEquals("REFUND_QUEUED",cases.at("/cases/0/status").asText());
        var refund=cases.at("/cases/0/refundId").asText();
        assertFalse(refund.isBlank());
        var id=extra.path("paymentId").asText();
        doAnswer(invocation->{invocation.callRealMethod();throw new IllegalStateException("simulated timeout after submit");})
                .when(gateway).submit(eq(PayChannel.MOCK),argThat(req->req!=null&&refund.equals(req.refundId())));
        refunds.process(id);
        assertEquals("REFUND_PROCESSING",details(f,order).at("/cases/0/status").asText());
        jdbc.update("UPDATE billing_payment_receipt SET next_check_at=? WHERE payment_id=?",PaymentAfterSales.ts(Instant.now().minusSeconds(2)),id);
        refunds.process(id);
        refunds.process(id);
        complete(f,extra);
        assertEquals("REFUNDED",details(f,order).at("/cases/0/status").asText());
        assertEquals(refund,details(f,order).at("/cases/0/refundId").asText());
        verify(gateway,times(1)).submit(eq(PayChannel.MOCK),eq(new OriginalRefund.Request(id,"mock_"+id,refund,12000)));
        assertEquals(afterFirst,balance(f));
        assertEquals(1,scalar("SELECT COUNT(*) FROM point_ledger WHERE event_key=?","recharge:"+order));
        assertEquals(1,scalar("SELECT COUNT(*) FROM billing_payment_receipt WHERE order_id=? AND primary_order_id IS NOT NULL",order));
        assertEquals("PAID",orderStatus(order));
    }

    @Test void voidedPurchaseCannotBeRestoredByALateReceiptOrRecheck() throws Exception {
        var f=owner("13900009721");
        var id=planOrder(f,"P1");
        var pay=checkout(f,id);
        close(f,id);
        complete(f,pay);
        assertEquals("LATE_CLOSED",details(f,id).at("/cases/0/kind").asText());
        assertEquals("REVIEW",details(f,id).path("fulfillment").asText());
        assertEquals(0,balance(f));
        assertEquals("REVIEW",reconcile(f,id).path("fulfillment").asText());
        assertTrue(details(f,id).at("/cases/0/canRequestRefund").asBoolean());
        complete(f,pay);
        assertEquals(0,balance(f));
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_contract WHERE tenant_id=?",f.tenant.value()));
        assertEquals(1,scalar("SELECT COUNT(*) FROM billing_payment WHERE order_id=?",id));
        assertEquals(79900,scalar("SELECT payable_fen FROM billing_order WHERE id=?",id));
        var replacement=activate(f,"P2");
        assertNotEquals(id,replacement);
        assertEquals(96000,balance(f));
    }

    @Test void supersededClosedPaymentRefundDoesNotOverwriteReplacementOrReopenOnCallback() throws Exception {
        var f=owner("13900009731");
        var outside=owner("13900009732");
        var old=planOrder(f,"P1");
        var pay=checkout(f,old);
        close(f,old);
        jdbc.update("UPDATE billing_order SET created_at=? WHERE id=?",PaymentAfterSales.ts(Instant.now().minusSeconds(1)),old);
        var replacement=activate(f,"P1");
        var ledger=balance(f);
        complete(f,pay);
        assertEquals("REVIEW",reconcile(f,old).path("fulfillment").asText());
        var id=pay.path("paymentId").asText();
        assertEquals(1604,call(post(path(old)+"/"+id+"/refund"),outside,null).path("code").asInt());
        var accepted=ok(call(post(path(old)+"/"+id+"/refund"),f,null));
        assertEquals("REFUND_QUEUED",accepted.path("fulfillment").asText());
        complete(f,pay);
        assertEquals("REFUND_QUEUED",reconcile(f,old).path("fulfillment").asText());
        assertEquals(accepted.at("/cases/0/refundId"),ok(call(post(path(old)+"/"+id+"/refund"),f,null)).at("/cases/0/refundId"));
        refunds.process(id);
        assertEquals("REFUNDED",details(f,old).path("fulfillment").asText());
        complete(f,pay);
        reconcile(f,old);
        assertEquals("REFUNDED",reconcile(f,old).path("fulfillment").asText());
        assertEquals(ledger,balance(f));
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_contract WHERE id=?",old));
        assertEquals(1,scalar("SELECT COUNT(*) FROM billing_contract WHERE id=? AND status='ACTIVE'",replacement));
        assertEquals(79900,scalar("SELECT payable_fen FROM billing_order WHERE id=?",replacement));
        var bills=ok(call(get(ROOT+"/bills"),f,null)).path("items");
        var refunded=java.util.stream.StreamSupport.stream(bills.spliterator(),false)
                .filter(row->old.equals(row.path("id").asText())).findFirst().orElseThrow();
        assertEquals("REFUNDED",refunded.path("status").asText());
        assertFalse(refunded.path("canDownloadInvoice").asBoolean());
    }

    @Test void paidButUnfulfilledCanRequestRefundAfter24HoursAndGrantCannotRacePastTheLock() throws Exception {
        var f=owner("13900009741");
        var id=planOrder(f,"P1");
        var pay=checkout(f,id);
        complete(f,pay);
        var payment=pay.path("paymentId").asText();
        assertEquals(1603,call(post(path(id)+"/"+payment+"/refund"),f,null).path("code").asInt());
        jdbc.update("UPDATE billing_payment_receipt SET paid_at=? WHERE payment_id=?",
                PaymentAfterSales.ts(Instant.now().minusSeconds(25*3600)),payment);
        assertTrue(details(f,id).at("/cases/0/canRequestRefund").asBoolean());
        ok(call(post(path(id)+"/"+payment+"/refund"),f,null));
        ok(call(post(ROOT+"/contracts/refresh"),f,null));
        assertEquals(0,balance(f));
        refunds.process(payment);
        complete(f,pay);
        assertEquals("REFUNDED",reconcile(f,id).path("fulfillment").asText());
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_contract WHERE id=?",id));
    }

    @Test void explicitRecheckCanRecoverOneVerifiedHistoricalUndeliveredQuoteWithoutReplayingFulfilledOrders() throws Exception {
        var f=owner("13900009751");
        var id=planOrder(f,"P1");
        var provider=checkout(f,id);
        var paid=PaymentAfterSales.ts(Instant.now());
        jdbc.update("UPDATE billing_order SET status='PAID',paid_at=? WHERE id=?",paid,id);
        jdbc.update("UPDATE billing_payment SET status='SUCCEEDED',completed_at=? WHERE id=?",paid,provider.path("paymentId").asText());
        jdbc.update("UPDATE billing_contract_quote SET status='PAYMENT_RECORDED' WHERE id=?",id);
        assertEquals("RECORDED",details(f,id).path("fulfillment").asText());
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_payment_receipt WHERE order_id=?",id));
        assertEquals("FULFILLED",reconcile(f,id).path("fulfillment").asText());
        assertEquals(20000,balance(f));
        assertEquals(paid.toInstant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                jdbc.queryForObject("SELECT paid_at FROM billing_order WHERE id=?",java.sql.Timestamp.class,id).toInstant()
                        .truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        assertEquals("FULFILLED",reconcile(f,id).path("fulfillment").asText());
        assertEquals(20000,balance(f));
    }

    private record Fixture(TenantId tenant,String token) {}
    private Fixture owner(String phone) {
        var tenant=new TenantId(UUID.randomUUID().toString());
        var user=new UserId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离支付售后测试')",tenant.value());
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",user.value(),phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'OWNER')",
                tenant.value(),user.value(),UUID.randomUUID().toString());
        return new Fixture(tenant,jwt.issue(user,Optional.of(tenant),MemberRole.OWNER,SysRole.USER));
    }
    private long balance(Fixture f){return wallet.balance(f.tenant.value()).available().longValueExact();}
    private int scalar(String sql,String key){return jdbc.queryForObject(sql,Integer.class,key);}
    private String orderStatus(String id){return jdbc.queryForObject("SELECT status FROM billing_order WHERE id=?",String.class,id);}
    private String path(String id){return ROOT+"/orders/"+id+"/after-sales";}
    private JsonNode details(Fixture f,String id)throws Exception{return ok(call(get(path(id)),f,null));}
    private JsonNode reconcile(Fixture f,String id)throws Exception{return ok(call(post(path(id)+"/reconcile"),f,null));}
    private String activate(Fixture f,String plan)throws Exception {
        String id=planOrder(f,plan);complete(f,checkout(f,id));ok(call(post(ROOT+"/contracts/refresh"),f,null));return id;
    }
    private String planOrder(Fixture f,String plan)throws Exception {
        var q=ok(call(post(ROOT+"/contracts/quotes"),f,Map.of("planCode",plan,"term","MONTH")));
        return ok(call(post(ROOT+"/contracts/quotes/"+q.path("id").asText()+"/checkout"),f,
                Map.of("termsVersion",ContractCatalog.TERMS_VERSION))).path("orderId").asText();
    }
    private String recharge(Fixture f,String key)throws Exception {
        return ok(call(post(ROOT+"/points/orders").header("Idempotency-Key",key),f,Map.of("code","TOPUP_120_V41"))).path("orderId").asText();
    }
    private JsonNode prepare(Fixture f,String id)throws Exception{
        var rules=ok(call(get(ROOT+"/checkout/rules").param("orderId",id),f,null));
        String agreement=rules.path("version").asText()+(rules.hasNonNull("digest")?":"+rules.path("digest").asText():"");
        return call(post(ROOT+"/checkout/orders/"+id+"/prepare"),f,Map.of("version",agreement));
    }
    private JsonNode checkout(Fixture f,String id)throws Exception{return ok(prepare(f,id)).path("payment");}
    private void close(Fixture f,String id)throws Exception {
        assertEquals("CLOSED",ok(call(post(ROOT+"/orders/"+id+"/close"),f,null)).path("status").asText());
    }
    private void complete(Fixture f,JsonNode payment)throws Exception {
        ok(call(post(ROOT+"/payments/"+payment.path("paymentId").asText()+"/mock-complete"),f,
                Map.of("nonce",payment.path("mockNonce").asText(),"success",true)));
    }
    private JsonNode seedIssuedAttempt(Fixture f,String order,int amount) {
        String id=UUID.randomUUID().toString(),nonce=mockPayment.expectedNonce(id,amount,f.tenant.value());
        jdbc.update("""
                INSERT INTO billing_payment(id,tenant_id,order_id,channel,status,amount_fen,mock_nonce)
                VALUES(?,?,?,'MOCK','CREATED',?,?)
                """,id,f.tenant.value(),order,amount,nonce);
        return json.valueToTree(Map.of("paymentId",id,"mockNonce",nonce));
    }
    private JsonNode call(MockHttpServletRequestBuilder req,Fixture f,Object body)throws Exception {
        req.header("Authorization","Bearer "+f.token);
        if(body!=null)req.contentType("application/json").content(json.writeValueAsBytes(body));
        return json.readTree(mvc.perform(req).andReturn().getResponse().getContentAsString());
    }
    private JsonNode ok(JsonNode result){assertEquals(0,result.path("code").asInt(),result.path("message").asText());return result.path("data");}
}
