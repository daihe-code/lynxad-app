package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.delivery.domain.model.PlanStatisticsRange;
import com.lynx.ad.modules.delivery.domain.model.PlanMetricTemplate;
import com.lynx.ad.modules.delivery.domain.port.AdManagementPort;
import com.lynx.ad.modules.delivery.infrastructure.adapter.QianchuanPlanMapping;
import com.lynx.ad.modules.delivery.infrastructure.persistence.BindingUsageStore;
import com.lynx.ad.modules.identity.application.QianchuanCredentialFacade;
import com.lynx.ad.modules.identity.domain.model.Platform;
import com.lynx.ad.modules.identity.domain.port.OauthAccountRepository;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class PlanStatisticsService {
    public record Metrics(BigDecimal cost,BigDecimal gmv,BigDecimal roi,Long orders,
                          BigDecimal netGmv,BigDecimal netRoi,BigDecimal refundRate) {
        public Metrics(BigDecimal cost,BigDecimal gmv,BigDecimal roi,Long orders) {this(cost,gmv,roi,orders,null,null,null);}
    }
    private static final Set<String> PAYMENT_FIELDS=Set.of("cost","gmv","roi","orders");
    public record Snapshot(Map<String,Metrics> plans,Instant fetchedAt,Set<String> metricFields,boolean scoped,String warning) {
        public Snapshot(Map<String,Metrics> plans,Instant fetchedAt,Set<String> fields){this(plans,fetchedAt,fields,false,null);}
        public Snapshot(Map<String,Metrics> plans,Instant fetchedAt) {this(plans,fetchedAt,knownFields(plans.values()));}
        /** A complete successful report omits plans with no activity; a present row may still lack a metric. */
        public Metrics forPlan(String id) {
            var value=plans.get(id);
            if(value!=null || metricFields.isEmpty() || scoped&&warning!=null)return value;
            return noActivity(metricFields);
        }
    }
    public record TrendPoint(String planId,String time,Metrics metrics) {}
    public record TrendSnapshot(List<TrendPoint> points,String timeDimension,Instant fetchedAt,String warning,Set<String> metricFields,boolean scoped) {
        public TrendSnapshot(List<TrendPoint> points,String timeDimension,Instant fetchedAt,String warning,Set<String> fields) {
            this(points,timeDimension,fetchedAt,warning,fields,false);
        }
        public TrendSnapshot(List<TrendPoint> points,String timeDimension,Instant fetchedAt,String warning) {
            this(points,timeDimension,fetchedAt,warning,knownFields(points.stream().map(TrendPoint::metrics).toList()));
        }
    }
    static Metrics noActivity(Set<String> fields) {
        return new Metrics(zero(fields,"cost"),zero(fields,"gmv"),zero(fields,"roi"),fields.contains("orders")?0L:null,
                zero(fields,"netGmv"),zero(fields,"netRoi"),zero(fields,"refundRate"));
    }
    private static BigDecimal zero(Set<String> fields,String field) {return fields.contains(field)?BigDecimal.ZERO:null;}
    private static Set<String> knownFields(Collection<Metrics> rows) {
        var fields=new HashSet<>(PAYMENT_FIELDS);
        if(rows.stream().anyMatch(m->m.netGmv()!=null))fields.add("netGmv");
        if(rows.stream().anyMatch(m->m.netRoi()!=null))fields.add("netRoi");
        if(rows.stream().anyMatch(m->m.refundRate()!=null))fields.add("refundRate");
        return Set.copyOf(fields);
    }
    private record Key(String tenant,String account,String advertiser,PlanStatisticsRange range,PlanMetricTemplate template) {}
    private record TrendKey(Key scope,boolean daily) {}
    private final Map<Key,Snapshot> cache=new LinkedHashMap<>();
    private final Map<TrendKey,TrendSnapshot> trendCache=new LinkedHashMap<>();
    private final OauthAccountRepository accounts;
    private final QianchuanCredentialFacade credentials;
    private final AdManagementPort management;
    private record HourlySync(String tenant,String binding,LocalDate day) {}
    private final Map<HourlySync,Instant> hourlySyncAttempts=new java.util.concurrent.ConcurrentHashMap<>();
    @org.springframework.beans.factory.annotation.Autowired private BindingUsageStore usage;
    @org.springframework.beans.factory.annotation.Autowired private com.lynx.ad.modules.tenant.application.WorkspaceAccess scope;
    @org.springframework.beans.factory.annotation.Autowired private com.lynx.ad.common.config.LynxAdProperties configuration;
    public BindingUsageStore.Window usageWindow(TenantId tenant,String account){
        if(scope!=null)scope.requireReadableBinding(tenant.value(),account);
        // Explicit local mock-bind plans are backed by synthetic snapshots, not a provider grant.
        if(configuration!=null&&configuration.getMock().isQianchuan()
                &&accounts.findById(tenant,new AccountId(account)).filter(a->a.grantId()==null).isPresent())return null;
        return usage==null?null:usage.window(tenant,account);
    }
    public PlanStatisticsService(OauthAccountRepository accounts,QianchuanCredentialFacade credentials,AdManagementPort management) {
        this.accounts=accounts;this.credentials=credentials;this.management=management;
    }
    /** Short-lived account/range cache keeps pagination and exports on the same report. */
    public synchronized Snapshot report(TenantId tenant,String accountId,PlanStatisticsRange range,boolean refresh) {
        return report(tenant,accountId,range,refresh,PlanMetricTemplate.PAYMENT);
    }
    public synchronized Snapshot report(TenantId tenant,String accountId,PlanStatisticsRange range,boolean refresh,PlanMetricTemplate template) {
        var window=usageWindow(tenant,accountId);
        if(window!=null)return scopedReport(tenant,window,range,refresh,template);
        var credential=credential(tenant,accountId);
        return liveReport(tenant,accountId,range,refresh,template,credential);
    }
    private Snapshot liveReport(TenantId tenant,String accountId,PlanStatisticsRange range,boolean refresh,PlanMetricTemplate template,
                                com.lynx.ad.modules.identity.domain.model.Credential credential) {
        Key key=new Key(tenant.value(),accountId,credential.advertiserId().value(),range,template);
        Instant now=Instant.now();
        cache.entrySet().removeIf(e->e.getValue().fetchedAt().plusSeconds(60).isBefore(now));
        Snapshot cached=cache.get(key);
        if(!refresh && cached!=null)return cached;
        Map<String,Metrics> values=new HashMap<>();
        var report=template==PlanMetricTemplate.NET?management.netReport(credential,range.startDate(),range.endDate()):null;
        var fields=report==null?Map.<String,String>of():report.metricFields();
        for(JsonNode row:report==null?management.report(credential,range.startDate(),range.endDate()):report.rows()) {
            String ad=PlanInsightsService.dimension(row,"ad_id");
            if(ad.isBlank())throw new BizException(1406,"千川区间报表缺少计划ID，请重试");
            if(values.putIfAbsent(ad,metrics(row.path("metrics"),fields))!=null)
                throw new BizException(1406,"千川区间报表包含重复计划，请重试");
        }
        var availableFields=report==null?PAYMENT_FIELDS:Set.copyOf(fields.keySet());
        Snapshot result=new Snapshot(Map.copyOf(values),Instant.now(),availableFields);
        if(cache.size()>=256)cache.remove(cache.keySet().iterator().next());
        cache.put(key,result);return result;
    }
    private com.lynx.ad.modules.identity.domain.model.Credential credential(TenantId tenant,String accountId) {
        var id=new AccountId(accountId);
        var account=accounts.findById(tenant,id).orElseThrow(()->new BizException(1201,"授权账户不存在或不属于当前拾个向账户"));
        if(account.platform()!=Platform.QIANCHUAN || !"ACTIVE".equals(account.status())) throw new BizException(1201,"该广告账户授权已失效，无法查询区间统计");
        return credentials.getUsableCredential(tenant,id);
    }
    public TrendSnapshot trend(TenantId tenant,String accountId,PlanStatisticsRange range,PlanMetricTemplate template,boolean daily,boolean refresh) {
        var window=usageWindow(tenant,accountId);
        if(window!=null) {
            synchronized(trendCache){return scopedTrend(tenant,window,range,template,daily,refresh);}
        }
        // A slow trend query must not hold the monitor used by ordinary list reports.
        synchronized(trendCache) { return cachedTrend(tenant,accountId,range,template,daily,refresh); }
    }
    private TrendSnapshot cachedTrend(TenantId tenant,String accountId,PlanStatisticsRange range,PlanMetricTemplate template,boolean daily,boolean refresh) {
        var credential=credential(tenant,accountId);
        var key=new TrendKey(new Key(tenant.value(),accountId,credential.advertiserId().value(),range,template),daily);
        trendCache.entrySet().removeIf(e->e.getValue().fetchedAt().plusSeconds(60).isBefore(Instant.now()));
        var cached=trendCache.get(key);if(!refresh && cached!=null)return cached;
        var result=fetchTrend(credential,range,template,daily);
        if(trendCache.size()>=32)trendCache.remove(trendCache.keySet().iterator().next());
        trendCache.put(key,result);return result;
    }
    private TrendSnapshot fetchTrend(com.lynx.ad.modules.identity.domain.model.Credential credential,PlanStatisticsRange range,PlanMetricTemplate template,boolean daily) {
        var report=management.planTrendReport(credential,range.startDate(),range.endDate(),template==PlanMetricTemplate.NET,daily);
        if(report.timeDimension()!=null && !Set.of("stat_time_hour","stat_time_day").contains(report.timeDimension()))throw new BizException(1406,"千川趋势报表的时间维度不正确");
        List<TrendPoint> points=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(JsonNode row:report.rows()) {
            String ad=PlanInsightsService.dimension(row,"ad_id");
            if(ad.isBlank() || report.timeDimension()==null)throw new BizException(1406,"千川趋势报表缺少计划或时间维度");
            String time=PlanInsightsService.reportTime(PlanInsightsService.dimension(row,report.timeDimension()),report.timeDimension(),range);
            try {
                if("stat_time_day".equals(report.timeDimension()))time=LocalDate.parse(time.substring(0,10)).toString();
                else {
                    var hour=LocalDateTime.parse(time.replace(' ','T'));
                    if(hour.getMinute()!=0||hour.getSecond()!=0||hour.getNano()!=0)throw new IllegalArgumentException();
                    time=hour.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                }
            } catch(RuntimeException invalid){throw new BizException(1406,"千川趋势报表的时间不正确");}
            if(!seen.add(ad+"/"+time))throw new BizException(1406,"千川趋势报表包含重复计划和时间，请重试");
            points.add(new TrendPoint(ad,time,metrics(row.path("metrics"),report.metricFields())));
        }
        return new TrendSnapshot(List.copyOf(points),report.timeDimension(),Instant.now(),report.warning(),Set.copyOf(report.metricFields().keySet()));
    }

    private Snapshot scopedReport(TenantId tenant,BindingUsageStore.Window window,PlanStatisticsRange range,boolean refresh,PlanMetricTemplate template) {
        var complete=window.completeDays(range);
        var pieces=new LinkedHashMap<String,List<Metrics>>();
        Instant time=null;
        Set<String> completeFields=Set.of();
        String warning=!range.equals(complete)?BindingUsageStore.UNAVAILABLE:null;
        if(window.live()&&window.known())try {
            var cred=credential(tenant,window.bindingId());
            if(complete!=null) {
                var base=liveReport(tenant,window.bindingId(),complete,refresh,template,cred);
                // Only a complete live report for exactly the requested range can prove zero for omitted plans.
                if(warning==null)completeFields=base.metricFields;
                if(template==PlanMetricTemplate.PAYMENT&&complete.startDate().equals(complete.endDate())
                        &&complete.endDate().isBefore(LocalDate.now(BindingUsageStore.ZONE)))
                    remember(tenant,window,complete.startDate(),base);
                base.plans.forEach((id,value)->pieces.computeIfAbsent(id,k->new ArrayList<>()).add(value));
                time=base.fetchedAt;
            }
            for(var day:edges(window,range)) {
                TrendSnapshot hours;
                try{hours=fetchTrend(cred,new PlanStatisticsRange(day,day),template,false);}
                catch(BizException unavailable){continue;}
                if(!"stat_time_hour".equals(hours.timeDimension))continue;
                for(var p:hours.points)if(owned(window,p.time,false))pieces.computeIfAbsent(p.planId,k->new ArrayList<>()).add(p.metrics);
                if(template==PlanMetricTemplate.PAYMENT)rememberHours(tenant,window,hours);
                time=hours.fetchedAt;
            }
            if(same(tenant,window))return new Snapshot(totals(pieces),time,completeFields,true,warning);
        } catch(BizException unavailable) { /* Fall back to verified archived activity, not synthetic zero. */ }
        var archive=archived(tenant,window,range);
        var local=new LinkedHashMap<String,List<Metrics>>();
        archive.points.forEach(p->local.computeIfAbsent(p.planId,k->new ArrayList<>()).add(p.metrics));
        return new Snapshot(totals(local),archive.time,Set.of(),true,BindingUsageStore.UNAVAILABLE);
    }

    private TrendSnapshot scopedTrend(TenantId tenant,BindingUsageStore.Window window,PlanStatisticsRange range,
                                      PlanMetricTemplate template,boolean daily,boolean refresh) {
        var complete=window.completeDays(range);
        var points=new ArrayList<TrendPoint>();
        String dimension=daily?"stat_time_day":"stat_time_hour";
        Instant time=null;
        String warning=range.equals(complete)?null:BindingUsageStore.UNAVAILABLE;
        if(window.live()&&window.known())try {
            var cred=credential(tenant,window.bindingId());
            if(complete!=null) {
                var base=cachedTrend(tenant,window.bindingId(),complete,template,daily,refresh);
                if(base.timeDimension!=null) {
                    dimension=base.timeDimension;
                    boolean days="stat_time_day".equals(dimension);
                    for(var p:base.points)if(owned(window,p.time,days))points.add(p);
                    if(days&&template==PlanMetricTemplate.PAYMENT)rememberPoints(tenant,window,base.points,base.fetchedAt);
                    if(!days&&template==PlanMetricTemplate.PAYMENT)rememberHours(tenant,window,base);
                }
                time=base.fetchedAt;
                if(base.warning!=null)warning=base.warning;
            }
            for(var day:edges(window,range)) {
                TrendSnapshot hours;
                try{hours=fetchTrend(cred,new PlanStatisticsRange(day,day),template,false);}
                catch(BizException unavailable){continue;}
                if(!"stat_time_hour".equals(hours.timeDimension))continue;
                if(template==PlanMetricTemplate.PAYMENT)rememberHours(tenant,window,hours);
                var owned=hours.points.stream().filter(p->owned(window,p.time,false)).toList();
                if("stat_time_day".equals(dimension)){
                    var pieces=new LinkedHashMap<String,List<Metrics>>();
                    for(var p:owned)pieces.computeIfAbsent(p.planId,k->new ArrayList<>()).add(p.metrics);
                    totals(pieces).forEach((id,value)->points.add(new TrendPoint(id,day.toString(),value)));
                } else points.addAll(owned);
                time=hours.fetchedAt;
            }
            if(same(tenant,window))return new TrendSnapshot(List.copyOf(points),dimension,time,warning,Set.of(),true);
        } catch(BizException unavailable) { /* Use only previously captured, correctly attributed history. */ }
        var archive=archived(tenant,window,range);
        return new TrendSnapshot(archive.points,"stat_time_day",archive.time,BindingUsageStore.UNAVAILABLE,Set.of(),true);
    }

    public void rememberDaily(TenantId tenant,BindingUsageStore.Window window,LocalDate day,Map<String,JsonNode> data,Instant captured) {
        if(usage!=null)usage.rememberDay(tenant,window,day,data,captured);
    }
    public void captureSyncedHours(TenantId tenant,BindingUsageStore.Window window,LocalDate day,
                                   com.lynx.ad.modules.identity.domain.model.Credential credential) {
        if(usage==null||window==null||!window.live()||!window.overlaps(day))return;
        Instant now=Instant.now();
        // Sync may run every five minutes. Recheck only twice an hour, and retain completed hours only.
        var recent=now.minusSeconds(1800);
        hourlySyncAttempts.entrySet().removeIf(e->e.getValue().isBefore(recent));
        if(hourlySyncAttempts.putIfAbsent(new HourlySync(tenant.value(),window.bindingId(),day),now)!=null)return;
        var hourly=fetchTrend(credential,new PlanStatisticsRange(day,day),PlanMetricTemplate.PAYMENT,false);
        if("stat_time_hour".equals(hourly.timeDimension))rememberHours(tenant,window,hourly);
    }
    private void remember(TenantId tenant,BindingUsageStore.Window window,LocalDate day,Snapshot snap) {
        var rows=new LinkedHashMap<String,JsonNode>();
        snap.plans.forEach((id,m)->rows.put(id,raw(m)));
        if(snap.metricFields.contains("netGmv")||snap.metricFields.contains("netRoi"))return;
        rememberDaily(tenant,window,day,rows,snap.fetchedAt);
    }
    private void rememberPoints(TenantId tenant,BindingUsageStore.Window window,List<TrendPoint> points,Instant fetchedAt) {
        var days=new LinkedHashMap<LocalDate,Map<String,JsonNode>>();
        for(var p:points)days.computeIfAbsent(LocalDate.parse(p.time),k->new LinkedHashMap<>()).put(p.planId,raw(p.metrics));
        days.forEach((day,data)->rememberDaily(tenant,window,day,data,fetchedAt));
    }
    private void rememberHours(TenantId tenant,BindingUsageStore.Window window,TrendSnapshot report) {
        usage.rememberHours(tenant,window,report.points.stream().map(p->new BindingUsageStore.Hour(
                p.planId,hourStart(p.time),raw(p.metrics),report.fetchedAt)).toList());
    }
    private JsonNode raw(Metrics m) {
        var json=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        if(m.cost()!=null)json.put("stat_cost",m.cost());
        if(m.gmv()!=null)json.put("total_pay_order_gmv_include_coupon_for_roi2",m.gmv());
        if(m.roi()!=null)json.put("total_prepay_and_pay_order_roi2",m.roi());
        if(m.orders()!=null)json.put("total_pay_order_count_for_roi2",m.orders());
        return json;
    }
    private boolean same(TenantId tenant,BindingUsageStore.Window expected){return Objects.equals(expected,usageWindow(tenant,expected.bindingId()));}
    private record Archive(List<TrendPoint> points,Instant time) {}
    private Archive archived(TenantId tenant,BindingUsageStore.Window requested,PlanStatisticsRange range) {
        var current=usageWindow(tenant,requested.bindingId());
        if(current==null)return new Archive(List.of(),null);
        return archiveWindow(tenant,current,range);
    }
    private Archive archiveWindow(TenantId tenant,BindingUsageStore.Window current,PlanStatisticsRange range) {
        var days=usage.history(tenant,current,range);
        var points=new ArrayList<TrendPoint>();Set<String> dailyKeys=new HashSet<>();
        for(var row:days){
            dailyKeys.add(row.planId()+"/"+row.date());
            points.add(new TrendPoint(row.planId(),row.date().toString(),metrics(row.row(),Map.of())));
        }
        var hourly=usage.hourHistory(tenant,current,range);
        var hoursByDay=new TreeMap<LocalDate,Map<String,List<Metrics>>>();
        for(var h:hourly) {
            var day=h.start().atZone(BindingUsageStore.ZONE).toLocalDate();
            if(!dailyKeys.contains(h.planId()+"/"+day))hoursByDay.computeIfAbsent(day,k->new LinkedHashMap<>())
                    .computeIfAbsent(h.planId(),k->new ArrayList<>()).add(metrics(h.row(),Map.of()));
        }
        hoursByDay.forEach((day,rows)->totals(rows).forEach((id,m)->points.add(new TrendPoint(id,day.toString(),m))));
        return new Archive(List.copyOf(points),java.util.stream.Stream.concat(days.stream().map(BindingUsageStore.Day::fetchedAt),
                hourly.stream().map(BindingUsageStore.Hour::fetchedAt)).max(Comparator.naturalOrder()).orElse(null));
    }
    public record ArchivedBinding(BindingUsageStore.Window window,Snapshot snapshot) {}
    public ArchivedBinding accountSummaryArchive(TenantId tenant,String binding,PlanStatisticsRange range) {
        var actor=scope.current();
        if(!actor.tenantId().equals(tenant.value()))throw new BizException(403,"工作空间权限已变化");
        var original=scope.requireAccountSummary(actor,binding);
        var window=usage.window(tenant,binding);
        if(window==null||!window.known())return new ArchivedBinding(window,null);
        var history=archiveWindow(tenant,window,range);
        var pieces=new LinkedHashMap<String,List<Metrics>>();
        history.points.forEach(point->pieces.computeIfAbsent(point.planId,k->new ArrayList<>()).add(point.metrics));
        if(!actor.equals(scope.current())||!original.equals(scope.requireAccountSummary(actor,binding))
                ||!window.equals(usage.window(tenant,binding)))throw new BizException(403,"广告账户绑定已变化，请重新查询");
        // Team supervisors view already-captured data only. Never reuse another member's grant.
        return new ArchivedBinding(window,new Snapshot(totals(pieces),history.time,Set.of(),true,"仅展示已同步且可归属本次绑定的报表数据。"));
    }
    private static List<LocalDate> edges(BindingUsageStore.Window binding,PlanStatisticsRange range) {
        Set<LocalDate> dates=new TreeSet<>();
        if(binding.startedAt()!=null)dates.add(binding.startedAt().atZone(BindingUsageStore.ZONE).toLocalDate());
        if(binding.endedAt()!=null)dates.add(binding.endedAt().atZone(BindingUsageStore.ZONE).toLocalDate());
        return dates.stream().filter(d->!d.isBefore(range.startDate())&&!d.isAfter(range.endDate())&&binding.overlaps(d)&&!binding.day(d)).toList();
    }
    private static boolean owned(BindingUsageStore.Window binding,String time,boolean daily) {
        if(daily)return binding.day(LocalDate.parse(time));
        Instant start=hourStart(time);
        return binding.bucket(start,start.plusSeconds(3600));
    }
    private static Instant hourStart(String time){return LocalDateTime.parse(time.replace(' ','T')).atZone(BindingUsageStore.ZONE).toInstant();}
    static Map<String,Metrics> totals(Map<String,List<Metrics>> values) {
        var result=new LinkedHashMap<String,Metrics>();
        values.forEach((id,rows)->{
            if(rows.size()==1){result.put(id,rows.getFirst());return;}
            var sum=CampaignTrendService.aggregate(rows);
            var orders=sum.get("orders");
            result.put(id,new Metrics(sum.get("cost"),sum.get("gmv"),sum.get("roi"),orders==null?null:orders.longValue(),
                    sum.get("netGmv"),sum.get("netRoi"),sum.get("refundRate")));
        });
        return Map.copyOf(result);
    }
    private static Metrics metrics(JsonNode m,Map<String,String> fields) {
        BigDecimal cost=QianchuanPlanMapping.number(m,fields.getOrDefault("cost","stat_cost")),gmv=QianchuanPlanMapping.number(m,fields.getOrDefault("gmv","total_pay_order_gmv_include_coupon_for_roi2"));
        BigDecimal orders=QianchuanPlanMapping.number(m,fields.getOrDefault("orders","total_pay_order_count_for_roi2")),roi=QianchuanPlanMapping.number(m,fields.getOrDefault("roi","total_prepay_and_pay_order_roi2"));
        if(roi==null && cost!=null && cost.signum()>0 && gmv!=null)roi=gmv.divide(cost,4,RoundingMode.HALF_UP);
        return new Metrics(cost,gmv,roi,orders==null?null:orders.longValue(),metric(m,fields,"netGmv"),metric(m,fields,"netRoi"),metric(m,fields,"refundRate"));
    }
    private static BigDecimal metric(JsonNode values,Map<String,String> fields,String key) {
        if(!fields.containsKey(key))return null;
        if("refundRate".equals(key)) {
            JsonNode value=values.path(fields.get(key));
            if(value.isObject())value=value.has("Value")?value.path("Value"):value.path("value");
            String text=value.asText().trim();
            if(text.endsWith("%"))try{return new BigDecimal(text.substring(0,text.length()-1).trim());}catch(NumberFormatException ignored){return null;}
        }
        return QianchuanPlanMapping.number(values,fields.get(key));
    }
}
