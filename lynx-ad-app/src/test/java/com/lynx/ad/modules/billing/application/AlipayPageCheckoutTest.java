package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.billing.domain.port.PaymentRepository;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter.Status;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

class AlipayPageCheckoutTest {
    private static final String URL = "https://openapi.alipay.com/gateway.do?method=alipay.trade.page.pay";
    private final TenantId tenant = new TenantId("workspace");
    private final String id = UUID.randomUUID().toString();
    private final String attempt = "ali_" + id.replace("-", "");
    private final Instant deadline = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(500);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final WorkspaceAccess access = mock(WorkspaceAccess.class);
    private final PlanContractService contracts = mock(PlanContractService.class);
    private final WorkspacePointOrders points = mock(WorkspacePointOrders.class);
    private final AlipayPaymentAdapter alipay = mock(AlipayPaymentAdapter.class);
    private final LynxAdProperties properties = new LynxAdProperties();
    private final PaymentCommandService service = new PaymentCommandService(orders, payments, null, null,
            null, alipay, null, properties, null, null);
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + id + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1"));
    private final String digest = PurchaseOffers.digest(ContractCatalog.TERMS_VERSION + "\nservice\nrefund\npoints");
    private final String agreement = ContractCatalog.TERMS_VERSION + ":" + digest;

