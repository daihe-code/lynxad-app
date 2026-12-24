package com.lynx.ad.modules.agentops.application;

import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.modules.agentops.infrastructure.*;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class OptimizationRuleDetailsService {
    private final OptimizationMonitoringService monitor;
    private final OptimizationAutomationStore journal;
    private final OptimizationRuleMetricsStore metrics;
    private final com.lynx.ad.modules.identity.domain.port.OauthAccountRepository accounts;
    private OptimizationReviewStore reviews;
    @org.springframework.beans.factory.annotation.Autowired public void reviews(OptimizationReviewStore value){reviews=value;}
    public OptimizationRuleDetailsService(OptimizationMonitoringService monitor,OptimizationAutomationStore journal,OptimizationRuleMetricsStore metrics,com.lynx.ad.modules.identity.domain.port.OauthAccountRepository accounts){this.monitor=monitor;this.journal=journal;this.metrics=metrics;this.accounts=accounts;}
    public record Details(OptimizationMonitoringService.View view,Long effectiveSeconds,OptimizationAutomationStore.RuleSummary summary,List<OptimizationAutomationStore.Event> pending,OptimizationAutomationStore.Page history,String accountStatus,String accountName,List<OptimizationAutomationStore.Event> actions,List<OptimizationReviewStore.Review> reviews,OptimizationAutomationStore.PausedRules pause,Instant firstEnabledAt,OptimizationRuleMetricsStore.RecentChecks recentChecks,List<OptimizationAutomationStore.Event> verifiedActions,
                          Instant generatedAt,List<OptimizationPatrol.Check> coverage,OptimizationAutomationStore.TransferReview transferReview,Operations operations,
                          String planId,java.time.LocalDate statDay,OptimizationAutomationStore.Revisions revisions,
                          List<OptimizationRuleMetricsStore.Day> durationDays,List<String> limitations,String tenantId,String zone,String snapshotRevision,List<String> unreadable){
        @com.fasterxml.jackson.annotation.JsonProperty("monitoredSeconds")
        public Long monitoredSeconds(){
            if(durationDays.isEmpty())return effectiveSeconds;
            return durationDays.stream().mapToLong(OptimizationRuleMetricsStore.Day::monitoredSeconds).sum();
        }
    }
    public record Operations(boolean manage,boolean pause,boolean configure,boolean decide,String disabledReason) {}
    // Never turn access denial, a missing plan or a validation error into an empty result.
    private static <T> T segment(List<String> errors,String name,java.util.function.Supplier<T> read,T fallback) {
        try { return read.get(); }
        catch (org.springframework.dao.DataAccessException ex) {
            org.slf4j.LoggerFactory.getLogger(OptimizationRuleDetailsService.class).warn("Monitoring section unavailable: {}",name,ex);
            errors.add(name);
            return fallback;
        }
    }
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Details details(TenantId tenant,PlanId id,boolean today,String category,int days,int page,int size){
        var now=Instant.now();
        var view=monitor.rulesView(tenant,id); // Ownership/lifecycle check precedes every history read.
        var account=accounts.findById(tenant,new AccountId(view.accountId())).orElse(null);
        String tenantId=tenant.value(), planId=id.value();
        boolean enabled=view.policy().enabled();
        var errors=new java.util.ArrayList<String>();
        var pause=!enabled && view.policy().rules()!=null
            ?journal.lastRulePause(tenantId,planId,view.version()).orElse(null):null;
        var snapshot=pause==null?null:pause.snapshot();
        Long seconds=segment(errors,"有效时长",()->snapshot==null || today?metrics.seconds(tenantId,planId,today):snapshot.effectiveSeconds(),null);
        var summary=segment(errors,"成效统计",()->journal.ruleSummary(tenantId,planId,today),null);
        boolean archived=com.lynx.ad.modules.delivery.domain.model.AdPlan.TRANSFER_ARCHIVED.equals(view.qcStatus());
        boolean transfer=OptimizationStore.TRANSFER_REVIEW_HOLD.equals(view.holdReason());
        String stopped="计划已结束".equals(view.unavailableReason()) || OptimizationStore.TERMINAL_HOLD.equals(view.holdReason())?"计划已结束":
            OptimizationStore.SERVICE_HOLD.equals(view.holdReason()) || OptimizationCollectionError.SERVICE.equals(view.error())?"服务已停止":
            account==null || !"ACTIVE".equals(account.status()) || OptimizationStore.AUTHORIZATION_HOLD.equals(view.holdReason())
                || OptimizationCollectionError.AUTHORIZATION.equals(view.error())?"授权不可用":
            view.policy().rules()==null?"尚未配置":view.error()!=null?view.error():view.stale()?"等待最新检查":null;
        var limits=new java.util.LinkedHashSet<String>();
        boolean ended="计划已结束".equals(stopped);
        boolean manage=!ended && monitor.canManageRules(tenant,id);
        boolean live=manage && view.available();
        if(stopped!=null)limits.add(stopped);
        if(OptimizationStore.SERVICE_HOLD.equals(view.holdReason()))limits.add("服务已停止");
        if(account==null || !"ACTIVE".equals(account.status()) || OptimizationStore.AUTHORIZATION_HOLD.equals(view.holdReason()))limits.add("授权不可用");
        if(OptimizationStore.WRITE_HOLD.equals(view.holdReason()))limits.add("平台拒绝写入，自动执行已暂停。请检查账户写权限，恢复后重新核对规则。");
        if(transfer)limits.add("转投后须核对规则");
        if(!enabled && view.policy().rules()!=null)limits.add("经营规则已暂停，广告状态不变");
        if(view.pendingRules()!=null)limits.add("待生效修改未应用，需重新核对");
        var checks=OptimizationPatrol.checks(view.result(),stopped,!enabled || OptimizationStore.lifecycleHold(view.holdReason()) && !OptimizationStore.WRITE_HOLD.equals(view.holdReason()),view.policy().rules());
        boolean delivering=view.result()!=null && "DELIVERING".equals(view.result().path("plan_status").asText());
        for(var c:checks){
            if(c.status().equals("ISSUE") || delivering && (
                    c.code().equals("SPEND") && (c.status().equals("PARTIAL") || c.status().equals("WAITING"))
                    || c.code().equals("ROI") && c.status().equals("WAITING")))limits.add(c.result());
        }
        var pending=segment(errors,"操作核实",()->journal.rulePending(tenantId,planId),List.<OptimizationAutomationStore.Event>of());
        var actions=segment(errors,"待办建议",()->journal.ruleActions(tenantId,planId,view.version()),List.<OptimizationAutomationStore.Event>of());
        var ops=new Operations(manage,manage && enabled && view.policy().rules()!=null,live,
            live && !archived && errors.isEmpty() && pending.isEmpty() && enabled && stopped==null && view.holdReason()==null && view.pendingRules()==null,
            ended?"计划已结束，仅可查看历史":!manage?"当前身份仅可查看":view.unavailableReason());
        var zone=java.time.ZoneId.of("Asia/Shanghai");
        return new Details(view,seconds,summary,archived?List.of():pending,
            segment(errors,"工作记录",()->journal.ruleHistory(tenantId,planId,category,days,page,size),
                new OptimizationAutomationStore.Page(List.of(),0,page,size)),
            account==null?"UNAVAILABLE":account.status(),account==null?null:account.accountName(),
            enabled && !archived && !OptimizationStore.lifecycleHold(view.holdReason())?actions:List.of(),
            reviews==null?List.of():segment(errors,"优化后表现",()->reviews.history(tenantId,planId,today),List.of()),pause,
            journal.firstRuleEnabledAt(tenantId,planId),
            segment(errors,"巡检统计",()->metrics.recentChecks(tenantId,planId,today,null),null),
            segment(errors,"已核实处理",()->journal.recentVerifiedActions(tenantId,planId,today,null),List.of()),
            now,checks,transfer?journal.transferReview(tenantId,planId):null,ops,
            planId,now.atZone(zone).toLocalDate(),
            segment(errors,"修订记录",()->journal.revisions(tenantId,planId,view.version(),view.pendingRules()!=null),null),
            segment(errors,"时长明细",()->metrics.breakdown(tenantId,planId,today),List.of()),
            List.copyOf(limits),tenantId,zone.getId(),view.version()+":"+now,List.copyOf(errors));
    }
}
