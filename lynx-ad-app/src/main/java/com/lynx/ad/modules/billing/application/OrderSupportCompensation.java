package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.delivery.application.SupportRedoQueue;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Exact supported effects. Caller owns the support-case lock and, for execution, the workspace lock. */
@Service
class OrderSupportCompensation {
    private final JdbcTemplate jdbc;
    private final PointWalletService wallet;
    private final SupportRedoQueue redo;
    OrderSupportCompensation(JdbcTemplate jdbc,PointWalletService wallet,SupportRedoQueue redo){this.jdbc=jdbc;this.wallet=wallet;this.redo=redo;}

    enum Effect { RESTORE_POINTS, EXTEND_BATCH, EXTEND_SUBSCRIPTION, SAME_SPEC_REDO }
    enum Phase { PROPOSED, APPROVED, REJECTED, EXECUTED, SUPERSEDED }
    record Spec(Effect effect,String target,String task,BigDecimal points,Instant beforeEnd,Instant afterEnd,Instant incidentFrom,Instant incidentTo,
                SupportRedoQueue.Target redoTarget) {
        Spec(Effect effect,String target,String task,BigDecimal points,Instant beforeEnd,Instant afterEnd,Instant from,Instant to){
            this(effect,target,task,points,beforeEnd,afterEnd,from,to,null);
        }
        String auditSnapshot(){return redoTarget==null?toString():"SAME_SPEC_REDO · 原任务 "+task+" · "+redoTarget.type()+" · 商品 "+redoTarget.productId()
                +" · 失败位置 "+redoTarget.slotId()+" · 原素材 "+redoTarget.parentId();}
    }
    record Stored(Spec spec,Phase phase,Instant executedAt) {}
    private record Purchase(String type,int fen,Instant paidAt) {}
    private record Period(String id,Instant start,Instant end) {}
    private record Charge(String id,BigDecimal points,boolean accounted,BigDecimal debt) {}
    private record Split(String source,String type,BigDecimal charged,Instant expires) {}

    static boolean supported(OrderSupportCases.Kind kind){
        return kind==OrderSupportCases.Kind.POINT_CORRECTION||kind==OrderSupportCases.Kind.EXTEND_VALIDITY||kind==OrderSupportCases.Kind.SAME_SPEC_REDO;
    }

    Stored load(String id) {
        return jdbc.query("SELECT * FROM billing_support_compensation WHERE case_id=?",(r,i)->{
            var spec=new Spec(Effect.valueOf(r.getString("effect")),r.getString("target_id"),r.getString("task_key"),
                    r.getBigDecimal("points"),time(r,"before_end"),time(r,"after_end"),time(r,"incident_from"),time(r,"incident_to"),redo.decode(r.getString("redo_spec_json")));
            return new Stored(spec,Phase.valueOf(r.getString("status")),time(r,"executed_at"));
        },id).stream().findFirst().orElse(null);
    }

    Spec propose(String id,String tenant,String order,OrderSupportCases.Kind kind,String task,Instant from,Instant to,String redoChoice) {
        var spec=compute(tenant,order,kind,task,from,to,now(),redoChoice);
        int updated=jdbc.update("""
                UPDATE billing_support_compensation SET effect=?,target_id=?,task_key=?,points=?,before_end=?,after_end=?,
                    incident_from=?,incident_to=?,status='PROPOSED',created_at=?,redo_spec_json=?
                WHERE case_id=? AND tenant_id=? AND order_id=? AND status='SUPERSEDED'
                """,spec.effect.name(),spec.target,spec.task,spec.points,ts(spec.beforeEnd),ts(spec.afterEnd),
                ts(spec.incidentFrom),ts(spec.incidentTo),ts(now()),redo.encode(spec.redoTarget),id,tenant,order);
        if(updated==0)jdbc.update("""
                INSERT INTO billing_support_compensation(case_id,tenant_id,order_id,effect,target_id,task_key,points,
                    before_end,after_end,incident_from,incident_to,status,created_at,redo_spec_json)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,'PROPOSED',?,?)
                """,id,tenant,order,spec.effect.name(),spec.target,spec.task,spec.points,ts(spec.beforeEnd),ts(spec.afterEnd),
                ts(spec.incidentFrom),ts(spec.incidentTo),ts(now()),redo.encode(spec.redoTarget));
        return spec;
    }

