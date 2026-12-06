package com.lynx.ad.modules.admin.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import com.lynx.ad.modules.billing.application.RefundQuoteQuery;
import com.lynx.ad.modules.billing.application.ApprovedOriginalRefunds;
import com.lynx.ad.modules.billing.application.RefundQuoteQuery.Eligibility;
import com.lynx.ad.modules.billing.application.RefundQuoteQuery.Quote;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** A review records an opinion about a quote. It is not a payable refund instruction. */
@Service
public class AdminRefundReviews {
    public enum Status { PENDING, APPROVED, REJECTED, STALE }
    public enum Decision { APPROVE, REJECT }
    public record Submission(UUID requestId,UUID orderId,String fingerprint,String note) {}
    public record Resolution(Decision decision,String note) {}
    public record Review(UUID id,Quote quote,Status status,String requestedBy,String requestNote,Instant requestedAt,
                         String decidedBy,String decisionNote,Instant decidedAt) {}
    public record Page(List<Review> records,long total,int pageNum,int pageSize) {}
    private final JdbcTemplate jdbc;
    private final AdminAuthService auth;
    private final AdminAccountStore admins;
    private final RefundQuoteQuery quotes;
    private final ObjectMapper json;
    private final ApprovedOriginalRefunds refunds;

    public AdminRefundReviews(JdbcTemplate jdbc,AdminAuthService auth,AdminAccountStore admins,RefundQuoteQuery quotes,ObjectMapper json,
                              ApprovedOriginalRefunds refunds) {
        this.jdbc=jdbc; this.auth=auth; this.admins=admins; this.quotes=quotes; this.json=json; this.refunds=refunds;
    }

    public Quote quote(UUID order) { auth.require(); return quotes.quote(order); }

    public ApprovedOriginalRefunds.Execution execution(UUID id) { auth.require(); return refunds.status(id); }

    public List<com.lynx.ad.modules.billing.domain.model.PayChannel> enabledChannels() {
        auth.require();
        return refunds.enabledChannels();
    }

    public ApprovedOriginalRefunds.Start execute(UUID id) {
        var actor=auth.require();
        var result=refunds.start(id,actor.id());
        admins.audit(actor,"REFUND_EXECUTE","SUCCESS",null,null,"退款审批 "+id
                +(result.quoteStale()?" · 需重新报价":" · 原退款单 "+result.execution().refundId()));
        return result;
    }

