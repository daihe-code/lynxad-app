package com.lynx.ad.modules.admin.application;

import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.infrastructure.adapter.ChannelBills;
import com.lynx.ad.modules.billing.infrastructure.adapter.ChannelBills.FailureReason;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Per-channel/day lease survives restarts and coordinates multiple API replicas. */
@Service
@ConditionalOnProperty(prefix="lynx.ad.billing.reconciliation",name="enabled",havingValue="true")
public class AutomaticFinancialReconciliation {
    private static final Logger log=LoggerFactory.getLogger(AutomaticFinancialReconciliation.class);
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final LocalTime START_AFTER=LocalTime.of(11,30);
    static final int LOOKBACK_DAYS=7;
    private final ChannelBills bills;
    private final AdminFinancialReconciliation cases;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final AdminAuthService auth;

    public AutomaticFinancialReconciliation(ChannelBills bills,AdminFinancialReconciliation cases,JdbcTemplate jdbc,
                                            PlatformTransactionManager transactions,AdminAuthService auth) {
        this.bills=bills;this.cases=cases;this.jdbc=jdbc;
        this.tx=new TransactionTemplate(transactions);
        this.auth=auth;
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private record Lease(String token,int attempt) {}
    private record State(String status,int attempts,Instant leaseUntil,Instant nextAttempt) {}
    private record Selected(PayChannel channel,LocalDate day) {}
    public record Pull(String status,PayChannel channel,LocalDate day) {}

    static Instant firstEligibleAt(LocalDate day) { return day.plusDays(1).atTime(START_AFTER).atZone(ZONE).toInstant(); }
    static Instant retryWindowEnd(LocalDate day) { return day.plusDays(LOOKBACK_DAYS+1).atStartOfDay(ZONE).toInstant(); }

    public Pull request(PayChannel channel,LocalDate day) {
        var admin=auth.require();
        var now=Instant.now();
        var today=now.atZone(ZONE).toLocalDate();
        if((channel!=PayChannel.WECHAT&&channel!=PayChannel.ALIPAY)||day==null||day.isBefore(today.minusDays(365))||!day.isBefore(today)
                ||now.isBefore(firstEligibleAt(day)))throw new BizException(1001,"请选择过去 365 天内已到拉取时间的微信或支付宝账单日");
        return tx.execute(s->{
            lock(channel);
            var previous=state(channel,day);
            if(previous!=null&&("CHECKED".equals(previous.status)||"REQUESTED".equals(previous.status)
                    ||previous.leaseUntil!=null&&previous.leaseUntil.isAfter(now)))
                return new Pull(previous.status,channel,day);
            if(previous!=null&&previous.nextAttempt!=null&&now.isBefore(previous.nextAttempt)
                    &&now.isBefore(retryWindowEnd(day)))throw new BizException(409,"此账单已排队自动重试，请先查看运行记录");
            var when=Timestamp.from(now);
            if(previous==null)jdbc.update("""
                    INSERT INTO billing_recon_run(channel,statement_day,status,attempts,updated_at,requested_at,requested_by)
                    VALUES(?,?,'REQUESTED',0,?,?,?)
                    """,channel.name(),day,when,when,admin.id());
            else jdbc.update("""
                    UPDATE billing_recon_run SET status='REQUESTED',updated_at=?,requested_at=?,requested_by=?,
                        lease_token=NULL,lease_until=NULL,next_attempt_at=NULL
                    WHERE channel=? AND statement_day=?
                    """,when,when,admin.id(),channel.name(),day);
            return new Pull("REQUESTED",channel,day);
        });
    }

    @Scheduled(initialDelay=15000,fixedDelay=60000,scheduler="billingReconciliationScheduler")
    public void pullRequested() {
        var due=jdbc.query("""
                SELECT channel,statement_day FROM billing_recon_run WHERE requested_at IS NOT NULL
                  AND (status='REQUESTED' OR (status='RUNNING' AND lease_until<=?))
                ORDER BY requested_at,channel,statement_day LIMIT 4
                """,(r,i)->new Selected(PayChannel.valueOf(r.getString(1)),r.getObject(2,LocalDate.class)),Timestamp.from(Instant.now()));
        for(var item:due)run(item.channel,item.day);
    }

    @Scheduled(initialDelay=30000,fixedDelay=900000,scheduler="billingReconciliationScheduler")
    public void pull() {
        var now=Instant.now().atZone(ZONE);
        int earliestOffset=now.toLocalTime().isBefore(START_AFTER)?2:1;
        for(int offset=earliestOffset;offset<=LOOKBACK_DAYS;offset++){
            var day=now.toLocalDate().minusDays(offset);
            for(var channel:List.of(PayChannel.WECHAT,PayChannel.ALIPAY)){
                try{run(channel,day);}
                catch(org.springframework.dao.DataAccessException failure){
                    log.warn("Daily reconciliation storage unavailable: channel={}, day={}, type={}",
                            channel,day,failure.getClass().getSimpleName());
                }
            }
        }
    }

    private void run(PayChannel channel,LocalDate day) {
        var lease=tx.execute(s->claim(channel,day));
        if(lease==null)return;
        try {
            // Never keep a database lock while waiting for either provider.
            var result=bills.load(channel,day);
            tx.executeWithoutResult(s->{
                lock(channel);
                String owner=jdbc.queryForObject("SELECT lease_token FROM billing_recon_run WHERE channel=? AND statement_day=?",
                        String.class,channel.name(),day);
                if(!lease.token().equals(owner))return;
                // Work orders and the successful-run record commit together.
                var scan=cases.scanChannelStatement(result.statement());
                var when=Timestamp.from(Instant.now());
                jdbc.update("""
                        UPDATE billing_recon_run SET status='CHECKED',finished_at=?,updated_at=?,lease_token=NULL,lease_until=NULL,
                            next_attempt_at=NULL,failure_reason=NULL,
                            artifact_sha256=?,captures=?,refunds=?,limited_checks=?,differences=?,new_cases=?
                        WHERE channel=? AND statement_day=? AND lease_token=?
                        """,when,when,result.sha256(),scan.captures(),scan.refunds(),scan.limitedLegacyChecks(),scan.issues(),
                        scan.newCases(),channel.name(),day,lease.token());
            });
        }catch(Exception failure){
            var now=Instant.now();
            long delayMinutes=lease.attempt()==1?15:lease.attempt()<5?60:360;
            var reason=failure instanceof ChannelBills.BillFailure billFailure ? billFailure.reason() : FailureReason.CHECK_FAILED;
            if(jdbc.update("""
                        UPDATE billing_recon_run SET status='UNAVAILABLE',updated_at=?,next_attempt_at=?,failure_reason=?,lease_token=NULL,lease_until=NULL
                        WHERE channel=? AND statement_day=? AND lease_token=?
                        """,Timestamp.from(now),Timestamp.from(now.plus(Duration.ofMinutes(delayMinutes))),reason.name(),
                        channel.name(),day,lease.token())>0) {
                // SDK exceptions can contain temporary download URLs or transaction data.
                log.warn("Daily reconciliation unavailable: channel={}, day={}, attempt={}, reason={}, type={}",
                        channel,day,lease.attempt(),reason,failure.getClass().getSimpleName());
            }
        }
    }

    private Lease claim(PayChannel channel,LocalDate day) {
        lock(channel);
        var now=Instant.now();
        var previous=state(channel,day);
        if(previous!=null&&("CHECKED".equals(previous.status())
                ||(previous.leaseUntil()!=null&&previous.leaseUntil().isAfter(now))
                ||(previous.nextAttempt()!=null&&previous.nextAttempt().isAfter(now))))return null;
        var lease=new Lease(UUID.randomUUID().toString(),previous==null?1:previous.attempts()+1);
        var expires=Timestamp.from(now.plus(Duration.ofMinutes(45)));
        var timestamp=Timestamp.from(now);
        if(previous==null)jdbc.update("""
                INSERT INTO billing_recon_run(channel,statement_day,status,attempts,lease_token,lease_until,updated_at)
                VALUES(?,?,'RUNNING',?,?,?,?)
                """,channel.name(),day,lease.attempt(),lease.token(),expires,timestamp);
        else jdbc.update("""
                UPDATE billing_recon_run SET status='RUNNING',attempts=?,lease_token=?,lease_until=?,updated_at=?,next_attempt_at=NULL
                WHERE channel=? AND statement_day=?
                """,lease.attempt(),lease.token(),expires,timestamp,channel.name(),day);
        return lease;
    }

    private State state(PayChannel channel,LocalDate day){
        return jdbc.query("""
                 SELECT status,attempts,lease_until,next_attempt_at FROM billing_recon_run WHERE channel=? AND statement_day=?
                 """,(r,i)->new State(r.getString(1),r.getInt(2),instant(r.getTimestamp(3)),instant(r.getTimestamp(4))),
                 channel.name(),day).stream().findFirst().orElse(null);
    }

    private void lock(PayChannel channel) {
        jdbc.queryForObject("SELECT channel FROM billing_recon_channel WHERE channel=? FOR UPDATE",String.class,channel.name());
    }

    private static Instant instant(Timestamp time) { return time==null?null:time.toInstant(); }
}
