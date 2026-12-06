package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.billing.api.dto.TrialVo;
import com.lynx.ad.modules.billing.domain.model.BillingPlan;
import com.lynx.ad.modules.billing.domain.model.Subscription;
import com.lynx.ad.modules.billing.domain.port.PlanRepository;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class EntitlementQueryService {

    private final SubscriptionSupport subscriptionSupport;
    private final BillingTrialService billingTrialService;
    private final PlanRepository planRepository;
    private WorkspacePricing workspacePricing;
    @org.springframework.beans.factory.annotation.Autowired
    public void workspacePricing(WorkspacePricing value) { workspacePricing = value; }

    public EntitlementQueryService(
            SubscriptionSupport subscriptionSupport,
            BillingTrialService billingTrialService,
            PlanRepository planRepository) {
        this.subscriptionSupport = subscriptionSupport;
        this.billingTrialService = billingTrialService;
        this.planRepository = planRepository;
    }

    public int adAccountLimit(TenantId tenantId) {
        Instant now = Instant.now();
        Optional<Subscription> sub = subscriptionSupport.effective(tenantId, now);
        if (sub.isPresent()) {
            return planRepository
                    .findByCode(sub.get().planCode())
                    .map(BillingPlan::adAccountLimit)
                    .orElse(1);
        }
        return 0;
    }

    public void requirePaid(TenantId tenantId) {
        if (subscriptionSupport.effective(tenantId,Instant.now()).isEmpty())
            throw new com.lynx.ad.common.exception.BizException(1904,"请先开通或续订套餐；历史计划和素材仍可查看");
    }

    public int childAccountLimit(TenantId tenantId) {
        Instant now = Instant.now();
        var subscription = subscriptionSupport.effective(tenantId, now);
        if (subscription.isPresent()) return workspacePricing.seats(subscription.get().planCode().name());
        return 0;
    }
}
