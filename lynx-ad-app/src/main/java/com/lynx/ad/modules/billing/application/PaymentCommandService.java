package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.IdempotencyKey;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.idempotency.IdempotencyService;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.billing.api.dto.OrderView;
import com.lynx.ad.modules.billing.api.dto.PaymentView;
import com.lynx.ad.modules.billing.domain.model.BillingOrder;
import com.lynx.ad.modules.billing.domain.model.BillingPayment;
import com.lynx.ad.modules.billing.domain.model.OrderStatus;
import com.lynx.ad.modules.billing.domain.model.OrderType;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.model.PaymentStatus;
import com.lynx.ad.modules.billing.domain.model.Subscription;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.billing.domain.port.PaymentPort;
import com.lynx.ad.modules.billing.domain.port.PaymentRepository;
import com.lynx.ad.modules.billing.domain.port.SubscriptionRepository;
import com.lynx.ad.modules.billing.domain.service.PeriodPolicy;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.MockPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentCommandService {

    static final java.time.Duration PAYMENT_WINDOW=java.time.Duration.ofMinutes(15);

    private static final DateTimeFormatter CHECKOUT_TIME = DateTimeFormatter.ofPattern("M月d日 HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final SubscriptionSupport subscriptionSupport;
    private final PaymentPort paymentPort;
    private final AlipayPaymentAdapter alipay;
    private final MockPaymentAdapter mockPaymentAdapter;
    private final LynxAdProperties properties;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;
    @org.springframework.beans.factory.annotation.Autowired private WorkspacePointOrders pointOrders;
    @org.springframework.beans.factory.annotation.Autowired private com.lynx.ad.modules.tenant.application.WorkspaceFoundation foundation;
    @org.springframework.beans.factory.annotation.Autowired private com.lynx.ad.modules.tenant.application.WorkspaceAccess workspaceAccess;
    @org.springframework.beans.factory.annotation.Autowired private org.springframework.jdbc.core.JdbcTemplate billingJdbc;
    @org.springframework.beans.factory.annotation.Autowired private PlanContractService contracts;
    @org.springframework.beans.factory.annotation.Autowired private PaymentAfterSales afterSales;
    @org.springframework.beans.factory.annotation.Autowired private com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter wechat;
    private TransactionTemplate checkoutTx;
    @org.springframework.beans.factory.annotation.Autowired
    void checkoutTransactions(org.springframework.transaction.PlatformTransactionManager manager) {
        checkoutTx=new TransactionTemplate(manager);
        checkoutTx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    @org.springframework.beans.factory.annotation.Autowired private CheckoutRules checkoutRules;
    @org.springframework.beans.factory.annotation.Autowired private org.springframework.context.ApplicationEventPublisher events;
    record CancellationRequested(TenantId tenant, String orderId) {}
    public static final String CASHIER_AGREEMENT="cashier-v1";
    private record Cashier(String payment,String mode,int amount,Instant expires,String code,Instant codeIssued) {
        // Only our explicit pre-signing state proves no external page exists. Null timestamps alone
        // are not proof: legacy pages/QR attempts may already be payable.
        boolean reservedPage(BillingPayment attempt) {
            return "ALIPAY_READY".equals(mode) && attempt.channel()==PayChannel.ALIPAY
                    && code==null && codeIssued==null && expires!=null
                    && attempt.status()==PaymentStatus.CREATED && attempt.channelTradeNo()==null;
        }

        String cancellationNotice(BillingPayment attempt,ChannelProgress progress) {
            if(progress==ChannelProgress.CONFIRMING)return "原订单正在确认付款，请稍后核对";
            if(progress!=ChannelProgress.NOT_FOUND || neverIssued(attempt))return null;
            if(expires==null)return "渠道尚未确认原付款单状态，请稍后核对，不要重复付款";
            String credential=attempt.channel()==PayChannel.ALIPAY && !"NATIVE".equals(mode) ? "支付宝付款链接" : "付款码";
            return credential+"仍有效，将于 "+CHECKOUT_TIME.format(expires)+"（北京时间）失效，届时可取消。";
        }

        private boolean neverIssued(BillingPayment attempt) {
            // A legacy page URL may be in a browser even when neither column was ever populated.
            return code==null && codeIssued==null && expires!=null
                    && attempt.status()==PaymentStatus.CREATED && attempt.channelTradeNo()==null
                    && ("NATIVE".equals(mode) || ("ALIPAY_PAGE".equals(mode) && attempt.channel()==PayChannel.ALIPAY));
        }
    }
    public record CheckoutView(OrderView order,PaymentView payment,boolean confirming,boolean pagePayReady,
                               String alipayQrUrl) {}
    private enum ChannelProgress { NOT_ISSUED, NOT_FOUND, WAITING, CONFIRMING, ATTEMPT_CLOSED, TERMINAL }

    public PaymentCommandService(
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            SubscriptionRepository subscriptionRepository,
            SubscriptionSupport subscriptionSupport,
            PaymentPort paymentPort,
            AlipayPaymentAdapter alipay,
            MockPaymentAdapter mockPaymentAdapter,
            LynxAdProperties properties,
            IdempotencyService idempotencyService,
            ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.subscriptionSupport = subscriptionSupport;
        this.paymentPort = paymentPort;
        this.alipay = alipay;
        this.mockPaymentAdapter = mockPaymentAdapter;
        this.properties = properties;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public PaymentView create(TenantId tenantId, String orderId, String idempotencyKey, boolean deferAlipayCheckout) {
        if (foundation != null) foundation.ensure(tenantId.value());
        BillingOrder order = orderRepository
                .findByIdForUpdate(tenantId, orderId)
                .orElseThrow(() -> new BizException(1604, "订单不存在"));
        requireRechargeOwner(order);
        if(checkoutRules!=null&&checkoutRules.requiresAgreement(order))throw new BizException(1603,"请从收银台确认适用协议");
        if(cashier(order)!=null)throw new BizException(1603,"请从原订单的收银台继续支付");
        requirePayable(order);
        Optional<BillingPayment> existingAlipay = alipayPayment(order);
        if (existingAlipay.isPresent() || properties.getPayment().isAlipay()) {
            if (!deferAlipayCheckout) return issueAlipayCheckout(order, existingAlipay);
            var payment = existingAlipay.orElseGet(() -> newAlipayPayment(order));
            String url = "/subscription/alipay-checkout?order=" + order.id()
                    + "&kind=" + (order.type() == OrderType.POINT_RECHARGE ? "recharge" : "package");
            return PaymentView.from(payment, url, null);
        }
        if (properties.getPayment().isLive() || order.type() == OrderType.POINT_RECHARGE || contractOrder(order)) idempotencyKey = "order:"+orderId;
        else if(idempotencyKey != null) idempotencyKey=orderId+":"+idempotencyKey;
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<String> replay =
                    idempotencyService.findReplay(tenantId, new IdempotencyKey("pay:" + idempotencyKey));
            if (replay.isPresent()) {
                try {
                    return objectMapper.readValue(replay.get(), PaymentView.class);
                } catch (Exception ex) {
                    throw new BizException(9999, "幂等回放失败");
                }
            }
        }
        String paymentId = properties.getPayment().isLive() ? order.id().replace("-","") : UUID.randomUUID().toString();
        PaymentPort.PaymentCreateResult created = paymentPort.create(new PaymentPort.PaymentCreateCommand(
                tenantId.value(),
                order.id(),
                paymentId,
                order.payableFen(),
                order.type() == OrderType.POINT_RECHARGE ? "拾个向积分充值" : order.planCode().displayName(),
                properties.getPayment().getWechat().getNotifyUrl()));
        Instant now = Instant.now();
        BillingPayment payment = new BillingPayment(
                paymentId,
                tenantId,
                order.id(),
                created.channel(),
                PaymentStatus.CREATED,
                order.payableFen(),
                created.channelTradeNo(),
                created.mockNonce(),
                now,
                null);
        paymentRepository.save(payment);
        PaymentView view = PaymentView.from(payment, created.codeUrl(), created.mockNonce());
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            try {
                idempotencyService.saveReplay(
                        tenantId, new IdempotencyKey("pay:" + idempotencyKey), objectMapper.writeValueAsString(view));
            } catch (Exception ex) {
                throw new BizException(9999, "幂等写入失败");
            }
        }
        return view;
    }

    @Transactional
    public PaymentView openAlipayCheckout(TenantId tenantId, String orderId) {
        lockWorkspace(tenantId);
        var order = orderRepository.findByIdForUpdate(tenantId, orderId)
                .orElseThrow(() -> new BizException(1604, "订单不存在"));
        requireOrderOwner(order);
        var cashier=cashier(order);
        if(cashier!=null&&!"LEGACY_ALI".equals(cashier.mode))throw new BizException(1603,"请从原订单的收银台继续支付");
        requirePayable(order);
        var existing = alipayPayment(order);
        if (existing.isEmpty()) {
            throw new BizException(1603, "尚未签发原付款凭证，请从收银台确认协议后继续");
        }
        return issueAlipayCheckout(order, existing);
    }

    public record CheckoutTerms(String version,String digest,String service,String refund,String points,PayChannel channel) {}

    private PayChannel configuredChannel() {
        var payment=properties.getPayment();
        if(payment.isAlipay())return PayChannel.ALIPAY;
        if(payment.isLive())return PayChannel.WECHAT;
        return payment.isMock()?PayChannel.MOCK:null;
    }

    @Transactional(readOnly=true)
    public CheckoutTerms checkoutRules(TenantId tenant,String id){
        workspaceAccess.require(MemberRole.OWNER);
        var terms=checkoutRules.published();
        var channel=configuredChannel();
        if(id!=null){
            var order=orderRepository.findById(tenant,id).orElseThrow(()->new BizException(1604,"订单不存在"));
            terms=checkoutRules.forOrder(order);
            // Resuming a payment must reflect its persisted channel, even after a configuration change.
            var attempts=paymentRepository.findByOrder(tenant,id);
            if(!attempts.isEmpty())channel=attempts.stream().map(BillingPayment::channel).distinct().count()==1
                    ?attempts.getFirst().channel():null;
        }
        return new CheckoutTerms(terms.version(),terms.digest(),terms.service(),terms.refund(),terms.points(),channel);
    }

    public CheckoutView prepareCheckout(TenantId tenant,String id,String agreement) {
        return prepareCheckout(tenant,id,agreement,false);
    }

    public CheckoutView prepareCheckout(TenantId tenant,String id,String agreement,boolean deferPagePay) {
        var initialized=checkoutTx.execute(s->initializeCheckout(tenant,id,agreement,deferPagePay));
        if(initialized!=null)return initialized; // A verified terminal state was committed, not rolled back as an error.
        return checkoutTx.execute(s->issueCheckout(tenant,id,deferPagePay));
    }

    private CheckoutView initializeCheckout(TenantId tenant,String id,String agreement,boolean deferPagePay) {
        var order=lockCheckoutOrder(tenant,id);
        if(order.status()!=OrderStatus.PENDING_PAY)return checkoutView(order,null,null,false);
        if(order.cancellationRequested())return checkoutView(order,null,null,false);
        requirePersonalProduct(order);
        var evidence=checkoutRules.evidence(order,agreement);
        var existingCashier=cashier(order);
        if(expireOrder(order,existingCashier))return checkoutView(order,null,null,false);
        if(existingCashier!=null && evidence.rules()!=null && billingJdbc.queryForObject("""
                SELECT COUNT(*) FROM billing_checkout WHERE order_id=? AND tenant_id=? AND rules_digest=? AND quote_digest=?
                """,Integer.class,id,tenant.value(),evidence.rules(),evidence.quote())!=1)
            throw new BizException(409,"原订单的金额或协议已变化，请先核对并关闭原单");
        if(existingCashier!=null)return renewCheckout(order,existingCashier,deferPagePay);
        var attempts=paymentRepository.findByOrder(tenant,id);
        if(attempts.size()>1)throw new BizException(1610,"原订单有多笔渠道记录，请先核对原单");
        BillingPayment payment=attempts.isEmpty()?null:attempts.getFirst();
        // Check the real channel under the workspace lock before offering any old payment attempt.
        if(payment!=null&&payment.channel()==PayChannel.ALIPAY)refreshAlipay(order,payment,false);
        if(payment!=null&&payment.channel()==PayChannel.WECHAT)refreshWechat(order,payment,false);
        if(order.status()!=OrderStatus.PENDING_PAY)return checkoutView(order,null,null,false);
        requirePayable(order);
        if(order.payableFen()==0&&contractOrder(order)&&payment==null) {
            contracts.settleCredit(order,workspaceAccess.require(MemberRole.OWNER).userId(),evidence);
            return checkoutView(order,null,null,false);
        }
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS),expires=null;
        String mode;
        if(payment==null) {
            PayChannel channel=configuredChannel();
            if(channel==null)throw new BizException(1605,"当前支付通道不可用");
            var paymentId=channel==PayChannel.ALIPAY?alipayPaymentId(id):channel==PayChannel.WECHAT?id.replace("-",""):UUID.randomUUID().toString();
            String nonce=channel==PayChannel.MOCK?mockPaymentAdapter.expectedNonce(paymentId,order.payableFen(),tenant.value()):null;
            payment=new BillingPayment(paymentId,tenant,id,channel,PaymentStatus.CREATED,order.payableFen(),null,nonce,now,null);
            mode=checkoutMode(channel,deferPagePay);
            expires=checkoutExpiry(order,now);
            paymentRepository.save(payment);
        } else {
            mode=switch(payment.channel()) { case ALIPAY -> "LEGACY_ALI"; case WECHAT -> "LEGACY_WX"; default -> "NATIVE"; };
            if("LEGACY_ALI".equals(mode))expires=alipay.checkoutExpiresAt(payment);
        }
        if(payment.amountFen()!=order.payableFen())throw new BizException(1609,"原支付金额与确认的订单金额不一致");
        var owner=workspaceAccess.require(MemberRole.OWNER);
        billingJdbc.update("""
                INSERT INTO billing_checkout(order_id,tenant_id,payment_id,actor_user_id,agreement_version,amount_fen,mode,accepted_at,expires_at,rules_digest,quote_digest)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """,id,tenant.value(),payment.id(),owner.userId(),evidence.version(),order.payableFen(),mode,Timestamp.from(now),ts(expires),evidence.rules(),evidence.quote());
        return null; // Persist the payment ID and consent before issuing a payment link or QR code.
    }

    private static String checkoutMode(PayChannel channel,boolean deferPagePay) {
        if(channel!=PayChannel.ALIPAY)return "NATIVE";
        return deferPagePay ? "ALIPAY_READY" : "ALIPAY_PAGE";
    }

    private Instant checkoutExpiry(BillingOrder order,Instant now) {
        // Only new attempts use this window. Resume an issued link with its persisted deadline.
        var expires=order.createdAt().plus(PAYMENT_WINDOW).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        if(contractOrder(order)) {
            var quote=contracts.orderStatus(order.tenantId(),order.id());
            if(quote==null)throw new BizException(409,"原报价已失效，请重新报价");
            if(quote.expiresAt().isBefore(expires))expires=quote.expiresAt().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        }
        if(!expires.isAfter(now.plusSeconds(65)))throw new BizException(409,"订单即将到期，请取消后重新下单");
        return expires;
    }

    /** A new channel attempt is allowed only after the old one is confirmed unpayable. The business order never changes. */
    private CheckoutView renewCheckout(BillingOrder order,Cashier cashier,boolean deferPagePay) {
        var payment=cashierPayment(order,cashier);
        var progress=inspectCheckout(order,payment,cashier);
        if(progress==ChannelProgress.TERMINAL||progress==ChannelProgress.CONFIRMING)
            return checkoutView(order,cashier,null,progress==ChannelProgress.CONFIRMING);
        boolean expired=cashier.expires!=null&&!cashier.expires.isAfter(Instant.now());
        if(!expired&&progress!=ChannelProgress.ATTEMPT_CLOSED)return null;
        requirePayable(order); // In particular, do not extend an expired subscription quote.
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS),expires=checkoutExpiry(order,now);
        if(progress!=ChannelProgress.ATTEMPT_CLOSED) {
            if(channelClose(payment))markAttemptClosed(payment);
            else {
                progress=inspectCheckout(order,payment,cashier);
                if(progress==ChannelProgress.TERMINAL||progress==ChannelProgress.CONFIRMING)
                    return checkoutView(order,cashier,null,progress==ChannelProgress.CONFIRMING);
                if(progress!=ChannelProgress.ATTEMPT_CLOSED)
                    throw new BizException(1610,"原付款凭证尚未确认失效，请核对原单后重试");
            }
        }
        String random=UUID.randomUUID().toString(),compact=random.replace("-","");
        String newId=switch(payment.channel()){case ALIPAY->"ali_"+compact;case WECHAT->compact;case MOCK->random;};
        String nonce=payment.channel()==PayChannel.MOCK?mockPaymentAdapter.expectedNonce(newId,order.payableFen(),order.tenantId().value()):null;
        paymentRepository.save(new BillingPayment(newId,order.tenantId(),order.id(),payment.channel(),PaymentStatus.CREATED,
                order.payableFen(),null,nonce,now,null));
        if(billingJdbc.update("""
                UPDATE billing_checkout SET payment_id=?,mode=?,expires_at=?,code_url=NULL,code_issued_at=NULL
                WHERE tenant_id=? AND order_id=? AND payment_id=?
                """,newId,checkoutMode(payment.channel(),deferPagePay),ts(expires),order.tenantId().value(),order.id(),payment.id())!=1)
            throw new BizException(1610,"原订单已变化，请重新核对");
        return null;
    }

    private CheckoutView issueCheckout(TenantId tenant,String id,boolean deferPagePay) {
        var order=lockCheckoutOrder(tenant,id);
        var cashier=cashier(order);
        if(order.status()!=OrderStatus.PENDING_PAY || order.cancellationRequested())return checkoutView(order,cashier,null,false);
        var payment=cashierPayment(order,cashier);
        var progress=inspectCheckout(order,payment,cashier);
        if(progress==ChannelProgress.ATTEMPT_CLOSED)
            return new CheckoutView(expiredAttempt(order,payment,cashier),null,false,false,null);
        if(progress==ChannelProgress.TERMINAL||progress==ChannelProgress.CONFIRMING)
            return checkoutView(order,cashier,null,progress==ChannelProgress.CONFIRMING);
        if(payment.status()==PaymentStatus.FAILED&&payment.channel()!=PayChannel.MOCK)
            throw new BizException(1610,"渠道状态与原付款凭证不一致，请先核对原单");
        if(cashier.expires!=null&&!cashier.expires.isAfter(Instant.now()))return checkoutView(order,cashier,null,false);
        requirePayable(order);
        if(progress==ChannelProgress.NOT_ISSUED)guardNoOtherPayment(order,payment);
        if(payment.channel()==PayChannel.MOCK)
            return checkoutView(order,cashier,PaymentView.from(payment,null,payment.mockNonce()),false);
        String code=cashier.code;
        if(payment.channel()==PayChannel.ALIPAY) {
            // Honor any already-issued QR or legacy link. Never start a second payment for it.
            if(code!=null)return checkoutView(order,cashier,PaymentView.from(payment,code,null),false);
            if("NATIVE".equals(cashier.mode)&&progress!=ChannelProgress.NOT_FOUND)
                return checkoutView(order,cashier,null,true);
            if(deferPagePay)return new CheckoutView(OrderView.from(order,cashier.expires),null,false,true,null);
            boolean recharge=order.type()==OrderType.POINT_RECHARGE;
            String title=recharge?"拾个向积分充值":"拾个向 "+order.planCode().displayName();
            String url=alipay.checkoutUrl(payment,title,recharge,cashier.expires);
            if(url==null||url.isBlank())throw new BizException(1610,"暂时无法打开支付宝收银台，请稍后重试");
            // Two locally signed presentations of one Page Pay attempt. No second channel trade or deadline.
            String qrUrl=alipay.embeddedQrUrl(payment,title,recharge,cashier.expires);
            // Re-sign on resume using the same payment ID and deadline. Do not store signed URLs.
            if(cashier.codeIssued==null && billingJdbc.update("""
                    UPDATE billing_checkout SET mode=?,code_issued_at=?
                    WHERE tenant_id=? AND order_id=? AND payment_id=?
                    ""","LEGACY_ALI".equals(cashier.mode)?cashier.mode:"ALIPAY_PAGE",
                    Timestamp.from(Instant.now()),tenant.value(),id,payment.id())!=1)
                throw new BizException(1610,"原订单已变化，请重新核对");
            return new CheckoutView(OrderView.from(order,cashier.expires),PaymentView.from(payment,url,null),false,false,qrUrl);
        }
        if(code==null||"LEGACY_WX".equals(cashier.mode)&&
                (cashier.codeIssued==null||cashier.codeIssued.plusSeconds(6900).isBefore(Instant.now()))) {
            String title=order.type()==OrderType.POINT_RECHARGE?"拾个向积分充值":order.planCode().displayName();
            code=wechat.create(new PaymentPort.PaymentCreateCommand(tenant.value(),id,payment.id(),
                    order.payableFen(),title,properties.getPayment().getWechat().getNotifyUrl()),cashier.expires).codeUrl();
            if(code==null||code.isBlank())throw new BizException(1610,"原订单付款码暂不可用，请核对后重试");
            billingJdbc.update("UPDATE billing_checkout SET code_url=?,code_issued_at=? WHERE tenant_id=? AND order_id=?",
                    code,Timestamp.from(Instant.now()),tenant.value(),id);
        }
        return checkoutView(order,cashier,PaymentView.from(payment,code,null),false);
    }

    private CheckoutView checkoutView(BillingOrder order,Cashier cashier,PaymentView payment,boolean confirming) {
        return new CheckoutView(OrderView.from(order,cashier==null?null:cashier.expires),payment,confirming,false,null);
    }

    private BillingOrder lockCheckoutOrder(TenantId tenant,String id) {
        lockWorkspace(tenant);
        var order=orderRepository.findByIdForUpdate(tenant,id).orElseThrow(()->new BizException(1604,"原订单不存在"));
        requireOrderOwner(order);
        return order;
    }

    private Cashier cashier(BillingOrder order) {
        if(billingJdbc==null)return null;
        return billingJdbc.query("""
                SELECT payment_id,mode,amount_fen,expires_at,code_url,code_issued_at FROM billing_checkout WHERE tenant_id=? AND order_id=?
                """,(r,i)->new Cashier(r.getString(1),r.getString(2),r.getInt(3),instant(r.getTimestamp(4)),r.getString(5),instant(r.getTimestamp(6))),
                order.tenantId().value(),order.id()).stream().findFirst().orElse(null);
    }

    private BillingPayment cashierPayment(BillingOrder order,Cashier cashier) {
        if(cashier==null||cashier.amount!=order.payableFen())throw new BizException(1609,"原订单付款凭证不完整");
        return paymentRepository.findById(order.tenantId(),cashier.payment)
                .filter(p->order.id().equals(p.orderId())&&p.amountFen()==cashier.amount)
                .orElseThrow(()->new BizException(1609,"原订单付款凭证不匹配"));
    }

    private ChannelProgress inspectCheckout(BillingOrder order,BillingPayment payment,Cashier cashier) {
        var progress=ChannelProgress.WAITING;
        if(cashier.reservedPage(payment)) {
            progress=ChannelProgress.NOT_ISSUED;
        } else if(payment.channel()==PayChannel.ALIPAY) {
            var trade=alipay.query(payment.id());
            applyAlipayTrade(order,payment,trade);
            if(trade.status()==AlipayPaymentAdapter.Status.NOT_FOUND)progress=ChannelProgress.NOT_FOUND;
            if(trade.status()==AlipayPaymentAdapter.Status.CLOSED)progress=ChannelProgress.ATTEMPT_CLOSED;
        } else if(payment.channel()==PayChannel.WECHAT) {
            var trade=wechat.queryPayment(payment.id());
            applyWechatTrade(order,payment,trade);
            if(trade.state()==WechatPaymentAdapter.TradeState.CLOSED)progress=ChannelProgress.ATTEMPT_CLOSED;
            if(trade.state()==WechatPaymentAdapter.TradeState.NOT_FOUND)progress=ChannelProgress.NOT_FOUND;
            if(trade.state()==WechatPaymentAdapter.TradeState.USER_PAYING)progress=ChannelProgress.CONFIRMING;
        }
        if((progress==ChannelProgress.NOT_FOUND||progress==ChannelProgress.NOT_ISSUED)
                &&cashier.expires!=null&&!cashier.expires.isAfter(Instant.now()))progress=ChannelProgress.ATTEMPT_CLOSED;
        if(progress==ChannelProgress.ATTEMPT_CLOSED)markAttemptClosed(payment);
        return order.status()!=OrderStatus.PENDING_PAY?ChannelProgress.TERMINAL:progress;
    }

    private boolean channelClose(BillingPayment payment) {
        return switch(payment.channel()) {
            case ALIPAY -> alipay.close(payment.id());
            case WECHAT -> wechat.closeUnpaid(payment.id());
            case MOCK -> true;
        };
    }

    private OrderView expiredAttempt(BillingOrder order,BillingPayment payment,Cashier cashier) {
        // A closed attempt does not close the business order. Keep a stable end time for older clients.
        Instant end=payment.completedAt();
        if(cashier.expires!=null && end!=null && cashier.expires.isBefore(end))end=cashier.expires;
        return OrderView.expiredPayment(order,end);
    }

    private void markAttemptClosed(BillingPayment payment) {
        if(payment.status()==PaymentStatus.CREATED) {
            payment.fail(Instant.now());
            paymentRepository.save(payment);
        }
    }

    private void guardNoOtherPayment(BillingOrder order,BillingPayment current) {
        // Keep inconsistent historical orders open for reconciliation, even when the latest attempt is missing.
        if(order.paidAt()!=null || current!=null && current.status()==PaymentStatus.SUCCEEDED
                || paymentRepository.findByOrder(order.tenantId(),order.id()).stream()
                    .anyMatch(p -> p.status()==PaymentStatus.SUCCEEDED
                            || p.status()==PaymentStatus.CREATED && (current==null || !current.id().equals(p.id())))
                || billingJdbc.queryForObject("""
                        SELECT COUNT(*) FROM billing_payment_receipt WHERE tenant_id=? AND order_id=?
                        """,Integer.class,order.tenantId().value(),order.id())!=0)
            throw new BizException(1610,"原订单有收款或其他付款记录，请核对支付结果，不要重复付款");
    }

    private OrderView closeCashier(BillingOrder order,Cashier cashier) {
        var payment=cashierPayment(order,cashier);
        var progress=inspectCheckout(order,payment,cashier);
        if(progress==ChannelProgress.TERMINAL)return OrderView.from(order);
        var notice=cashier.cancellationNotice(payment,progress);
        if(notice!=null) {
            if(order.cancellationRequested())return OrderView.from(order,cashier.expires);
            throw new BizException(1610,notice);
        }
        guardNoOtherPayment(order,payment);
        if(payment.channel()==PayChannel.MOCK || progress==ChannelProgress.NOT_ISSUED || progress==ChannelProgress.ATTEMPT_CLOSED
                || progress==ChannelProgress.NOT_FOUND && cashier.neverIssued(payment)) {
            closeAlipay(order,payment);
        } else {
            if(channelClose(payment))closeAlipay(order,payment);
            else {
                var current=inspectCheckout(order,payment,cashier);
                if(current==ChannelProgress.ATTEMPT_CLOSED)closeAlipay(order,payment);
                else if(current!=ChannelProgress.TERMINAL)
                    throw new BizException(1610,"渠道尚未确认取消结果，请稍后核对原订单");
            }
        }
        return OrderView.from(order);
    }

    private static Timestamp ts(Instant value){return value==null?null:Timestamp.from(value);}
    private static Instant instant(Timestamp value){return value==null?null:value.toInstant();}

    private PaymentView issueAlipayCheckout(BillingOrder order, Optional<BillingPayment> existing) {
        var payment = existing.orElseGet(() -> newAlipayPayment(order));
        if (alipay.expired(payment, Instant.now())) return PaymentView.from(payment, null, null);
        boolean recharge = order.type() == OrderType.POINT_RECHARGE;
        String title = recharge ? "拾个向积分充值" : "拾个向 " + order.planCode().displayName();
        String url = alipay.checkoutUrl(payment, title, recharge);
        if (url == null || url.isBlank()) throw new BizException(1610, "暂时无法打开支付宝收银台，请稍后重试");
        // A persisted row means a signed gateway URL may be in a browser. This includes payments from older versions.
        if (existing.isEmpty()) paymentRepository.save(payment);
        return PaymentView.from(payment, url, null);
    }

    private BillingPayment newAlipayPayment(BillingOrder order) {
        if (paymentRepository.findById(order.tenantId(), order.id().replace("-", "")).isPresent()) {
            throw new BizException(1603, "请先核实原支付渠道的订单状态");
        }
        return new BillingPayment(alipayPaymentId(order.id()), order.tenantId(), order.id(), PayChannel.ALIPAY,
                PaymentStatus.CREATED, order.payableFen(), null, null, Instant.now(), null);
    }

    private static void requirePersonalProduct(BillingOrder order) {
        if (order.planCode()!=null && order.planCode().teamPlan()) throw new BizException(409,"套餐已停售");
    }

    private void requirePayable(BillingOrder order) {
        requirePersonalProduct(order);
        if (order.status() != OrderStatus.PENDING_PAY) throw new BizException(1603, "订单状态不允许支付");
        if(order.cancellationRequested())throw new BizException(1603,"订单取消处理中，请勿重复支付");
        if(afterSales!=null)afterSales.guardCheckout(order);
        if (order.type() == OrderType.POINT_RECHARGE) pointOrders.requireRechargeSubscription(order.tenantId());
        if (contractOrder(order)) contracts.verifyPaymentOrder(order);
    }

    private boolean expireOrder(BillingOrder order,Cashier cashier) {
        if(order.status()!=OrderStatus.PENDING_PAY) return false;
        var now=Instant.now();
        if(cashier!=null && (cashier.expires==null || cashier.expires.isAfter(now))) return false;
        if(order.type()==OrderType.POINT_RECHARGE) {
            if(order.createdAt().plus(PAYMENT_WINDOW).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).isAfter(now))return false;
        } else {
            if(!contractOrder(order))return false;
            var quote=contracts.orderStatus(order.tenantId(),order.id());
            if(quote==null || !"AWAITING_PAYMENT".equals(quote.status()) || quote.expiresAt().isAfter(now)
                    || quote.amountFen()!=order.payableFen()) return false;
        }
        if(cashier!=null) {
            // Recheck the current attempt under the same locks as an explicit cancellation and a callback.
            closeCashier(order,cashier);
        } else {
            if(!paymentRepository.findByOrder(order.tenantId(),order.id()).isEmpty()) return false;
            guardNoOtherPayment(order,null);
            order.close();
            orderRepository.save(order);
        }
        return true;
    }

    private record VoidedAttempt(BillingPayment payment,Instant expires) {}

    void reconcileCheckout(TenantId tenant,String id) {
        var attempt=checkoutTx.execute(tx -> {
            if(!foundation.lockForDispatch(tenant.value()))return null;
            var order=orderRepository.findByIdForUpdate(tenant,id).orElse(null);
            if(order==null || order.status()==OrderStatus.PAID)return null;
            if(order.cancellationRequested())cancelPending(order); // Pre-cutover requests.
            else if(order.status()==OrderStatus.PENDING_PAY)expireOrder(order,cashier(order));
            else if(order.status()==OrderStatus.CLOSED && order.cancellationRequestedAt()!=null) {
                var cashier=cashier(order);
                var payment=validateCancellation(order,cashier);
                if(payment!=null && payment.status()==PaymentStatus.CREATED)
                    return new VoidedAttempt(payment,cashier==null?null:cashier.expires);
            }
            return null;
        });
        if(attempt!=null)closeVoidedAttempt(tenant,id,attempt);
    }

    // No workspace/order locks during gateway I/O. A callback can win while we wait;
    // re-read under the settlement lock before recording either outcome.
    private void closeVoidedAttempt(TenantId tenant,String id,VoidedAttempt attempt) {
        var payment=attempt.payment();
        var ali=payment.channel()==PayChannel.ALIPAY?alipay.query(payment.id()):null;
        var wx=payment.channel()==PayChannel.WECHAT?wechat.queryPayment(payment.id()):null;
        var now=Instant.now();
        if(ali!=null) {
            if(!payment.id().equals(ali.paymentId()))throw new BizException(1609,"支付单与订单不一致");
            if(ali.status()==null)return;
            if(ali.status()==AlipayPaymentAdapter.Status.NOT_FOUND &&
                    (attempt.expires()==null ? !alipay.expired(payment,now) : attempt.expires().isAfter(now)))return;
            if(ali.status()==AlipayPaymentAdapter.Status.WAITING && !channelClose(payment))return;
        } else if(wx!=null) {
            if(wx.state()==null || wx.state()==WechatPaymentAdapter.TradeState.USER_PAYING)return;
            if(wx.state()==WechatPaymentAdapter.TradeState.NOT_FOUND &&
                    (attempt.expires()==null || attempt.expires().isAfter(now)))return;
            if(wx.state()==WechatPaymentAdapter.TradeState.OPEN && !channelClose(payment))return;
        } else return; // Missing gateway response is not evidence of closure.
        checkoutTx.executeWithoutResult(tx -> {
            foundation.lockForSettlement(tenant.value());
            var order=orderRepository.findByIdForUpdate(tenant,id).orElseThrow();
            if(order.status()!=OrderStatus.CLOSED || order.cancellationRequestedAt()==null)return;
            var current=paymentRepository.findById(tenant,payment.id()).orElseThrow();
            if(current.status()!=PaymentStatus.CREATED || !current.orderId().equals(id))return;
            if(ali!=null && ali.status()==AlipayPaymentAdapter.Status.PAID)applyAlipayTrade(order,current,ali);
            else if(wx!=null && wx.state()==WechatPaymentAdapter.TradeState.PAID)applyWechatTrade(order,current,wx);
            else markAttemptClosed(current);
        });
    }

    @Transactional
    public OrderView check(TenantId tenantId, String orderId) {
        lockWorkspace(tenantId);
        BillingOrder order = orderRepository.findByIdForUpdate(tenantId, orderId)
                .orElseThrow(() -> new BizException(1604, "订单不存在"));
        requireRechargeOwner(order);
        if (order.status() == OrderStatus.PENDING_PAY) {
            var cashier=cashier(order);
            if(order.cancellationRequested())return cancelPending(order);
            if(expireOrder(order,cashier))return OrderView.from(order);
            if(cashier!=null) {
                var payment=cashierPayment(order,cashier);
                var progress=inspectCheckout(order,payment,cashier);
                if(progress==ChannelProgress.ATTEMPT_CLOSED
                        || order.status()==OrderStatus.PENDING_PAY && payment.status()==PaymentStatus.FAILED)
                    return expiredAttempt(order,payment,cashier);
                return OrderView.from(order,cashier.expires,cashier.cancellationNotice(payment,progress));
            }
            var payment = alipayPayment(order);
            if (payment.isPresent()) {
                refreshAlipay(order, payment.get(), false);
                if (order.status() == OrderStatus.PENDING_PAY) {
                    return OrderView.from(order, alipay.checkoutExpiresAt(payment.get()));
                }
            } else if(wechat!=null)wechatPayment(order).ifPresent(p->refreshWechat(order,p,false));
        }
        return OrderView.from(order);
    }

    /** Explicit reconciliation also checks other issued attempts, including those on a paid/closed order. */
    @Transactional
    public void verifyOriginal(TenantId tenant,String orderId) {
        lockWorkspace(tenant);
        var order=orderRepository.findByIdForUpdate(tenant,orderId).orElseThrow(()->new BizException(1604,"订单不存在"));
        requireOrderOwner(order);
        for(var p:paymentRepository.findByOrder(tenant,orderId)) {
            if(p.status()==PaymentStatus.SUCCEEDED) {
                if(afterSales!=null)afterSales.adoptOutstanding(order,p);
                continue; // Immutable already-verified receipt.
            }
            if(p.channel()==PayChannel.ALIPAY)applyAlipayTrade(order,p,alipay.query(p.id()));
            if(p.channel()==PayChannel.WECHAT)refreshWechat(order,p,false);
        }
    }

    /** Never wait for a gateway on the owner's cancellation request. */
    public OrderView requestCancellation(TenantId tenant, String id, boolean recharge) {
        return checkoutTx.execute(tx -> {
            var order = lockCheckoutOrder(tenant,id);
            if (recharge != (order.type() == OrderType.POINT_RECHARGE)) throw new BizException(1604,"订单不存在");
            if (order.status() == OrderStatus.PENDING_PAY && !order.cancellationRequested()) {
                var cashier=cashier(order);
                var payment=validateCancellation(order,cashier);
                order.requestCancellation(Instant.now());
                if(cashier!=null && cashier.reservedPage(payment)) {
                    // The same order lock guards URL issuance. Close and release the pending slot
                    // in this transaction, without a gateway call or a background reconciliation.
                    closeAlipay(order,payment);
                } else if (payment == null || payment.channel() == PayChannel.MOCK) {
                    // No external credential. Retain the legacy conflict and receipt checks.
                    return cancelPending(order);
                } else {
                    // Release the business slot and any unredeemed offer now. The payment ID
                    // remains durable for background close and for any late, verified receipt.
                    order.close();
                    orderRepository.save(order);
                    events.publishEvent(new CancellationRequested(tenant, id));
                    return OrderView.from(order);
                }
            }
            return OrderView.from(order);
        });
    }

    private BillingPayment validateCancellation(BillingOrder order,Cashier cashier) {
        var current = cashier!=null ? cashierPayment(order,cashier)
                : alipayPayment(order).or(() -> wechatPayment(order))
                .orElseGet(() -> paymentRepository.findByOrder(order.tenantId(),order.id()).stream()
                        .filter(p -> p.channel()==PayChannel.MOCK).findFirst().orElse(null));
        guardNoOtherPayment(order,current);
        return current;
    }

    @Transactional
    public OrderView close(TenantId tenantId, String orderId, boolean recharge) {
        lockWorkspace(tenantId);
        BillingOrder order = orderRepository.findByIdForUpdate(tenantId, orderId)
                .orElseThrow(() -> new BizException(1604, "订单不存在"));
        if (recharge != (order.type() == OrderType.POINT_RECHARGE)) {
            throw new BizException(1604, "订单不存在");
        }
        requireRechargeOwner(order);
        if (order.status() != OrderStatus.PENDING_PAY) return OrderView.from(order);
        return cancelPending(order);
    }

    private OrderView cancelPending(BillingOrder order) {
        var tenantId = order.tenantId();
        var cashier=cashier(order);
        if(cashier==null && order.cancellationRequested())validateCancellation(order,null);
        if(cashier!=null)return closeCashier(order,cashier);
        var payment = alipayPayment(order);
        if (payment.isPresent()) {
            refreshAlipay(order, payment.get(), true);
        } else if(wechat!=null&&wechatPayment(order).isPresent()) {
            refreshWechat(order,wechatPayment(order).orElseThrow(),true);
        } else {
            if (properties.getPayment().isAlipay()
                    && paymentRepository.findById(tenantId, order.id().replace("-", "")).isPresent()) {
                throw new BizException(1603, "请先核实原支付渠道的订单状态");
            }
            order.close();
            orderRepository.save(order);
        }
        return OrderView.from(order);
    }

    @Transactional
    public OrderView closePackageCheckout(TenantId tenantId, String orderId) {
        lockWorkspace(tenantId);
        var order = orderRepository.findByIdForUpdate(tenantId, orderId)
                .filter(o -> o.type() != OrderType.POINT_RECHARGE)
                .orElseThrow(() -> new BizException(1604, "套餐订单不存在"));
        if (order.status() == OrderStatus.PENDING_PAY) {
            var cashier=cashier(order);
            if(cashier!=null)return closeCashier(order,cashier);
            var payment = alipayPayment(order)
                    .orElseThrow(() -> new BizException(1610, "支付宝支付单无法核对，请稍后重试"));
            refreshAlipay(order, payment, true);
        }
        return OrderView.from(order);
    }

    private void refreshAlipay(BillingOrder order, BillingPayment payment, boolean closeRequested) {
        var trade = alipay.query(payment.id());
        if (trade.status() == AlipayPaymentAdapter.Status.NOT_FOUND && alipay.expired(payment, Instant.now())) {
            closeAlipay(order, payment);
            return;
        }
        applyAlipayTrade(order, payment, trade);
        if (!closeRequested || order.status() != OrderStatus.PENDING_PAY) return;
        if (trade.status() == AlipayPaymentAdapter.Status.NOT_FOUND) {
            // A browser may still open an issued checkout URL before the signed expiry.
            if(order.cancellationRequested())return;
            throw new BizException(1603, "支付宝尚未受理。付款链接将于 "
                    + CHECKOUT_TIME.format(alipay.checkoutExpiresAt(payment)) + "（北京时间）失效，届时可取消。");
        }
        if (alipay.close(payment.id())) {
            closeAlipay(order, payment);
            return;
        }
        // The customer may have paid between the initial query and the close request.
        applyAlipayTrade(order, payment, alipay.query(payment.id()));
        if (order.status() == OrderStatus.PENDING_PAY) throw new BizException(1610, "暂时无法取消支付宝订单，请稍后查询");
    }

    @Transactional
    public void alipayNotify(Map<String, String> fields) {
        var trade = alipay.notification(fields);
        BillingPayment payment = paymentRepository.findByIdOnly(trade.paymentId())
                .filter(candidate -> candidate.channel() == PayChannel.ALIPAY)
                .orElseThrow(() -> new BizException(1604, "支付单不存在"));
        if(foundation!=null)foundation.lockForSettlement(payment.tenantId().value());
        BillingOrder order = orderRepository.findByIdForUpdate(payment.tenantId(), payment.orderId())
                .orElseThrow(() -> new BizException(1604, "订单不存在"));
        // The locking read sees the committed order even if a concurrent query settled it first.
        applyAlipayTrade(order, payment, trade);
    }

    private void applyAlipayTrade(BillingOrder order, BillingPayment payment, AlipayPaymentAdapter.Trade trade) {
        if (!payment.id().equals(trade.paymentId()) || payment.amountFen() != order.payableFen()) {
            throw new BizException(1609, "支付单与订单不一致");
        }
        if (trade.status() == AlipayPaymentAdapter.Status.PAID) {
            if (!Objects.equals(trade.amountFen(), order.payableFen())) {
                throw new BizException(1609, "支付金额与订单应付不一致");
            }
            settleSuccess(order, payment, Instant.now(), trade.tradeNo(),trade.paidAt());
        } else if (trade.status() == AlipayPaymentAdapter.Status.CLOSED) {
            if(cashier(order)!=null)markAttemptClosed(payment);
            else closeAlipay(order,payment);
        }
    }

    private void closeAlipay(BillingOrder order, BillingPayment payment) {
        if (order.status() != OrderStatus.PENDING_PAY) return;
        markAttemptClosed(payment);
        order.close();
        orderRepository.save(order);
    }

    private Optional<BillingPayment> wechatPayment(BillingOrder order) {
        return paymentRepository.findByOrder(order.tenantId(),order.id()).stream().filter(p->p.channel()==PayChannel.WECHAT).findFirst();
    }

    private void refreshWechat(BillingOrder order,BillingPayment payment,boolean close) {
        var trade=wechat.queryPayment(payment.id());
        if(applyWechatTrade(order,payment,trade)||!close||order.status()!=OrderStatus.PENDING_PAY)return;
        if(trade.state()==WechatPaymentAdapter.TradeState.USER_PAYING||trade.state()==WechatPaymentAdapter.TradeState.NOT_FOUND)
            throw new BizException(1610,"原订单状态仍待确认，请稍后查询");
        if(trade.state()==com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter.TradeState.CLOSED
                ||wechat.closeUnpaid(payment.id())) {
            closeAlipay(order,payment);
            return;
        }
        if(!applyWechatTrade(order,payment,wechat.queryPayment(payment.id())))
            throw new BizException(1610,"暂时无法取消微信支付订单，请稍后核对原单");
    }

    private boolean applyWechatTrade(BillingOrder order,BillingPayment payment,
                    com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter.Trade trade) {
        if(trade.state()!=com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter.TradeState.PAID)return false;
        if(payment.amountFen()!=order.payableFen()||!Objects.equals(trade.fen(),payment.amountFen()))
            throw new BizException(1609,"微信支付回执金额不一致");
        settleSuccess(order,payment,Instant.now(),trade.trade(),trade.paidAt());
        return true;
    }

    private Optional<BillingPayment> alipayPayment(BillingOrder order) {
        return paymentRepository.findById(order.tenantId(), alipayPaymentId(order.id()))
                .filter(payment -> payment.channel() == PayChannel.ALIPAY && payment.orderId().equals(order.id()));
    }

    private static String alipayPaymentId(String orderId) {
        return "ali_" + orderId.replace("-", "");
    }

    private void lockWorkspace(TenantId tenantId) {
        if (foundation != null) foundation.ensure(tenantId.value());
    }

    @Transactional
    public PaymentView mockComplete(TenantId tenantId, String paymentId, boolean success, String nonce, Boolean paid) {
        if (paid != null) {
            throw new BizException(1604, "禁止前端声明已支付");
        }
        if (!properties.getPayment().isMock()) {
            throw new BizException(1605, "当前不是演示支付模式");
        }
        if (foundation != null) foundation.ensure(tenantId.value());
        BillingPayment payment = paymentRepository
                .findById(tenantId, paymentId)
                .filter(candidate -> candidate.channel() == PayChannel.MOCK)
                .orElseThrow(() -> new BizException(1604, "支付单不存在"));
        BillingOrder order = orderRepository
                .findById(tenantId, payment.orderId())
                .orElseThrow(() -> new BizException(1604, "订单不存在"));
        String expected = mockPaymentAdapter.expectedNonce(payment.id(), payment.amountFen(), tenantId.value());
        requirePersonalProduct(order);
        if (nonce == null || !expected.equals(nonce) || !paymentPort.verifyMockComplete(paymentId, nonce)) {
            throw new BizException(1604, "支付确认无效");
        }
        if (payment.amountFen() != order.payableFen()) {
            throw new BizException(1609, "支付金额与订单应付不一致");
        }
        requireRechargeOwner(order);
        if (afterSales==null&&order.status() == OrderStatus.PAID) return PaymentView.from(payment, null, null);
        if (afterSales==null&&order.type() == OrderType.POINT_RECHARGE) pointOrders.requireRechargeSubscription(tenantId);
        Instant now = Instant.now();
        if (!success) {
            if(payment.status()==PaymentStatus.SUCCEEDED)return PaymentView.from(payment,null,null);
            payment.fail(now);
            paymentRepository.save(payment);
            return PaymentView.from(payment, null, null);
        }
        settleSuccess(order, payment, now);
        return PaymentView.from(payment, null, null);
    }

    @Transactional
    public String wechatNotify(String rawBody, Map<String, String> headers) {
        PaymentPort.PaymentNotify notify = paymentPort.parseAndVerifyNotify(rawBody, headers);
        BillingPayment payment = paymentRepository
                .findByIdOnly(notify.paymentId())
                .filter(candidate -> candidate.channel() == PayChannel.WECHAT)
                .orElseThrow(() -> new BizException(1604, "支付单不存在"));
        if (foundation != null) foundation.lockForSettlement(payment.tenantId().value());
        BillingOrder order = orderRepository
                .findByIdForUpdate(payment.tenantId(), payment.orderId())
                .orElseThrow(() -> new BizException(1604, "订单不存在"));
        if (payment.amountFen() != order.payableFen() || (notify.success() && !java.util.Objects.equals(notify.amountFen(),order.payableFen()))) {
            throw new BizException(1609, "支付金额与订单应付不一致");
        }
        if (notify.success())
            settleSuccess(order,payment,Instant.now(),notify.channelTradeNo(),notify.paidAt());
        return "{\"code\":\"SUCCESS\",\"message\":\"成功\"}";
    }

    private void settleSuccess(BillingOrder order, BillingPayment payment, Instant now) {
        settleSuccess(order,payment,now,payment.channelTradeNo(),null);
    }

    private void requireRechargeOwner(BillingOrder order) {
        if (order.type() == OrderType.POINT_RECHARGE || contractOrder(order)) requireOrderOwner(order);
    }

    private void requireOrderOwner(BillingOrder order) {
        var owner = workspaceAccess.require(MemberRole.OWNER);
        if (!order.tenantId().value().equals(owner.tenantId())) throw new BizException(1604, "订单不存在");
    }

    private void settleSuccess(BillingOrder order, BillingPayment payment, Instant now, String tradeNo,Instant providerPaidAt) {
        if(afterSales!=null){
            afterSales.record(order,payment,tradeNo,providerPaidAt,now);
            return;
        }
        if (order.status() == OrderStatus.PAID) return;
        boolean voided=order.status()==OrderStatus.CLOSED&&order.cancellationRequestedAt()!=null;
        boolean paidAfterClose=order.status()==OrderStatus.CLOSED&&(contractOrder(order)||voided);
        if (order.status() != OrderStatus.PENDING_PAY&&!paidAfterClose) {
            throw new BizException(1603, "订单已关闭，请核对支付结果");
        }
        payment.succeed(tradeNo, now);
        order.markPaid(now);
        paymentRepository.save(payment);
        orderRepository.save(order);
        if(foundation!=null&&foundation.isStopping(order.tenantId().value())) {
            // The verified payment is a fact; do not reactivate service, grant points, or send a refund.
            billingJdbc.update("""
                    INSERT INTO workspace_termination_payment(order_id,tenant_id,payment_id,amount_fen,received_at) VALUES(?,?,?,?,?)
                    """,order.id(),order.tenantId().value(),payment.id(),payment.amountFen(),java.sql.Timestamp.from(now));
            billingJdbc.update("UPDATE workspace_termination SET reviewed_at=NULL,review_reference=NULL WHERE tenant_id=?",order.tenantId().value());
            return;
        }
        if(voided)return; // No automatic delivery even without the after-sales adapter.
        if(contractOrder(order)) {
            contracts.paymentRecorded(order,paidAfterClose);  // Never let a fulfillment retry re-charge the customer.
            return;
        }
        if (order.type() == OrderType.POINT_RECHARGE) {
            if(providerPaidAt!=null&&!providerPaidAt.isAfter(now))pointOrders.settle(order,providerPaidAt);
            else pointOrders.settle(order);
            return;
        }
        PeriodPolicy periods = new PeriodPolicy(ZoneId.of(properties.getPayment().getTimezone()));
        if (order.type() == OrderType.UPGRADE) {
            Subscription sub = subscriptionSupport
                    .effective(order.tenantId(), now)
                    .orElseThrow(() -> new BizException(1604, "订阅不存在"));
            sub.upgradeInPeriod(order.planCode(), order.payableFen(), now);
            sub.recordPaymentMethod(payment.channel());
            subscriptionRepository.save(sub);
            if (pointOrders != null) pointOrders.ensureCurrentGrant(order.tenantId().value());
            return;
        }
        PeriodPolicy.Period period = periods.fromPaidAt(now);
        Optional<Subscription> existing = subscriptionRepository.findByTenant(order.tenantId());
        Subscription sub = existing.orElseGet(() -> new Subscription(
                order.tenantId(),
                order.planCode(),
                com.lynx.ad.modules.billing.domain.model.SubStatus.ACTIVE,
                period.start(),
                period.end(),
                true,
                payment.channel().name(),
                order.payableFen(),
                null,
                now));
        sub.activateNewPeriod(order.planCode(), period.start(), period.end(), order.payableFen(), now);
        sub.recordPaymentMethod(payment.channel());
        subscriptionRepository.save(sub);
        if (pointOrders != null) pointOrders.ensureCurrentGrant(order.tenantId().value());
    }
    private static boolean contractOrder(BillingOrder order){
        return order.type()!=OrderType.POINT_RECHARGE&&order.planCode().contractSku();
    }
}
