package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** Reconcile explicit cancellations and expired subscription quotes even after the browser closes. Each order is rechecked in its own transaction. */
@Component
public class ExpiredCheckoutWorker {
    private static final Logger log=LoggerFactory.getLogger(ExpiredCheckoutWorker.class);
    private final JdbcTemplate jdbc;
    private final PaymentCommandService payments;
    private final ThreadPoolExecutor cancellations = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("checkout-cancel-", 0).factory());
    private record Candidate(TenantId tenant,String id) {}
    private String cursor="";

    public ExpiredCheckoutWorker(JdbcTemplate jdbc, PaymentCommandService payments) {
        this.jdbc=jdbc;
        this.payments=payments;
        cancellations.allowCoreThreadTimeOut(true);
    }

    @jakarta.annotation.PreDestroy
    void shutdown() { cancellations.shutdown(); }

    // A closed order with an unfinished payment is durable. Wake only after commit.
    @TransactionalEventListener
    public void onCancellation(PaymentCommandService.CancellationRequested event) {
        try {
            cancellations.execute(() -> reconcile(new Candidate(event.tenant(),event.orderId())));
        } catch (RejectedExecutionException full) {
            log.warn("Checkout worker busy; scheduled reconciliation will pick up order {}", event.orderId());
        }
    }

    @Scheduled(initialDelayString="${lynx.ad.billing.checkout-expiry-poll-ms:60000}",
            fixedDelayString="${lynx.ad.billing.checkout-expiry-poll-ms:60000}")
    public void tick() {
        var now=Timestamp.from(Instant.now());
        var due=jdbc.query("""
                SELECT o.tenant_id,o.id FROM billing_order o
                JOIN sys_tenant t ON t.id=o.tenant_id AND t.status='ACTIVE'
                LEFT JOIN billing_contract_quote q ON q.tenant_id=o.tenant_id AND q.id=o.id
                LEFT JOIN billing_checkout c ON c.tenant_id=o.tenant_id AND c.order_id=o.id
                WHERE o.paid_at IS NULL AND o.id>? AND (
                  (o.status='CLOSED' AND o.cancellation_requested_at IS NOT NULL AND EXISTS (
                    SELECT 1 FROM billing_payment p WHERE p.tenant_id=o.tenant_id AND p.order_id=o.id AND p.status='CREATED'))
                  OR (o.status='PENDING_PAY' AND o.cancellation_requested_at IS NOT NULL)
                  OR (o.status='PENDING_PAY' AND
                    ((o.type='POINT_RECHARGE' AND o.created_at<=?) OR
                     (o.type<>'POINT_RECHARGE' AND q.status='AWAITING_PAYMENT' AND q.expires_at<=?))
                    AND (c.expires_at<=? OR (c.order_id IS NULL AND NOT EXISTS (
                        SELECT 1 FROM billing_payment p WHERE p.tenant_id=o.tenant_id AND p.order_id=o.id))))
                )
                ORDER BY o.id LIMIT 20
                """,(r,i)->new Candidate(new TenantId(r.getString(1)),r.getString(2)),cursor,
                Timestamp.from(now.toInstant().minus(PaymentCommandService.PAYMENT_WINDOW)),now,now);
        // A persistently unavailable channel must not block the next batch.
        cursor=due.size()==20 ? due.getLast().id() : "";
        due.forEach(this::reconcile);
    }

    private void reconcile(Candidate order) {
        try {
            payments.reconcileCheckout(order.tenant(),order.id());
        } catch(RuntimeException ex) {
            log.warn("Deferred checkout verification for order {} ({})",order.id(),ex.getClass().getSimpleName());
        }
    }
}
