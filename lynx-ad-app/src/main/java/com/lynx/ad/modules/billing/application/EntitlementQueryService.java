package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.billing.api.dto.TrialVo;
import com.lynx.ad.modules.billing.domain.model.BillingPlan;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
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
    @org.springframework.beans.factory.annotation.Autowired(required=false) private PlanContractService contracts;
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
            if(sub.get().planCode().contractSku()) {
                var sku=contractSku(tenantId);return sku==null?0:sku.accounts();
            }
            return legacyAccountLimit(sub.get().planCode());
        }
        return 0;
    }

    public void requirePaid(TenantId tenantId) {
        var sub=subscriptionSupport.effective(tenantId,Instant.now());
        if (sub.isEmpty()||sub.get().planCode().contractSku()&&contractSku(tenantId)==null)
            throw new com.lynx.ad.common.exception.BizException(1904,"请先开通或续订套餐；历史计划和素材仍可查看");
    }

    public ContractCatalog.Sku contractSku(TenantId tenantId) {return contracts==null?null:contracts.activeSku(tenantId);}
    public void requireMonitoring(TenantId tenantId) {
        var sku=contractSku(tenantId);
        if(sku!=null&&!sku.monitoring())throw new com.lynx.ad.common.exception.BizException(1904,"当前套餐不含持续盯盘与自动优化");
    }

    public int childAccountLimit(TenantId tenantId) {
        Instant now = Instant.now();
        var subscription = subscriptionSupport.effective(tenantId, now);
        if(subscription.isPresent()&&subscription.get().planCode().contractSku()) {
            var sku=contractSku(tenantId);return sku==null?0:sku.members()-1;
        }
        if (subscription.isPresent()) return workspacePricing.seats(subscription.get().planCode().name());
        return 0;
    }

    public record WorkspacePlan(String displayName, int accountLimit, int childAccountLimit) {}

    /** A switching preview reads existing limits without expiring plans or granting points. */
    public WorkspacePlan workspacePlan(TenantId tenantId) {
        return subscriptionSupport.peekEffective(tenantId, Instant.now()).map(sub -> {
            var code = sub.planCode();
            if (code.contractSku()) {
                var sku = contractSku(tenantId);
                return sku == null ? new WorkspacePlan("无有效套餐", 0, 0)
                        : new WorkspacePlan(sku.name(), sku.accounts(), sku.members()-1);
            }
            return new WorkspacePlan(code.displayName(), legacyAccountLimit(code), workspacePricing.seats(code.name()));
        }).orElseGet(() -> new WorkspacePlan("无有效套餐", 0, 0));
    }

    private int legacyAccountLimit(PlanCode code) {
        return planRepository.findByCode(code).map(BillingPlan::adAccountLimit).orElse(1);
    }
}
