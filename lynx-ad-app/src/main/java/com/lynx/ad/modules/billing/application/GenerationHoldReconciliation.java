package com.lynx.ad.modules.billing.application;

import java.sql.Timestamp;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Time-boxes the billing hold only. Does not resubmit, cancel, or modify a generation job. */
@Component
public class GenerationHoldReconciliation {
    private static final Logger LOG=LoggerFactory.getLogger(GenerationHoldReconciliation.class);
    private static final int BATCH_LIMIT=200;
    private final JdbcTemplate jdbc;
    private final PointWalletService wallet;
    private record Hold(String tenant,String task) {}

    public GenerationHoldReconciliation(JdbcTemplate jdbc,PointWalletService wallet) {
        this.jdbc=jdbc;
        this.wallet=wallet;
    }

    @Scheduled(initialDelayString="${lynx.ad.billing.generation-hold-initial-ms:60000}",
            fixedDelayString="${lynx.ad.billing.generation-hold-poll-ms:60000}")
    public void tick() {
        Instant now=Instant.now();
        var due=jdbc.query("""
                SELECT r.tenant_id,r.task_key FROM point_reservation r
                JOIN workspace_generation_charge g ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
                WHERE r.status='HELD' AND r.created_at<=?
                  AND (r.reconciliation_started_at IS NULL OR r.created_at<=?)
                ORDER BY r.created_at,r.id LIMIT ?
                """,(rs,i)->new Hold(rs.getString(1),rs.getString(2)),
                Timestamp.from(now.minus(PointWalletService.GENERATION_REVIEW_AFTER)),
                Timestamp.from(now.minus(PointWalletService.GENERATION_RELEASE_AFTER)),BATCH_LIMIT);
        for(var hold:due) {
            try {
                // Recheck under the same locks as receipt settlement; each row commits independently.
                wallet.reconcileAgedGenerationHold(hold.tenant(),hold.task());
            } catch(RuntimeException ex) {
                LOG.warn("Generation hold reconciliation for workspace {} will retry ({})",
                        hold.tenant(),ex.getClass().getSimpleName());
            }
        }
    }
}
