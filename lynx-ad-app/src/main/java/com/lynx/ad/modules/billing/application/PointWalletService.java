package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** All mutations lock the tenant wallet; caller-supplied balances are never trusted. */
@Service
public class PointWalletService {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    static final Duration GENERATION_REVIEW_AFTER = Duration.ofHours(24);
    static final Duration GENERATION_RELEASE_AFTER = Duration.ofHours(48);
    private static final Logger log = LoggerFactory.getLogger(PointWalletService.class);
    private final JdbcTemplate jdbc;
    private final WorkspaceFoundation foundation;
    private final PointActivityNotice notices;
    private final ApplicationEventPublisher events;
    private final PointBatchBook batches;
    public PointWalletService(JdbcTemplate jdbc, WorkspaceFoundation foundation, PointActivityNotice notices,
            ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.foundation = foundation;
        this.notices = notices;
        this.events = events;
        this.batches = new PointBatchBook(jdbc);
    }
    public record Wallet(BigDecimal available,BigDecimal frozen,BigDecimal consumed,long version) {}
    private record Position(BigDecimal available,BigDecimal debt,BigDecimal frozen,BigDecimal consumed,long version) {
        BigDecimal net() { return available.subtract(debt); }
        Wallet view() { return new Wallet(net(),frozen,consumed,version); }
    }
    public record Adjustment(Wallet wallet, boolean applied) {}
    public record Reservation(String id,String tenantId,String taskKey,String bindingId,String actorUserId,BigDecimal amount,
                              BigDecimal settled,String status,BigDecimal fundedAmount,String admissionKey,
                              boolean lotAccounted,BigDecimal openDebt,Instant createdAt,
                              Instant reconciliationStartedAt,Instant settlementTimedOutAt) {
        BigDecimal funded() { return fundedAmount==null?amount:fundedAmount; }
    }
    private record Admission(String key,BigDecimal amount) {}
    public record Shortfall(String tenant, BigDecimal required) {}
    public Wallet balance(String tenant) {
        // Read one snapshot; never advertise expired credits even before the expiry sweep runs.
        return jdbc.query("""
                SELECT w.available-w.debt-COALESCE((SELECT SUM(b.available) FROM point_batch b
                  WHERE b.tenant_id=w.tenant_id AND b.expires_at<=? AND b.available>0),0) AS net,
                  w.frozen,w.consumed,w.version FROM point_wallet w WHERE w.tenant_id=?
                """,(r,i)->new Wallet(r.getBigDecimal("net"),r.getBigDecimal("frozen"),r.getBigDecimal("consumed"),r.getLong("version")),
                Timestamp.from(Instant.now()),tenant).stream().findFirst().orElseThrow(()->new BizException(1901,"积分账户尚未初始化"));
    }
    private Position readLocked(String tenant) {
        return jdbc.query("SELECT * FROM point_wallet WHERE tenant_id=? FOR UPDATE",
                (r,i)->new Position(r.getBigDecimal("available"),r.getBigDecimal("debt"),r.getBigDecimal("frozen"),r.getBigDecimal("consumed"),r.getLong("version")),tenant)
                .stream().findFirst().orElseThrow(()->new BizException(1901,"积分账户尚未初始化"));
    }
    private Position lock(String tenant) {
        foundation.ensure(tenant);
        // MySQL transactions may have opened a snapshot before acquiring the workspace lock.
        return readLocked(tenant);
    }
    private Position lockForExistingWork(String tenant) {
        foundation.lockForSettlement(tenant);
        return readLocked(tenant);
    }
    private BigDecimal amount(BigDecimal value,boolean zero) {
        if(value==null||value.scale()>4||value.precision()-value.scale()>16||(zero?value.signum()<0:value.signum()<=0)) throw new BizException(1901,"积分数量无效");
        return value.setScale(4);
    }
    /** New grants do not silently repay a previous job's overage. Keep gross availability and debt separately. */
    private void updateWallet(String tenant,BigDecimal availableDelta,BigDecimal debtDelta,BigDecimal frozenDelta,BigDecimal consumedDelta) {
        jdbc.update("""
                UPDATE point_wallet SET available=available+?,debt=debt+?,frozen=frozen+?,
                consumed=consumed+?,version=version+1 WHERE tenant_id=?
                """,availableDelta,debtDelta,frozenDelta,consumedDelta,tenant);
    }
    private Position expireLocked(String tenant,Position before,Instant now) {
        var expired=batches.expire(tenant,now);
        if(expired.signum()==0) return before;
        updateWallet(tenant,expired.negate(),ZERO,ZERO,ZERO);
        return readLocked(tenant);
    }

