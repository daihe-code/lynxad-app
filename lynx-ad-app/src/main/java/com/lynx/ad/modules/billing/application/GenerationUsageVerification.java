package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.creative.application.CreationAssetImporter;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Re-read immutable delivered assets; never rerun generation or publish a material. */
@Component
public class GenerationUsageVerification {
    private static final Logger LOG=LoggerFactory.getLogger(GenerationUsageVerification.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CreationAssetImporter importer;
    private final GenerationCharges charges;
    private final AtomicBoolean running=new AtomicBoolean();
    private final java.util.concurrent.ExecutorService readers=Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("generation-usage-reader").daemon(true).factory());

    public GenerationUsageVerification(JdbcTemplate jdbc,ObjectMapper json,CreationAssetImporter importer,GenerationCharges charges) {
        this.jdbc=jdbc;
        this.json=json;
        this.importer=importer;
        this.charges=charges;
    }

    private record Pending(String tenant,String task,String usage,Instant deadline) {}

    @Scheduled(fixedDelayString="${lynx.ad.billing.generation-usage-poll-ms:15000}",initialDelayString="${lynx.ad.billing.generation-usage-poll-ms:15000}")
    public void tick() {
        if(!running.compareAndSet(false,true))return;
        readers.execute(()->{
            try { scan(); }
            catch(RuntimeException ex) { LOG.warn("Generation usage scan will retry ({})",ex.getClass().getSimpleName()); }
            finally { running.set(false); }
        });
    }

    // Media I/O cannot block the 24h/48h reservation sweeper.
    private void scan() {
        var now=Instant.now();
        var due=jdbc.query("""
                SELECT g.tenant_id,g.task_key,g.usage_pending_json,r.created_at FROM workspace_generation_charge g
                JOIN point_reservation r ON r.tenant_id=g.tenant_id AND r.task_key=g.task_key
                WHERE r.status='HELD' AND r.created_at>? AND g.usage_retry_at<=? AND g.usage_pending_json IS NOT NULL
                ORDER BY g.usage_retry_at,r.id LIMIT 20
                """,(r,i)->new Pending(r.getString(1),r.getString(2),r.getString(3),
                r.getTimestamp(4).toInstant().plus(PointWalletService.GENERATION_RELEASE_AFTER)),
                Timestamp.from(now.minus(PointWalletService.GENERATION_RELEASE_AFTER)),Timestamp.from(now));
        for(var pending:due)try {
            if(Thread.currentThread().isInterrupted())return;
            var started=Instant.now();
            if(!started.isBefore(pending.deadline))continue;
            // Compare-and-set a short lease across API replicas; a crashed reader is eligible again.
            if(jdbc.update("""
                    UPDATE workspace_generation_charge SET usage_retry_at=? WHERE tenant_id=? AND task_key=? AND usage_retry_at<=?
                    """,Timestamp.from(started.plusSeconds(900)),pending.tenant,pending.task,Timestamp.from(started))!=1)continue;
            var usage=json.readValue(pending.usage,GenerationCharges.MeasuredUsage.class);
            var verified=new HashMap<>(usage.verified());
            var missing=new ArrayList<GenerationCharges.UsageProbe>();
            var tenant=new TenantId(pending.tenant);
            for(var probe:usage.missing()) {
                Integer amount=null;
                if(probe.assetId()!=null&&Instant.now().isBefore(pending.deadline))amount=switch(probe.unit()) {
                    case WorkspacePricing.VIDEO_SECOND -> importer.videoSeconds(tenant,probe.assetId());
                    case WorkspacePricing.IMAGE_UNIT, MediaCost.IMAGE_1K -> importer.imageUnits(tenant,probe.assetId());
                    default -> null;
                };
                if(amount==null||amount<=0)missing.add(probe);
                // Verify the delivered object as before, but local resizing does not change the supplier tier.
                else if(MediaCost.IMAGE_1K.equals(probe.unit()))verified.merge(WorkspacePricing.IMAGE_UNIT,1,Math::addExact);
                else verified.merge(probe.unit(),amount,Math::addExact);
            }
            Instant retry=missing.stream().allMatch(probe->probe.assetId()==null)?pending.deadline:Instant.now().plusSeconds(300);
            charges.resolveUsage(pending.tenant,pending.task,pending.usage,new GenerationCharges.MeasuredUsage(verified,missing),retry);
        }catch(Exception ex) {
            LOG.warn("Generation usage could not be verified for task {} ({})",pending.task,ex.getClass().getSimpleName());
        }
    }

    @PreDestroy void stop() { readers.shutdownNow(); }
}
