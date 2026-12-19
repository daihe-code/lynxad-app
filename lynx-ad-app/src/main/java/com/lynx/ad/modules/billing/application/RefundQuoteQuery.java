package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Point-in-time estimates. No provider calls, reservations, expiry sweep, or changes to an order or contract. */
@Service
public class RefundQuoteQuery {
    public enum Kind { ANNUAL_TERMINATION, POINT_RECHARGE, FUTURE_CANCELLATION, OTHER }
    public enum Eligibility { AVAILABLE, NO_REFUND, MANUAL_REVIEW }
    public record ContractBasis(String planCode, String skuVersion, String termsVersion, Instant startsAt, Instant endsAt,
                                int startedMonths, int lockedMonthFen, long startedServiceFen, Instant currentServiceMonthEndsAt) {}
    public record BatchBasis(String batchId, String issuedPoints, String eligiblePoints, String heldPoints, Instant expiresAt) {}
    public record Basis(UUID orderId, String tenantId, Kind kind, String paymentId, String channel,
                        Integer originalPaidFen, Integer locallyRefundedFen, Integer recordedChannelRemainingFen,
                        int estimatedRefundFen, Eligibility eligibility, String reason, ContractBasis contract, BatchBasis batch) {}
    public record Quote(Basis basis, String fingerprint) {}
    private record Order(String id,String tenant,String tenantStatus,String status,String type,int payable,String action,String quoteStatus,
                         String quoteTerm,String sku,Integer quoteAmount,String contractStatus,String contractTerm, int contractPaid,
                         long contractVersion,Instant starts,Instant ends,int anchor,int monthsGranted,boolean cancellation) {}
    private record Capture(String paymentId,String channel,String status,int paid,String refundId,Instant refundedAt,
                           String paymentStatus,String paymentChannel,Integer paymentAmount,String paymentTrade,String trade) {}
    private record Lot(String id,BigDecimal issued,BigDecimal available,BigDecimal held,Instant expires,
                       BigDecimal purchased,BigDecimal credited,String ledgerType) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public RefundQuoteQuery(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc=jdbc; this.json=json; }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,propagation=Propagation.REQUIRES_NEW)
    public Quote quote(UUID id) { return compute(id,Instant.now()); }

    // Kept explicit for boundary tests; the HTTP flow always obtains its time on the server.
    Quote compute(UUID id, Instant now) {
        var order = jdbc.query("""
                SELECT o.id,o.tenant_id,COALESCE(team.status,t.status) AS tenant_status,o.status,o.type,o.payable_fen,
                       q.action,q.status AS quote_status,q.term AS quote_term,q.sku_json,q.amount_fen AS quote_amount,
                       c.status AS contract_status,c.term AS contract_term,c.paid_fen AS contract_paid,c.version AS contract_version,
                       c.starts_at,c.ends_at,c.anchor_day,c.months_granted,x.order_id AS cancellation_order
                FROM billing_order o JOIN sys_tenant t ON t.id=o.tenant_id
                LEFT JOIN billing_contract_quote q ON q.id=o.id AND q.tenant_id=o.tenant_id
                LEFT JOIN sys_tenant team ON team.id=q.fulfilled_team_id
                LEFT JOIN billing_contract c ON c.id=o.id AND c.tenant_id=COALESCE(q.fulfilled_team_id,o.tenant_id)
                LEFT JOIN billing_scheduled_cancellation x ON x.order_id=o.id AND x.tenant_id=o.tenant_id
                WHERE o.id=?
                """,(r,i)->new Order(r.getString("id"),r.getString("tenant_id"),r.getString("tenant_status"),r.getString("status"),
                r.getString("type"),r.getInt("payable_fen"),r.getString("action"),r.getString("quote_status"),r.getString("quote_term"),
                r.getString("sku_json"),r.getObject("quote_amount",Integer.class),r.getString("contract_status"),r.getString("contract_term"),
                r.getInt("contract_paid"),r.getLong("contract_version"),date(r,"starts_at"),date(r,"ends_at"),r.getInt("anchor_day"),
                r.getInt("months_granted"),r.getString("cancellation_order")!=null),
                id.toString()).stream().findFirst().orElseThrow(()->new BizException(404,"原订单不存在"));
        Kind kind = order.cancellation?Kind.FUTURE_CANCELLATION:"POINT_RECHARGE".equals(order.type) ? Kind.POINT_RECHARGE : "YEAR".equals(order.quoteTerm)
                ? Kind.ANNUAL_TERMINATION : Kind.OTHER;
        var capture=jdbc.query("""
                SELECT r.payment_id,r.channel,r.status,r.amount_fen,r.refund_id,r.refunded_at,r.trade_no,
                       p.status AS p_status,p.channel AS p_channel,p.amount_fen AS p_amount,p.channel_trade_no
                FROM billing_payment_receipt r
                LEFT JOIN billing_payment p ON p.id=r.payment_id AND p.tenant_id=r.tenant_id AND p.order_id=r.order_id
                WHERE r.tenant_id=? AND r.order_id=? AND r.primary_order_id=?
                """,(r,i)->new Capture(r.getString("payment_id"),r.getString("channel"),r.getString("status"),
                r.getInt("amount_fen"),r.getString("refund_id"),date(r,"refunded_at"),r.getString("p_status"),
                r.getString("p_channel"),r.getObject("p_amount",Integer.class),r.getString("channel_trade_no"),r.getString("trade_no")),
                order.tenant,order.id,order.id).stream().findFirst().orElse(null);
        return sign(calculate(id,order,kind,capture,now));
    }

    private Basis calculate(UUID id,Order o,Kind k,Capture p,Instant now) {
        if (!"PAID".equals(o.status)) return info(id,o,k,null,null,Eligibility.NO_REFUND,"原订单未确认付款");
        if (k==Kind.OTHER) return info(id,o,k,null,null,Eligibility.MANUAL_REVIEW,"本入口仅处理已开通的年付和充值原批次；月付本服务月不作常规退款");
        if (!"ACTIVE".equals(o.tenantStatus)) return info(id,o,k,null,null,Eligibility.MANUAL_REVIEW,"工作空间状态已变化，请核对原服务");
        if (p==null || !verified(p,o.payable))
            return info(id,o,k,null,null,Eligibility.MANUAL_REVIEW,"缺少可核对的原支付凭证，请先完成财务核对");
        if ("REFUNDED".equals(p.status) && p.refundId!=null && p.refundedAt!=null)
            return result(id,o,k,p,p.paid,0,Eligibility.NO_REFUND,"原支付已全额退款",null,null);
        if (p.refundId!=null || p.refundedAt!=null)
            return info(id,o,k,p,null,Eligibility.MANUAL_REVIEW,"原支付已有退款记录待核对，不重复报价");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM billing_approved_refund WHERE active_payment_id=?",Long.class,p.paymentId)>0)
            return info(id,o,k,p,null,Eligibility.MANUAL_REVIEW,"原支付有退款在途，请查看原退款单");
        if (k==Kind.FUTURE_CANCELLATION) {
            var returned=jdbc.queryForObject("""
                    SELECT COALESCE(SUM(amount_fen),0) FROM billing_approved_refund
                    WHERE tenant_id=? AND order_id=? AND payment_id=? AND status='SUCCEEDED'
                    """,Long.class,o.tenant,o.id,p.paymentId);
            if ("REFUNDED".equals(o.quoteStatus)&&returned==p.paid)
                return result(id,o,k,p,p.paid,0,Eligibility.NO_REFUND,"该预约已确认原路退款",null,null);
            if(returned!=0)return info(id,o,k,p,null,Eligibility.MANUAL_REVIEW,"原收款已有退款，请核对原退款单");
            if (!"NEXT".equals(o.action)||!"CANCEL_REQUESTED".equals(o.quoteStatus)||!"CANCEL_REQUESTED".equals(o.contractStatus)
                    ||o.monthsGranted!=0||o.contractVersion!=2||o.starts==null||o.ends==null
                    ||o.quoteAmount==null||o.quoteAmount!=p.paid||o.contractPaid!=p.paid
                    ||!java.util.List.of("RECORDED","FULFILLED").contains(p.status))
                return info(id,o,k,p,null,Eligibility.MANUAL_REVIEW,"未开通预约、原收款或发分状态不能核对");
            return result(id,o,k,p,0,p.paid,Eligibility.AVAILABLE,"下期预约尚未开通且未发积分，仅退这笔原收款",null,null);
        }
        if (k==Kind.ANNUAL_TERMINATION) return annual(id,o,p,now);
        if (!"FULFILLED".equals(p.status))
            return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"充值原单尚未履约，请走原支付异常处理");
        return recharge(id,o,p,now);
    }

    private Basis annual(UUID id,Order o,Capture p,Instant now) {
        var k=Kind.ANNUAL_TERMINATION;
        if (!("FULFILLED".equals(p.status)||"RECORDED".equals(p.status))
                || !"FULFILLED".equals(o.quoteStatus) || !("START".equals(o.action)||"NEXT".equals(o.action))
                || !"YEAR".equals(o.contractTerm) || o.starts==null || o.ends==null || o.anchor<1 || o.anchor>31
                || o.quoteAmount==null || o.quoteAmount!=p.paid || now.isBefore(o.starts))
            return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"这不是已生效、可直接核对的年付原合同");
        if (o.contractVersion!=1 || o.contractPaid!=p.paid)
            return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"合同已经升级或变更，需要按历史分段和多笔原收款人工核价");
        if (!("ACTIVE".equals(o.contractStatus)||"ENDED".equals(o.contractStatus))
                || !o.ends.equals(ContractCatalog.monthBoundary(o.starts,o.anchor,12)))
            return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"年付合同的状态或服务区间需要核对");
        ContractCatalog.Sku sku;
        try { sku=json.readValue(o.sku,ContractCatalog.Sku.class); }
        catch (JsonProcessingException | IllegalArgumentException e) {
            return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"无法读取购买时的合同价格快照");
        }
        if (sku==null || sku.code()==null || sku.monthFen()<=0 || sku.yearFen()!=p.paid
                || sku.termsVersion()==null || sku.version()==null)
            return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"原合同月付价、实付金额或合同版本不能核对");
        int started = ContractCatalog.monthIndex(o.starts,o.anchor,12,now)+1;
        int unit=ContractCatalog.annualUnit(sku);
        long used=(long)started*unit;
        var cutoff=ContractCatalog.monthBoundary(o.starts,o.anchor,started);
        var terms=new ContractBasis(sku.code().name(),sku.version(),sku.termsVersion(),o.starts,o.ends,started,unit,used,cutoff);
        boolean ended=!now.isBefore(o.ends)||"ENDED".equals(o.contractStatus);
        int amount=ended?0:remaining(p.paid,0,used);
        return result(id,o,k,p,0,amount,amount>0?Eligibility.AVAILABLE:Eligibility.NO_REFUND,
                ended?"年付服务已结束，不追补年付折扣":amount>0?null:"已开始服务月的费用已达到原实付金额",terms,null);
    }

    private Basis recharge(UUID id,Order o,Capture p,Instant now) {
        var k=Kind.POINT_RECHARGE;
        var lot=jdbc.query("""
                SELECT b.id,b.issued,b.available,b.expires_at,w.points,l.amount,l.event_type,
                       (SELECT COALESCE(SUM(a.held),0) FROM point_batch_allocation a JOIN point_reservation r ON r.id=a.reservation_id
                        WHERE a.batch_id=b.id AND r.tenant_id=b.tenant_id AND r.status='HELD') AS held
                FROM workspace_point_order w
                JOIN point_batch b ON b.tenant_id=w.tenant_id AND b.source_key=? AND b.source_type='RECHARGE'
                JOIN point_ledger l ON l.tenant_id=b.tenant_id AND l.event_key=b.source_key
                WHERE w.order_id=? AND w.tenant_id=?
                """,(r,i)->new Lot(r.getString("id"),r.getBigDecimal("issued"),r.getBigDecimal("available"),r.getBigDecimal("held"),
                date(r,"expires_at"),r.getBigDecimal("points"),r.getBigDecimal("amount"),r.getString("event_type")),
                "recharge:"+o.id,o.id,o.tenant).stream().findFirst().orElse(null);
        if (lot==null || !"CREDIT".equals(lot.ledgerType) || lot.issued.signum()<=0 || lot.purchased.compareTo(lot.issued)!=0
                || lot.credited.compareTo(lot.issued)!=0 || lot.held.signum()<0 || lot.available.signum()<0
                || lot.available.add(lot.held).compareTo(lot.issued)>0)
            return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"原充值订单、入账流水与积分批次不一致");
        // Availability already excludes open holds, consumption and any debt repaid by this purchase.
        // Do not subtract holds twice, count an expired lot or perform an expiry sweep.
        boolean expired=lot.expires!=null&&!now.isBefore(lot.expires);
        if(lot.held.signum()>0)return info(id,o,k,p,0,Eligibility.MANUAL_REVIEW,"请先等待该批次的暂占任务结算");
        var eligible=expired?BigDecimal.ZERO:lot.available;
        var cumulative=jdbc.queryForObject("""
                SELECT COALESCE(SUM(points),0),COALESCE(SUM(amount_fen),0) FROM billing_approved_refund
                WHERE payment_id=? AND tenant_id=? AND order_id=? AND batch_id=? AND status='SUCCEEDED'
                """,(r,i)->new Refunded(r.getBigDecimal(1),r.getInt(2)),p.paymentId,o.tenant,o.id,lot.id);
        if (cumulative.fen>p.paid || cumulative.points.add(eligible).add(lot.held).compareTo(lot.issued)>0)
            return info(id,o,k,p,null,Eligibility.MANUAL_REVIEW,"历史退款和原积分批次可退余额不一致");
        int amount=eligible.signum()==0?0:proportional(p.paid,cumulative.fen,cumulative.points.add(eligible),lot.issued);
        var batch=new BatchBasis(lot.id,points(lot.issued),points(eligible),points(lot.held),lot.expires);
        return result(id,o,k,p,cumulative.fen,amount,amount>0?Eligibility.AVAILABLE:Eligibility.NO_REFUND,
                expired?"原充值批次已到期":amount>0?null:"原充值批次没有可退款的积分或折算不足一分",null,batch);
    }

    private record Refunded(BigDecimal points,int fen) {}

    static int proportional(int paid,int alreadyRefunded,BigDecimal eligible,BigDecimal issued) {
        // Quote up to the currently refundable proportion; drop sub-cent fractions conservatively.
        int cumulative=BigDecimal.valueOf(paid).multiply(eligible).divide(issued,0,RoundingMode.DOWN).intValueExact();
        return remaining(paid,alreadyRefunded,paid-cumulative);
    }
    static int remaining(int paid,int alreadyRefunded,long usedOrExcluded) {
        return (int)Math.max(0,Math.min(paid-(long)alreadyRefunded,paid-(long)alreadyRefunded-usedOrExcluded));
    }
    private static boolean verified(Capture p,int due) {
        return p.paid>0 && p.paid==due && Objects.equals(p.paymentAmount,p.paid) && "SUCCEEDED".equals(p.paymentStatus)
                && p.channel.equals(p.paymentChannel) && p.trade.equals(p.paymentTrade);
    }
    private Basis info(UUID id,Order o,Kind k,Capture p,Integer refunded,Eligibility e,String reason) {
        return result(id,o,k,p,refunded,0,e,reason,null,null);
    }
    private Basis result(UUID id,Order o,Kind k,Capture p,Integer refunded,int amount,Eligibility e,String reason,
                         ContractBasis c,BatchBasis b) {
        return new Basis(id,o.tenant,k,p==null?null:p.paymentId,p==null?null:p.channel,p==null?null:p.paid,refunded,
                p==null||refunded==null?null:p.paid-refunded,amount,e,reason,c,b);
    }
    private Quote sign(Basis basis) {
        try {
            return new Quote(basis,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(basis))));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) { throw new IllegalStateException("Cannot encode refund basis",e); }
    }
    private static String points(BigDecimal n) { return n.stripTrailingZeros().toPlainString(); }
    private static Instant date(ResultSet r,String key) throws SQLException {
        var t=r.getTimestamp(key); return t==null?null:t.toInstant();
    }
}
