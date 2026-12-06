package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import com.lynx.ad.modules.tenant.domain.model.BizRef;
import com.lynx.ad.modules.tenant.infrastructure.persistence.InboxOutboxStore;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Only generates station inbox notices. Does not refresh subscriptions, run expiry, or access payment providers. */
@Component
public class BillingExpiryReminders {
    public static final String PLAN_NOTICE="BILLING_PLAN_EXPIRING";
    public static final String POINT_NOTICE="POINTS_BATCH_EXPIRING";
    private static final Logger LOG=LoggerFactory.getLogger(BillingExpiryReminders.class);
    private static final int BATCH_LIMIT=200;
    private static final int PLAN_DAYS=7,POINT_DAYS=3;
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));
    private static final String ACTIVE_OWNER="""
            EXISTS (SELECT 1 FROM tenant_member m JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                    WHERE m.tenant_id=t.id AND m.status='ACTIVE' AND m.member_role='OWNER')
            """;
    private final JdbcTemplate jdbc;
    private final WorkspaceFoundation workspace;
    private final InboxOutboxStore outbox;
    private final LynxAdProperties properties;
    private final TransactionTemplate tx;

    public BillingExpiryReminders(JdbcTemplate jdbc,WorkspaceFoundation workspace,InboxOutboxStore outbox,
                                  LynxAdProperties properties,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.workspace=workspace;this.outbox=outbox;this.properties=properties;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private record Plan(String tenant,String ref,Instant end) {}
    private record Batch(String tenant,String id,String source,BigDecimal available,Instant end) {}

    @Scheduled(initialDelayString="${lynx.ad.billing.expiry-reminder-initial-ms:10000}",
            fixedDelayString="${lynx.ad.billing.expiry-reminder-poll-ms:900000}")
    public void tick(){scan(Instant.now());}

    public void scan(Instant now) {
        try {
            for(var due:plans(null,now,BATCH_LIMIT))run(due.tenant(),()->plans(due.tenant(),now,1).stream().findFirst().ifPresent(p->plan(p,now)));
        } catch(RuntimeException unavailable){LOG.warn("Plan expiry reminders will retry ({})",unavailable.getClass().getSimpleName());}
        try {
            for(var due:batches(null,null,now,BATCH_LIMIT))run(due.tenant(),()->batches(due.tenant(),due.id(),now,1).stream().findFirst().ifPresent(b->points(b,now)));
        } catch(RuntimeException unavailable){LOG.warn("Point expiry reminders will retry ({})",unavailable.getClass().getSimpleName());}
    }

    private void run(String tenant,Runnable notice) {
        // The same workspace lock gates order fulfillment and new holds. Check eligibility again after locking.
        try {tx.executeWithoutResult(status->{if(workspace.lockForDispatch(tenant))notice.run();});}
        catch(RuntimeException ex){LOG.warn("Billing expiry reminder will retry for workspace {} ({})",tenant,ex.getClass().getSimpleName());}
    }

    private List<Plan> plans(String tenant,Instant now,int limit) {
        Timestamp at=ts(now),cutoff=ts(now.plus(PLAN_DAYS,ChronoUnit.DAYS));
        var sql=new StringBuilder("""
                WITH due_plan AS (
                    SELECT c.tenant_id,c.id AS ref,c.starts_at AS started,c.ends_at AS ending
                    FROM billing_contract c WHERE c.status='ACTIVE' AND c.paid_fen>0 AND c.starts_at<=? AND c.ends_at>? AND c.ends_at<=?
                    UNION ALL
                    SELECT s.tenant_id,'legacy' AS ref,s.period_start AS started,s.period_end AS ending
                    FROM billing_subscription s WHERE s.status IN ('ACTIVE','PENDING_DOWNGRADE') AND s.paid_fen_this_period>0
                      AND s.plan_code IN ('BASIC','PROFESSIONAL','FLAGSHIP') AND s.period_start<=? AND s.period_end>? AND s.period_end<=?
                      AND (s.auto_renew=FALSE OR s.pay_method='ALIPAY' OR ?=TRUE)
                      AND NOT EXISTS (SELECT 1 FROM billing_contract c WHERE c.tenant_id=s.tenant_id AND c.status='ACTIVE' AND c.starts_at<=? AND c.ends_at>?)
                ) SELECT d.tenant_id,d.ref,d.ending FROM due_plan d JOIN sys_tenant t ON t.id=d.tenant_id AND t.status='ACTIVE'
                WHERE
                """).append(ACTIVE_OWNER).append("""
                  AND NOT EXISTS (SELECT 1 FROM inbox_outbox n WHERE n.tenant_id=d.tenant_id AND n.biz_type='BILLING_PLAN_EXPIRING'
                       AND n.biz_id=d.ref AND (d.ref<>'legacy' OR n.occurred_at>=d.started))
                  AND NOT EXISTS (SELECT 1 FROM billing_contract next_period WHERE next_period.tenant_id=d.tenant_id
                       AND next_period.id<>d.ref AND next_period.paid_fen>0 AND next_period.starts_at<=d.ending AND next_period.ends_at>d.ending
                       AND next_period.status IN ('ACTIVE','SCHEDULED','BLOCKED_CAPACITY'))
                  AND NOT EXISTS (SELECT 1 FROM billing_contract_quote q JOIN billing_order o ON o.id=q.id AND o.tenant_id=q.tenant_id
                       WHERE q.tenant_id=d.tenant_id AND q.action='NEXT' AND q.coverage_start=d.ending AND o.status='PAID'
                         AND q.status IN ('PAYMENT_RECORDED','REVIEW_REQUIRED','BLOCKED_CAPACITY','REFUND_LOCKED'))
                """);
        var args=new ArrayList<Object>(List.of(at,at,cutoff,at,at,cutoff,properties.getPayment().isAlipay(),at,at));
        if(tenant!=null){sql.append(" AND d.tenant_id=?");args.add(tenant);}
        sql.append(" ORDER BY d.ending,d.tenant_id,d.ref LIMIT ?");args.add(limit);
        return jdbc.query(sql.toString(),(r,i)->new Plan(r.getString(1),r.getString(2),r.getTimestamp(3).toInstant()),args.toArray());
    }

    private List<Batch> batches(String tenant,String id,Instant now,int limit){
        var args=new ArrayList<Object>(List.of(ts(now),ts(now.plus(POINT_DAYS,ChronoUnit.DAYS))));
        var sql=new StringBuilder("""
                SELECT b.tenant_id,b.id,b.source_type,b.available,b.expires_at FROM point_batch b
                JOIN sys_tenant t ON t.id=b.tenant_id AND t.status='ACTIVE'
                WHERE b.expires_at>? AND b.expires_at<=? AND b.available>0 AND
                """).append(ACTIVE_OWNER).append("""
                  AND NOT EXISTS (SELECT 1 FROM inbox_outbox n WHERE n.tenant_id=b.tenant_id AND n.biz_type='POINTS_BATCH_EXPIRING' AND n.biz_id=b.id)
                """);
        if(tenant!=null){sql.append(" AND b.tenant_id=? AND b.id=?");args.add(tenant);args.add(id);}
        sql.append(" ORDER BY b.expires_at,b.tenant_id,b.id LIMIT ?");args.add(limit);
        return jdbc.query(sql.toString(),(r,i)->new Batch(r.getString(1),r.getString(2),r.getString(3),r.getBigDecimal(4),r.getTimestamp(5).toInstant()),args.toArray());
    }

    private void plan(Plan p,Instant now) {
        outbox.enqueue(new TenantId(p.tenant()),"plan-expiry:"+("legacy".equals(p.ref())?"legacy:"+p.end().toEpochMilli():p.ref()),
                "套餐即将到期", "当前套餐将于 "+TIME.format(p.end())+"（北京时间）到期，请前往订阅页手动续订。",
                new BizRef(PLAN_NOTICE,p.ref()),now);
    }

    private void points(Batch b,Instant now) {
        String name=switch(b.source()){case "SUBSCRIPTION"->"套餐月度积分";case "RECHARGE"->"充值积分";default->"历史积分";};
        String shortId=b.id().substring(0,Math.min(12,b.id().length()));
        outbox.enqueue(new TenantId(b.tenant()),"point-expiry:"+b.id(),"积分批次即将到期",
                name+"（批次 "+shortId+"）提醒生成时还有 "+b.available().stripTrailingZeros().toPlainString()
                        +" 积分可用，将于 "+TIME.format(b.end())+"（北京时间）到期。",new BizRef(POINT_NOTICE,b.id()),now);
    }

    private static Timestamp ts(Instant value){return Timestamp.from(value);}
}