    public ApprovedOriginalRefunds.Execution recheck(UUID id) {
        var actor=auth.require();
        var result=refunds.recheck(id);
        admins.audit(actor,"REFUND_RECHECK","SUCCESS",null,null,"重新核对原退款单 "+result.refundId());
        return result;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Review submit(Submission request) {
        var actor=auth.require();
        if (request==null || request.requestId==null || request.orderId==null || request.fingerprint==null
                || !request.fingerprint.matches("[a-f0-9]{64}"))
            throw new BizException(1001,"请先获取退款报价");
        String requestNote=note(request.note);
        var old=read(request.requestId,true);
        if (old!=null) {
            if (old.requestedBy.equals(actor.id()) && old.quote.basis().orderId().equals(request.orderId)
                    && old.quote.fingerprint().equals(request.fingerprint) && old.requestNote.equals(requestNote)) return old;
            throw new BizException(409,"提交编号已被其他审批使用");
        }
        var current=quotes.quote(request.orderId);
        var b=current.basis();
        if (b.eligibility()!=Eligibility.AVAILABLE || b.estimatedRefundFen()<=0 || !request.fingerprint.equals(current.fingerprint()))
            throw new BizException(409,"可退金额或依据已变化，请重新报价");
        var now=Instant.now();
        try {
            jdbc.update("""
                    INSERT INTO billing_refund_review(id,tenant_id,order_id,payment_id,active_order_id,kind,amount_fen,
                        basis_digest,snapshot_json,status,requested_by,request_note,requested_at)
                    VALUES(?,?,?,?,?,?,?,?,?,'PENDING',?,?,?)
                    """,request.requestId.toString(),b.tenantId(),b.orderId().toString(),b.paymentId(),b.orderId().toString(),
                    b.kind().name(),b.estimatedRefundFen(),current.fingerprint(),encode(current),actor.id(),requestNote,Timestamp.from(now));
        } catch (DuplicateKeyException e) {
            throw new BizException(409,"该原订单已有待审批或已通过的报价，请查询已有记录");
        }
        admins.audit(actor,"REFUND_QUOTE_REQUEST","SUCCESS",null,b.tenantId(),
                "退款报价审批 " + request.requestId + " · 预计 " + b.estimatedRefundFen() + " 分");
        return read(request.requestId,false);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Review decide(UUID id,Resolution request) {
        var actor=auth.require();
        if (request==null || request.decision==null) throw new BizException(1001,"请选择审批结果");
        String decisionNote=note(request.note);
        var prior=read(id,true);
        if (prior==null) throw new BizException(404,"退款报价审批不存在");
        if (prior.requestedBy.equals(actor.id())) throw new BizException(403,"请由另一位平台管理员复核");
        Status requested=request.decision==Decision.APPROVE?Status.APPROVED:Status.REJECTED;
        if (prior.status!=Status.PENDING) {
            if (prior.status==requested && Objects.equals(prior.decidedBy,actor.id()) && Objects.equals(prior.decisionNote,decisionNote))
                return prior;
            throw new BizException(409,"该报价已处理，请刷新后查看");
        }
        Status result=requested;
        if (requested==Status.APPROVED && !stillCurrent(prior.quote)) {
            result=Status.STALE;
            decisionNote="原支付、服务月份或积分批次余额已变化，请重新报价";
        }
        // An approved review occupies only the deduplication slot. It does not freeze money or points.
        jdbc.update("""
                UPDATE billing_refund_review SET status=?,active_order_id=?,decided_by=?,decision_note=?,decided_at=? WHERE id=?
                """,result.name(),result==Status.APPROVED?prior.quote.basis().orderId().toString():null,
                actor.id(),decisionNote,Timestamp.from(Instant.now()),id.toString());
        admins.audit(actor,"REFUND_QUOTE_DECISION","SUCCESS",null,prior.quote.basis().tenantId(),
                "退款报价审批 " + id + " · " + result + " · " + decisionNote);
        return read(id,false);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(Status status,UUID order,int page) {
        auth.require();
        if (page<1 || page>100000) throw new BizException(1001,"分页参数不正确");
        var sql=new StringBuilder(" FROM billing_refund_review WHERE 1=1");
        var args=new ArrayList<Object>();
        if (status!=null) { sql.append(" AND status=?"); args.add(status.name()); }
        if (order!=null) { sql.append(" AND order_id=?"); args.add(order.toString()); }
        long total=jdbc.queryForObject("SELECT COUNT(*)"+sql,Long.class,args.toArray());
        args.add((page-1)*20L);
        var records=jdbc.query("SELECT *"+sql+" ORDER BY requested_at DESC,id LIMIT 20 OFFSET ?",this::map,args.toArray());
        return new Page(records,total,page,20);
    }

    private boolean stillCurrent(Quote prior) {
        try {
            var current=quotes.quote(prior.basis().orderId());
            return current.basis().eligibility()==Eligibility.AVAILABLE && current.fingerprint().equals(prior.fingerprint());
        } catch (BizException e) {
            if (e.code()==404) return false;
            throw e;
        }
    }
    private Review read(UUID id,boolean lock) {
        return jdbc.query("SELECT * FROM billing_refund_review WHERE id=?"+(lock?" FOR UPDATE":""),this::map,id.toString())
                .stream().findFirst().orElse(null);
    }
    private Review map(ResultSet r,int i) throws SQLException {
        var at=r.getTimestamp("decided_at");
        return new Review(UUID.fromString(r.getString("id")),decode(r.getString("snapshot_json")),Status.valueOf(r.getString("status")),
                r.getString("requested_by"),r.getString("request_note"),r.getTimestamp("requested_at").toInstant(),
                r.getString("decided_by"),r.getString("decision_note"),at==null?null:at.toInstant());
    }
    private static String note(String content) {
        String value=content==null?"":content.strip();
        if (value.length()<2 || value.length()>300) throw new BizException(1001,"请填写 2 至 300 字的备注");
        return value;
    }
    private String encode(Quote q) {
        try { return json.writeValueAsString(q); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot save refund quote",e); }
    }
    private Quote decode(String s) {
        try { return json.readValue(s,Quote.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot read refund quote",e); }
    }
}
