package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.ApprovedRefundChannel.Payment;
import com.lynx.ad.modules.billing.application.ApprovedRefundChannel.Request;
import com.lynx.ad.modules.billing.application.RefundQuoteQuery.Eligibility;
import com.lynx.ad.modules.billing.application.RefundQuoteQuery.Kind;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Only explicit execution of an approved review creates a refund order. */
@Service
public class ApprovedOriginalRefunds {
    private static final Logger LOG=LoggerFactory.getLogger(ApprovedOriginalRefunds.class);
    public enum Status { QUEUED, PROCESSING, REVIEW, SUCCEEDED }
    public record Execution(String reviewId,String refundId,String orderId,int amountFen,String refundPoints,Instant cutoffAt,
                            Status status,String detail,Instant refundedAt,String providerReference) {}
    public record Start(Execution execution,boolean quoteStale) {}
    private record Approval(String id,String tenant,String order,String payment,String fingerprint,String status) {}
    private record Job(Execution view,String tenant,Kind kind,Payment payment,BigDecimal points,String batch,int attempt) {
        Request request(){return new Request(payment,view.refundId,view.amountFen);}
    }
    private final JdbcTemplate jdbc;
    private final RefundQuoteQuery quotes;
    private final ApprovedRefundChannel provider;
    private final PointWalletService wallet;
    private final PlanContractService contracts;
    private final TransactionTemplate tx;

