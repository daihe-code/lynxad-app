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
    public static final String LOW_NOTICE="POINTS_LOW_BALANCE";
    public static final String AUTH_NOTICE="QIANCHUAN_TRIAL_EXPIRING";
    private static final Logger LOG=LoggerFactory.getLogger(BillingExpiryReminders.class);
    private static final int BATCH_LIMIT=200;
    private static final int PLAN_DAYS=3,POINT_DAYS=3;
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

    private record Notice(String tenant,String ref,Instant end,BigDecimal balance,boolean free) {}
    private record Batch(String tenant,String id,String source,BigDecimal available,Instant end) {}

    @Scheduled(initialDelayString="${lynx.ad.billing.expiry-reminder-initial-ms:10000}",
            fixedDelayString="${lynx.ad.billing.expiry-reminder-poll-ms:900000}")
    public void tick(){scan(Instant.now());}

    @Scheduled(cron="0 0 9,13,17 * * *", zone="Asia/Shanghai")
    public void daytime(){scanDaytime(Instant.now());}

    public void scan(Instant now) {
        scanDaytime(now); // catch up after a restart, but only during the scheduled hour
        try {
            for(var due:batches(null,null,now,BATCH_LIMIT))run(due.tenant(),()->batches(due.tenant(),due.id(),now,1).stream().findFirst().ifPresent(b->points(b,now)));
        } catch(RuntimeException unavailable){LOG.warn("Point expiry reminders will retry ({})",unavailable.getClass().getSimpleName());}
    }

    void scanDaytime(Instant now) {
        var local=now.atZone(TIME.getZone());
        int hour=local.getHour();
        if(hour!=9 && hour!=13 && hour!=17)return;
        var key="billing-daytime:"+local.toLocalDate()+":"+hour;
        try {
            String cursor="";
            while(true){
                var page=notices(null,cursor,now,key);
                for(var due:page)run(due.tenant(),()->notices(due.tenant(),"",now,key).stream().findFirst()
                        .ifPresent(item->send(item,key,now)));
                if(page.size()<BATCH_LIMIT)break;
                cursor=page.getLast().tenant();
            }
        } catch(RuntimeException ex){LOG.warn("Daytime reminders will retry ({})",ex.getClass().getSimpleName());}
    }

    private void run(String tenant,Runnable notice) {
        // The same workspace lock gates order fulfillment and new holds. Check eligibility again after locking.
        try {tx.executeWithoutResult(status->{if(workspace.lockForDispatch(tenant))notice.run();});}
        catch(RuntimeException ex){LOG.warn("Billing expiry reminder will retry for workspace {} ({})",tenant,ex.getClass().getSimpleName());}
    }

    private List<Notice> notices(String tenant,String cursor,Instant now,String key) {
        Timestamp at=ts(now),cutoff=ts(now.plus(PLAN_DAYS,ChronoUnit.DAYS));
        var sql=new StringBuilder("""
                WITH due_plan AS (
                    SELECT c.tenant_id,c.id AS ref,c.starts_at AS started,c.ends_at AS ending
                    FROM billing_contract c WHERE c.status='ACTIVE' AND (c.paid_fen>0 OR c.pay_method='CREDIT') AND c.starts_at<=? AND c.ends_at>? AND c.ends_at<=?
                    UNION ALL
                    SELECT s.tenant_id,'legacy' AS ref,s.period_start AS started,s.period_end AS ending
                    FROM billing_subscription s WHERE s.status IN ('ACTIVE','PENDING_DOWNGRADE') AND s.paid_fen_this_period>0
                      AND s.plan_code IN ('BASIC','PROFESSIONAL','FLAGSHIP') AND s.period_start<=? AND s.period_end>? AND s.period_end<=?
                      AND (s.auto_renew=FALSE OR s.pay_method='ALIPAY' OR ?=TRUE)
                      AND NOT EXISTS (SELECT 1 FROM billing_contract c WHERE c.tenant_id=s.tenant_id AND c.status='ACTIVE' AND c.starts_at<=? AND c.ends_at>?)
                ), expiring AS (
                  SELECT d.tenant_id,d.ref,d.ending FROM due_plan d
                  WHERE NOT EXISTS (SELECT 1 FROM billing_contract next_period WHERE next_period.tenant_id=d.tenant_id
                       AND next_period.id<>d.ref AND next_period.paid_fen>0 AND next_period.starts_at<=d.ending AND next_period.ends_at>d.ending
                       AND next_period.status IN ('ACTIVE','SCHEDULED','BLOCKED_CAPACITY'))
                  AND NOT EXISTS (SELECT 1 FROM billing_contract_quote q JOIN billing_order o ON o.id=q.id AND o.tenant_id=q.tenant_id
                       WHERE q.tenant_id=d.tenant_id AND q.action='NEXT' AND q.coverage_start=d.ending AND o.status='PAID'
                         AND q.status IN ('PAYMENT_RECORDED','REVIEW_REQUIRED','BLOCKED_CAPACITY','REFUND_LOCKED'))
                ), free_access AS (
                  SELECT b.tenant_id,MIN(b.usage_started_at) AS started
                  FROM ad_account_binding b JOIN real_ad_account a ON a.id=b.real_account_id AND a.platform='QIANCHUAN'
                  WHERE NOT EXISTS (SELECT 1 FROM billing_subscription s WHERE s.tenant_id=b.tenant_id)
                    AND NOT EXISTS (SELECT 1 FROM billing_contract c WHERE c.tenant_id=b.tenant_id)
                  GROUP BY b.tenant_id
                  HAVING MIN(b.usage_started_at)>? AND MIN(b.usage_started_at)<=?
                    AND MAX(CASE WHEN b.status='ACTIVE' THEN 1 ELSE 0 END)=1
                ), balance AS (
                  SELECT w.tenant_id,w.available-w.debt-COALESCE((SELECT SUM(b.available) FROM point_batch b
                    WHERE b.tenant_id=w.tenant_id AND b.expires_at<=? AND b.available>0),0) AS net
                  FROM point_wallet w JOIN billing_subscription s ON s.tenant_id=w.tenant_id
                  WHERE s.status IN ('ACTIVE','PENDING_DOWNGRADE') AND s.period_start<=? AND s.period_end>?
                    AND (s.plan_code IN ('BASIC','PROFESSIONAL','FLAGSHIP') OR EXISTS (
                      SELECT 1 FROM billing_contract c WHERE c.tenant_id=w.tenant_id AND c.status='ACTIVE'
                      AND c.starts_at<=? AND c.ends_at>?))
                )
                SELECT t.id,d.ref,d.ending,f.started,w.net FROM sys_tenant t
                LEFT JOIN expiring d ON d.tenant_id=t.id
                LEFT JOIN free_access f ON f.tenant_id=t.id
                LEFT JOIN balance w ON w.tenant_id=t.id AND w.net<1000
                WHERE t.status='ACTIVE' AND (d.ref IS NOT NULL OR f.started IS NOT NULL OR w.net IS NOT NULL)
                  AND NOT EXISTS (SELECT 1 FROM inbox_outbox n WHERE n.tenant_id=t.id AND n.event_key=?)
                  AND
                """).append(ACTIVE_OWNER).append(" AND ").append(com.lynx.ad.modules.tenant.application.PersonalAccountScope.PERSONAL);
        var earliest=now.minus(EntitlementQueryService.AUTHORIZATION_WINDOW);
        var args=new ArrayList<Object>(List.of(at,at,cutoff,at,at,cutoff,properties.getPayment().isAlipay(),at,at,
                ts(earliest),ts(now.truncatedTo(ChronoUnit.HOURS)),at,at,at,at,at,key));
        sql.append(tenant==null?" AND t.id>?":" AND t.id=?");args.add(tenant==null?cursor:tenant);
        sql.append(" ORDER BY t.id LIMIT ?");args.add(tenant==null?BATCH_LIMIT:1);
        return jdbc.query(sql.toString(),(r,i)->{
            var start=r.getTimestamp(4);var end=r.getTimestamp(3);
            Instant expires=start!=null?start.toInstant().plus(EntitlementQueryService.AUTHORIZATION_WINDOW)
                    :end==null?null:end.toInstant();
            return new Notice(r.getString(1),r.getString(2),expires,r.getBigDecimal(5),start!=null);
        },args.toArray());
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

    private void send(Notice item,String key,Instant now) {
        String title,body,type;
        if(item.free()){
            type=AUTH_NOTICE;title=item.end().isAfter(now.plus(1,ChronoUnit.DAYS)) ? "千川免费授权使用提醒" : "千川免费授权即将到期";
            body="免费查看将于 "+TIME.format(item.end())+"（北京时间）结束。购买套餐后可继续使用千川授权。";
        }else if(item.end()!=null){
            type=PLAN_NOTICE;title=item.balance()==null?"套餐即将到期":"套餐即将到期，积分不足 1000";
            body="当前套餐将于 "+TIME.format(item.end())+"（北京时间）到期，请前往订阅页手动续订。";
        }else{
            type=LOW_NOTICE;title="可用积分不足 1000";body="";
        }
        if(item.balance()!=null)body+="当前可用积分 "+item.balance().stripTrailingZeros().toPlainString()+"，请按需补充。";
        outbox.enqueue(new TenantId(item.tenant()),key,title,body,new BizRef(type,item.ref()==null?key:item.ref()),now);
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