    void approve(String id,String tenant,String order,OrderSupportCases.Kind kind,String task) {
        recheck(id,tenant,order,kind,task,Phase.PROPOSED,now());
        changePhase(id,Phase.PROPOSED,Phase.APPROVED,null,null);
    }

    void reject(String id) {
        if(load(id)!=null)changePhase(id,Phase.PROPOSED,Phase.REJECTED,null,null);
    }

    void supersede(String id) {
        jdbc.update("UPDATE billing_support_compensation SET status='SUPERSEDED' WHERE case_id=? AND status IN ('PROPOSED','APPROVED')",id);
    }

    Stored execute(String id,String tenant,String order,OrderSupportCases.Kind kind,String task,String actor) {
        var old=load(id);
        if(old!=null&&old.phase==Phase.EXECUTED)return old;
        Instant at=now();
        var spec=recheck(id,tenant,order,kind,task,Phase.APPROVED,at);
        switch(spec.effect) {
            case SAME_SPEC_REDO -> redo.enqueue(id,tenant,order,task,spec.redoTarget);
            case RESTORE_POINTS -> wallet.correctSupportedCharge(tenant,task,spec.points,at);
            case EXTEND_BATCH -> {
                if(jdbc.update("""
                        UPDATE point_batch SET expires_at=? WHERE id=? AND tenant_id=? AND source_type='RECHARGE'
                            AND source_key=? AND expires_at=? AND available>0
                        """,ts(spec.afterEnd),spec.target,tenant,"recharge:"+order,ts(spec.beforeEnd))!=1)
                    throw changed();
            }
            case EXTEND_SUBSCRIPTION -> {
                if(jdbc.update("""
                        UPDATE billing_contract SET ends_at=?,version=version+1
                        WHERE tenant_id=? AND id=? AND status='ACTIVE' AND version=1 AND ends_at=?
                        """,ts(spec.afterEnd),tenant,spec.target,ts(spec.beforeEnd))!=1
                    ||jdbc.update("""
                        UPDATE billing_subscription SET period_end=?,updated_at=?
                        WHERE tenant_id=? AND status='ACTIVE' AND period_end=?
                        """,ts(spec.afterEnd),ts(at),tenant,ts(spec.beforeEnd))!=1)throw changed();
            }
        }
        changePhase(id,Phase.APPROVED,Phase.EXECUTED,actor,at);
        return new Stored(spec,Phase.EXECUTED,at);
    }

    private void changePhase(String id,Phase before,Phase after,String actor,Instant executed){
        if(jdbc.update("""
                UPDATE billing_support_compensation SET status=?,executed_by=?,executed_at=? WHERE case_id=? AND status=?
                """,after.name(),actor,ts(executed),id,before.name())!=1)throw changed();
    }

    private Spec recheck(String id,String tenant,String order,OrderSupportCases.Kind kind,String task,Phase phase,Instant at){
        var saved=load(id);
        if(saved==null||saved.phase!=phase)throw new BizException(409,"没有适用的补偿方案，请重新核对和审批");
        var spec=saved.spec;
        var live=compute(tenant,order,kind,task,spec.incidentFrom,spec.incidentTo,at,
                spec.redoTarget==null?null:spec.redoTarget.choiceId());
        if(!Objects.equals(spec,live))throw changed();
        return live;
    }