    public ApprovedOriginalRefunds(JdbcTemplate jdbc,RefundQuoteQuery quotes,ApprovedRefundChannel provider,PointWalletService wallet,
                                   PlanContractService contracts,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.quotes=quotes;this.provider=provider;this.wallet=wallet;this.contracts=contracts;
        this.tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Execution status(UUID id) {
        approval(id,false);
        var job=read(id.toString(),false);
        return job==null?null:job.view;
    }

    public java.util.List<PayChannel> enabledChannels() {
        return java.util.Arrays.stream(PayChannel.values()).filter(provider::enabled).toList();
    }

    public Start start(UUID id,String actor) {
        var review=approval(id,false);
        var prior=read(review.id,false);
        if(prior!=null)return new Start(prior.view,false);
        requireApproved(review);
        var before=quotes.quote(UUID.fromString(review.order));
        final Payment preflight=matches(review,before)?payment(review):null;
        final Integer checked=preflight==null?null:provider.remaining(preflight);
        return tx.execute(s->{
            lockWorkspace(review.tenant);
            var locked=approval(id,true);
            var existing=read(locked.id,false);
            if(existing!=null)return new Start(existing.view,false);
            requireApproved(locked);
            Instant now=Instant.now();
            var fresh=quotes.compute(UUID.fromString(locked.order),now);
            if(!matches(locked,fresh)) {
                jdbc.update("""
                        UPDATE billing_refund_review SET status='STALE',active_order_id=NULL WHERE id=? AND status='APPROVED'
                        """,locked.id);
                return new Start(null,true);
            }
            if(checked==null) throw new BizException(409,"报价依据已变化，请重新核对原支付");
            var basis=fresh.basis();
            var payment=payment(locked);
            if(!payment.equals(preflight))throw new BizException(409,"原渠道交易已变化，请重新核对");
            if(checked<basis.estimatedRefundFen())
                throw new BizException(409,"渠道可退金额低于审批金额，未创建退款");
            var idForChannel=UUID.randomUUID().toString();
            BigDecimal amount=null;
            String batch=null;
            Instant cutoff=null;
            if(basis.kind()==Kind.POINT_RECHARGE) {
                batch=basis.batch().batchId();
                amount=new BigDecimal(basis.batch().eligiblePoints());
                wallet.earmarkCashRefund(locked.tenant,locked.order,batch,idForChannel,amount,now);
            } else if(basis.kind()==Kind.ANNUAL_TERMINATION) {
                cutoff=basis.contract().currentServiceMonthEndsAt();
                scheduleContractCutoff(locked,basis.contract(),cutoff,now);
            } else if(basis.kind()==Kind.FUTURE_CANCELLATION) {
                if(basis.estimatedRefundFen()!=payment.total()||!futureCancellationHeld(locked.tenant,locked.order))
                    throw new BizException(409,"原预约已变化，未创建退款");
            } else {
                throw new BizException(409,"原订单类型不支持此次退款");
            }
            jdbc.update("""
                    INSERT INTO billing_approved_refund(review_id,refund_id,tenant_id,order_id,payment_id,active_payment_id,
                        channel,trade_no,kind,original_fen,amount_fen,preflight_fen,points,batch_id,cutoff_at,status,due_at,actor_id,created_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'QUEUED',?,?,?)
                    """,locked.id,idForChannel,locked.tenant,locked.order,payment.id(),payment.id(),payment.channel().name(),payment.trade(),
                    basis.kind().name(),payment.total(),basis.estimatedRefundFen(),checked,amount,batch,ts(cutoff),
                    ts(cutoff==null?now:cutoff),actor,ts(now));
            return new Start(read(locked.id,false).view,false);
        });
    }

    public Execution recheck(UUID id) {
        return tx.execute(s->{
            var job=read(id.toString(),true);
            if(job==null)throw new BizException(404,"退款单不存在");
            if(job.view.status()==Status.REVIEW) {
                jdbc.update("UPDATE billing_approved_refund SET status='QUEUED',due_at=? WHERE review_id=?",
                        ts(Instant.now()),id.toString());
            }
            return read(id.toString(),false).view;
        });
    }

    @Scheduled(initialDelayString="${lynx.ad.billing.approved-refund-initial-ms:30000}",
            fixedDelayString="${lynx.ad.billing.approved-refund-poll-ms:30000}")
    public void tick() {
        var now=Instant.now();
        for(var channel:enabledChannels()) {
            var ids=jdbc.queryForList("""
                    SELECT review_id FROM billing_approved_refund WHERE channel=? AND due_at<=?
                        AND status IN ('QUEUED','PROCESSING') ORDER BY due_at,review_id LIMIT 30
                    """,String.class,channel.name(),ts(now));
            for(var id:ids)try{process(id,now);}
            catch(RuntimeException ex){LOG.warn("Approved refund deferred for review {} ({})",id,ex.getClass().getSimpleName());}
        }
    }

    void process(String id,Instant asOf) {
        var job=tx.execute(s->claim(id,asOf));
        if(job==null)return;
        var request=job.request();
        OriginalRefund.Result result;
        try {
            // Always check the same provider refund ID. An exception or unknown response never authorizes a new ID.
            result=provider.query(request);
            if(result.status()==OriginalRefund.Status.NOT_FOUND) {
                if(job.kind==Kind.ANNUAL_TERMINATION)
                    contracts.fulfill(new TenantId(contracts.entitlementTenant(job.tenant,job.view.orderId)),asOf);
                boolean safe=Boolean.TRUE.equals(tx.execute(s->canSubmit(job,asOf)));
                if(!safe) { save(job,Status.REVIEW,null,null,"原合同、批次或回执状态需要核对"); return; }
                if(provider.remaining(job.payment)<job.view.amountFen) {
                    save(job,Status.REVIEW,null,null,"渠道可退金额不足；未再次提交");return;
                }
                result=provider.submit(request);
            }
        } catch(RuntimeException e) {
            save(job,Status.PROCESSING,null,next(asOf,job.attempt),"渠道结果未确认，将按原退款单号查询");
            return;
        }
        switch(result.status()) {
            case SUCCEEDED -> {
                if(result.providerReference()==null || result.providerReference().isBlank()) {
                    save(job,Status.PROCESSING,null,next(asOf,job.attempt),"渠道未返回可核对的退款流水号");
                } else save(job,Status.SUCCEEDED,result.providerReference(),null,null);
            }
            case REVIEW -> save(job,Status.REVIEW,result.providerReference(),null,"渠道结果需人工核对；不会创建新的退款单");
            default -> save(job,Status.PROCESSING,result.providerReference(),next(asOf,job.attempt),"等待原退款单结果");
        }
    }

    private Job claim(String id,Instant now) {
        var found=read(id,true);
        if(found==null||!provider.enabled(found.payment.channel()))return null;
        if(jdbc.update("""
                UPDATE billing_approved_refund SET status='PROCESSING',attempt=attempt+1,due_at=?
                WHERE review_id=? AND status IN ('QUEUED','PROCESSING') AND due_at<=?
                """,ts(now.plusSeconds(90)),id,ts(now))!=1)return null;
        return read(id,false);
    }

    private boolean canSubmit(Job job,Instant now) {
        lockWorkspace(job.tenant);
        var live=read(job.view.reviewId,true);
        if(live==null || live.attempt!=job.attempt || live.view.status!=Status.PROCESSING)return false;
        var a=approval(UUID.fromString(job.view.reviewId),false);
        if(!"APPROVED".equals(a.status))return false;
        try { if(!job.payment.equals(payment(a)))return false; }
        catch(BizException ex){return false;}
        if(job.kind==Kind.ANNUAL_TERMINATION) {
            var serviceTenant=contracts.entitlementTenant(job.tenant,job.view.orderId);
            if(!job.tenant.equals(serviceTenant))lockWorkspace(serviceTenant);
            return job.view.cutoffAt!=null && !now.isBefore(job.view.cutoffAt) && jdbc.queryForObject("""
                    SELECT COUNT(*) FROM billing_contract WHERE id=? AND tenant_id=? AND status='ENDED'
                      AND ends_at=? AND version=2 AND next_grant_at IS NULL
                    """,Long.class,job.view.orderId,serviceTenant,ts(job.view.cutoffAt))==1;
        }
        if(job.kind==Kind.FUTURE_CANCELLATION)
            return job.view.amountFen==job.payment.total()&&futureCancellationHeld(job.tenant,job.view.orderId);
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM point_ledger l JOIN point_batch b ON b.tenant_id=l.tenant_id
                WHERE l.tenant_id=? AND l.event_key=? AND l.event_type='CASH_HOLD' AND l.amount=? AND b.id=? AND b.source_key=?
                """,Long.class,job.tenant,"cash-refund-hold:"+job.view.refundId,job.points,job.batch,"recharge:"+job.view.orderId)==1;
    }

    private void save(Job claimed,Status status,String reference,Instant next,String detail) {
        tx.executeWithoutResult(s->{
            // The tenant lock is shared with normal generation settlement and contract changes.
            if(status==Status.SUCCEEDED) lockExistingWorkspace(claimed.tenant);
            var job=read(claimed.view.reviewId,true);
            if(job==null || job.attempt!=claimed.attempt || job.view.status!=Status.PROCESSING)return;
            if(status==Status.SUCCEEDED && job.points!=null)wallet.finishCashRefund(job.tenant,job.view.refundId,job.points);
            if(status==Status.SUCCEEDED && job.kind==Kind.FUTURE_CANCELLATION) {
                if(!futureCancellationHeld(job.tenant,job.view.orderId)) {
                    jdbc.update("UPDATE billing_approved_refund SET status='REVIEW',due_at=NULL,detail=?,provider_reference=? WHERE review_id=?",
                            "渠道已确认，原预约状态需人工核对",reference,job.view.reviewId);
                    return;
                }
                jdbc.update("UPDATE billing_contract SET status='REFUNDED' WHERE id=? AND tenant_id=? AND status='CANCEL_REQUESTED'",
                        job.view.orderId,job.tenant);
                jdbc.update("UPDATE billing_contract_quote SET status='REFUNDED' WHERE id=? AND tenant_id=? AND status='CANCEL_REQUESTED'",
                        job.view.orderId,job.tenant);
            }
            jdbc.update("""
                    UPDATE billing_approved_refund SET status=?,due_at=?,detail=?,
                        provider_reference=COALESCE(?,provider_reference),refunded_at=?,active_payment_id=?
                    WHERE review_id=?
                    """,status.name(),ts(next),detail,reference,ts(status==Status.SUCCEEDED?Instant.now():null),
                    status==Status.SUCCEEDED?null:job.payment.id(),job.view.reviewId);
            if(status==Status.SUCCEEDED)
                jdbc.update("UPDATE billing_refund_review SET active_order_id=NULL WHERE id=?",job.view.reviewId);
        });
    }

    private boolean futureCancellationHeld(String tenant,String order) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM billing_scheduled_cancellation x
                JOIN billing_contract c ON c.id=x.order_id AND c.tenant_id=x.tenant_id
                JOIN billing_contract_quote q ON q.id=x.order_id AND q.tenant_id=x.tenant_id
                WHERE x.order_id=? AND x.tenant_id=? AND q.action='NEXT' AND q.fulfilled_team_id IS NULL
                  AND c.status='CANCEL_REQUESTED' AND q.status='CANCEL_REQUESTED'
                  AND c.months_granted=0 AND c.version=2 AND c.next_grant_at IS NULL
                """,Long.class,order,tenant)==1;
    }

