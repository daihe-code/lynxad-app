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
import com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter.TradeState;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
    private final Instant deadline = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1100);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final WorkspaceAccess access = mock(WorkspaceAccess.class);
    private final PlanContractService contracts = mock(PlanContractService.class);
    private final WorkspacePointOrders points = mock(WorkspacePointOrders.class);
    private final AlipayPaymentAdapter alipay = mock(AlipayPaymentAdapter.class);
    private final org.springframework.context.ApplicationEventPublisher events = mock(org.springframework.context.ApplicationEventPublisher.class);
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
        ReflectionTestUtils.setField(service, "events", events);
        ReflectionTestUtils.setField(service, "workspaceAccess", access);
        ReflectionTestUtils.setField(service, "billingJdbc", db);
        ReflectionTestUtils.setField(service, "contracts", contracts);
        ReflectionTestUtils.setField(service, "pointOrders", points);
        ReflectionTestUtils.setField(service, "checkoutRules", ApprovedCheckoutRulesTest.fixture(db,"service","refund","points",digest));
        db.execute("""
                CREATE TABLE billing_checkout (order_id VARCHAR PRIMARY KEY, tenant_id VARCHAR, payment_id VARCHAR,
                    actor_user_id VARCHAR, agreement_version VARCHAR, amount_fen INT, mode VARCHAR, accepted_at TIMESTAMP,
                    expires_at TIMESTAMP, code_url VARCHAR, code_issued_at TIMESTAMP, rules_digest VARCHAR, quote_digest VARCHAR)
                """);
        db.execute("CREATE TABLE billing_payment_receipt (tenant_id VARCHAR, order_id VARCHAR)");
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
        configure(action, Instant.now().truncatedTo(ChronoUnit.SECONDS));
    }

    private void configure(String action, Instant created) {
        boolean topUp = action.equals("TOPUP");
        OrderType type = topUp ? OrderType.POINT_RECHARGE
                : action.equals("UPGRADE") ? OrderType.UPGRADE : OrderType.FIRST_SUBSCRIBE;
        int amount = topUp ? 12000 : 79900;
        var order = new BillingOrder(id, tenant, PlanCode.P1, null, type, OrderStatus.PENDING_PAY,
                amount, amount, null, created, null);
        when(orders.findByIdForUpdate(tenant,id)).thenReturn(Optional.of(order));
        if (topUp) {
            db.update("INSERT INTO workspace_point_order VALUES (?,?, 'TOPUP_120_V41',9600,12,?)",
                    tenant.value(),id,ContractCatalog.TERMS_VERSION);
        } else {
            db.update("INSERT INTO billing_contract_quote VALUES (?,?,'owner',?,'MONTH',?,0,'source')",
                    tenant.value(),id,"{\"termsVersion\":\""+ContractCatalog.TERMS_VERSION+"\"}",action);
            when(contracts.orderStatus(tenant,id)).thenReturn(new PlanContractService.Quote(id,null,null,
                    PlanContractService.Action.valueOf(action),amount,0,null,null,deadline,"PENDING_PAY"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"START","NEXT","UPGRADE","TOPUP"})
    void agreementOnlyCanBeCancelledImmediatelyEvenWithGatewayOffline(String action) {
        configure(action);
        boolean recharge=action.equals("TOPUP");
        var accepted=service.prepareCheckout(tenant,id,agreement,true);
        assertTrue(accepted.pagePayReady());
        assertNull(accepted.alipayQrUrl());
        assertNull(accepted.payment());
        assertEquals("ALIPAY_READY",db.queryForObject("SELECT mode FROM billing_checkout",String.class));
        assertNull(db.queryForObject("SELECT code_issued_at FROM billing_checkout",Instant.class));
        assertEquals(digest,db.queryForObject("SELECT rules_digest FROM billing_checkout",String.class));
        assertEquals(accepted,service.prepareCheckout(tenant,id,agreement,true));
        assertEquals("PENDING_PAY",service.check(tenant,id).status());
        var cancelled=service.requestCancellation(tenant,id,recharge);
        assertEquals("CLOSED",cancelled.status());
        assertFalse(cancelled.cancellationRequested());
        assertEquals(cancelled,service.requestCancellation(tenant,id,recharge));
        assertNull(service.prepareCheckout(tenant,id,agreement,false).payment());
        assertEquals(PaymentStatus.FAILED,payments.findById(tenant,attempt).orElseThrow().status());
        verify(orders).save(any());
        verifyNoInteractions(alipay,events);
    }

    @ParameterizedTest
    @ValueSource(strings={"START","NEXT","UPGRADE","TOPUP"})
    void payClickPromotesSameAttemptAndClosesRealUnpaidTradeOnce(String action) {
        configure(action);
        boolean recharge=action.equals("TOPUP");
        var accepted=service.prepareCheckout(tenant,id,agreement,true);
        when(alipay.embeddedQrUrl(argThat(p->p.id().equals(attempt)),anyString(),eq(recharge),
                eq(accepted.order().paymentExpiresAt()))).thenReturn(URL+"&embedded");
        var signed=service.prepareCheckout(tenant,id,agreement,false);
        assertFalse(signed.pagePayReady());
        assertEquals(URL+"&embedded",signed.alipayQrUrl());
        assertEquals(URL,signed.payment().codeUrl());
        assertEquals(attempt,signed.payment().paymentId());
        assertEquals(accepted.order().paymentExpiresAt(),signed.order().paymentExpiresAt());
        assertEquals("ALIPAY_PAGE",db.queryForObject("SELECT mode FROM billing_checkout",String.class));
        assertNotNull(db.queryForObject("SELECT code_issued_at FROM billing_checkout",Instant.class));
        assertTrue(service.prepareCheckout(tenant,id,agreement,true).pagePayReady());
        verify(alipay).checkoutUrl(any(),anyString(),eq(recharge),any(Instant.class));
        verify(payments).save(any());
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.WAITING,null,null));
        when(alipay.close(attempt)).thenReturn(true);
        clearInvocations(alipay);
        assertEquals("CLOSED",service.requestCancellation(tenant,id,recharge).status());
        assertEquals("CLOSED",service.requestCancellation(tenant,id,recharge).status());
        verifyNoInteractions(alipay);
        verify(events).publishEvent(new PaymentCommandService.CancellationRequested(tenant,id));
        reconcile();
        reconcile();
        assertEquals("CLOSED",service.requestCancellation(tenant,id,recharge).status());
        assertNull(service.prepareCheckout(tenant,id,agreement,false).alipayQrUrl());
        verify(alipay).close(attempt);
    }

    @Test
    void cancelRacingPageSignatureCannotTreatAnIssuedLinkAsUnissued() throws Exception {
        configure("TOPUP");
        service.prepareCheckout(tenant,id,agreement,true);
        var order=orders.findByIdForUpdate(tenant,id);
        var signing=new CountDownLatch(1);
        var cancelling=new CountDownLatch(1);
        // Emulate the repository's FOR UPDATE with a real row lock in the H2 checkout transaction.
        doAnswer(call -> {
            if(signing.getCount()==0)cancelling.countDown();
            db.queryForObject("SELECT order_id FROM billing_checkout WHERE order_id=? FOR UPDATE",String.class,id);
            return order;
        }).when(orders).findByIdForUpdate(tenant,id);
        when(alipay.checkoutUrl(any(),anyString(),eq(true),any(Instant.class))).thenAnswer(call -> {
            signing.countDown();
            assertTrue(cancelling.await(5,TimeUnit.SECONDS));
            return URL;
        });
        try(var pool=Executors.newFixedThreadPool(2)) {
            var pay=pool.submit(()->service.prepareCheckout(tenant,id,agreement,false));
            assertTrue(signing.await(5,TimeUnit.SECONDS));
            var cancel=pool.submit(()->service.requestCancellation(tenant,id,true));
            assertEquals(attempt,pay.get(8,TimeUnit.SECONDS).payment().paymentId());
            assertEquals("CLOSED",cancel.get(8,TimeUnit.SECONDS).status());
        }
        assertNull(service.prepareCheckout(tenant,id,agreement,false).payment());
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.PAID,"race",12000));
        reconcile();
        assertEquals("PAID",service.check(tenant,id).status());
        assertEquals("PAID",service.requestCancellation(tenant,id,true).status());
        verify(alipay).checkoutUrl(any(),anyString(),eq(true),any(Instant.class));
        verify(alipay,never()).close(anyString());
        verify(points,never()).settle(any());
    }

    @Test
    void deferredPaymentRevalidatesConsentOwnerAmountAndReceipts() {
        configure("UPGRADE");
        service.prepareCheckout(tenant,id,agreement,true);
        assertThrows(BizException.class,()->service.prepareCheckout(tenant,id,"cashier-v1",false));
        assertThrows(BizException.class,()->service.openAlipayCheckout(tenant,id));
        assertEquals(1604,assertThrows(BizException.class,()->service.requestCancellation(tenant,id,true)).code());
        db.update("UPDATE billing_checkout SET amount_fen=1");
        assertEquals(1609,assertThrows(BizException.class,()->service.requestCancellation(tenant,id,false)).code());
        db.update("UPDATE billing_checkout SET amount_fen=79900");
        db.update("INSERT INTO billing_payment_receipt VALUES (?,?)",tenant.value(),id);
        assertEquals(1610,assertThrows(BizException.class,()->service.requestCancellation(tenant,id,false)).code());
        assertEquals(1610,assertThrows(BizException.class,()->service.prepareCheckout(tenant,id,agreement,false)).code());
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"无权限"));
        assertEquals(403,assertThrows(BizException.class,()->service.requestCancellation(tenant,id,false)).code());
        assertEquals(403,assertThrows(BizException.class,()->service.prepareCheckout(tenant,id,agreement,false)).code());
        verify(orders,never()).save(any());
        verifyNoInteractions(alipay);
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
        var created=orders.findByIdForUpdate(tenant,id).orElseThrow().createdAt();
        assertEquals(created.plus(15,ChronoUnit.MINUTES),first.order().paymentExpiresAt());
        boolean topUp = action.equals("TOPUP");
        if(topUp)verify(points,atLeastOnce()).requireRechargeSubscription(tenant);
        else {
            verify(contracts,atLeastOnce()).verifyPaymentOrder(any());
            assertEquals(deadline,contracts.orderStatus(tenant,id).expiresAt());
        }
        verify(alipay,times(2)).checkoutUrl(argThat(p -> p.id().equals(attempt)),anyString(),eq(topUp),
                eq(first.order().paymentExpiresAt()));
        verify(payments,times(1)).save(any());
        assertThrows(BizException.class, () -> service.openAlipayCheckout(tenant,id));
        db.update("UPDATE billing_checkout SET quote_digest='changed'");
        assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement));
    }

    @Test
    void shorterQuoteStillCapsBothAlipayPresentations() {
        configure("START");
        var sooner=Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(120);
        when(contracts.orderStatus(tenant,id)).thenReturn(new PlanContractService.Quote(id,null,null,
                PlanContractService.Action.START,79900,0,null,null,sooner,"AWAITING_PAYMENT"));
        assertEquals(sooner,service.prepareCheckout(tenant,id,agreement).order().paymentExpiresAt());
        verify(alipay).checkoutUrl(any(),anyString(),eq(false),eq(sooner));
        verify(alipay).embeddedQrUrl(any(),anyString(),eq(false),eq(sooner));
    }

    @Test
    void issuedTopUpKeepsPreviousDeadlineWhenResumedOrCancelled() {
        configure("TOPUP");
        service.prepareCheckout(tenant,id,agreement);
        var previous=payments.findById(tenant,attempt).orElseThrow().createdAt().plus(30,ChronoUnit.MINUTES);
        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(previous));
        assertEquals(previous,service.prepareCheckout(tenant,id,agreement).order().paymentExpiresAt());
        verify(alipay).checkoutUrl(any(),anyString(),eq(true),eq(previous));
        assertEquals("CLOSED",service.requestCancellation(tenant,id,true).status());
        reconcile();
        assertEquals(PaymentStatus.CREATED,payments.findById(tenant,attempt).orElseThrow().status());
        verify(alipay,never()).close(anyString());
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

    @ParameterizedTest
    @ValueSource(strings={"START","NEXT","UPGRADE","TOPUP"})
    void missingTradeBeforeIssuanceIsCancellableOnlyOnExplicitRequest(String action) {
        configure(action);
        when(alipay.checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class)))
                .thenThrow(new BizException(1610,"签发失败"));
        assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement));
        if(!action.equals("TOPUP"))db.update("UPDATE billing_checkout SET mode='NATIVE'"); // historical failed precreate
        var pending=service.check(tenant,id);
        assertEquals("PENDING_PAY",pending.status());
        assertNull(pending.cancellationNotice());
        assertEquals("CLOSED",service.close(tenant,id,action.equals("TOPUP")).status());
        assertEquals("CLOSED",service.close(tenant,id,action.equals("TOPUP")).status());
        assertEquals(PaymentStatus.FAILED,payments.findById(tenant,attempt).orElseThrow().status());
        verify(orders,times(1)).save(any());
        verify(alipay,never()).close(anyString());
        assertNull(service.prepareCheckout(tenant,id,agreement).payment());
    }

    @Test
    void legacyLinkIssuedQrOrReceiptNeverTreatedAsUnissued() {
        configure("START");
        service.prepareCheckout(tenant,id,agreement);
        db.update("UPDATE billing_checkout SET mode='LEGACY_ALI', code_issued_at=NULL");
        assertThrows(BizException.class, () -> service.close(tenant,id,false));
        db.update("UPDATE billing_checkout SET mode='NATIVE', code_url='https://qr.alipay.com/issued'");
        assertThrows(BizException.class, () -> service.close(tenant,id,false));
        db.update("UPDATE billing_checkout SET code_url=NULL");
        db.update("INSERT INTO billing_payment_receipt VALUES (?,?)",tenant.value(),id);
        assertThrows(BizException.class, () -> service.close(tenant,id,false));
        verify(orders,never()).save(any());
        verify(alipay,never()).close(anyString());
    }

    @Test
    void timeoutOrMismatchedAttemptCannotCancelAndOwnerIsRechecked() {
        configure("START");
        service.prepareCheckout(tenant,id,agreement);
        db.update("UPDATE billing_checkout SET code_issued_at=NULL");
        when(alipay.query(attempt)).thenThrow(new BizException(1610,"查询超时"))
                .thenReturn(new AlipayPaymentAdapter.Trade("other",Status.NOT_FOUND,null,null));
        assertEquals(1610,assertThrows(BizException.class, () -> service.close(tenant,id,false)).code());
        assertEquals(1609,assertThrows(BizException.class, () -> service.close(tenant,id,false)).code());
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"无权限"));
        assertEquals(403,assertThrows(BizException.class, () -> service.close(tenant,id,false)).code());
        verify(orders,never()).save(any());
        verify(alipay,never()).close(anyString());
    }

    @Test
    void paymentDuringCancellationWinsEvenWithoutLocalCode() {
        configure("NEXT");
        service.prepareCheckout(tenant,id,agreement);
        db.update("UPDATE billing_checkout SET code_issued_at=NULL");
        when(alipay.query(attempt)).thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.WAITING,null,null),
                new AlipayPaymentAdapter.Trade(attempt,Status.PAID,"trade",79900));
        when(alipay.close(attempt)).thenReturn(false);
        assertEquals("PAID",service.close(tenant,id,false).status());
        assertEquals("PAID",service.close(tenant,id,false).status());
        verify(contracts).paymentRecorded(any(),eq(false));
        verify(alipay,times(1)).close(attempt);
    }

    @ParameterizedTest
    @ValueSource(strings={"START","NEXT","UPGRADE","TOPUP"})
    void issuedLinkIsQueuedOnlyOnceAndNoNewCredentialCanBeIssued(String action) {
        configure(action);
        boolean recharge=action.equals("TOPUP");
        service.prepareCheckout(tenant,id,agreement);
        var pending=service.requestCancellation(tenant,id,recharge);
        assertEquals("CLOSED",pending.status());
        assertFalse(pending.cancellationRequested());
        assertEquals("CLOSED",service.requestCancellation(tenant,id,recharge).status());
        reconcile();
        assertEquals(PaymentStatus.CREATED,payments.findById(tenant,attempt).orElseThrow().status());
        verify(orders,times(1)).save(any());
        assertNull(service.prepareCheckout(tenant,id,agreement).payment());
        verify(alipay,times(1)).checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class));
        verify(alipay,never()).close(anyString());

        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(Instant.now().minusSeconds(5)));
        reconcile();
        assertEquals(PaymentStatus.FAILED,payments.findById(tenant,attempt).orElseThrow().status());
        assertEquals("CLOSED",service.check(tenant,id).status());
        assertFalse(service.requestCancellation(tenant,id,recharge).cancellationRequested());
    }

    @Test
    void cancellationDoesNotBypassOwnerTypeOrReceiptChecks() {
        configure("UPGRADE");
        service.prepareCheckout(tenant,id,agreement);
        assertEquals(1604,assertThrows(BizException.class,()->service.requestCancellation(tenant,id,true)).code());
        db.update("INSERT INTO billing_payment_receipt VALUES (?,?)",tenant.value(),id);
        assertEquals(1610,assertThrows(BizException.class,()->service.requestCancellation(tenant,id,false)).code());
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"无权限"));
        assertEquals(403,assertThrows(BizException.class,()->service.requestCancellation(tenant,id,false)).code());
        verify(orders,never()).save(any());
        verify(alipay,never()).close(anyString());
    }

    @ParameterizedTest
    @ValueSource(strings={"START","NEXT","UPGRADE","TOPUP"})
    void closedAttemptHasStableExpiryAndOnlyExplicitRenewalCanIssueAnotherCode(String action) {
        configure(action);
        var issued=service.prepareCheckout(tenant,id,agreement);
        assertFalse(issued.order().paymentExpired());
        assertFalse(service.check(tenant,id).paymentExpired());
        when(alipay.query(anyString())).thenAnswer(call -> {
            String current=call.getArgument(0);
            return new AlipayPaymentAdapter.Trade(current,attempt.equals(current)?Status.CLOSED:Status.NOT_FOUND,null,null);
        });
        var stopped=service.check(tenant,id);
        assertEquals("PENDING_PAY",stopped.status());
        assertTrue(stopped.paymentExpired());
        assertEquals(payments.findById(tenant,attempt).orElseThrow().completedAt(),stopped.paymentExpiresAt());
        assertTrue(stopped.paymentExpiresAt().isBefore(issued.order().paymentExpiresAt()));
        assertEquals(stopped,service.check(tenant,id));
        verify(alipay).checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class));
        verify(orders,never()).save(any());

        var renewed=service.prepareCheckout(tenant,id,agreement);
        assertEquals(id,renewed.order().orderId());
        assertFalse(renewed.order().paymentExpired());
        assertNotEquals(attempt,renewed.payment().paymentId());
        assertEquals(renewed.payment(),service.prepareCheckout(tenant,id,agreement).payment());
    }

    @Test
    void expiredTopUpKeepsOriginalDeadlineEvenAfterRepeatedChecks() {
        configure("TOPUP");
        service.prepareCheckout(tenant,id,agreement);
        Instant expired=Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.SECONDS);
        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(expired));
        var checked=service.check(tenant,id);
        assertTrue(checked.paymentExpired());
        assertEquals(expired,checked.paymentExpiresAt());
        assertEquals(checked,service.check(tenant,id));
        assertEquals("CLOSED",service.requestCancellation(tenant,id,true).status());
        reconcile();
        assertEquals("CLOSED",service.requestCancellation(tenant,id,true).status());
        verify(alipay).checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class));
    }

    private void reconcile() {
        var foundation=mock(com.lynx.ad.modules.tenant.application.WorkspaceFoundation.class);
        ReflectionTestUtils.setField(service,"foundation",foundation);
        when(foundation.lockForDispatch(tenant.value())).thenReturn(true);
        service.reconcileCheckout(tenant,id);
    }

    @Test
    void noPaymentClosesWithoutWaitingForWorker() {
        configure("START");
        assertEquals("CLOSED",service.requestCancellation(tenant,id,false).status());
        verifyNoInteractions(alipay,events);
    }

    @Test
    void blockedGatewayRunsOnlyAfterCommitAndDoesNotHoldCancellationResponse() throws Exception {
        configure("START");
        service.prepareCheckout(tenant,id,agreement);
        var foundation=mock(com.lynx.ad.modules.tenant.application.WorkspaceFoundation.class);
        ReflectionTestUtils.setField(service,"foundation",foundation);
        when(foundation.lockForDispatch(tenant.value())).thenReturn(true);
        var querying=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        when(alipay.query(attempt)).thenAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            querying.countDown();
            assertTrue(release.await(5,TimeUnit.SECONDS));
            return new AlipayPaymentAdapter.Trade(attempt,Status.WAITING,null,null);
        });
        when(alipay.close(attempt)).thenReturn(true);
        try (var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.registerBean(org.springframework.transaction.event.TransactionalEventListenerFactory.class);
            context.registerBean(ExpiredCheckoutWorker.class,()->new ExpiredCheckoutWorker(db,service));
            context.refresh();
            ReflectionTestUtils.setField(service,"events",context);
            var transaction=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
            transaction.executeWithoutResult(tx -> {
                context.publishEvent(new PaymentCommandService.CancellationRequested(tenant,id));
                tx.setRollbackOnly();
            });
            try {
                transaction.executeWithoutResult(tx -> {
                    assertEquals("CLOSED",service.requestCancellation(tenant,id,false).status());
                    verify(foundation,never()).lockForDispatch(anyString());
                });
                assertTrue(querying.await(3,TimeUnit.SECONDS));
                verify(alipay,never()).close(anyString());
            } finally {
                release.countDown();
            }
            verify(payments,timeout(3000).times(2)).save(any());
            verify(orders).save(any());
            verify(alipay).close(attempt);
            verify(foundation).lockForDispatch(tenant.value());
        }
    }

    @Test
    void livePageCannotBeCancelledOnMissingTradeAndExpiredQuoteCannotBeExtended() {
        configure("START");
        service.prepareCheckout(tenant,id,agreement);
        var blocked = assertThrows(BizException.class, () -> service.closePackageCheckout(tenant,id));
        assertTrue(blocked.getMessage().contains("失效，届时可取消"));
        assertEquals(blocked.getMessage(),service.check(tenant,id).cancellationNotice());
        Instant expired = Instant.now().minusSeconds(5);
        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(expired));
        when(contracts.orderStatus(tenant,id)).thenReturn(new PlanContractService.Quote(id,null,null,
                PlanContractService.Action.START,79900,0,null,null,expired,"PENDING_PAY"));
        assertEquals(409,assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement)).code());
        verify(alipay,times(1)).checkoutUrl(any(),anyString(),anyBoolean(),any(Instant.class));
        verify(alipay,never()).close(anyString());
    }

    private void expireQuote() {
        Instant expired=Instant.now().minusSeconds(5);
        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(expired));
        when(contracts.orderStatus(tenant,id)).thenReturn(new PlanContractService.Quote(id,null,null,
                PlanContractService.Action.START,79900,0,null,null,expired,"AWAITING_PAYMENT"));
    }

    @Test
    void checkAutomaticallyClosesExpiredUnpaidSubscription() {
        configure("START");
        service.prepareCheckout(tenant,id,agreement);
        expireQuote();
        assertEquals("CLOSED",service.check(tenant,id).status());
        assertEquals("CLOSED",service.close(tenant,id,false).status());
        verify(orders,times(1)).save(any());
        verify(alipay,never()).close(anyString());
    }

    @Test
    void expiredQuoteWithoutPaymentOrCashierReleasesPendingOrder() {
        configure("START");
        expireQuote();
        assertEquals("CLOSED",service.check(tenant,id).status());
        verifyNoInteractions(alipay);
    }

    private void prepareWorkerTables() {
        db.execute("CREATE TABLE sys_tenant (id VARCHAR, status VARCHAR)");
        db.execute("CREATE TABLE billing_order (id VARCHAR, tenant_id VARCHAR, status VARCHAR, paid_at TIMESTAMP, type VARCHAR,cancellation_requested_at TIMESTAMP, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        db.execute("CREATE TABLE billing_payment (order_id VARCHAR, tenant_id VARCHAR, status VARCHAR)");
        db.execute("ALTER TABLE billing_contract_quote ADD status VARCHAR DEFAULT 'AWAITING_PAYMENT'");
        db.execute("ALTER TABLE billing_contract_quote ADD expires_at TIMESTAMP");
        // Both the worker query and the mocked contract must see the same deadline as the cashier.
        db.update("UPDATE billing_contract_quote SET expires_at=(SELECT expires_at FROM billing_checkout WHERE order_id=?) WHERE id=?",id,id);
        db.update("INSERT INTO sys_tenant VALUES (?,'ACTIVE')",tenant.value());
        db.update("INSERT INTO billing_order VALUES (?,?,'PENDING_PAY',NULL,'FIRST_SUBSCRIBE',NULL,CURRENT_TIMESTAMP)",id,tenant.value());
    }

    @Test
    void expiryJobRechecksUnderLockAndRetriesUnknownOutcome() {
        configure("START");
        service.prepareCheckout(tenant,id,agreement);
        expireQuote();
        var foundation=mock(com.lynx.ad.modules.tenant.application.WorkspaceFoundation.class);
        ReflectionTestUtils.setField(service,"foundation",foundation);
        when(foundation.lockForDispatch(tenant.value())).thenReturn(true);
        prepareWorkerTables();
        var worker=new ExpiredCheckoutWorker(db,service);
        when(alipay.query(attempt)).thenThrow(new BizException(1610,"查询超时"))
                .thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.NOT_FOUND,null,null));
        worker.tick();
        verify(orders,never()).save(any());
        worker.tick();
        verify(orders).save(argThat(o->o.status()==OrderStatus.CLOSED));
        verify(foundation,times(2)).lockForDispatch(tenant.value());
    }

    @Test
    void scheduledWorkerFindsVoidedAttemptAfterRestartAndRetriesWithoutReopeningOrder() {
        configure("TOPUP");
        service.prepareCheckout(tenant,id,agreement);
        assertEquals("CLOSED",service.requestCancellation(tenant,id,true).status());
        var foundation=mock(com.lynx.ad.modules.tenant.application.WorkspaceFoundation.class);
        ReflectionTestUtils.setField(service,"foundation",foundation);
        when(foundation.lockForDispatch(tenant.value())).thenReturn(true);
        prepareWorkerTables();
        db.update("UPDATE billing_order SET type='POINT_RECHARGE',status='CLOSED',cancellation_requested_at=CURRENT_TIMESTAMP");
        db.update("INSERT INTO billing_payment VALUES (?,?,'CREATED')",id,tenant.value());
        when(alipay.query(attempt)).thenThrow(new BizException(1610,"查询超时"))
                .thenReturn(new AlipayPaymentAdapter.Trade(attempt,Status.WAITING,null,null));
        when(alipay.close(attempt)).thenReturn(true);
        var worker=new ExpiredCheckoutWorker(db,service);
        worker.tick();
        assertEquals(PaymentStatus.CREATED,payments.findById(tenant,attempt).orElseThrow().status());
        worker.tick();
        verify(alipay).close(attempt);
        assertEquals(PaymentStatus.FAILED,payments.findById(tenant,attempt).orElseThrow().status());
        assertEquals("CLOSED",service.check(tenant,id).status());
    }

    @Test
    void expiredTopUpWithoutCodeCannotStartAnotherFifteenMinuteWindow() {
        configure("TOPUP",Instant.now().minusSeconds(901));
        assertEquals("CLOSED",service.prepareCheckout(tenant,id,agreement).order().status());
        verifyNoInteractions(alipay);
        verify(payments,never()).save(any());
    }

    @Test
    void expiredTopUpRenewsPaymentOnlyUnderOriginalOrder() {
        configure("TOPUP");
        service.prepareCheckout(tenant,id,agreement);
        db.update("UPDATE billing_checkout SET expires_at=?",java.sql.Timestamp.from(Instant.now().minusSeconds(5)));
        when(alipay.query(anyString())).thenAnswer(call ->
                new AlipayPaymentAdapter.Trade(call.getArgument(0),Status.NOT_FOUND,null,null));
        assertEquals("PENDING_PAY",service.check(tenant,id).status());
        var renewed = service.prepareCheckout(tenant,id,agreement);
        assertEquals(URL,renewed.payment().codeUrl());
        assertNotEquals(attempt,renewed.payment().paymentId());
        assertEquals("ALIPAY_PAGE",db.queryForObject("SELECT mode FROM billing_checkout WHERE order_id=?",String.class,id));
        var payment=payments.findById(tenant,renewed.payment().paymentId()).orElseThrow();
        assertEquals(id,payment.orderId());
        assertEquals(orders.findByIdForUpdate(tenant,id).orElseThrow().createdAt().plus(15,ChronoUnit.MINUTES),renewed.order().paymentExpiresAt());
    }

    @Test
    void wechatRequiresDefinitiveMissingTradeAndNoIssuedQr() {
        configure("TOPUP");
        properties.getPayment().setMode("live");
        var wechat=mock(WechatPaymentAdapter.class);
        ReflectionTestUtils.setField(service,"wechat",wechat);
        var payment=id.replace("-","");
        var missing=new WechatPaymentAdapter.Trade(TradeState.NOT_FOUND,null,null,null);
        when(wechat.queryPayment(payment)).thenReturn(missing);
        when(wechat.create(any(),any())).thenThrow(new BizException(1610,"签发失败"));
        assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement));
        when(wechat.queryPayment(payment)).thenReturn(
                new WechatPaymentAdapter.Trade(TradeState.USER_PAYING,null,null,null),missing);
        assertThrows(BizException.class, () -> service.close(tenant,id,true));
        db.update("UPDATE billing_checkout SET code_url='weixin://wxpay/issued'");
        assertThrows(BizException.class, () -> service.close(tenant,id,true));
        db.update("UPDATE billing_checkout SET code_url=NULL");
        assertEquals("CLOSED",service.close(tenant,id,true).status());
        verify(wechat,never()).closeUnpaid(anyString());
    }

    @Test
    void nonOwnerCannotObtainPaymentLink() {
        configure("START");
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"无权限"));
        assertEquals(403,assertThrows(BizException.class, () -> service.prepareCheckout(tenant,id,agreement)).code());
        verifyNoInteractions(alipay, payments);
    }
}
