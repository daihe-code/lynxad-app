package com.lynx.ad.modules.delivery.infrastructure.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.delivery.domain.model.PlanStatisticsRange;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class BindingUsageStore {
    public static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    public static final String UNAVAILABLE="未同步：只统计本次绑定区间内可核实的数据";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public BindingUsageStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}

    public record Window(String bindingId,Instant startedAt,Instant endedAt,boolean live,boolean known) {
        public boolean day(LocalDate day){return bucket(at(day),at(day.plusDays(1)));}
        public boolean bucket(Instant from,Instant until) {
            return known&&(startedAt==null||!from.isBefore(startedAt))&&(endedAt==null||!until.isAfter(endedAt));
        }
        public boolean overlaps(LocalDate day) {
            return known&&(startedAt==null||startedAt.isBefore(at(day.plusDays(1))))&&(endedAt==null||endedAt.isAfter(at(day)));
        }
        public PlanStatisticsRange completeDays(PlanStatisticsRange range) {
            if(!known)return null;
            var start=range.startDate();
            var end=range.endDate();
            if(startedAt!=null) {
                var earliest=startedAt.atZone(ZONE).toLocalDate();
                if(!at(earliest).equals(startedAt))earliest=earliest.plusDays(1);
                if(earliest.isAfter(start))start=earliest;
            }
            if(endedAt!=null) {
                var last=endedAt.atZone(ZONE).toLocalDate().minusDays(1);
                if(last.isBefore(end))end=last;
            }
            return start.isAfter(end)?null:new PlanStatisticsRange(start,end);
        }
        public boolean historicalCapture(LocalDate day,Instant captured) {
            return day(day)&&captured!=null&&(endedAt==null||!captured.isAfter(endedAt));
        }
    }
    public static Instant at(LocalDate day){return day.atStartOfDay(ZONE).toInstant();}

    /** Null means no known binding row. A known-but-unverifiable period fails closed. */
    public Window window(TenantId tenant,String binding) { return read(tenant,binding,false); }
    /** Endpoints that only offer date totals must not ask for a mixed ownership day. */
    public PlanStatisticsRange platformRange(Window window,PlanStatisticsRange requested) {
        if(window==null)return requested;
        var range=window.live()?window.completeDays(requested):null;
        if(range==null)throw new BizException(1406,UNAVAILABLE);
        return range;
    }
    public void verify(TenantId tenant,Window expected) {
        if(expected!=null&&!Objects.equals(expected,window(tenant,expected.bindingId())))
            throw new BizException(1406,UNAVAILABLE);
    }
    private Window read(TenantId tenant,String binding,boolean lock) {
        return jdbc.query("""
                SELECT b.id,b.usage_started_at,b.usage_ended_at,b.status,
                    (SELECT COUNT(*) FROM ad_account_binding h WHERE h.real_account_id=b.real_account_id AND h.id<>b.id) AS other_bindings
                FROM ad_account_binding b WHERE b.tenant_id=? AND b.id=?
                """+(lock?" FOR UPDATE":""),(r,i)->{
            Timestamp start=r.getTimestamp(2),end=r.getTimestamp(3);
            var status=r.getString(4);
            boolean stopped=List.of("RELEASING","RELEASED","HANDOFF_PENDING").contains(status);
            boolean known=!status.equals("REVIEW_REQUIRED")&&(!stopped||end!=null)
                    &&(start!=null||r.getInt(5)==0);
            return new Window(r.getString(1),start==null?null:start.toInstant(),end==null?null:end.toInstant(),
                    "ACTIVE".equals(status)&&end==null,known);
        },tenant.value(),binding).stream().findFirst().orElse(null);
    }

    public record Day(String planId,LocalDate date,JsonNode row,Instant fetchedAt) {}
    public record Hour(String planId,Instant start,JsonNode row,Instant fetchedAt) {}
    public List<Day> history(TenantId tenant,Window binding,PlanStatisticsRange range) {
        var complete=binding.completeDays(range);
        if(complete==null)return List.of();
        var days=new java.util.LinkedHashMap<String,Day>();
        jdbc.query("""
                SELECT qc_plan_id,report_date,metrics_json,fetched_at FROM ad_account_usage_day
                WHERE tenant_id=? AND binding_id=? AND report_date BETWEEN ? AND ? AND metric_template='PAYMENT'
                ORDER BY report_date,qc_plan_id
                """,(r,i)->new Day(r.getString(1),r.getDate(2).toLocalDate(),parse(r.getString(3)),r.getTimestamp(4).toInstant()),
                tenant.value(),binding.bindingId(),Date.valueOf(complete.startDate()),Date.valueOf(complete.endDate())).stream()
                .filter(row->binding.historicalCapture(row.date,row.fetchedAt)).forEach(row->days.put(row.planId+"/"+row.date,row));
        // Keep the original pre-migration readings where their binding, date and capture time prove ownership.
        jdbc.query("""
                SELECT qc_plan_id,yesterday_report,report_date,report_ts,last_report,last_report_date,last_report_ts
                FROM qc_plan_metadata WHERE tenant_id=? AND oauth_account_id=?
                """,r->{
            Date day=r.getDate(3),last=r.getDate(6);
            if(day!=null)addLegacy(days,complete,binding,r.getString(1),day.toLocalDate().minusDays(1),r.getString(2),r.getTimestamp(4));
            if(last!=null)addLegacy(days,complete,binding,r.getString(1),last.toLocalDate(),r.getString(5),r.getTimestamp(7));
        },tenant.value(),binding.bindingId());
        return List.copyOf(days.values());
    }

    private void addLegacy(Map<String,Day> days,PlanStatisticsRange range,Window window,String id,LocalDate date,String raw,Timestamp ts) {
        if(raw==null||ts==null||date.isBefore(range.startDate())||date.isAfter(range.endDate())
                ||ts.toInstant().isBefore(at(date.plusDays(1)))||!window.historicalCapture(date,ts.toInstant()))return;
        var values=parse(raw);
        if(PlanRemoteStore.validReport(values)) days.putIfAbsent(id+"/"+date,new Day(id,date,values,ts.toInstant()));
    }

    public List<Hour> hourHistory(TenantId tenant,Window window,PlanStatisticsRange range) {
        if(!window.known())return List.of();
        return jdbc.query("""
                SELECT qc_plan_id,hour_start,metrics_json,fetched_at FROM ad_account_usage_hour
                WHERE tenant_id=? AND binding_id=? AND hour_start>=? AND hour_start<?
                ORDER BY hour_start,qc_plan_id
                """,(r,i)->new Hour(r.getString(1),r.getTimestamp(2).toInstant(),parse(r.getString(3)),r.getTimestamp(4).toInstant()),
                tenant.value(),window.bindingId(),Timestamp.from(at(range.startDate())),Timestamp.from(at(range.endDate().plusDays(1))))
                .stream().filter(h->completeHour(window,h)).toList();
    }
    private boolean completeHour(Window window,Hour hour) {
        var end=hour.start.plusSeconds(3600);
        return window.bucket(hour.start,end)&&!hour.fetchedAt.isBefore(end)
                &&(window.endedAt()==null||!hour.fetchedAt.isAfter(window.endedAt()));
    }

    @Transactional
    public void rememberHours(TenantId tenant,Window expected,List<Hour> rows) {
        if(rows.isEmpty())return;
        var window=read(tenant,expected.bindingId(),true);
        if(!expected.equals(window)||!window.live())return;
        for(var h:rows) {
            if(!completeHour(window,h)||!PlanRemoteStore.validReport(h.row))continue;
            var key=new Object[]{tenant.value(),window.bindingId(),h.planId,Timestamp.from(h.start)};
            if(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM ad_account_usage_hour WHERE tenant_id=? AND binding_id=? AND qc_plan_id=? AND hour_start=?
                    """,Integer.class,key)==0) {
                jdbc.update("""
                        INSERT INTO ad_account_usage_hour(tenant_id,binding_id,qc_plan_id,hour_start,metrics_json,fetched_at) VALUES(?,?,?,?,?,?)
                        """,key[0],key[1],key[2],key[3],h.row.toString(),Timestamp.from(h.fetchedAt));
            } else jdbc.update("""
                    UPDATE ad_account_usage_hour SET metrics_json=?,fetched_at=? WHERE tenant_id=? AND binding_id=?
                      AND qc_plan_id=? AND hour_start=? AND fetched_at<=?
                    """,h.row.toString(),Timestamp.from(h.fetchedAt),key[0],key[1],key[2],key[3],Timestamp.from(h.fetchedAt));
        }
    }

    @Transactional
    public void rememberDay(TenantId tenant,Window expected,LocalDate day,Map<String,JsonNode> rows,Instant observed) {
        if(expected==null||observed.isBefore(at(day.plusDays(1)))||!expected.day(day))return;
        // Match the write locks used by binding transitions; a fetch started before handoff may finish after it.
        Window current=read(tenant,expected.bindingId(),true);
        if(!Objects.equals(expected,current)||!current.live()||!current.historicalCapture(day,observed))return;
        for(var item:rows.entrySet()) {
            if(!PlanRemoteStore.validReport(item.getValue()))continue; // Never materialize zero for an absent row.
            var key=new Object[]{tenant.value(),current.bindingId(),item.getKey(),Date.valueOf(day)};
            if(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM ad_account_usage_day WHERE tenant_id=? AND binding_id=? AND qc_plan_id=?
                      AND report_date=? AND metric_template='PAYMENT'
                    """,Integer.class,key)==0) {
                jdbc.update("""
                        INSERT INTO ad_account_usage_day(tenant_id,binding_id,qc_plan_id,report_date,metric_template,metrics_json,fetched_at)
                        VALUES(?,?,?,?,'PAYMENT',?,?)
                        """,key[0],key[1],key[2],key[3],item.getValue().toString(),Timestamp.from(observed));
            } else jdbc.update("""
                    UPDATE ad_account_usage_day SET metrics_json=?,fetched_at=?
                    WHERE tenant_id=? AND binding_id=? AND qc_plan_id=? AND report_date=? AND metric_template='PAYMENT' AND fetched_at<=?
                    """,item.getValue().toString(),Timestamp.from(observed),key[0],key[1],key[2],key[3],Timestamp.from(observed));
        }
    }
    private JsonNode parse(String value) {
        try{return json.readTree(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("绑定报表缓存格式错误",e);}
    }
}
