package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.*;
import com.lynx.ad.modules.billing.domain.service.PeriodPolicy;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentAfterSales {
    private static final Logger log=LoggerFactory.getLogger(PaymentAfterSales.class);
    private static final Duration REFUND_WAIT=Duration.ofHours(24);
    private final JdbcTemplate jdbc;
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final SubscriptionRepository subscriptions;
    private final SubscriptionSupport support;
    private final WorkspaceFoundation workspace;
    private final PlanContractService contracts;
    private final WorkspacePointOrders points;
    private final LynxAdProperties config;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    public PaymentAfterSales(JdbcTemplate jdbc,OrderRepository orders,PaymentRepository payments,
                             SubscriptionRepository subscriptions,SubscriptionSupport support,WorkspaceFoundation workspace,
                             PlanContractService contracts,WorkspacePointOrders points,LynxAdProperties config,
                             ApplicationEventPublisher events,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.orders=orders;this.payments=payments;this.subscriptions=subscriptions;this.support=support;
        this.workspace=workspace;this.contracts=contracts;this.points=points;this.config=config;this.events=events;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private record Accepted(TenantId tenant,String order) {}
    private record SwitchPaid(TenantId tenant,String order) {}
    record Receipt(String payment,String tenant,String order,boolean primary,PayChannel channel,String trade,int fen,
                   String kind,String status,Instant paid,Instant received,String refund,int attempt) {}
    public record CaseView(String paymentId,String kind,String status,PayChannel channel,int amountFen,
                           Instant paidAt,String refundId,boolean canRequestRefund) {}
    public record View(String orderId,String fulfillment,List<CaseView> cases) {}

    /** Caller holds both the workspace and order locks; this transaction records money, not entitlement. */
    void record(BillingOrder order,BillingPayment payment,String providerTrade,Instant reportedAt,Instant received) {
        String tenant=order.tenantId().value();
        String trade=payment.channel()==PayChannel.MOCK?"mock_"+payment.id():providerTrade;
        if(trade==null||trade.isBlank()||trade.length()>64||payment.amountFen()!=order.payableFen())
            throw new BizException(1609,"无法核对原支付凭证");
        var existing=find(payment.id(),true);
        if(existing!=null){
            if(!tenant.equals(existing.tenant)||!order.id().equals(existing.order)||payment.channel()!=existing.channel||!trade.equals(existing.trade))
                throw new BizException(1609,"支付凭证与原单不一致");
            payment.succeed(trade,existing.paid); // The caller may hold an older read of the payment.
            return;
        }
        if(payment.status()==PaymentStatus.SUCCEEDED) {
            // Do not replay an already-applied pre-cutover payment or reinterpret its trade number.
            if(payment.channel()==PayChannel.MOCK||Objects.equals(trade,payment.channelTradeNo())){
                adoptOutstanding(order,payment);
                return;
            }
            throw new BizException(1609,"支付凭证与历史原单不一致");
        }
        if(count("SELECT COUNT(*) FROM billing_payment WHERE channel=? AND channel_trade_no=? AND id<>? AND status='SUCCEEDED'",
                payment.channel().name(),trade,payment.id())!=0
                ||count("SELECT COUNT(*) FROM billing_payment_receipt WHERE channel=? AND trade_no=?",payment.channel().name(),trade)!=0)
            throw new BizException(1609,"同一渠道交易号不能关联不同支付单");
        var original=primary(tenant,order.id(),true);
        boolean historical=order.status()==OrderStatus.PAID&&original==null;
        boolean legacyOriginal=historical&&count("""
                SELECT COUNT(*) FROM billing_payment WHERE tenant_id=? AND order_id=? AND id<>? AND status='SUCCEEDED'
                """,tenant,order.id(),payment.id())==1;
        boolean canonical=original==null&&!historical;
        boolean stopped=workspace.isStopping(tenant);
        boolean late=order.status()==OrderStatus.CLOSED;
        boolean retired=canonical&&retiredPurchase(order);
        String kind=canonical?(late?"LATE_CLOSED":"UNFULFILLED"):
                (original!=null||legacyOriginal?"DUPLICATE":"HISTORICAL_REVIEW");
        Instant paid=reportedAt!=null&&!reportedAt.isAfter(received)?reportedAt:received;
        String status=retired||stopped||"HISTORICAL_REVIEW".equals(kind)||late&&canonical?"REVIEW":
                canonical?"RECORDED":"REFUND_QUEUED";
        String refund="REFUND_QUEUED".equals(status)?newRefundId():null;
        jdbc.update("""
                INSERT INTO billing_payment_receipt(payment_id,tenant_id,order_id,primary_order_id,channel,trade_no,
                    amount_fen,kind,status,paid_at,received_at,next_check_at,refund_id,refund_requested_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,payment.id(),tenant,order.id(),canonical?order.id():null,payment.channel().name(),trade,payment.amountFen(),
                kind,status,ts(paid),ts(received),ts(stopped?null:received),refund,ts(refund==null?null:received));
        payment.succeed(trade,paid);
        payments.save(payment);
        if (!canonical) return;
        order.markPaid(paid);
        orders.save(order);
        if(stopped) {
            jdbc.update("""
                    INSERT INTO workspace_termination_payment(order_id,tenant_id,payment_id,amount_fen,received_at) VALUES(?,?,?,?,?)
                    """,order.id(),tenant,payment.id(),payment.amountFen(),ts(received));
            jdbc.update("UPDATE workspace_termination SET reviewed_at=NULL,review_reference=NULL WHERE tenant_id=?",tenant);
            return;
        }
        if(contract(order)) {
            if(!contracts.recordReceipt(order,late||retired))setState(payment.id(),"REVIEW");
            else if(!late&&!retired&&count("""
                    SELECT COUNT(*) FROM billing_plan_switch WHERE tenant_id=? AND quote_id=?
                    """,order.tenantId().value(),order.id())==1)
                events.publishEvent(new SwitchPaid(order.tenantId(),order.id()));
        }
        else if(!late&&!retired) events.publishEvent(new Accepted(order.tenantId(),order.id()));
    }

    /** Only a positively identified, still-unfulfilled historical quote can enter recovery on explicit recheck. */
    void adoptOutstanding(BillingOrder order,BillingPayment payment) {
        var tenant=order.tenantId();
        if(order.status()!=OrderStatus.PAID||order.paidAt()==null||!contract(order)
                ||payment.status()!=PaymentStatus.SUCCEEDED||payment.amountFen()!=order.payableFen()
                ||payment.amountFen()<=0||primary(tenant.value(),order.id(),true)!=null||find(payment.id(),true)!=null
                ||count("SELECT COUNT(*) FROM billing_payment WHERE tenant_id=? AND order_id=? AND status='SUCCEEDED'",
                        tenant.value(),order.id())!=1)return;
        var quote=contracts.orderStatus(tenant,order.id());
        if(quote==null||!List.of("PAYMENT_RECORDED","REVIEW_REQUIRED","BLOCKED_CAPACITY").contains(quote.status())
                ||count("""
                        SELECT COUNT(*) FROM billing_contract WHERE id=? AND tenant_id=? AND (months_granted>0 OR status IN ('ACTIVE','ENDED'))
                        """,order.id(),tenant.value())>0)return;
        var trade=payment.channel()==PayChannel.MOCK?"mock_"+payment.id():payment.channelTradeNo();
        if(trade==null||trade.isBlank()||trade.length()>64||count(
                "SELECT COUNT(*) FROM billing_payment_receipt WHERE channel=? AND trade_no=?",payment.channel().name(),trade)>0)return;
        jdbc.update("""
                INSERT INTO billing_payment_receipt(payment_id,tenant_id,order_id,primary_order_id,channel,trade_no,
                    amount_fen,kind,status,paid_at,received_at,next_check_at)
                VALUES(?,?,?,?,?,?,?,'UNFULFILLED',?,?,?,?)
                """,payment.id(),tenant.value(),order.id(),order.id(),payment.channel().name(),trade,payment.amountFen(),
                "PAYMENT_RECORDED".equals(quote.status())?"RECORDED":"REVIEW",ts(order.paidAt()),
                ts(payment.completedAt()==null?order.paidAt():payment.completedAt()),ts(Instant.now()));
    }

    // Commit the receipt first. The existing contract poller retries interrupted delivery
    // from PAYMENT_RECORDED without issuing another payment or duplicating a point lot.
    @TransactionalEventListener
    public void switchAfterCommit(SwitchPaid event) {
        try { tx.executeWithoutResult(status->contracts.refresh(event.tenant)); }
        catch(RuntimeException ex) {
            log.warn("Plan switch delivery pending for order {} ({})",event.order,ex.getClass().getSimpleName());
        }
    }

    @TransactionalEventListener
    public void deliverAfterCommit(Accepted event) {
        quietlyDeliver(event.tenant,event.order);
    }

    @Scheduled(fixedDelayString="${lynx.ad.billing.receipt-poll-ms:30000}")
    public void retryRecordedReceipts() {
        jdbc.query("""
                SELECT r.tenant_id,r.order_id FROM billing_payment_receipt r
                JOIN billing_order o ON o.id=r.order_id JOIN sys_tenant t ON t.id=r.tenant_id
                WHERE r.status='RECORDED' AND r.primary_order_id IS NOT NULL AND r.next_check_at<=? AND t.status='ACTIVE'
                  AND (o.type='POINT_RECHARGE' OR NOT EXISTS(SELECT 1 FROM billing_contract_quote q WHERE q.id=o.id))
                ORDER BY r.next_check_at,r.payment_id LIMIT 40
                """,(r,i)->new Accepted(new TenantId(r.getString(1)),r.getString(2)),ts(Instant.now()))
                .forEach(e->quietlyDeliver(e.tenant,e.order));
    }

    private void quietlyDeliver(TenantId tenant,String id) {
        try { deliver(tenant,id,false); }
        catch(RuntimeException ex) {
            log.warn("Payment delivery remains pending for order {} ({})",id,ex.getClass().getSimpleName());
            try { tx.executeWithoutResult(s->jdbc.update("""
                    UPDATE billing_payment_receipt SET next_check_at=? WHERE tenant_id=? AND primary_order_id=? AND status='RECORDED'
                    """,ts(Instant.now().plusSeconds(60)),tenant.value(),id)); }
            catch(RuntimeException retry){log.warn("Could not defer recorded payment {}",id);}
        }
    }

    /** Explicit original-order recovery; a locked refund cannot be reopened here or by a late callback. */
    public View reconcile(TenantId tenant,String id) {
        try { deliver(tenant,id,true); }
        catch(BizException ex) { throw ex; }
        catch(RuntimeException ex) { log.warn("Manual payment recovery remains pending for {}",id); }
        return view(tenant,id);
    }

    // Do not resume delivery for old point orders, even on reconciliation or an explicit retry.
    private boolean retiredPurchase(BillingOrder order) {
        return order.planCode()!=null && order.planCode().teamPlan() ||
                com.lynx.ad.modules.tenant.application.PersonalAccountScope.isShared(jdbc,order.tenantId().value());
    }

    private void deliver(TenantId tenant,String id,boolean manual) {
        boolean runContract=Boolean.TRUE.equals(tx.execute(s->{
            if(workspace.lockForSettlement(tenant.value())) return false;
            var order=lockOrder(tenant,id);
            var receipt=primary(tenant.value(),id,true);
            if(receipt==null||receipt.refund!=null) return false;
            String state=state(tenant,order,receipt);
            if(!List.of("RECORDED","REVIEW").contains(state)||("REVIEW".equals(state)&&!manual))return false;
            if("LATE_CLOSED".equals(receipt.kind) && order.cancellationRequestedAt()!=null)return false;
            if(retiredPurchase(order)||hasSuccessor(order)) {
                setState(receipt.payment,"REVIEW");
                if(contract(order))contracts.holdRecovery(tenant,id);
                return false;
            }
            if(contract(order)) {
                return manual&&contracts.prepareRecovery(order,receipt.paid);
            }
            if("LATE_CLOSED".equals(receipt.kind)&&order.type()!=OrderType.POINT_RECHARGE)return false;
            fulfillLegacyOrRecharge(order,receipt.channel,receipt.paid,receipt.received,subscriptions,support,points,config);
            setState(receipt.payment,"FULFILLED");
            return false;
        }));
        // Contracts use their own durable quote/grant transaction. Refund changes the quote under the same workspace lock.
        if(runContract)contracts.refresh(tenant);
    }

    static void fulfillLegacyOrRecharge(BillingOrder order,PayChannel channel,Instant paid,Instant received,
                                       SubscriptionRepository subscriptions,SubscriptionSupport support,
                                       WorkspacePointOrders points,LynxAdProperties config) {
        if(order.type()==OrderType.POINT_RECHARGE) {
            if(paid.equals(received))points.settle(order);
            else points.settle(order,paid);
            return;
        }
        var tenant=order.tenantId();
        var now=Instant.now();
        if(order.type()==OrderType.UPGRADE) {
            var sub=support.effective(tenant,now).orElseThrow(()->new BizException(1604,"订阅不存在"));
            if(order.fromPlanCode()!=null&&sub.planCode()!=order.fromPlanCode())
                throw new BizException(1603,"原升级方案对应的订阅已变更");
            sub.upgradeInPeriod(order.planCode(),order.payableFen(),paid);
            sub.recordPaymentMethod(channel);
            subscriptions.save(sub);
        } else {
            var period=new PeriodPolicy(ZoneId.of(config.getPayment().getTimezone())).fromPaidAt(paid);
            if(!period.end().isAfter(now))throw new BizException(1603,"原订阅服务周期已结束");
            var sub=subscriptions.findByTenant(tenant).orElseGet(()->new Subscription(tenant,order.planCode(),
                    SubStatus.ACTIVE,period.start(),period.end(),true,channel.name(),order.payableFen(),null,paid));
            sub.activateNewPeriod(order.planCode(),period.start(),period.end(),order.payableFen(),paid);
            sub.recordPaymentMethod(channel);
            subscriptions.save(sub);
        }
        if(points!=null)points.ensureCurrentGrant(tenant.value());
    }

    public View view(TenantId tenant,String id) {
        var order=orders.findById(tenant,id).orElseThrow(PaymentAfterSales::notFound);
        var rows=jdbc.query("SELECT * FROM billing_payment_receipt WHERE tenant_id=? AND order_id=? ORDER BY received_at,payment_id",
                this::map,tenant.value(),id);
        var canonical=rows.stream().filter(Receipt::primary).findFirst().orElse(null);
        String fulfillment=canonical==null?historicalState(tenant,order):state(tenant,order,canonical);
        return new View(id,fulfillment,rows.stream().map(r->{
            var status=r.primary?fulfillment:r.status;
            return new CaseView(r.payment,r.kind,status,r.channel,r.fen,r.paid,r.refund,refundable(r,status,Instant.now()));
        }).filter(v->!"FULFILLED".equals(v.status)||"LATE_CLOSED".equals(v.kind)).toList());
    }

    private String historicalState(TenantId tenant,BillingOrder order) {
        if(order.status()!=OrderStatus.PAID)return "UNPAID";
        if(contract(order)) {
            var quote=contracts.orderStatus(tenant,order.id());
            if(quote!=null&&order.payableFen()==0&&"FULFILLED".equals(quote.status()))return "FULFILLED";
            if(quote!=null&&"PAYMENT_RECORDED".equals(quote.status()))return "RECORDED";
            if(quote!=null&&List.of("REVIEW_REQUIRED","BLOCKED_CAPACITY").contains(quote.status()))return "REVIEW";
        }
        return "HISTORICAL";
    }

    record BillReceipt(PayChannel channel,String status) {}
    java.util.Map<String,BillReceipt> billReceipts(TenantId tenant) {
        var facts=new java.util.HashMap<String,BillReceipt>();
        jdbc.query("""
                SELECT primary_order_id,channel,status FROM billing_payment_receipt
                WHERE tenant_id=? AND primary_order_id IS NOT NULL
                """,r-> { facts.put(r.getString(1),new BillReceipt(PayChannel.valueOf(r.getString(2)),r.getString(3))); },
                tenant.value());
        return facts;
    }

    public View requestRefund(TenantId tenant,String id,String payment,String actor) {
        tx.executeWithoutResult(s->{
            if(workspace.lockForSettlement(tenant.value()))throw notFound();
            var order=lockOrder(tenant,id);
            var r=find(payment,true);
            if(r==null||!r.tenant.equals(tenant.value())||!r.order.equals(id))throw notFound();
            if(r.refund!=null)return;
            var now=Instant.now();
            if(!refundable(r,state(tenant,order,r),now))throw new BizException(1603,"仅已核实且未履约的原款可以申请退款");
            if(contract(order)&&!contracts.lockUnfulfilledRefund(tenant,id))
                throw new BizException(1603,"原套餐已经履约，不能走异常全额退款");
            jdbc.update("""
                    UPDATE billing_payment_receipt SET status='REFUND_QUEUED',refund_id=?,refund_requested_at=?,
                        refund_requested_by=?,next_check_at=? WHERE payment_id=?
                    """,newRefundId(),ts(now),actor,ts(now),r.payment);
        });
        return view(tenant,id);
    }

    void guardCheckout(BillingOrder order) {
        if(count("""
                SELECT COUNT(*) FROM billing_payment_receipt r JOIN billing_order o ON o.id=r.order_id
                  LEFT JOIN billing_contract_quote q ON q.id=o.id
                WHERE r.tenant_id=? AND r.primary_order_id IS NOT NULL AND o.id<>?
                  AND NOT (r.kind='LATE_CLOSED' AND o.cancellation_requested_at IS NOT NULL)
                  AND (CASE WHEN o.type='POINT_RECHARGE' THEN 1 ELSE 0 END)=?
                  AND r.status IN ('RECORDED','REVIEW','REFUND_QUEUED','REFUND_PROCESSING','REFUND_REVIEW')
                  AND (q.status IS NULL OR q.status NOT IN ('FULFILLED','CREDITED','SCHEDULED','REFUNDED'))
                """,order.tenantId().value(),order.id(),order.type()==OrderType.POINT_RECHARGE?1:0)>0)
            throw new BizException(1603,"有已付款的同类原订单待处理，请先核对原订单，不要重复付款");
    }

    private boolean hasSuccessor(BillingOrder order) {
        // Another paid order supersedes the old purchase. An unpaid draft is not a replacement.
        return count("""
                SELECT COUNT(*) FROM billing_order o
                LEFT JOIN billing_contract_quote successor ON successor.id=o.id AND successor.tenant_id=o.tenant_id
                LEFT JOIN billing_contract_quote original ON original.id=? AND original.tenant_id=o.tenant_id
                WHERE o.tenant_id=? AND o.id<>? AND o.created_at>? AND o.status='PAID'
                  AND (CASE WHEN o.type='POINT_RECHARGE' THEN 1 ELSE 0 END)=?
                  AND (CASE WHEN successor.new_team_owner_id IS NULL THEN 0 ELSE 1 END)
                    =(CASE WHEN original.new_team_owner_id IS NULL THEN 0 ELSE 1 END)
                """,order.id(),order.tenantId().value(),order.id(),ts(order.createdAt()),order.type()==OrderType.POINT_RECHARGE?1:0)>0;
    }

    private String state(TenantId tenant,BillingOrder order,Receipt r) {
        if(!r.primary||r.refund!=null||!contract(order))return r.status;
        var quote=contracts.orderStatus(tenant,order.id());
        if(quote==null)return "REVIEW";
        return switch(quote.status()) {
            case "FULFILLED","CREDITED" -> "FULFILLED";
            case "SCHEDULED" -> "SCHEDULED";
            case "CANCEL_REQUESTED","REFUNDED" -> quote.status();
            case "REVIEW_REQUIRED","BLOCKED_CAPACITY" -> "REVIEW";
            default -> r.status;
        };
    }

    private boolean refundable(Receipt r,String state,Instant now) {
        return r.primary&&r.refund==null&&List.of("RECORDED","REVIEW").contains(state)
                &&("LATE_CLOSED".equals(r.kind)||!now.isBefore(r.paid.plus(REFUND_WAIT)));
    }

    Receipt claimRefund(String payment) {
        return tx.execute(s->{
            var r=find(payment,true);
            var now=Instant.now();
            if(r==null||r.refund==null||!List.of("REFUND_QUEUED","REFUND_PROCESSING").contains(r.status)
                    ||count("SELECT COUNT(*) FROM billing_payment_receipt WHERE payment_id=? AND next_check_at<=?",payment,ts(now))==0)return null;
            jdbc.update("""
                    UPDATE billing_payment_receipt SET status='REFUND_PROCESSING',refund_attempt=refund_attempt+1,next_check_at=?
                    WHERE payment_id=?
                    """,ts(now.plusSeconds(120)),payment);
            return find(payment,true);
        });
    }

    void refundResult(Receipt claimed,String status,String reference,Instant next) {
        tx.executeWithoutResult(s->{
            // Consistent lock order with receipts, grant delivery and the user's refund request.
            workspace.lockForSettlement(claimed.tenant);
            if(jdbc.update("""
                    UPDATE billing_payment_receipt SET status=?,refund_reference=?,refunded_at=?,next_check_at=?
                    WHERE payment_id=? AND status='REFUND_PROCESSING' AND refund_attempt=?
                    """,status,reference,ts("REFUNDED".equals(status)?Instant.now():null),ts(next),claimed.payment,claimed.attempt)!=1)return;
            if(claimed.primary&&"REFUNDED".equals(status))contracts.markRefunded(new TenantId(claimed.tenant),claimed.order);
        });
    }

    private Receipt primary(String tenant,String order,boolean lock) {
        return jdbc.query("SELECT * FROM billing_payment_receipt WHERE tenant_id=? AND primary_order_id=?"+(lock?" FOR UPDATE":""),
                this::map,tenant,order).stream().findFirst().orElse(null);
    }
    private Receipt find(String payment,boolean lock) {
        return jdbc.query("SELECT * FROM billing_payment_receipt WHERE payment_id=?"+(lock?" FOR UPDATE":""),
                this::map,payment).stream().findFirst().orElse(null);
    }
    private Receipt map(ResultSet r,int i)throws SQLException {
        return new Receipt(r.getString("payment_id"),r.getString("tenant_id"),r.getString("order_id"),r.getString("primary_order_id")!=null,
                PayChannel.valueOf(r.getString("channel")),r.getString("trade_no"),r.getInt("amount_fen"),r.getString("kind"),
                r.getString("status"),r.getTimestamp("paid_at").toInstant(),r.getTimestamp("received_at").toInstant(),
                r.getString("refund_id"),r.getInt("refund_attempt"));
    }
    private void setState(String payment,String state) {
        jdbc.update("UPDATE billing_payment_receipt SET status=?,next_check_at=NULL WHERE payment_id=?",state,payment);
    }
    private BillingOrder lockOrder(TenantId tenant,String id){
        return orders.findByIdForUpdate(tenant,id).orElseThrow(PaymentAfterSales::notFound);
    }
    static boolean contract(BillingOrder order){return order.type()!=OrderType.POINT_RECHARGE&&order.planCode().contractSku();}
    private static BizException notFound(){return new BizException(1604,"原订单或支付回执不存在");}
    private int count(String sql,Object...values){return jdbc.queryForObject(sql,Integer.class,values);}
    private static String newRefundId(){return "rf_"+UUID.randomUUID().toString().replace("-","");}
    static Timestamp ts(Instant value){return value==null?null:Timestamp.from(value);}
}
