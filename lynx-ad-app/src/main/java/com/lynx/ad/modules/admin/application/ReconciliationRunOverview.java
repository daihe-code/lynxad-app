package com.lynx.ad.modules.admin.application;

import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.infrastructure.adapter.ChannelBills.FailureReason;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Admin-facing calendar. No statement data or provider exception text leaves the server. */
@Service
public class ReconciliationRunOverview {
    private final JdbcTemplate jdbc;
    private final AdminAuthService auth;
    private final boolean enabled;

    public ReconciliationRunOverview(JdbcTemplate jdbc,AdminAuthService auth,
            @Value("${lynx.ad.billing.reconciliation.enabled:false}") boolean enabled) {
        this.jdbc=jdbc;this.auth=auth;this.enabled=enabled;
    }

    public enum RunStatus { WAITING, NOT_STARTED, DISABLED, RUNNING, RETRY_PENDING, UNAVAILABLE, CHECKED }
    public record Overview(boolean enabled,List<ChannelRun> rows) {}
    public record ChannelRun(PayChannel channel,LocalDate day,RunStatus status,int attempts,Instant updatedAt,Instant nextAttemptAt,
                             FailureReason failureReason,Integer captures,Integer refunds,Integer issues,Integer newCases) {}
    private record Key(PayChannel channel,LocalDate day) {}

    @Transactional(readOnly=true)
    public Overview recent() {
        auth.require();
        var now=Instant.now();
        var today=now.atZone(AutomaticFinancialReconciliation.ZONE).toLocalDate();
        var stored=new HashMap<Key,ChannelRun>();
        jdbc.query("""
                SELECT channel,statement_day,status,attempts,updated_at,next_attempt_at,lease_until,
                    failure_reason,captures,refunds,differences,new_cases
                FROM billing_recon_run WHERE statement_day>=? AND statement_day<? AND channel IN ('WECHAT','ALIPAY')
                """,r->{
                    var channel=PayChannel.valueOf(r.getString("channel"));
                    var day=r.getObject("statement_day",LocalDate.class);
                    var originalStatus=RunStatus.valueOf(r.getString("status"));
                    var retry=instant(r.getTimestamp("next_attempt_at"));
                    var lease=instant(r.getTimestamp("lease_until"));
                    var status=originalStatus;
                    if(originalStatus==RunStatus.RUNNING && (lease==null || !now.isBefore(lease))) {
                        status=enabled?RunStatus.RETRY_PENDING:RunStatus.UNAVAILABLE;
                    } else if(originalStatus==RunStatus.UNAVAILABLE && enabled && retry!=null
                            && retry.isBefore(AutomaticFinancialReconciliation.retryWindowEnd(day))) {
                        status=RunStatus.RETRY_PENDING;
                    }
                    var reason=r.getString("failure_reason");
                    stored.put(new Key(channel,day),new ChannelRun(channel,day,status,r.getInt("attempts"),
                            instant(r.getTimestamp("updated_at")),status==RunStatus.RETRY_PENDING?retry:null,
                            reason==null?null:FailureReason.valueOf(reason),r.getObject("captures",Integer.class),
                            r.getObject("refunds",Integer.class),r.getObject("differences",Integer.class),r.getObject("new_cases",Integer.class)));
                },today.minusDays(AutomaticFinancialReconciliation.LOOKBACK_DAYS),today);
        var rows=new ArrayList<ChannelRun>();
        for(int offset=1;offset<=AutomaticFinancialReconciliation.LOOKBACK_DAYS;offset++){
            var day=today.minusDays(offset);
            var eligible=AutomaticFinancialReconciliation.firstEligibleAt(day);
            for(var channel:List.of(PayChannel.WECHAT,PayChannel.ALIPAY)){
                var row=stored.get(new Key(channel,day));
                if(row==null) {
                    var status=!enabled?RunStatus.DISABLED:now.isBefore(eligible)?RunStatus.WAITING:RunStatus.NOT_STARTED;
                    row=new ChannelRun(channel,day,status,0,null,status==RunStatus.WAITING?eligible:null,null,null,null,null,null);
                }
                rows.add(row);
            }
        }
        return new Overview(enabled,List.copyOf(rows));
    }

    private static Instant instant(Timestamp time) { return time==null?null:time.toInstant(); }
}
