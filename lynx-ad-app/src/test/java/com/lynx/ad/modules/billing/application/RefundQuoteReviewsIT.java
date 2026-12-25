package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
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
        "lynx.ad.billing.receipt-poll-ms=3600000","lynx.ad.billing.refund-poll-ms=3600000",
        "lynx.ad.billing.approved-refund-initial-ms=3600000","lynx.ad.workspace-pricing.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RefundQuoteReviewsIT extends AbstractContainerIT {
    private static final String BILLING="/api/v1/billing", ADMIN="/api/v1/admin/refund-reviews";
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired AdminAccountStore admins;
    @Autowired PointWalletService wallet;
    @Autowired RefundQuoteQuery quotes;
    @Autowired ApprovedOriginalRefunds executions;
    @Autowired PaymentBillQuery bills;
    @MockitoSpyBean PaymentRefundGateway gateway;
    @MockitoSpyBean ApprovedRefundChannel channel;

    @Test void annualUsesImmutableOrderPriceAndActualServiceMonthBoundaries() throws Exception {
        var f=owner("13900007601"); var manager=admin("13900007611");
        var order=buy(f,"P1","YEAR");
        // The V4.1 annual effective rate is locked to the purchase price, not the monthly list price.
        var snapshot=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT sku_json FROM billing_contract_quote WHERE id=?",String.class,order));
        snapshot.put("monthFen",87900);
        jdbc.update("UPDATE billing_contract_quote SET sku_json=? WHERE id=?",json.writeValueAsString(snapshot),order);
        var unchanged=snapshot(f);
        var b=quote(manager,order).path("basis");
        int paid=ContractCatalog.find(PlanCode.P1).yearFen();
        assertEquals(paid,b.path("originalPaidFen").asInt());
        assertEquals(76415,b.at("/contract/lockedMonthFen").asInt());
        assertEquals(1,b.at("/contract/startedMonths").asInt());
        assertEquals(paid-76415,b.path("estimatedRefundFen").asInt());
        var cutoff=Instant.parse(b.at("/contract/currentServiceMonthEndsAt").asText());
        assertEquals(1,quotes.compute(UUID.fromString(order),cutoff.minusMillis(1)).basis().contract().startedMonths());
        var after=quotes.compute(UUID.fromString(order),cutoff).basis();
        assertEquals(2,after.contract().startedMonths());
        assertEquals(paid-2*76415,after.estimatedRefundFen());
        var finished=quotes.compute(UUID.fromString(order),Instant.parse(b.at("/contract/endsAt").asText())).basis();
        assertEquals(0,finished.estimatedRefundFen());
        assertEquals(12,finished.contract().startedMonths());
        assertEquals(unchanged,snapshot(f));
    }

    @Test void approvalOnlyRecordsAnOpinionAndDoesNotModifyOriginalTables() throws Exception {
        var f=owner("13900007602"); var maker=admin("13900007612"); var checker=admin("13900007622");
        var order=buy(f,"P1","YEAR");
        var before=snapshot(f);
        assertNotEquals(0,call(get(ADMIN+"/quote/"+order),f.token,null).path("code").asInt());
        var quote=quote(maker,order);
        var request=request(order,quote);
        var r=ok(call(post(ADMIN),maker,request)); var id=r.path("id").asText();
        assertEquals("PENDING",r.path("status").asText());
        assertEquals(id,ok(call(post(ADMIN),maker,request)).path("id").asText());
        assertEquals(409,call(post(ADMIN),maker,request(order,quote)).path("code").asInt());
        assertEquals(403,decide(maker,id,"APPROVE").path("code").asInt());
        assertEquals("APPROVED",ok(decide(checker,id,"APPROVE")).path("status").asText());
        assertEquals(quote,ok(decide(checker,id,"APPROVE")).path("quote"));
        assertEquals(1,ok(call(get(ADMIN).param("status","APPROVED").param("orderId",order),checker,null)).path("total").asInt());
        assertEquals(409,call(post(ADMIN),maker,request(order,quote)).path("code").asInt());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM platform_admin_audit WHERE description LIKE ?",Integer.class,"%"+id+"%"));
        assertEquals(before,snapshot(f));
        verify(gateway,never()).submit(eq(PayChannel.MOCK),any());
    }

    @Test void rechargeRefundUsesOnlyTheOriginalAvailableLotAndAChangeRequiresNewQuote() throws Exception {
        var f=owner("13900007603"); var maker=admin("13900007613"); var checker=admin("13900007623");
        buy(f,"P1","MONTH");
        // Spend the included subscription points so test reservations hit the original recharge lot.
        hold(f,"use-plan",20000);
        wallet.settle(f.tenant,"use-plan",BigDecimal.valueOf(20000));
        var first=recharge(f,"review-recharge-one");
        hold(f,"used-recharge",200);
        wallet.settle(f.tenant,"used-recharge",BigDecimal.valueOf(200));
        hold(f,"pending-task",300);
        recharge(f,"review-recharge-two"); // This independent lot must not increase the first quote.
        var held=quote(maker,first);
        assertEquals("MANUAL_REVIEW",held.at("/basis/eligibility").asText());
        assertEquals(0,held.at("/basis/estimatedRefundFen").asInt());
        wallet.release(f.tenant,"pending-task");
        var before=snapshot(f);
        var q=quote(maker,first);
        assertEquals("9600",q.at("/basis/batch/issuedPoints").asText());
        assertEquals("9400",q.at("/basis/batch/eligiblePoints").asText());
        assertEquals("0",q.at("/basis/batch/heldPoints").asText());
        assertEquals(11750,q.at("/basis/estimatedRefundFen").asInt());
        var id=ok(call(post(ADMIN),maker,request(first,q))).path("id").asText();
        assertEquals(before,snapshot(f));
        hold(f,"another-task",300);
        wallet.settle(f.tenant,"another-task",BigDecimal.valueOf(300));
        var afterSettlement=snapshot(f);
        assertEquals("STALE",ok(decide(checker,id,"APPROVE")).path("status").asText());
        var refreshed=quote(maker,first);
        assertEquals("9100",refreshed.at("/basis/batch/eligiblePoints").asText());
        var replacement=ok(call(post(ADMIN),maker,request(first,refreshed))).path("id").asText();
        assertEquals("REJECTED",ok(decide(checker,replacement,"REJECT")).path("status").asText());
        assertEquals("PENDING",ok(call(post(ADMIN),maker,request(first,refreshed))).path("status").asText());
        assertEquals(afterSettlement,snapshot(f));
        verify(gateway,never()).submit(eq(PayChannel.MOCK),any());
    }

    @Test void expiredRechargeStaysUntouchedAndOriginalRefundCannotBeQuotedAgain() throws Exception {
        var f=owner("13900007604"); var maker=admin("13900007614");
        buy(f,"P1","MONTH");
        var original=recharge(f,"review-expiring");
        jdbc.update("UPDATE point_batch SET expires_at=? WHERE tenant_id=? AND source_key=?",
                Timestamp.from(Instant.now().minusSeconds(10)),f.tenant,"recharge:"+original);
        var old=snapshot(f); var q=quote(maker,original);
        assertEquals("NO_REFUND",q.at("/basis/eligibility").asText());
        assertEquals("0",q.at("/basis/batch/eligiblePoints").asText());
        assertEquals(409,call(post(ADMIN),maker,request(original,q)).path("code").asInt());
        assertEquals(old,snapshot(f));
        // Seed a historic verified full refund in the test data, without commanding any payout.
        jdbc.update("UPDATE billing_payment_receipt SET status='REFUNDED',refund_id=?,refunded_at=? WHERE primary_order_id=?",
                UUID.randomUUID().toString(),Timestamp.from(Instant.now()),original);
        var refunded=snapshot(f);
        assertEquals(12000,quote(maker,original).at("/basis/locallyRefundedFen").asInt());
        assertEquals(0,quote(maker,original).at("/basis/recordedChannelRemainingFen").asInt());
        assertEquals(refunded,snapshot(f));
        verify(gateway,never()).submit(eq(PayChannel.MOCK),any());
    }

    @Test void contractAfterPaidUpgradeAndHistoricalMissingReceiptNeedManualReview() throws Exception {
        var f=owner("13900007605"); var maker=admin("13900007615");
        var original=buy(f,"P1","YEAR");
        buy(f,"P2","YEAR");
        var unchanged=snapshot(f);
        assertEquals("MANUAL_REVIEW",quote(maker,original).at("/basis/eligibility").asText());
        assertTrue(quote(maker,original).at("/basis/reason").asText().contains("分段"));
        assertEquals(unchanged,snapshot(f));
        jdbc.update("DELETE FROM billing_payment_receipt WHERE primary_order_id=?",original);
        var historical=snapshot(f);
        assertTrue(quote(maker,original).at("/basis/reason").asText().contains("原支付凭证"));
        assertEquals(historical,snapshot(f));
    }

    @Test void manualExecutionOnlyHoldsUnusedRechargeAndTimeoutQueriesTheSameRefundBeforeFinishing() throws Exception {
        var f=owner("13900007606"); var maker=admin("13900007616"); var checker=admin("13900007626");
        buy(f,"P1","MONTH");
        hold(f,"spend-subscription",20000);
        wallet.settle(f.tenant,"spend-subscription",BigDecimal.valueOf(20000));
        var order=recharge(f,"approved-recharge-1");
        hold(f,"generation-used",300);
        wallet.settle(f.tenant,"generation-used",BigDecimal.valueOf(300));
        var approved=approve(maker,checker,order);
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_approved_refund WHERE order_id=?",order));
        assertNotEquals(0,call(post(ADMIN+"/"+approved+"/execution"),f.token,null).path("code").asInt());
        var exec=execute(checker,approved);
        var same=execute(checker,approved);
        var refund=exec.path("refundId").asText();
        assertEquals(refund,same.path("refundId").asText());
        assertEquals("9300",exec.path("refundPoints").asText());
        assertEquals("QUEUED",exec.path("status").asText());
        int amount=exec.path("amountFen").asInt();
        assertEquals(11625,amount);
        assertEquals(0,wallet.balance(f.tenant).frozen().intValueExact());
        assertEquals(0,wallet.balance(f.tenant).available().intValueExact());
        assertEquals(1,scalar("SELECT COUNT(*) FROM point_ledger WHERE event_key=?","cash-refund-hold:"+refund));
        var sentAt=Instant.now().plusSeconds(1);
        doThrow(new IllegalStateException("simulated network timeout")).when(channel).submit(argThat(r->r!=null&&refund.equals(r.id())));
        executions.process(approved,sentAt);
        assertEquals("PROCESSING",executions.status(UUID.fromString(approved)).status().name());
        assertEquals(0,scalar("SELECT COUNT(*) FROM point_ledger WHERE event_key=?","cash-refund:"+refund));
        var original=original(order);
        // The external simulator accepted the request; the caller lost its response.
        jdbc.update("INSERT INTO billing_mock_refund_provider(refund_id,payment_id,trade_no,original_fen,amount_fen) VALUES(?,?,?,?,?)",
                refund,original.get("payment_id"),original.get("trade_no"),12000,amount);
        executions.process(approved,sentAt.plusSeconds(120));
        executions.process(approved,sentAt.plusSeconds(600));
        assertEquals("SUCCEEDED",executions.status(UUID.fromString(approved)).status().name());
        verify(channel,times(1)).submit(argThat(r->r!=null&&refund.equals(r.id())));
        verify(channel,times(2)).query(argThat(r->r!=null&&refund.equals(r.id())));
        assertEquals(1,scalar("SELECT COUNT(*) FROM point_ledger WHERE event_key=?","cash-refund:"+refund));
        assertEquals(0,wallet.balance(f.tenant).available().intValueExact());
        assertEquals(0,wallet.balance(f.tenant).frozen().intValueExact());
        assertEquals(1,scalar("SELECT COUNT(*) FROM billing_mock_refund_provider WHERE refund_id=?",refund));
        var bill=bills.list(new TenantId(f.tenant),new PaymentBillQuery.Filter(null,null,null,null,order),1,20).items().getFirst();
        assertEquals(PaymentBillQuery.Status.PARTIAL_REFUND,bill.status());
        assertEquals(amount,bill.refundedFen());
        var subsequent=quote(maker,order);
        assertEquals("0",subsequent.at("/basis/batch/eligiblePoints").asText());
        assertEquals(0,subsequent.at("/basis/estimatedRefundFen").asInt());
    }

    @Test void insufficientProviderBalanceOrStaleApprovalCannotTouchPoints() throws Exception {
        var f=owner("13900007607"); var maker=admin("13900007617"); var checker=admin("13900007627");
        buy(f,"P1","MONTH");
        var order=recharge(f,"approved-recharge-2");
        var approved=approve(maker,checker,order);
        var original=original(order);
        jdbc.update("INSERT INTO billing_mock_refund_provider(refund_id,payment_id,trade_no,original_fen,amount_fen) VALUES(?,?,?,?,?)",
                UUID.randomUUID().toString(),original.get("payment_id"),original.get("trade_no"),12000,500);
        var before=snapshot(f);
        assertEquals(409,call(post(ADMIN+"/"+approved+"/execution"),checker,null).path("code").asInt());
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_approved_refund WHERE order_id=?",order));
        assertEquals(before,snapshot(f));
        jdbc.update("UPDATE point_batch SET expires_at=? WHERE tenant_id=? AND source_key=?",
                Timestamp.from(Instant.now().minusSeconds(2)),f.tenant,"recharge:"+order);
        var newBalance=snapshot(f);
        assertTrue(ok(call(post(ADMIN+"/"+approved+"/execution"),checker,null)).path("quoteStale").asBoolean());
        assertEquals(newBalance,snapshot(f));
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_approved_refund WHERE order_id=?",order));
        assertFalse(channel.enabled(PayChannel.WECHAT));
        assertFalse(channel.enabled(PayChannel.ALIPAY));
    }

    @Test void annualRefundWaitsForServiceMonthEndAndDoesNotGrantNextMonth() throws Exception {
        var f=owner("13900007608"); var maker=admin("13900007618"); var checker=admin("13900007628");
        var order=buy(f,"P1","YEAR");
        var approved=approve(maker,checker,order);
        var exec=execute(checker,approved); var refund=exec.path("refundId").asText();
        Instant cutoff=Instant.parse(exec.path("cutoffAt").asText());
        executions.process(approved,cutoff.minusMillis(1));
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_mock_refund_provider WHERE refund_id=?",refund));
        assertEquals("ACTIVE",jdbc.queryForObject("SELECT status FROM billing_contract WHERE id=?",String.class,order));
        assertEquals(20000,wallet.balance(f.tenant).available().intValueExact());
        executions.process(approved,cutoff);
        assertEquals("ENDED",jdbc.queryForObject("SELECT status FROM billing_contract WHERE id=?",String.class,order));
        assertEquals(1,scalar("SELECT months_granted FROM billing_contract WHERE id=?",order));
        assertEquals(0,scalar("SELECT COUNT(*) FROM point_ledger WHERE event_key=?","contract-month:"+order+":2"));
        assertEquals(1,scalar("SELECT COUNT(*) FROM billing_mock_refund_provider WHERE refund_id=?",refund));
        assertEquals("SUCCEEDED",executions.status(UUID.fromString(approved)).status().name());
        assertEquals("PAID",jdbc.queryForObject("SELECT status FROM billing_order WHERE id=?",String.class,order));
    }

    @Test void missingOriginalRefundIsQueriedBeforeRetryingTheSameNumber() throws Exception {
        var f=owner("13900007609"); var maker=admin("13900007619"); var checker=admin("13900007629");
        buy(f,"P1","MONTH"); var order=recharge(f,"approved-recharge-3");
        var approved=approve(maker,checker,order); var refund=execute(checker,approved).path("refundId").asText();
        doThrow(new IllegalStateException("before provider accepts"))
                .doCallRealMethod().when(channel).submit(argThat(r->r!=null&&refund.equals(r.id())));
        var first=Instant.now().plusSeconds(1);
        executions.process(approved,first);
        assertEquals(0,scalar("SELECT COUNT(*) FROM billing_mock_refund_provider WHERE refund_id=?",refund));
        executions.process(approved,first.plusSeconds(120));
        var sequence=inOrder(channel);
        sequence.verify(channel).query(argThat(r->r!=null&&refund.equals(r.id())));
        sequence.verify(channel).submit(argThat(r->r!=null&&refund.equals(r.id())));
        sequence.verify(channel).query(argThat(r->r!=null&&refund.equals(r.id())));
        sequence.verify(channel).submit(argThat(r->r!=null&&refund.equals(r.id())));
        assertEquals("SUCCEEDED",executions.status(UUID.fromString(approved)).status().name());
        assertEquals(1,scalar("SELECT COUNT(*) FROM point_ledger WHERE event_key=?","cash-refund-hold:"+refund));
        assertEquals(1,scalar("SELECT COUNT(*) FROM billing_mock_refund_provider WHERE refund_id=?",refund));
    }

    private Map<String,Object> original(String order) {
        return jdbc.queryForMap("SELECT payment_id,trade_no FROM billing_payment_receipt WHERE primary_order_id=?",order);
    }
    private int scalar(String sql,String key){return jdbc.queryForObject(sql,Integer.class,key);}
    private String approve(String maker,String checker,String order)throws Exception {
        var id=ok(call(post(ADMIN),maker,request(order,quote(maker,order)))).path("id").asText();
        assertEquals("APPROVED",ok(decide(checker,id,"APPROVE")).path("status").asText());return id;
    }
    private JsonNode execute(String actor,String id)throws Exception {return ok(call(post(ADMIN+"/"+id+"/execution"),actor,null)).path("execution");}

    private record Fixture(String tenant,String user,String token) {}
    private Fixture owner(String phone) {
        var tenant=new TenantId(UUID.randomUUID().toString()); var user=new UserId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'隔离退款报价测试')",tenant.value());
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",user.value(),phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'OWNER')",
                tenant.value(),user.value(),UUID.randomUUID().toString());
        return new Fixture(tenant.value(),user.value(),jwt.issue(user,Optional.of(tenant),MemberRole.OWNER,SysRole.USER));
    }
    private String admin(String phone) {
        var id=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO platform_admin_account(id,username,display_name,status,phone,can_manage_admins,created_at,updated_at)
                VALUES(?,?,'退款测试管理员','ACTIVE',?,FALSE,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """,id,"refund-"+id.substring(0,8),phone);
        var token=jwt.issue(new UserId(id),Optional.empty(),null,SysRole.ADMIN);
        var now=Instant.now();
        admins.login(admins.account(id).orElseThrow(),jwt.parse(token).sessionId().orElseThrow(),now.plusSeconds(1800),now);
        return token;
    }
    private String buy(Fixture f,String plan,String term) throws Exception {
        var quote=ok(call(post(BILLING+"/contracts/quotes"),f.token,Map.of("planCode",plan,"term",term)));
        var order=ok(call(post(BILLING+"/contracts/quotes/"+quote.path("id").asText()+"/checkout"),f.token,
                Map.of("termsVersion",ContractCatalog.TERMS_VERSION))).path("orderId").asText();
        complete(f,order);
        ok(call(post(BILLING+"/contracts/refresh"),f.token,null));
        return order;
    }
    private String recharge(Fixture f,String key)throws Exception {
        var order=ok(call(post(BILLING+"/points/orders").header("Idempotency-Key",key),f.token,Map.of("code","TOPUP_120_V41"))).path("orderId").asText();
        complete(f,order);
        return order;
    }
    private void complete(Fixture f,String order)throws Exception {
        var rules=ok(call(get(BILLING+"/checkout/rules").param("orderId",order),f.token,null));
        var pay=ok(call(post(BILLING+"/checkout/orders/"+order+"/prepare"),f.token,Map.of("version",rules.path("version").asText()+":"+rules.path("digest").asText()))).path("payment");
        ok(call(post(BILLING+"/payments/"+pay.path("paymentId").asText()+"/mock-complete"),f.token,
                Map.of("nonce",pay.path("mockNonce").asText(),"success",true)));
    }
    private void hold(Fixture f,String task,int amount) {
        wallet.reserve(f.tenant,task,null,f.user,BigDecimal.valueOf(amount));
    }
    private JsonNode quote(String admin,String id)throws Exception { return ok(call(get(ADMIN+"/quote/"+id),admin,null)); }
    private Map<String,?> request(String id,JsonNode quote) {
        return Map.of("orderId",id,"requestId",UUID.randomUUID().toString(),"fingerprint",quote.path("fingerprint").asText(),"note","按原单提出复核");
    }
    private JsonNode decide(String actor,String id,String result)throws Exception {
        return call(post(ADMIN+"/"+id+"/decision"),actor,Map.of("decision",result,"note","已核对留痕"));
    }
    private List<Object> snapshot(Fixture f) {
        var out=new ArrayList<>();
        var tables=Map.ofEntries(Map.entry("billing_order","id"),Map.entry("billing_payment","id"),
                Map.entry("billing_payment_receipt","payment_id"),Map.entry("billing_contract_quote","id"),Map.entry("billing_contract","id"),
                Map.entry("workspace_point_order","order_id"),Map.entry("point_wallet","tenant_id"),Map.entry("point_batch","id"),
                Map.entry("point_ledger","id"),Map.entry("billing_subscription","tenant_id"),Map.entry("point_reservation","id"));
        tables.forEach((table,column)->out.add(jdbc.queryForList("SELECT * FROM "+table+" WHERE tenant_id=? ORDER BY "+column,f.tenant)));
        out.add(jdbc.queryForList("""
                SELECT a.* FROM point_batch_allocation a JOIN point_reservation r ON r.id=a.reservation_id
                WHERE r.tenant_id=? ORDER BY a.reservation_id,a.batch_id
                """,f.tenant));
        return out;
    }
    private JsonNode call(MockHttpServletRequestBuilder req,String token,Object body)throws Exception {
        req.header("Authorization","Bearer "+token);
        if(body!=null)req.contentType("application/json").content(json.writeValueAsBytes(body));
        return json.readTree(mvc.perform(req).andReturn().getResponse().getContentAsString());
    }
    private JsonNode ok(JsonNode result) { assertEquals(0,result.path("code").asInt(),result.path("message").asText());return result.path("data"); }
}