    private void scheduleContractCutoff(Approval a,RefundQuoteQuery.ContractBasis b,Instant cutoff,Instant now) {
        var serviceTenant=contracts.entitlementTenant(a.tenant,a.order);
        if(!a.tenant.equals(serviceTenant))lockWorkspace(serviceTenant);
        if(!cutoff.isAfter(now)||!cutoff.isBefore(b.endsAt())
                ||jdbc.queryForObject("""
                        SELECT COUNT(*) FROM billing_order WHERE tenant_id=? AND status='PENDING_PAY' AND type<>'POINT_RECHARGE'
                        """,Long.class,serviceTenant)>0
                ||jdbc.queryForObject("""
                        SELECT COUNT(*) FROM billing_contract_quote WHERE tenant_id=? AND id<>?
                          AND status IN ('PAYMENT_RECORDED','SCHEDULED','BLOCKED_CAPACITY','REVIEW_REQUIRED','REFUND_LOCKED','CANCEL_REQUESTED')
                        """,Long.class,serviceTenant,a.order)>0)
            throw new BizException(409,"另有待处理套餐订单或服务月已变化，请先核对后重试");
        if(jdbc.update("""
                UPDATE billing_contract SET ends_at=?,version=version+1 WHERE id=? AND tenant_id=?
                  AND status='ACTIVE' AND version=1 AND ends_at=? AND months_granted<=?
                """,ts(cutoff),a.order,serviceTenant,ts(b.endsAt()),b.startedMonths())!=1
                ||jdbc.update("""
                UPDATE billing_subscription SET period_end=?,auto_renew=FALSE,updated_at=?
                WHERE tenant_id=? AND status='ACTIVE' AND plan_code=? AND period_start=? AND period_end=?
                """,ts(cutoff),ts(now),serviceTenant,b.planCode(),ts(b.startsAt()),ts(b.endsAt()))!=1)
            throw new BizException(409,"原年付权益或开通状态已变化");
    }

