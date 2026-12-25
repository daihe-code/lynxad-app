package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.billing.api.dto.TrialVo;
import com.lynx.ad.modules.billing.domain.model.BillingPlan;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import com.lynx.ad.modules.billing.domain.model.Subscription;
import com.lynx.ad.modules.billing.domain.port.PlanRepository;
import java.time.Instant;
import java.time.Duration;
import java.sql.Timestamp;
import com.lynx.ad.common.exception.BizException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class EntitlementQueryService {

    private final SubscriptionSupport subscriptionSupport;
    private final BillingTrialService billingTrialService;
    private final PlanRepository planRepository;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private PlanContractService contracts;
    @org.springframework.beans.factory.annotation.Autowired
    private JdbcTemplate jdbc;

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
        Optional<Subscription> sub = subscriptionSupport.peekEffective(tenantId, now);
        if (sub.isPresent()) {
            if(sub.get().planCode().contractSku()) {
                var sku=contractSku(tenantId);return sku==null?0:sku.accounts();
            }
            return legacyAccountLimit(sub.get().planCode());
        }
        return 0;
    }

    // This is exclusively an OAuth/read entitlement. Never use its quota for paid writes.
    public static final Duration AUTHORIZATION_WINDOW = Duration.ofDays(3);
    public record Authorization(String status, Instant expiresAt, int accountLimit) {
        public boolean usable() { return "PAID".equals(status) || "ACTIVE".equals(status); }
    }

    public Authorization authorization(TenantId tenant) {
        int paid = adAccountLimit(tenant);
        if (paid > 0) return new Authorization("PAID", null, paid);
        // Binding history survives unlink, deletion and token rotation. The first usage timestamp
        // commits in the same transaction as the binding, never on registration or OAuth start.
        return jdbc.query("""
                SELECT EXISTS(SELECT 1 FROM billing_subscription WHERE tenant_id=t.id)
                    OR EXISTS(SELECT 1 FROM billing_contract WHERE tenant_id=t.id) AS purchased,
                    (SELECT MIN(b.usage_started_at) FROM ad_account_binding b
                     JOIN real_ad_account a ON a.id=b.real_account_id
                     WHERE b.tenant_id=t.id AND a.platform='QIANCHUAN') AS first_bound
                FROM sys_tenant t WHERE t.id=? AND t.status='ACTIVE' AND
                """ + com.lynx.ad.modules.tenant.application.PersonalAccountScope.PERSONAL,
                (rs,i) -> authorizationWindow(rs.getBoolean("purchased"), rs.getTimestamp("first_bound"), Instant.now()),
                tenant.value()).stream().findFirst().orElse(new Authorization("UNAVAILABLE", null, 0));
    }

    static Authorization authorizationWindow(boolean purchased, Timestamp first, Instant now) {
        if (purchased) return new Authorization("SUBSCRIPTION_ENDED", null, 0);
        if (first == null) return new Authorization("ELIGIBLE", null, 1);
        Instant end = first.toInstant().plus(AUTHORIZATION_WINDOW);
        return now.isBefore(end) ? new Authorization("ACTIVE", end, 1) : new Authorization("EXPIRED", end, 0);
    }

    public int requireAuthorization(TenantId tenant) {
        Authorization access = authorization(tenant);
        if (access.accountLimit() == 0) throw new BizException(1904, "请购买或续订套餐后使用千川授权");
        return access.accountLimit();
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

    private int legacyAccountLimit(PlanCode code) {
        return planRepository.findByCode(code).map(BillingPlan::adAccountLimit).orElse(1);
    }
}