    @BeforeEach
    void setup() {
        properties.getPayment().setMode("alipay");
        service.checkoutTransactions(new DataSourceTransactionManager(db.getDataSource()));
        ReflectionTestUtils.setField(service, "workspaceAccess", access);
        ReflectionTestUtils.setField(service, "billingJdbc", db);
        ReflectionTestUtils.setField(service, "contracts", contracts);
        ReflectionTestUtils.setField(service, "pointOrders", points);
        ReflectionTestUtils.setField(service, "checkoutRules", new CheckoutRules(db,"service","refund","points",digest));
        db.execute("""
                CREATE TABLE billing_checkout (order_id VARCHAR PRIMARY KEY, tenant_id VARCHAR, payment_id VARCHAR,
                    actor_user_id VARCHAR, agreement_version VARCHAR, amount_fen INT, mode VARCHAR, accepted_at TIMESTAMP,
                    expires_at TIMESTAMP, code_url VARCHAR, code_issued_at TIMESTAMP, rules_digest VARCHAR, quote_digest VARCHAR)
                """);
        db.execute("""
                CREATE TABLE billing_contract_quote (tenant_id VARCHAR, id VARCHAR, buyer_id VARCHAR,
                    sku_json VARCHAR, term VARCHAR, action VARCHAR, bonus_points BIGINT, source_fingerprint VARCHAR)
                """);
        db.execute("""
                CREATE TABLE workspace_point_order (tenant_id VARCHAR, order_id VARCHAR, sku VARCHAR,
                    points BIGINT, validity_months INT, terms_version VARCHAR)
                """);
        when(access.require(MemberRole.OWNER)).thenReturn(
                new WorkspaceAccess.Membership("member", tenant.value(), "owner", MemberRole.OWNER, 1));
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt, Status.NOT_FOUND, null, null));
        when(alipay.checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class))).thenReturn(URL);
        doAnswer(call -> {
            BillingPayment p = call.getArgument(0);
            when(payments.findById(tenant,p.id())).thenReturn(Optional.of(p));
            return null;
        }).when(payments).save(any());
    }

    private void configure(String action) {
        boolean topUp = action.equals("TOPUP");
        OrderType type = topUp ? OrderType.POINT_RECHARGE
                : action.equals("UPGRADE") ? OrderType.UPGRADE : OrderType.FIRST_SUBSCRIBE;
        int amount = topUp ? 12000 : 79900;
        var order = new BillingOrder(id, tenant, PlanCode.P1, null, type, OrderStatus.PENDING_PAY,
                amount, amount, null, Instant.now(), null);
        when(orders.findByIdForUpdate(tenant,id)).thenReturn(Optional.of(order));
        if (topUp) {
            db.update("INSERT INTO workspace_point_order VALUES (?,?, 'TOPUP_120_V41',9600,12,?)",
                    tenant.value(),id,ContractCatalog.TERMS_VERSION);
        } else {
            db.update("INSERT INTO billing_contract_quote VALUES (?,?,'owner','{}','MONTH',?,0,'source')",
                    tenant.value(),id,action);
            when(contracts.orderStatus(tenant,id)).thenReturn(new PlanContractService.Quote(id,null,null,
                    PlanContractService.Action.valueOf(action),amount,0,null,null,deadline,"PENDING_PAY",null,null));
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"START","NEXT","UPGRADE","TOPUP"})
    void pagePayRequiresConsentAndResumesSameOrder(String action) {
        configure(action);
        assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,"cashier-v1"));
        verifyNoInteractions(alipay);
        var first = service.prepareCheckout(tenant,id,agreement);
        assertEquals(URL,first.payment().codeUrl());
        assertEquals(attempt,first.payment().paymentId());
        assertEquals("ALIPAY_PAGE",db.queryForObject("SELECT mode FROM billing_checkout",String.class));
        assertEquals(digest,db.queryForObject("SELECT rules_digest FROM billing_checkout",String.class));
        assertNull(db.queryForObject("SELECT code_url FROM billing_checkout",String.class));
        var retry = service.prepareCheckout(tenant,id,agreement);
        assertEquals(first.payment(),retry.payment());
        assertEquals(first.order().paymentExpiresAt(),retry.order().paymentExpiresAt());
        boolean topUp = action.equals("TOPUP");
        if(topUp)verify(points,atLeastOnce()).requireRechargeSubscription(tenant);
        else {
            verify(contracts,atLeastOnce()).verifyPaymentOrder(any());
            assertEquals(deadline,first.order().paymentExpiresAt());
        }
        verify(alipay,times(2)).checkoutUrl(argThat(p -> p.id().equals(attempt)),anyString(),eq(topUp),
                eq(first.order().paymentExpiresAt()));
        verify(payments,times(1)).save(any());
        assertThrows(BizException.class, () -> service.openAlipayCheckout(tenant,id));
        db.update("UPDATE billing_checkout SET quote_digest='changed'");
        assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement));
    }

    @Test
    void failedQrWithoutTradeCanResumeButCannotDuplicateAnExistingTrade() {
        configure("START");
        var current = service.prepareCheckout(tenant,id,agreement);
        db.update("UPDATE billing_checkout SET mode='NATIVE',code_issued_at=NULL");
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.WAITING,null,null));
        var waiting = service.prepareCheckout(tenant,id,agreement);
        assertTrue(waiting.confirming());
        assertNull(waiting.payment());
        String qr = "https://qr.alipay.com/issued";
        db.update("UPDATE billing_checkout SET code_url=?",qr);
        assertEquals(qr,service.prepareCheckout(tenant,id,agreement).payment().codeUrl());
        verify(alipay,times(1)).checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class));

        db.update("UPDATE billing_checkout SET code_url=NULL");
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.NOT_FOUND,null,null));
        var resumed = service.prepareCheckout(tenant,id,agreement);
        assertEquals(current,resumed);
        verify(payments,times(1)).save(any());
    }

    @Test
    void livePageCannotBeCancelledOnMissingTradeAndExpiredQuoteCannotBeExtended() {
        configure("START");
        service.prepareCheckout(tenant,id,agreement);
        var blocked = assertThrows(BizException.class, () -> service.closePackageCheckout(tenant,id));
        assertTrue(blocked.getMessage().contains("失效，届时可取消"));
        Instant expired = Instant.now().minusSeconds(5);
        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(expired));
        when(contracts.orderStatus(tenant,id)).thenReturn(new PlanContractService.Quote(id,null,null,
                PlanContractService.Action.START,79900,0,null,null,expired,"PENDING_PAY",null,null));
        assertEquals(409,assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement)).code());
        verify(alipay,times(1)).checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class));
        verify(alipay,never()).close(anyString());
    }

    @Test
    void expiredTopUpRenewsPaymentOnlyUnderOriginalOrder() {
        configure("TOPUP");
        service.prepareCheckout(tenant,id,agreement);
        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(Instant.now().minusSeconds(5)));
        when(alipay.query(anyString())).thenAnswer(call ->
                new AlipayPaymentAdapter.Trade(call.getArgument(0),Status.NOT_FOUND,null,null));
        var renewed = service.prepareCheckout(tenant,id,agreement);
        assertEquals(URL,renewed.payment().codeUrl());
        assertNotEquals(attempt,renewed.payment().paymentId());
        assertEquals("ALIPAY_PAGE",db.queryForObject("SELECT mode FROM billing_checkout WHERE order_id=?",String.class,id));
        assertEquals(id,payments.findById(tenant,renewed.payment().paymentId()).orElseThrow().orderId());
    }

    @Test
    void nonOwnerCannotObtainPaymentLink() {
        configure("START");
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"无权限"));
        assertEquals(403,assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement)).code());
        verifyNoInteractions(alipay, payments);
    }
}