    private Approval approval(UUID id,boolean lock) {
        return jdbc.query("SELECT * FROM billing_refund_review WHERE id=?"+(lock?" FOR UPDATE":""),(r,i)->new Approval(
                r.getString("id"),r.getString("tenant_id"),r.getString("order_id"),r.getString("payment_id"),
                r.getString("basis_digest"),r.getString("status")),id.toString()).stream().findFirst()
                .orElseThrow(()->new BizException(404,"退款审批不存在"));
    }
    private void requireApproved(Approval a) {
        if(!"APPROVED".equals(a.status))throw new BizException(409,"只有审批通过的报价可以单独发起退款");
    }
    private static boolean matches(Approval approval,RefundQuoteQuery.Quote offer) {
        return offer.basis().eligibility()==Eligibility.AVAILABLE&&approval.fingerprint.equals(offer.fingerprint())
                &&offer.basis().paymentId().equals(approval.payment)&&offer.basis().tenantId().equals(approval.tenant);
    }
    private Payment payment(Approval a) {
        return jdbc.query("""
                SELECT r.channel,r.payment_id,r.trade_no,r.amount_fen FROM billing_payment_receipt r
                  JOIN billing_order o ON o.id=r.order_id AND o.tenant_id=r.tenant_id
                  JOIN billing_payment p ON p.id=r.payment_id AND p.order_id=o.id AND p.tenant_id=o.tenant_id
                WHERE r.tenant_id=? AND r.order_id=? AND r.primary_order_id=r.order_id AND r.payment_id=?
                  AND r.refund_id IS NULL AND r.refunded_at IS NULL AND r.status IN ('RECORDED','FULFILLED')
                  AND o.status='PAID' AND p.status='SUCCEEDED' AND r.amount_fen=o.payable_fen AND p.amount_fen=r.amount_fen
                  AND p.channel=r.channel AND p.channel_trade_no=r.trade_no
                """,(r,i)->new Payment(PayChannel.valueOf(r.getString(1)),r.getString(2),r.getString(3),r.getInt(4)),
                a.tenant,a.order,a.payment).stream().findFirst().orElseThrow(()->new BizException(409,"原支付凭证已变化"));
    }
    private void lockWorkspace(String id) {
        if(!"ACTIVE".equals(lockExistingWorkspace(id)))throw new BizException(409,"工作空间状态有变，请人工核对原退款单");
    }
    private String lockExistingWorkspace(String id) {
        return jdbc.queryForList("SELECT status FROM sys_tenant WHERE id=? FOR UPDATE",String.class,id).stream()
                .findFirst().orElseThrow(()->new BizException(409,"原工作空间不存在"));
    }
    private Job read(String id,boolean lock) {
        return jdbc.query("SELECT * FROM billing_approved_refund WHERE review_id=?"+(lock?" FOR UPDATE":""),(r,i)->{
            var points=r.getBigDecimal("points");
            var view=new Execution(id,r.getString("refund_id"),r.getString("order_id"),r.getInt("amount_fen"),
                    points==null?null:points.stripTrailingZeros().toPlainString(),time(r,"cutoff_at"),Status.valueOf(r.getString("status")),
                    r.getString("detail"),time(r,"refunded_at"),r.getString("provider_reference"));
            return new Job(view,r.getString("tenant_id"),Kind.valueOf(r.getString("kind")),new Payment(
                    PayChannel.valueOf(r.getString("channel")),r.getString("payment_id"),r.getString("trade_no"),r.getInt("original_fen")),
                    points,r.getString("batch_id"),r.getInt("attempt"));
        },id).stream().findFirst().orElse(null);
    }
    private static Instant next(Instant asOf,int attempt){return asOf.plusSeconds(Math.min(3600,60L*attempt));}
    private static Timestamp ts(Instant v){return v==null?null:Timestamp.from(v);}
    private static Instant time(ResultSet r,String key)throws SQLException {var v=r.getTimestamp(key);return v==null?null:v.toInstant();}
}