    /** Called inside the refund execution transaction, with the workspace locked first. */
    void earmarkCashRefund(String tenant,String order,String batch,String refund,BigDecimal value,Instant now) {
        value=amount(value,false);
        var locked=readLocked(tenant);
        // This is a cash-refund hold, not a generation reservation. Do not modify generation holds.
        if (locked.available().compareTo(value)<0 || jdbc.update("""
                UPDATE point_batch SET available=available-? WHERE id=? AND tenant_id=? AND source_key=?
                    AND source_type='RECHARGE' AND available>=? AND (expires_at IS NULL OR expires_at>?)
                """,value,batch,tenant,"recharge:"+order,value,Timestamp.from(now))!=1)
            throw new BizException(409,"原充值积分批次已变化，请重新报价");
        updateWallet(tenant,value.negate(),ZERO,ZERO,ZERO);
        ledger(tenant,"cash-refund-hold:"+refund,"CASH_HOLD",value,null,value.negate());
    }

    /** Finalizes the already-earmarked points; the wallet available balance was reduced once at execution. */
    void finishCashRefund(String tenant,String refund,BigDecimal points) {
        readLocked(tenant);
        ledger(tenant,"cash-refund:"+refund,"CASH_REFUND",points,null,ZERO);
    }
    @Transactional
    public void expire(String tenant) {
        expire(tenant,Instant.now());
    }
    @Transactional
    public void expire(String tenant,Instant asOf) {
        var locked=lockForExistingWork(tenant);
        var now=Instant.now();
        expireLocked(tenant,locked,now.isBefore(asOf)?asOf:now);
    }
    private void key(String key,int max) {if(key==null||key.isBlank()||key.length()>max)throw new BizException(1901,"积分记账标识无效");}
    Optional<Reservation> reservation(String tenant,String task) {
        return readReservation(tenant, task, false);
    }
    Optional<Reservation> reservationForUpdate(String tenant, String task) {
        return readReservation(tenant, task, true);
    }
    /** Called inside the generation charge transaction before examining settlement state. */
    Optional<Reservation> lockWalletAndReservation(String tenant,String task) {
        lockForExistingWork(tenant);
        return reservationForUpdate(tenant,task);
    }
    private Optional<Reservation> readReservation(String tenant, String task, boolean forUpdate) {
        return jdbc.query("SELECT * FROM point_reservation WHERE tenant_id=? AND task_key=?" + (forUpdate ? " FOR UPDATE" : ""),
                (r,i)->new Reservation(r.getString("id"),tenant,task,r.getString("binding_id"),r.getString("actor_user_id"),
                        r.getBigDecimal("amount"),r.getBigDecimal("settled"),r.getString("status"),r.getBigDecimal("funded_amount"),
                        r.getString("admission_key"),r.getBoolean("lot_accounted"),r.getBigDecimal("open_debt"),
                        instant(r.getTimestamp("created_at")),instant(r.getTimestamp("reconciliation_started_at")),
                        instant(r.getTimestamp("settlement_timed_out_at"))),tenant,task)
                .stream().findFirst();
    }
    private static Instant instant(Timestamp value) { return value==null?null:value.toInstant(); }

    @Transactional
    public void reconcileAgedGenerationHold(String tenant,String task) {
        var locked=lockForExistingWork(tenant);
        reservationForUpdate(tenant,task).ifPresent(r->applyGenerationDeadline(locked,r,Instant.now(),true));
    }