    private Spec compute(String tenant,String order,OrderSupportCases.Kind kind,String task,Instant from,Instant to,Instant at,String redoChoice){
        var purchase=verifiedPurchase(tenant,order);
        if(kind==OrderSupportCases.Kind.SAME_SPEC_REDO){
            var target=redo.target(tenant,order,task,redoChoice);
            return new Spec(Effect.SAME_SPEC_REDO,target.planId(),task,null,null,null,null,null,target);
        }
        if(kind==OrderSupportCases.Kind.POINT_CORRECTION) {
            if(from!=null||to!=null)throw new BizException(1001,"积分冲正不需要故障时间区间");
            var charge=jdbc.query("""
                    SELECT r.id,r.settled,r.lot_accounted,r.open_debt
                    FROM point_reservation r JOIN workspace_generation_charge g ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
                    WHERE r.tenant_id=? AND r.task_key=? AND r.status='SETTLED' AND r.settlement_timed_out_at IS NULL
                    """,(r,i)->new Charge(r.getString(1),r.getBigDecimal(2),r.getBoolean(3),r.getBigDecimal(4)),
                    tenant,task).stream().findFirst().orElse(null);
            if(charge==null||!charge.accounted||charge.points==null||charge.points.signum()<=0||charge.debt.signum()!=0)
                throw new BizException(409,"只支持已结算、有原批次依据且无任务欠分的冲正");
            var splits=jdbc.query("""
                    SELECT b.source_key,b.source_type,a.charged,b.expires_at FROM point_batch_allocation a
                    JOIN point_batch b ON b.id=a.batch_id AND b.tenant_id=?
                    WHERE a.reservation_id=? AND a.charged>0
                    """,(r,i)->new Split(r.getString(1),r.getString(2),r.getBigDecimal(3),time(r,"expires_at")),tenant,charge.id);
            if(splits.stream().anyMatch(x->!originalBatch(x,order)||(x.expires!=null&&!x.expires.isAfter(at)))
                    ||splits.stream().map(Split::charged).reduce(BigDecimal.ZERO,BigDecimal::add).compareTo(charge.points)!=0)
                throw new BizException(409,"原任务扣分跨订单、批次已到期或分摊不完整，不能执行整笔冲正");
            return new Spec(Effect.RESTORE_POINTS,charge.id,task,charge.points.setScale(4),null,null,null,null);
        }
        if(kind!=OrderSupportCases.Kind.EXTEND_VALIDITY)throw new BizException(409,"该补偿尚未接入独立执行");
        if(from==null||to==null)throw new BizException(1001,"请填写实际故障起止时间");
        from=from.truncatedTo(ChronoUnit.MILLIS);to=to.truncatedTo(ChronoUnit.MILLIS);
        var length=Duration.between(from,to);
        if(length.compareTo(Duration.ofMinutes(1))<0||length.compareTo(Duration.ofDays(30))>0||to.isAfter(at)||from.isBefore(purchase.paidAt))
            throw new BizException(1001,"故障须发生在原订单付款后、当前时间之前，单次顺延 1 分钟至 30 天");
        boolean recharge="POINT_RECHARGE".equals(purchase.type);
        var period=recharge?rechargeBatch(tenant,order,purchase.paidAt):currentContract(tenant,order,purchase.fen);
        if(period==null||period.end==null||!period.end.isAfter(at)||from.isBefore(period.start)||to.isAfter(period.end))
            throw new BizException(409,"原权益已到期、暂占中或已变化，不能顺延");
        if(jdbc.queryForObject("""
                SELECT COUNT(*) FROM billing_support_compensation WHERE tenant_id=? AND effect=? AND target_id=? AND status='EXECUTED'
                  AND incident_from<? AND incident_to>?
                """,Integer.class,tenant,recharge?Effect.EXTEND_BATCH.name():Effect.EXTEND_SUBSCRIPTION.name(),period.id,ts(to),ts(from))>0)
            throw new BizException(409,"该故障区间已有顺延记录，不能重复补偿");
        return new Spec(recharge?Effect.EXTEND_BATCH:Effect.EXTEND_SUBSCRIPTION,period.id,null,null,period.end,period.end.plus(length),from,to);
    }

    private Period rechargeBatch(String tenant,String order,Instant paid) {
        return jdbc.query("""
                SELECT b.id,b.expires_at FROM point_batch b JOIN workspace_point_order w ON w.tenant_id=b.tenant_id AND w.order_id=?
                WHERE b.tenant_id=? AND b.source_key=? AND b.source_type='RECHARGE' AND b.issued=w.points AND b.available>0
                  AND NOT EXISTS(SELECT 1 FROM point_batch_allocation a JOIN point_reservation r ON r.id=a.reservation_id
                      WHERE a.batch_id=b.id AND r.tenant_id=b.tenant_id AND r.status='HELD' AND a.held>0)
                """,(r,i)->new Period(r.getString(1),paid,time(r,"expires_at")),order,tenant,"recharge:"+order).stream().findFirst().orElse(null);
    }

