package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter.Status;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(classes=LynxAdApplication.class,properties={"lynx.ad.billing.checkout-expiry-poll-ms=3600000",
        "lynx.ad.billing.point-expiry-poll-ms=3600000","lynx.ad.billing.legacy-order-creation=false","lynx.ad.workspace-pricing.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CheckoutCancellationIT extends AbstractContainerIT {
    private static final String BASE="/api/v1/billing";
    private static final String ROOT=BASE+"/contracts";
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean AlipayPaymentAdapter alipay;
    @Autowired ExpiredCheckoutWorker worker;
    @Autowired PointWalletService wallet;

    @Test void replacementCanPayWhileTheOldGatewayAttemptIsUnresolved() throws Exception {
        var owner=fixture("13900009758");
        var other=fixture("13900009759");
        String id=checkout(owner,quote(owner,"P3","MONTH"));
        var rules=ok(request(get(BASE+"/checkout/rules"),owner.token,null));
        assertEquals("MOCK",rules.path("channel").asText());
        var consent=Map.of("version",rules.path("version").asText()+":"+rules.path("digest").asText());
        var prepare=BASE+"/checkout/orders/"+id+"/prepare";
        String attempt=ok(request(post(prepare),owner.token,consent)).at("/payment/paymentId").asText();
        // Represent an already-issued signed link without ever contacting a payment provider.
        jdbc.update("UPDATE billing_payment SET channel='ALIPAY' WHERE id=?",attempt);
        assertEquals("ALIPAY",ok(request(get(BASE+"/checkout/rules").param("orderId",id),owner.token,null)).path("channel").asText());
        jdbc.update("UPDATE billing_checkout SET mode='ALIPAY_PAGE',code_issued_at=CURRENT_TIMESTAMP WHERE order_id=?",id);
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.NOT_FOUND,null,null));
        String close=BASE+"/orders/"+id+"/close";
        assertEquals(1604,request(post(close),other.token,Map.of()).path("code").asInt());
        assertFalse(ok(request(get(BASE+"/orders/pending"),owner.token,null)).path("cancellationRequested").asBoolean());
        assertEquals("CLOSED",ok(request(post(close),owner.token,Map.of())).path("status").asText());
        verify(alipay,timeout(5000)).query(attempt); // No browser check or scheduled tick is needed.
        assertFalse(ok(request(get(BASE+"/orders/pending"),owner.token,null)).hasNonNull("orderId"));
        assertFalse(ok(request(post(prepare),owner.token,consent)).hasNonNull("payment"));
        assertEquals("CLOSED",ok(request(get(BASE+"/bills/history"),owner.token,null)).at("/items/0/status").asText());
        var replacement=checkout(owner,quote(owner,"P2","MONTH"));
        assertNotEquals(id,replacement);
        assertTrue(ok(request(post(BASE+"/checkout/orders/"+replacement+"/prepare"),owner.token,consent)).hasNonNull("payment"));
        verify(alipay,times(1)).query(attempt);
        worker.tick();
        verify(alipay,never()).close(anyString());
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.WAITING,null,null));
        when(alipay.close(attempt)).thenReturn(true);
        worker.tick();
        worker.tick();
        verify(alipay).close(attempt);
        assertEquals("CLOSED",ok(request(post(close),owner.token,Map.of())).path("status").asText());
        assertEquals(replacement,ok(request(get(BASE+"/orders/pending"),owner.token,null)).path("orderId").asText());
    }

    @Test void voidedTopUpIsReconciledWithoutCreditingOrBlockingTheReplacement() throws Exception {
        var f=fixture("13900009760");
        var rules=ok(request(get(BASE+"/checkout/rules"),f.token,null));
        var consent=Map.of("version",rules.path("version").asText()+":"+rules.path("digest").asText());
        String subscription=checkout(f,quote(f,"P1","MONTH"));
        var pay=ok(request(post(BASE+"/checkout/orders/"+subscription+"/prepare"),f.token,consent)).path("payment");
        ok(request(post(BASE+"/payments/"+pay.path("paymentId").asText()+"/mock-complete"),f.token,
                Map.of("success",true,"nonce",pay.path("mockNonce").asText())));
        ok(request(post(ROOT+"/refresh"),f.token,null));
        long initial=wallet.balance(f.tenant.value()).available().longValueExact();
        String id=ok(request(post(BASE+"/points/orders").header("Idempotency-Key","cancellation-recharge"),
                f.token,Map.of("code","TOPUP_120_V41"))).path("orderId").asText();
        String attempt=ok(request(post(BASE+"/checkout/orders/"+id+"/prepare"),f.token,consent)).at("/payment/paymentId").asText();
        jdbc.update("UPDATE billing_payment SET channel='ALIPAY' WHERE id=?",attempt);
        jdbc.update("UPDATE billing_checkout SET mode='ALIPAY_PAGE',code_issued_at=CURRENT_TIMESTAMP WHERE order_id=?",id);
        when(alipay.query(attempt)).thenThrow(new com.lynx.ad.common.exception.BizException(1610,"查询超时"))
                .thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.PAID,"cancel-race-"+attempt,12000));
        String close=BASE+"/points/orders/"+id+"/close";
        assertEquals("CLOSED",ok(request(post(close),f.token,null)).path("status").asText());
        verify(alipay,timeout(5000)).query(attempt);
        assertFalse(ok(request(get(BASE+"/points/orders/pending"),f.token,null)).hasNonNull("orderId"));
        var replacement=ok(request(post(BASE+"/points/orders").header("Idempotency-Key","replacement-recharge"),
                f.token,Map.of("code","TOPUP_360_V41"))).path("orderId").asText();
        worker.tick();
        worker.tick();
        var paid=ok(request(post(close),f.token,null));
        assertEquals("PAID",paid.path("status").asText());
        assertFalse(paid.path("cancellationRequested").asBoolean());
        verify(alipay,never()).close(attempt);
        assertEquals(initial,wallet.balance(f.tenant.value()).available().longValueExact());
        assertEquals("REVIEW",ok(request(post(BASE+"/orders/"+id+"/after-sales/reconcile"),f.token,null)).path("fulfillment").asText());
        assertTrue(ok(request(post(BASE+"/checkout/orders/"+replacement+"/prepare"),f.token,consent)).hasNonNull("payment"));
    }

    private record Fixture(TenantId tenant,String token){}
    private Fixture fixture(String phone) {
        var tenant=new TenantId(UUID.randomUUID().toString());var owner=new UserId(UUID.randomUUID().toString());
        jdbc.update("INSERT INTO sys_tenant(id,name,workspace_kind) VALUES(?,'隔离订阅履约测试',?)",tenant.value(),"PERSONAL");
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,?)",owner.value(),phone);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'OWNER')",tenant.value(),owner.value(),UUID.randomUUID().toString());
        return new Fixture(tenant,jwt.issue(owner,Optional.of(tenant),MemberRole.OWNER,SysRole.USER));
    }
    private JsonNode quote(Fixture f,String code,String term)throws Exception{return ok(request(post(ROOT+"/quotes"),f.token,Map.of("planCode",code,"term",term)));}
    private String checkout(Fixture f,JsonNode quote)throws Exception{return ok(request(post(ROOT+"/quotes/"+quote.path("id").asText()+"/checkout"),f.token,Map.of("termsVersion",ContractCatalog.TERMS_VERSION))).path("orderId").asText();}
    private JsonNode request(MockHttpServletRequestBuilder req,String token,Object body)throws Exception{
        req.header("Authorization","Bearer "+token);
        if(body!=null)req.contentType("application/json").content(json.writeValueAsBytes(body));
        return json.readTree(mvc.perform(req).andReturn().getResponse().getContentAsString());
    }
    private JsonNode ok(JsonNode response){assertEquals(0,response.path("code").asInt(),response.path("message").asText());return response.path("data");}
}
