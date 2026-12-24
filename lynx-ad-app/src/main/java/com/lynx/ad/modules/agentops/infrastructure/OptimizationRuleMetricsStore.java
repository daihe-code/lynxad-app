package com.lynx.ad.modules.agentops.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Counts consecutive observations that support a verified monitoring check. */
@Repository
public class OptimizationRuleMetricsStore {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper();
    public record RecentChecks(long count,Instant lastCheckedAt,BigDecimal lastSpend,Instant spendAsOf) {}
    private final JdbcTemplate jdbc;
    public OptimizationRuleMetricsStore(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public void observed(OptimizationStore.State state,JsonNode report){
        if(state.policy().rules()==null)return;
        var at=OffsetDateTime.parse(report.path("observed_at").asText()).toInstant();
        var day=at.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
        boolean enabled=state.enabled() && !state.basicOnly() && state.holdReason()==null;
        boolean eligible=enabled && report.path("effective_monitoring").asBoolean();
        boolean monitored=eligible || enabled && report.path("monitoring_active").asBoolean();
        var rows=jdbc.queryForList("SELECT last_observed_at,last_eligible,last_monitored FROM optimization_rule_day WHERE tenant_id=? AND plan_id=? AND day_key=? FOR UPDATE",state.tenant(),state.plan(),day);
        if(rows.isEmpty()){
            jdbc.update("""
                INSERT INTO optimization_rule_day(tenant_id,plan_id,day_key,last_observed_at,last_eligible,last_monitored)
                VALUES(?,?,?,?,?,?)
                """,state.tenant(),state.plan(),day,Timestamp.from(at),eligible,monitored);
            return;
        }
        var row=rows.getFirst();var old=row.get("last_observed_at");var last=old instanceof Timestamp t?t.toInstant():null;
        if(last!=null && !at.isAfter(last))return;
        long seconds=last==null || at.isAfter(last.plusSeconds(90)) || report.path("observation_interrupted").asBoolean()
            ?0:Duration.between(last,at).getSeconds();
        boolean prior=flag(row.get("last_eligible"));
        long counted=eligible && prior?seconds:0;
        long watched=monitored && (prior || flag(row.get("last_monitored")))?seconds:0;
        jdbc.update("""
            UPDATE optimization_rule_day SET effective_seconds=effective_seconds+?,monitored_seconds=monitored_seconds+?,
            last_observed_at=?,last_eligible=?,last_monitored=? WHERE tenant_id=? AND plan_id=? AND day_key=?
            """,counted,watched,Timestamp.from(at),eligible,monitored,state.tenant(),state.plan(),day);
    }
    private static boolean flag(Object value){return Boolean.TRUE.equals(value) || value instanceof Number n && n.intValue()==1;}
    public void reset(String tenant,String plan){jdbc.update("UPDATE optimization_rule_day SET last_eligible=FALSE,last_monitored=FALSE WHERE tenant_id=? AND plan_id=?",tenant,plan);}
    public long seconds(String tenant,String plan,boolean today){String sql="SELECT COALESCE(SUM(effective_seconds),0) FROM optimization_rule_day WHERE tenant_id=? AND plan_id=?";return today?jdbc.queryForObject(sql+" AND day_key=?",Long.class,tenant,plan,LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()):jdbc.queryForObject(sql,Long.class,tenant,plan);}
    public record Day(String day,long seconds,Instant lastObservedAt,long monitoredSeconds) {}
    public java.util.List<Day> breakdown(String tenant,String plan,boolean today) {
        return jdbc.query("""
            SELECT day_key,effective_seconds,last_observed_at,GREATEST(monitored_seconds,effective_seconds) FROM optimization_rule_day
            WHERE tenant_id=? AND plan_id=? AND day_key>=? ORDER BY day_key DESC
            """,(r,i)->new Day(r.getString(1),r.getLong(2),r.getTimestamp(3)==null?null:r.getTimestamp(3).toInstant(),r.getLong(4)),
            tenant,plan,today?LocalDate.now(ZONE).toString():"0001-01-01");
    }

    /** The outbox retains seven days of checks; only completed platform observations count. */
    public RecentChecks recentChecks(String tenant,String plan,boolean today,Instant until) {
        var now=Instant.now();
        var from=today?LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant():now.minus(Duration.ofDays(7));
        var to=until==null?now:until;
        String scope=" FROM optimization_outbox WHERE tenant_id=? AND plan_id=? AND status='SENT' AND updated_at>=? AND updated_at<=? AND payload_json LIKE ?";
        Object[] args={tenant,plan,Timestamp.from(from),Timestamp.from(to),"%\"plan_checked_at\":%"};
        var checks=jdbc.queryForObject("SELECT COUNT(*) AS checks,MAX(updated_at) AS checked_at"+scope,(r,i)->{
            var last=r.getTimestamp("checked_at");
            return new RecentChecks(r.getLong("checks"),last==null?null:last.toInstant(),null,null);
        },args);
        if(checks==null || checks.count()==0)return new RecentChecks(0,null,null,null);
        // Read only a bounded set of the latest snapshots; never turn missing data into zero.
        var snapshots=jdbc.queryForList("SELECT payload_json"+scope+" ORDER BY updated_at DESC LIMIT 12",String.class,args);
        for(String snapshot:snapshots)try {
            var n=JSON.readTree(snapshot);
            if(!n.path("complete").asBoolean() || !n.hasNonNull("daily_spend") || !n.hasNonNull("fetched_at"))continue;
            var spend=new BigDecimal(n.path("daily_spend").asText());
            if(spend.signum()>=0)return new RecentChecks(checks.count(),checks.lastCheckedAt(),spend,Instant.parse(n.path("fetched_at").asText()));
        }catch(java.io.IOException | IllegalArgumentException | java.time.DateTimeException ignored){/* Not a verified spend snapshot. */}
        return checks;
    }
}