    private Period currentContract(String tenant,String order,int fen) {
        return jdbc.query("""
                SELECT c.id,c.starts_at,c.ends_at FROM billing_contract c JOIN billing_subscription s ON s.tenant_id=c.tenant_id
                JOIN billing_contract_quote q ON q.id=c.id AND q.tenant_id=c.tenant_id
                WHERE c.tenant_id=? AND c.id=? AND c.paid_fen=? AND c.version=1 AND c.status='ACTIVE'
                    AND q.status='FULFILLED' AND q.fulfilled_team_id IS NULL
                    AND s.status='ACTIVE' AND s.period_end=c.ends_at AND s.period_start=c.starts_at
                    AND NOT EXISTS (SELECT 1 FROM billing_order o WHERE o.tenant_id=c.tenant_id AND o.type<>'POINT_RECHARGE' AND o.status='PENDING_PAY')
                    AND NOT EXISTS (SELECT 1 FROM billing_contract_quote n WHERE n.tenant_id=c.tenant_id AND n.id<>c.id
                       AND n.status IN ('PAYMENT_RECORDED','SCHEDULED','BLOCKED_CAPACITY','REVIEW_REQUIRED','REFUND_LOCKED','CANCEL_REQUESTED'))
                """,(r,i)->new Period(r.getString(1),time(r,"starts_at"),time(r,"ends_at")),
                tenant,order,fen).stream().findFirst().orElse(null);
    }

    private static boolean originalBatch(Split split,String order) {
        return "RECHARGE".equals(split.type)&&("recharge:"+order).equals(split.source)
                ||"SUBSCRIPTION".equals(split.type)&&(("contract-upgrade:"+order).equals(split.source)
                ||("contract-tail:"+order).equals(split.source)||split.source.startsWith("contract-month:"+order+":"));
    }

    void requireVerifiedPurchase(String tenant,String order){verifiedPurchase(tenant,order);}

    private Purchase verifiedPurchase(String tenant,String order){
        return jdbc.query("""
                SELECT o.type,o.payable_fen,r.paid_at FROM billing_order o
                JOIN billing_payment_receipt r ON r.tenant_id=o.tenant_id AND r.order_id=o.id AND r.primary_order_id=o.id
                JOIN billing_payment p ON p.tenant_id=o.tenant_id AND p.order_id=o.id AND p.id=r.payment_id
                WHERE o.tenant_id=? AND o.id=? AND o.status='PAID'
                  AND p.status='SUCCEEDED' AND p.amount_fen=o.payable_fen AND p.channel=r.channel AND p.channel_trade_no=r.trade_no
                  AND r.amount_fen=o.payable_fen AND r.paid_at IS NOT NULL AND r.refund_id IS NULL AND r.refunded_at IS NULL
                  AND r.status IN ('RECORDED','FULFILLED')
                  AND NOT EXISTS(SELECT 1 FROM billing_approved_refund f WHERE f.payment_id=r.payment_id AND f.tenant_id=o.tenant_id)
                """,(r,i)->new Purchase(r.getString(1),r.getInt(2),time(r,"paid_at")),tenant,order)
                .stream().findFirst().orElseThrow(()->new BizException(409,"原付款无法核实或已有退款，请先在原订单核对"));
    }
    private static BizException changed(){return new BizException(409,"补偿依据已变化，请重新核对后审批");}
    private static Instant now(){return Instant.now().truncatedTo(ChronoUnit.MILLIS);}
    private static Timestamp ts(Instant t){return t==null?null:Timestamp.from(t);}
    private static Instant time(ResultSet r,String key)throws SQLException{var t=r.getTimestamp(key);return t==null?null:t.toInstant();}
}
