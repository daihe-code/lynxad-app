package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import com.lynx.ad.modules.tenant.application.PersonalAccountScope;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Owner request holds only the future service. Approval and channel execution are separate admin actions. */
@Service
public class ScheduledPlanCancellation {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final WorkspaceFoundation workspace;
    private final PersonalAccountScope accountScope;
    private final RefundQuoteQuery quotes;
    public ScheduledPlanCancellation(JdbcTemplate jdbc,ObjectMapper json,WorkspaceFoundation workspace,
                                     PersonalAccountScope accountScope,RefundQuoteQuery quotes){
        this.jdbc=jdbc;this.json=json;this.workspace=workspace;this.accountScope=accountScope;this.quotes=quotes;
    }
    public record Progress(String orderId,String status,Instant requestedAt) {}

    @Transactional(readOnly=true)
    public Progress progress(TenantId tenant,UUID id){
        return jdbc.query("""
                SELECT c.requested_at,v.status AS review_status,r.status AS refund_status
                FROM billing_scheduled_cancellation c
                LEFT JOIN billing_refund_review v ON v.order_id=c.order_id AND v.tenant_id=c.tenant_id AND v.kind='FUTURE_CANCELLATION'
                LEFT JOIN billing_approved_refund r ON r.review_id=v.id AND r.order_id=c.order_id AND r.tenant_id=c.tenant_id
                WHERE c.tenant_id=? AND c.order_id=?
                ORDER BY CASE WHEN r.status='SUCCEEDED' THEN 0 WHEN r.status IS NOT NULL THEN 1 ELSE 2 END,v.requested_at DESC,v.id
                LIMIT 1
                """,(r,i)->{
                    var refund=r.getString("refund_status");
                    var review=r.getString("review_status");
                    String status=refund!=null?switch(refund){
                        case "SUCCEEDED" -> "REFUNDED";
                        case "REVIEW" -> "REFUND_REVIEW";
                        default -> "REFUND_PROCESSING";
                    }:review==null?"PENDING":review;
                    return new Progress(id.toString(),status,r.getTimestamp("requested_at").toInstant());
                },tenant.value(),id.toString()).stream().findFirst().orElse(null);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Progress request(TenantId tenant,UUID id,String actor) {
        String scope=tenant.value(),order=id.toString();
        if(!workspace.lockForDispatch(scope)||!accountScope.owns(scope,actor))
            throw new BizException(403,"只有工作空间所有者可以撤销下期方案");
        var previous=progress(tenant,id);
        if(previous!=null)return previous;
        // Do not refund the source of an in-flight switch while a cashier can still collect the difference.
        if(jdbc.queryForObject("""
                SELECT COUNT(*) FROM billing_contract_quote q JOIN billing_order o ON o.id=q.id AND o.tenant_id=q.tenant_id
                WHERE q.tenant_id=? AND q.action='SWITCH'
                  AND (o.status='PENDING_PAY' OR q.status IN ('PAYMENT_RECORDED','REVIEW_REQUIRED','REFUND_LOCKED'))
                """,Integer.class,scope)>0)
            throw new BizException(409,"有套餐变更订单待处理，请先核对或取消变更订单");
        var now=Instant.now();
        var at=Timestamp.from(now);
        if(jdbc.update("""
                UPDATE billing_contract_quote SET status='CANCEL_REQUESTED'
                WHERE id=? AND tenant_id=? AND status IN ('SCHEDULED','BLOCKED_CAPACITY') AND action='NEXT'
                  AND new_team_owner_id IS NULL AND fulfilled_team_id IS NULL
                """,order,scope)!=1
                ||jdbc.update("""
                UPDATE billing_contract SET status='CANCEL_REQUESTED',next_grant_at=NULL,version=version+1
                WHERE id=? AND tenant_id=? AND months_granted=0
                  AND (status='BLOCKED_CAPACITY' OR (status='SCHEDULED' AND starts_at>?))
                """,order,scope,at)!=1)
            throw new BizException(409,"只能撤销尚未开通、未发放积分的下期方案");
        var review=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO billing_scheduled_cancellation(order_id,tenant_id,requested_by,review_id,requested_at)
                VALUES(?,?,?,?,?)
                """,order,scope,actor,review,at);
        var quote=quotes.compute(id,now);
        var b=quote.basis();
        if(b.kind()!=RefundQuoteQuery.Kind.FUTURE_CANCELLATION || b.eligibility()!=RefundQuoteQuery.Eligibility.AVAILABLE)
            throw new BizException(409,"无法核实原收款，未提交撤销。请从原订单核对后再试");
        final String snapshot;
        try{snapshot=json.writeValueAsString(quote);}
        catch(IOException e){throw new IllegalStateException(e);}
        jdbc.update("""
                INSERT INTO billing_refund_review(id,tenant_id,order_id,payment_id,active_order_id,kind,amount_fen,
                    basis_digest,snapshot_json,status,requested_by,request_note,requested_at)
                VALUES(?,?,?,?,?,?,?,?,?,'PENDING',?,?,?)
                """,review,scope,order,b.paymentId(),order,b.kind().name(),b.estimatedRefundFen(),
                quote.fingerprint(),snapshot,actor,"工作空间所有者请求撤销已付款、未开通的下期方案",at);
        return new Progress(order,"PENDING",now);
    }
}
