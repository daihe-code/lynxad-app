package com.lynx.ad.modules.billing.application;

import static java.math.BigDecimal.ZERO;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Internal lot accounting. Every write is in the owning wallet transaction, with the wallet locked. */
final class PointBatchBook {
    enum Source { SUBSCRIPTION, RECHARGE, LEGACY }
    record Credit(BigDecimal available, BigDecimal repaid) {}
    private record Batch(String id, BigDecimal available) {}
    private record Debt(String reservation, BigDecimal open) {}
    private record Allocation(String batch, BigDecimal held, BigDecimal charged, BigDecimal available, Instant expires) {}
    private final JdbcTemplate jdbc;

    PointBatchBook(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // Converted money has its own fixed first-month expiry, even on a subsequent switch.
    private static final String CARRYABLE = """
            WHERE tenant_id=? AND source_type='SUBSCRIPTION' AND available>0 AND expires_at>?
              AND source_key NOT LIKE 'contract-tail:%'
            """;

    List<ContractCatalog.CarryBalance> carryBalances(String tenant,Instant at) {
        return jdbc.query("SELECT expires_at,SUM(available) FROM point_batch "+CARRYABLE+
                        " GROUP BY expires_at ORDER BY expires_at",
                (r,i)->new ContractCatalog.CarryBalance(r.getTimestamp(1).getTime(),r.getBigDecimal(2)),
                tenant,Timestamp.from(at));
    }

    /** Move available points, never credit them to the wallet a second time. */
    void carry(String tenant,String order,Instant at,Instant until) {
        var held=jdbc.query("SELECT id,available FROM point_batch "+CARRYABLE+"""
                AND EXISTS (SELECT 1 FROM point_batch_allocation a JOIN point_reservation r ON r.id=a.reservation_id
                    WHERE a.batch_id=point_batch.id AND a.held>0 AND r.tenant_id=? AND r.status='HELD')
                ORDER BY id FOR UPDATE
                """,(r,i)->new Batch(r.getString(1),r.getBigDecimal(2)),tenant,Timestamp.from(at),tenant);
        for(var lot:held) {
            // Leave in-flight allocations on their original batch, including its return deadline.
            jdbc.update("UPDATE point_batch SET available=0 WHERE tenant_id=? AND id=?",tenant,lot.id);
            issue(tenant,"contract-month:"+order+":carry:"+lot.id,Source.SUBSCRIPTION,lot.available,until,at,ZERO);
        }
        jdbc.update("UPDATE point_batch SET expires_at=? "+CARRYABLE+" AND expires_at<>?",
                Timestamp.from(until),tenant,Timestamp.from(at),Timestamp.from(until));
    }

    BigDecimal expire(String tenant, Instant now) {
        var due = jdbc.query("""
                SELECT id,available FROM point_batch
                WHERE tenant_id=? AND expires_at<=? AND available>0 FOR UPDATE
                """, (r,i) -> new Batch(r.getString(1),r.getBigDecimal(2)),tenant,Timestamp.from(now));
        var total = ZERO;
        for (var batch : due) {
            jdbc.update("UPDATE point_batch SET available=0,expired=expired+? WHERE id=?",batch.available,batch.id);
            jdbc.update("""
                    INSERT INTO point_ledger(id,tenant_id,event_key,event_type,amount,available_change)
                    VALUES(?,?,?,'EXPIRE',?,?)
                    """,id(),tenant,"expire:"+batch.id,batch.available,batch.available.negate());
            total = total.add(batch.available);
        }
        return total;
    }

    Credit issue(String tenant,String event,Source source,BigDecimal value,Instant expires,Instant now,BigDecimal debt) {
        if (value.signum()==0) return new Credit(ZERO,ZERO);
        boolean expired = expired(expires,now);
        var repaid = !expired && source==Source.RECHARGE ? debt.min(value) : ZERO;
        var spendable = expired ? ZERO : value.subtract(repaid);
        String batch = id();
        jdbc.update("""
                INSERT INTO point_batch(id,tenant_id,source_key,source_type,issued,available,expired,expires_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,batch,tenant,event,source.name(),value,spendable,expired?value:ZERO,expires==null?null:Timestamp.from(expires));
        if (repaid.signum()>0) attributeRepayment(tenant,batch,debt,repaid);
        return new Credit(spendable,repaid);
    }

    private void attributeRepayment(String tenant,String batch,BigDecimal totalDebt,BigDecimal paid) {
        var debts = jdbc.query("""
                SELECT id,open_debt FROM point_reservation WHERE tenant_id=? AND open_debt>0
                ORDER BY created_at,id FOR UPDATE
                """,(r,i)->new Debt(r.getString(1),r.getBigDecimal(2)),tenant);
        // The migration leaves existing debt untouched. Pay this unallocated opening debt first.
        var opening = totalDebt.subtract(debts.stream().map(Debt::open).reduce(ZERO,BigDecimal::add));
        var remaining = paid.subtract(opening.min(paid));
        for (var d : debts) {
            if (remaining.signum()==0) break;
            var part = d.open.min(remaining);
            jdbc.update("UPDATE point_reservation SET open_debt=open_debt-? WHERE id=?",part,d.reservation);
            jdbc.update("""
                    INSERT INTO point_batch_allocation(reservation_id,batch_id,spend_order,held,charged)
                    VALUES(?,?,0,0,?)
                    """,d.reservation,batch,part);
            remaining = remaining.subtract(part);
        }
    }

    /** First expiry first; for a tie, spend monthly benefits before a recharge. Legacy has no new expiry. */
    void take(String tenant, BigDecimal value, Instant now, String reservation) {
        take(tenant,value,now,reservation,false);
    }

    /** Debit only at delivery. No held allocation is created, even for a fully funded task. */
    Settlement chargeDelivered(String tenant,String reservation,BigDecimal actual,BigDecimal spendable,Instant now) {
        var paid=actual.min(spendable);
        take(tenant,paid,now,reservation,true);
        return new Settlement(paid.negate(),actual.subtract(paid));
    }

    private void take(String tenant,BigDecimal value,Instant now,String reservation,boolean delivered) {
        if (value.signum()==0) return;
        var batches = jdbc.query("""
                SELECT id,available FROM point_batch WHERE tenant_id=? AND available>0 AND (expires_at IS NULL OR expires_at>?)
                ORDER BY CASE WHEN expires_at IS NULL THEN 1 ELSE 0 END,expires_at,
                  CASE WHEN source_type='SUBSCRIPTION' THEN 0 ELSE 1 END,id FOR UPDATE
                """,(r,i)->new Batch(r.getString(1),r.getBigDecimal(2)),tenant,Timestamp.from(now));
        var remaining = value;
        int position = 0;
        for (var batch : batches) {
            if (remaining.signum()==0) break;
            var part = remaining.min(batch.available);
            jdbc.update("UPDATE point_batch SET available=available-? WHERE id=?",part,batch.id);
            if (reservation!=null) jdbc.update("""
                    INSERT INTO point_batch_allocation(reservation_id,batch_id,spend_order,held,charged)
                    VALUES(?,?,?,?,?)
                    """,reservation,batch.id,++position,delivered?ZERO:part,delivered?part:ZERO);
            remaining = remaining.subtract(part);
        }
        if (remaining.signum()!=0) throw new IllegalStateException("Wallet balance and available point batches disagree");
    }

    private List<Allocation> allocations(String tenant,String reservation) {
        return jdbc.query("""
                SELECT a.batch_id,a.held,a.charged,b.available,b.expires_at
                FROM point_batch_allocation a JOIN point_batch b ON b.id=a.batch_id
                WHERE a.reservation_id=? AND b.tenant_id=? ORDER BY a.spend_order,a.batch_id FOR UPDATE
                """,(r,i)->new Allocation(r.getString(1),r.getBigDecimal(2),r.getBigDecimal(3),r.getBigDecimal(4),
                r.getTimestamp(5)==null?null:r.getTimestamp(5).toInstant()),reservation,tenant);
    }

    record Settlement(BigDecimal availableChange, BigDecimal unfunded) {}
    Settlement settle(String tenant,String reservation,BigDecimal actual,BigDecimal spendable,Instant now) {
        var splits = allocations(tenant,reservation);
        var remaining = actual;
        var restored = ZERO;
        for (var item : splits) {
            var charged = item.held.min(remaining);
            var unused = item.held.subtract(charged);
            remaining = remaining.subtract(charged);
            boolean expired = expired(item.expires,now);
            restored = restored.add(restore(item.batch,unused,expired));
            jdbc.update("""
                    UPDATE point_batch_allocation SET charged=?,expired_return=? WHERE reservation_id=? AND batch_id=?
                    """,charged,expired?unused:ZERO,reservation,item.batch);
        }
        // Use unreserved funds only in the very same still-valid lots. Across expiry, or for an
        // unfunded admitted hold, the excess is a receivable; today's grant is not a substitute.
        if (remaining.signum()>0 && splits.stream().noneMatch(item->expired(item.expires,now))) {
            var extraBudget=spendable;
            for (var item : splits) {
                if (remaining.signum()==0 || extraBudget.signum()==0) break;
                var extra=remaining.min(extraBudget).min(item.available);
                if (extra.signum()==0) continue;
                jdbc.update("UPDATE point_batch SET available=available-? WHERE id=?",extra,item.batch);
                jdbc.update("""
                        UPDATE point_batch_allocation SET charged=charged+? WHERE reservation_id=? AND batch_id=?
                        """,extra,reservation,item.batch);
                remaining=remaining.subtract(extra);
                extraBudget=extraBudget.subtract(extra);
                restored=restored.subtract(extra);
            }
        }
        return new Settlement(restored,remaining);
    }

    record Refund(BigDecimal restored, BigDecimal charged) {}
    Refund refund(String tenant,String reservation,Instant now) {
        var restored = ZERO;
        var charged = ZERO;
        for (var item : allocations(tenant,reservation)) {
            charged=charged.add(item.charged);
            boolean expired = expired(item.expires,now);
            restored = restored.add(restore(item.batch,item.charged,expired));
            if (expired && item.charged.signum()>0) jdbc.update("""
                    UPDATE point_batch_allocation SET expired_return=expired_return+? WHERE reservation_id=? AND batch_id=?
                    """,item.charged,reservation,item.batch);
        }
        return new Refund(restored,charged);
    }

    private BigDecimal restore(String batch,BigDecimal value,boolean expired) {
        if (value.signum()==0) return ZERO;
        jdbc.update(expired?"UPDATE point_batch SET expired=expired+? WHERE id=?"
                :"UPDATE point_batch SET available=available+? WHERE id=?",value,batch);
        return expired?ZERO:value;
    }

    private static boolean expired(Instant expires,Instant now) {return expires!=null&&!now.isBefore(expires);}
    private static String id() {return UUID.randomUUID().toString();}
}