    /** Called with workspace, wallet and reservation locked, both by the sweep and by receipt settlement. */
    private Reservation applyGenerationDeadline(Position locked,Reservation r,Instant now,boolean startReview) {
        if(!"HELD".equals(r.status()))return r;
        boolean timedOut=!now.isBefore(r.createdAt().plus(GENERATION_RELEASE_AFTER));
        boolean review=startReview&&r.reconciliationStartedAt()==null&&!now.isBefore(r.createdAt().plus(GENERATION_REVIEW_AFTER));
        if(!timedOut&&!review)return r;
        if(!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM workspace_generation_charge WHERE tenant_id=? AND task_key=?)
                """,Boolean.class,r.tenantId(),r.taskKey())))return r;
        if(timedOut)return releaseLocked(locked,r,now,true);
        // Keep the funds frozen and allow verified delivery to settle until the original 48h deadline.
        jdbc.update("UPDATE point_reservation SET reconciliation_started_at=? WHERE tenant_id=? AND id=?",
                Timestamp.from(now),r.tenantId(),r.id());
        return r;
    }
    private void ledger(String tenant,String event,String type,BigDecimal value,Reservation r,BigDecimal availableChange) {
        jdbc.update("""
                INSERT INTO point_ledger(id,tenant_id,event_key,event_type,amount,reservation_id,binding_id,actor_user_id,available_change)
                VALUES(?,?,?,?,?,?,?,?,?)
                """,UUID.randomUUID().toString(),tenant,event,type,value,r==null?null:r.id(),r==null?null:r.bindingId(),
                r==null?null:r.actorUserId(),availableChange);
    }
    /** Internal settlement/payment integration only; there is deliberately no end-user credit API. */
    @Transactional
    public Wallet credit(String tenant,String event,BigDecimal value) {
        return credit(tenant,event,value,null);
    }
    @Transactional
    public Wallet credit(String tenant,String event,BigDecimal value,String actor) {
        var source=event!=null&&event.startsWith("recharge:")?PointBatchBook.Source.RECHARGE:PointBatchBook.Source.LEGACY;
        return credit(tenant,event,value,actor,source,null,null);
    }
    @Transactional
    public Wallet creditRecharge(String tenant,String event,BigDecimal value,String actor,Instant expires) {
        return credit(tenant,event,value,actor,PointBatchBook.Source.RECHARGE,expires,null);
    }
    @Transactional
    public void creditServiceMonth(String tenant,String event,BigDecimal value,Instant expires,Instant asOf) {
        credit(tenant,event,value,null,PointBatchBook.Source.SUBSCRIPTION,Objects.requireNonNull(expires),asOf);
    }
    List<ContractCatalog.CarryBalance> carryBalances(String tenant,Instant at) {
        return batches.carryBalances(tenant,at);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void switchPoints(String tenant,String order,Instant at,Instant until,long tailPoints) {
        var locked=lock(tenant);
        expireLocked(tenant,locked,at);
        batches.carry(tenant,order,at,until);
        if(tailPoints>0)creditServiceMonth(tenant,"contract-tail:"+order,BigDecimal.valueOf(tailPoints),until,at);
    }
    private Wallet credit(String tenant,String event,BigDecimal value,String actor,PointBatchBook.Source source,Instant expires,Instant asOf) {
        key(event,160);value=amount(value,false);
        var locked=lock(tenant);
        Instant now=Instant.now();
        if (asOf!=null&&now.isBefore(asOf)) now=asOf;
        var before=expireLocked(tenant,locked,now);
        var old=jdbc.queryForList("SELECT event_type,amount FROM point_ledger WHERE tenant_id=? AND event_key=? FOR UPDATE",tenant,event);
        if(!old.isEmpty()) {
            if(!"CREDIT".equals(old.getFirst().get("event_type"))||value.compareTo((BigDecimal)old.getFirst().get("amount"))!=0)throw new BizException(1902,"积分请求标识已用于其他操作");
            return before.view();
        }
        var issue=batches.issue(tenant,event,source,value,expires,now,before.debt());
        updateWallet(tenant,issue.available(),issue.repaid().negate(),ZERO,ZERO);
        String entry = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO point_ledger(id,tenant_id,event_key,event_type,amount,actor_user_id,available_change)
                VALUES(?,?,?,'CREDIT',?,?,?)
                """,entry,tenant,event,value,actor,issue.available().add(issue.repaid()));
        var after = readLocked(tenant).view();
        if (event.startsWith("recharge:")) notices.recharged(tenant, entry, value, after.available());
        return after;
    }

    @Transactional
    public Adjustment adjustAvailable(String tenant, UUID request, String fingerprint, BigDecimal change, long expectedVersion) {
        BigDecimal value = amount(change.abs(), false);
        String prefix = "admin-adjust:" + request + ":";
        String event = prefix + fingerprint;
        key(event,160);
        var locked = lock(tenant);
        var previous = jdbc.queryForList("SELECT event_key FROM point_ledger WHERE tenant_id=? AND event_key LIKE ? FOR UPDATE",
                String.class, tenant, prefix + "%");
        if (!previous.isEmpty()) {
            if (!previous.getFirst().equals(event)) throw new BizException(409, "该请求已用于其他积分调整，请重新确认");
            return new Adjustment(expireLocked(tenant,locked,Instant.now()).view(), false);
        }
        if (locked.version() != expectedVersion) throw new BizException(409, "可用积分已变化，请核对余额后重新确认");
        Instant now=Instant.now();
        var before=expireLocked(tenant,locked,now);
        boolean increase = change.signum() > 0;
        if (!increase && before.net().compareTo(value)<0) throw new BizException(1903, "扣减积分不能超过可用积分");
        if (increase) batches.issue(tenant,event,PointBatchBook.Source.LEGACY,value,null,now,before.debt());
        else batches.take(tenant,value,now,null);
        updateWallet(tenant,change,ZERO,ZERO,ZERO);
        ledger(tenant,event,increase?"ADMIN_CREDIT":"ADMIN_DEBIT",value,null,change);
        return new Adjustment(readLocked(tenant).view(), true);
    }

    static final String POSTPAID = "postpaid:";
    private static final String LEGACY_DIRECT = POSTPAID+"direct";

    private BigDecimal requirePositive(String tenant,Position locked) {
        var available=expireLocked(tenant,locked,Instant.now()).net();
        if(available.signum()>0)return available;
        reportShortfall(tenant,null);
        String debt=available.signum()<0?"，当前欠 "+display(available.negate())+" 积分":"";
        throw new BizException(1903,"积分不足"+debt+"，请充值后再发起生成任务");
    }

    /** The admission row proves this batch started with a positive balance. Its amount
     * is a snapshot, not a commitment. Other batches do not spend against it. */
    @Transactional
    public void admitDelivery(String tenant,String admissionKey) {
        key(admissionKey,128);
        if(!admissionKey.startsWith(POSTPAID))throw new IllegalArgumentException("Invalid delivery admission");
        var locked=lock(tenant);
        if(!jdbc.queryForList("SELECT admission_key FROM workspace_generation_admission WHERE tenant_id=? AND admission_key=? FOR UPDATE",
                String.class,tenant,admissionKey).isEmpty())return;
        var available=requirePositive(tenant,locked);
        jdbc.update("INSERT INTO workspace_generation_admission(tenant_id,admission_key,amount) VALUES(?,?,?)",
                tenant,admissionKey,available);
    }

    /** Reuse the durable task/settlement state machine with funded_amount=0.
     * A planned batch already passed admission; direct tasks check at registration. */
    @Transactional
    public Reservation registerDelivery(String tenant,String task,String binding,String actor,BigDecimal quoted,String admission) {
        key(task,128);quoted=amount(quoted,false);
        String marker=admission==null?POSTPAID+"direct-v2":admission;
        if(!marker.startsWith(POSTPAID))throw new IllegalArgumentException("Invalid delivery admission");
        var locked=lock(tenant);
        var old=reservationForUpdate(tenant,task);
        if(old.isPresent()) {
            if(admission==null && LEGACY_DIRECT.equals(old.get().admissionKey()))marker=LEGACY_DIRECT;
            return matchingReservation(old.get(),marker,binding,actor,quoted);
        }
        validateBinding(tenant,binding,actor);
        if(admission==null)requirePositive(tenant,locked);
        else if(jdbc.update("DELETE FROM workspace_generation_admission WHERE tenant_id=? AND admission_key=?",tenant,admission)!=1)
            throw new BizException(1903,"没有本次生成任务的提交记录");
        return createReservation(tenant,task,binding,actor,quoted,ZERO,marker,Instant.now());
    }

    /** Legacy preflight for the original reservation contract only. */
    @Transactional
    public void admitPlanned(String tenant,String admissionKey,BigDecimal estimate) {
        key(admissionKey,128);estimate=amount(estimate,false);
        var locked=lock(tenant);
        var before=expireLocked(tenant,locked,Instant.now());
        var pending=jdbc.query("SELECT admission_key,amount FROM workspace_generation_admission WHERE tenant_id=? FOR UPDATE",
                (r,i)->new Admission(r.getString(1),r.getBigDecimal(2)),tenant);
        BigDecimal committed=BigDecimal.ZERO;
        for(var entry:pending) {
            if(admissionKey.equals(entry.key())) {
                if(estimate.compareTo(entry.amount())!=0)throw new BizException(1902,"生成任务的预估积分已变化");
                return;
            }
            if(!entry.key().startsWith(POSTPAID))committed=committed.add(entry.amount());
        }
        var available=before.net().signum()<0?before.net():before.net().subtract(committed).max(ZERO);
        if(available.compareTo(estimate)<0) {
            if(before.net().compareTo(estimate)<0)reportShortfall(tenant,estimate);
            throw new BizException(1903,"本次预计需 "+display(estimate)+" 积分，当前可用于新任务 "+display(available)
                    +" 积分，还差 "+display(estimate.subtract(available))+" 积分");
        }
        jdbc.update("INSERT INTO workspace_generation_admission(tenant_id,admission_key,amount) VALUES(?,?,?)",tenant,admissionKey,estimate);
    }

    private static String display(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }

    @Transactional
    public boolean releaseUnsubmittedAdmission(String tenant,String admissionKey) {
        key(admissionKey,128);
        lockForExistingWork(tenant);
        // The approval path consumes this exact admission under the same wallet lock.
        return jdbc.update("""
                DELETE FROM workspace_generation_admission WHERE tenant_id=? AND admission_key=?
                  AND NOT EXISTS (SELECT 1 FROM point_reservation WHERE tenant_id=? AND admission_key=?)
                """,tenant,admissionKey,tenant,admissionKey)==1;
    }

    @Transactional
    public void releasePlannedAdmission(String tenant,String admissionKey) {
        key(admissionKey,128);lockForExistingWork(tenant);
        jdbc.update("DELETE FROM workspace_generation_admission WHERE tenant_id=? AND admission_key=?",tenant,admissionKey);
    }

    @Transactional
    public Reservation reserveAdmittedPlanned(String tenant,String admissionKey,String task,String binding,String actor,BigDecimal plannedValue) {
        key(admissionKey,128);key(task,128);plannedValue=amount(plannedValue,false);
        var locked=lock(tenant);
        var old=reservationForUpdate(tenant,task);
        if(old.isPresent()) return matchingReservation(old.get(),admissionKey,binding,actor,plannedValue);
        validateBinding(tenant,binding,actor);
        if(jdbc.update("DELETE FROM workspace_generation_admission WHERE tenant_id=? AND admission_key=?",tenant,admissionKey)!=1)
            throw new BizException(1903,"生成任务未通过提交前的积分预估");
        // Planning admission is not permission to overdraw the wallet.
        Instant now=Instant.now();
        if(expireLocked(tenant,locked,now).net().compareTo(plannedValue)<0){
            reportShortfall(tenant,plannedValue);
            throw new BizException(1903,"可用积分不足，未启动生成");
        }
        return createReservation(tenant,task,binding,actor,plannedValue,plannedValue,admissionKey,now);
    }

    private Reservation matchingReservation(Reservation old,String admissionKey,String binding,String actor,BigDecimal value) {
        if(old.amount().compareTo(value)!=0||!Objects.equals(binding,old.bindingId())||!Objects.equals(actor,old.actorUserId())
                ||!Objects.equals(admissionKey,old.admissionKey()))throw new BizException(1902,"任务积分预占信息不一致");
        return old;
    }

    private void validateBinding(String tenant,String binding,String actor) {
        if(binding!=null&&jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE id=? AND tenant_id=? AND bound_user_id=? AND status='ACTIVE'",Integer.class,binding,tenant,actor)!=1)
            throw new BizException(403,"积分任务账户归属不匹配");
    }

    @Transactional
    public Reservation reserve(String tenant,String task,String binding,String actor,BigDecimal value) {
        key(task,128);value=amount(value,false);
        var locked = lock(tenant);
        var old=reservationForUpdate(tenant,task);
        if(old.isPresent())return matchingReservation(old.get(),null,binding,actor,value);
        validateBinding(tenant,binding,actor);
        Instant now=Instant.now();
        if (expireLocked(tenant,locked,now).net().compareTo(value) < 0) {
            reportShortfall(tenant, value);
            throw new BizException(1903, "可用积分不足");
        }
        return createReservation(tenant,task,binding,actor,value,value,null,now);
    }

    private Reservation createReservation(String tenant,String task,String binding,String actor,BigDecimal quoted,BigDecimal funded,String admissionKey,Instant now) {
        String id=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO point_reservation(id,tenant_id,task_key,binding_id,actor_user_id,amount,funded_amount,admission_key,status,lot_accounted)
                VALUES(?,?,?,?,?,?,?,?,'HELD',TRUE)
                """,
                id,tenant,task,binding,actor,quoted,admissionKey==null?null:funded,admissionKey);
        batches.take(tenant,funded,now,id);
        if(funded.signum()>0)updateWallet(tenant,funded.negate(),ZERO,funded,ZERO);
        var r=reservationForUpdate(tenant,task).orElseThrow();
        if(funded.signum()>0)ledger(tenant,"reserve:"+id,"RESERVE",funded,r,funded.negate());
        return r;
    }

    @Transactional
    public Reservation settle(String tenant,String task,BigDecimal actual) {
        return settle(tenant,task,actual,false);
    }

    @Transactional
    public Reservation settleActualVideo(String tenant,String task,BigDecimal actual) {
        return settle(tenant,task,actual,true);
    }

    private Reservation settle(String tenant,String task,BigDecimal actual,boolean allowOverage) {
        var locked=lockForExistingWork(tenant);
        var r=reservationForUpdate(tenant,task).orElseThrow(()->new BizException(1901,"积分预占记录不存在"));
        Instant now=Instant.now();
        r=applyGenerationDeadline(locked,r,now,false);
        if(r.settlementTimedOutAt()!=null)return r;
        actual=amount(actual,true);
        if(!allowOverage&&actual.compareTo(r.amount())>0)throw new BizException(1901,"结算积分不能超过已确认的预占额度");
        if(!"HELD".equals(r.status())) {
            if(!"SETTLED".equals(r.status())||r.settled().compareTo(actual)!=0)throw new BizException(1902,"积分任务已结束，不能重复结算");
            return r;
        }
        var before=expireLocked(tenant,locked,now);
        // Recommendations admitted under the previous no-overdraft terms keep their original protection.
        if (LEGACY_DIRECT.equals(r.admissionKey()) && task.startsWith("recommendation:"))
            actual=actual.min(before.net().max(ZERO).setScale(0,java.math.RoundingMode.DOWN));
        String event="settle:"+r.id();
        var result=finishHold(tenant,r,actual,before.net().max(ZERO),event,now);
        updateWallet(tenant,result.availableChange(),result.unfunded(),r.funded().negate(),actual);
        jdbc.update("UPDATE point_reservation SET status='SETTLED',settled=?,open_debt=? WHERE id=? AND tenant_id=?",
                actual,result.unfunded(),r.id(),tenant);
        var delta=result.availableChange().subtract(result.unfunded());
        ledger(tenant,event,"SETTLE",actual,r,delta);
        if (actual.signum() > 0) notices.consumed(tenant,r.id(),actual,before.net().add(delta));
        return reservationForUpdate(tenant,task).orElseThrow();
    }

    private PointBatchBook.Settlement finishHold(String tenant,Reservation r,BigDecimal actual,BigDecimal spendable,String event,Instant now) {
        if(r.admissionKey()!=null&&r.admissionKey().startsWith(POSTPAID)&&r.funded().signum()==0)
            return batches.chargeDelivered(tenant,r.id(),actual,spendable,now);
        if(r.lotAccounted()) return batches.settle(tenant,r.id(),actual,spendable,now);
        // Old holds had no split and no expiry. Never reconstruct (or expire) their historical funding.
        var restored=r.funded().subtract(actual).max(ZERO);
        batches.issue(tenant,event,PointBatchBook.Source.LEGACY,restored,null,now,ZERO);
        return new PointBatchBook.Settlement(restored,actual.subtract(r.funded()).max(ZERO));
    }

    void reportShortfall(String tenant, BigDecimal required) {
        try {
            events.publishEvent(new Shortfall(tenant, required));
        } catch (RuntimeException unavailable) {
            log.warn("Could not record points shortfall notice", unavailable);
        }
    }

    // Failed reservations roll back. Recheck committed funds before recording the alert in its own transaction.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordShortfall(Shortfall event) {
        var current=expireLocked(event.tenant(),lock(event.tenant()),Instant.now());
        boolean insufficient = event.required() == null ? current.net().signum() <= 0
                : current.net().compareTo(event.required()) < 0;
        if (insufficient) notices.insufficient(event.tenant(),current.view(),event.required());
    }
    @Transactional
    public Reservation release(String tenant,String task) {
        var locked=lockForExistingWork(tenant);var r=reservationForUpdate(tenant,task).orElseThrow(()->new BizException(1901,"积分预占记录不存在"));
        Instant now=Instant.now();
        r=applyGenerationDeadline(locked,r,now,false);
        if("RELEASED".equals(r.status()))return r;
        if(!"HELD".equals(r.status()))throw new BizException(1902,"已结算任务须走退款流程");
        return releaseLocked(locked,r,now,false);
    }
    private Reservation releaseLocked(Position locked,Reservation r,Instant now,boolean timedOut) {
        String tenant=r.tenantId();
        expireLocked(tenant,locked,now);
        String event="release:"+r.id();
        var restored=finishHold(tenant,r,ZERO,ZERO,event,now).availableChange();
        if(r.funded().signum()>0)updateWallet(tenant,restored,ZERO,r.funded().negate(),ZERO);
        jdbc.update("UPDATE point_reservation SET status='RELEASED',settlement_timed_out_at=? WHERE id=? AND tenant_id=?",
                timedOut?Timestamp.from(now):null,r.id(),tenant);
        if(r.funded().signum()>0)ledger(tenant,event,"RELEASE",r.funded(),r,restored);
        return reservationForUpdate(tenant,r.taskKey()).orElseThrow();
    }
    @Transactional
    public Reservation refund(String tenant,String task) {
        return refund(tenant,task,null,null);
    }

    /** Only the support executor calls this after verifying the approved source allocations. */
    @Transactional
    public Reservation correctSupportedCharge(String tenant,String task,BigDecimal approvedPoints,Instant verifiedAt) {
        return refund(tenant,task,amount(approvedPoints,false),Objects.requireNonNull(verifiedAt));
    }

    private Reservation refund(String tenant,String task,BigDecimal approvedPoints,Instant verifiedAt) {
        var locked=lockForExistingWork(tenant);var r=reservationForUpdate(tenant,task).orElseThrow(()->new BizException(1901,"积分预占记录不存在"));
        if(approvedPoints==null&&"REFUNDED".equals(r.status()))return r;
        if(!"SETTLED".equals(r.status()))throw new BizException(1902,"仅已结算任务可以退款");
        if(approvedPoints!=null&&(!r.lotAccounted()||r.openDebt().signum()!=0||r.settled().compareTo(approvedPoints)!=0))
            throw new BizException(409,"原任务已结算数量或积分批次有变");
        Instant now=verifiedAt==null?Instant.now():verifiedAt;
        if(approvedPoints==null)expireLocked(tenant,locked,now);
        String event="refund:"+r.id();
        var refund=batches.refund(tenant,r.id(),now);
        if(approvedPoints!=null&&(refund.charged().compareTo(approvedPoints)!=0||refund.restored().compareTo(approvedPoints)!=0))
            throw new BizException(409,"原扣分批次不完整或已到期，未执行冲正");
        var restored=refund.restored();
        if(!r.lotAccounted()) {
            var legacy=r.settled().subtract(refund.charged()).subtract(r.openDebt());
            restored=restored.add(batches.issue(tenant,event,PointBatchBook.Source.LEGACY,legacy,null,now,ZERO).available());
        }
        updateWallet(tenant,restored,r.openDebt().negate(),ZERO,r.settled().negate());
        jdbc.update("UPDATE point_reservation SET status='REFUNDED',open_debt=0 WHERE id=? AND tenant_id=?",r.id(),tenant);
        ledger(tenant,event,"REFUND",r.settled(),r,restored.add(r.openDebt()));
        return reservationForUpdate(tenant,task).orElseThrow();
    }
    public List<Map<String,Object>> ledger(String tenant,int page,int size) {
        int limit=Math.clamp(size,1,100),offset=(Math.clamp(page,1,10000)-1)*limit;
        return jdbc.queryForList("SELECT event_key,event_type,amount,binding_id,actor_user_id,reservation_id,created_at FROM point_ledger WHERE tenant_id=? ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",tenant,limit,offset);
    }
}
