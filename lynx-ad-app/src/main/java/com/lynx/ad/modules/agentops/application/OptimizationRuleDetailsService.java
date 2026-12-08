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
    public record Details(OptimizationMonitoringService.View view,long effectiveSeconds,OptimizationAutomationStore.RuleSummary summary,List<OptimizationAutomationStore.Event> pending,OptimizationAutomationStore.Page history,String accountStatus,String accountName,List<OptimizationAutomationStore.Event> actions,List<OptimizationReviewStore.Review> reviews,OptimizationAutomationStore.PausedRules pause,Instant firstEnabledAt,OptimizationRuleMetricsStore.RecentChecks recentChecks,List<OptimizationAutomationStore.Event> verifiedActions,
                          Instant generatedAt,List<OptimizationPatrol.Check> coverage,OptimizationAutomationStore.TransferReview transferReview,Operations operations){}
    public record Operations(boolean manage) {}
    public Details details(TenantId tenant,PlanId id,boolean today,String category,int days,int page,int size){
        var view=monitor.rulesView(tenant,id); // Ownership/lifecycle check precedes every history read.
        var account=accounts.findById(tenant,new AccountId(view.accountId())).orElse(null);
        String tenantId=tenant.value(), planId=id.value();
        boolean enabled=view.policy().enabled();
        var pause=!enabled && view.policy().rules()!=null
            ?journal.lastRulePause(tenantId,planId,view.version()).orElse(null):null;
        var snapshot=pause==null?null:pause.snapshot();
        long seconds=snapshot==null || today?metrics.seconds(tenantId,planId,today):snapshot.effectiveSeconds();
        var summary=journal.ruleSummary(tenantId,planId,today);
        boolean archived=com.lynx.ad.modules.delivery.domain.model.AdPlan.TRANSFER_ARCHIVED.equals(view.qcStatus());
        boolean transfer=OptimizationStore.TRANSFER_REVIEW_HOLD.equals(view.holdReason());
        String stopped=archived || OptimizationStore.TERMINAL_HOLD.equals(view.holdReason())?"计划已结束":
            OptimizationStore.SERVICE_HOLD.equals(view.holdReason()) || OptimizationCollectionError.SERVICE.equals(view.error())?"服务已停止":
            account==null || !"ACTIVE".equals(account.status()) || OptimizationStore.AUTHORIZATION_HOLD.equals(view.holdReason())
                || OptimizationCollectionError.AUTHORIZATION.equals(view.error())?"授权不可用":
            view.policy().rules()==null?"尚未配置":view.error()!=null?view.error():view.stale()?"等待最新检查":null;
        return new Details(view,seconds,summary,archived?List.of():journal.rulePending(tenantId,planId),
            journal.ruleHistory(tenantId,planId,category,days,page,size),account==null?"UNAVAILABLE":account.status(),
            account==null?null:account.accountName(),enabled && !archived && !OptimizationStore.lifecycleHold(view.holdReason())?journal.ruleActions(tenantId,planId,view.version()):List.of(),
            reviews==null?List.of():reviews.history(tenantId,planId,today),pause,
            journal.firstRuleEnabledAt(tenantId,planId),metrics.recentChecks(tenantId,planId,today,null),
            journal.recentVerifiedActions(tenantId,planId,today,null),
            Instant.now(),OptimizationPatrol.checks(view.result(),stopped,!enabled || OptimizationStore.lifecycleHold(view.holdReason())),
            transfer?journal.transferReview(tenantId,planId):null,new Operations(monitor.canManageRules(tenant,id)));
    }
}
