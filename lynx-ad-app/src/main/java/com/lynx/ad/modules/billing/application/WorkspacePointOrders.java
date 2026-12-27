package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.billing.api.dto.OrderView;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkspacePointOrders {
    @org.springframework.beans.factory.annotation.Autowired private PlanContractService contracts;
    private final WorkspacePricing pricing;
    private final WorkspaceAccess access;
    private final WorkspaceFoundation foundation;
    private final OrderRepository orders;
    private final PointWalletService wallet;
    private final JdbcTemplate jdbc;
    private final SubscriptionSupport subscriptions;

    private WorkspaceAccess.Membership personalOwner() {
        var owner=access.require(MemberRole.OWNER);
        access.requirePersonal(owner);
        return owner;
    }

    public WorkspacePointOrders(WorkspacePricing pricing, WorkspaceAccess access, WorkspaceFoundation foundation,
            OrderRepository orders, PointWalletService wallet, JdbcTemplate jdbc, SubscriptionSupport subscriptions) {
        this.pricing = pricing; this.access = access; this.foundation = foundation; this.orders = orders;
        this.wallet = wallet; this.jdbc = jdbc; this.subscriptions = subscriptions;
    }

    public List<WorkspacePricing.RechargeOption> options() {
        var owner = personalOwner();
        return availability(new TenantId(owner.tenantId())) == RechargeAvailability.AVAILABLE
                ? pricing.options() : List.of();
    }

    public enum RechargeAvailability {
        AVAILABLE,
        PAID_SUBSCRIPTION_REQUIRED, // Legacy API value for a workspace without an effective subscription.
        DISABLED
    }
    public record RechargeCatalog(RechargeAvailability availability, List<WorkspacePricing.RechargeOption> options, OrderView pending) {}

    public RechargeCatalog catalog() {
        var tenant = new TenantId(personalOwner().tenantId());
        var availability = availability(tenant);
        return new RechargeCatalog(availability, availability == RechargeAvailability.DISABLED ? List.of() : pricing.options(),
                orders.findPendingRecharge(tenant).map(OrderView::from).orElse(null));
    }

    private RechargeAvailability availability(TenantId tenant) {
        if (!pricing.isEnabled()) return RechargeAvailability.DISABLED;
        return effectiveSubscription(tenant).isPresent()
                ? RechargeAvailability.AVAILABLE : RechargeAvailability.PAID_SUBSCRIPTION_REQUIRED;
    }

    public WorkspacePricing.RechargeOption quote(int amountFen) {
        personalOwner(); // Price lookup only; create and payment both verify eligibility.
        if (!pricing.isEnabled()) throw new BizException(1904, "积分充值尚未开放");
        return pricing.rechargeQuote(amountFen);
    }

    private Optional<Subscription> effectiveSubscription(TenantId tenant) {
        return subscriptions.effective(tenant, Instant.now()).filter(s -> (s.paidFenThisPeriod()>0||"ADMIN".equals(s.payMethod())||"CREDIT".equals(s.payMethod()))
                && !s.planCode().teamPlan() && s.planCode()!=PlanCode.P0 && (!s.planCode().contractSku()||contracts.activeSku(tenant)!=null));
    }

    public Subscription requireRechargeSubscription(TenantId tenant) {
        if (!pricing.isEnabled()) throw new BizException(1904, "积分充值尚未开放");
        return effectiveSubscription(tenant).orElseThrow(() -> new BizException(1904, "开通正式套餐后可充值积分"));
    }

    public OrderView status(String id) {
        var owner = personalOwner();
        return orders.findById(new TenantId(owner.tenantId()),id).filter(o -> o.type()==OrderType.POINT_RECHARGE)
                .map(OrderView::from).orElseThrow(() -> new BizException(1604,"订单不存在"));
    }

    public OrderView pending() {
        var owner = personalOwner();
        return orders.findPendingRecharge(new TenantId(owner.tenantId())).map(OrderView::from).orElse(null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderView create(String code, String key) {
        var owner = personalOwner();
        if (key == null || !key.matches("[A-Za-z0-9_-]{8,64}")) throw new BizException(1001,"充值请求标识无效");
        var tenant = new TenantId(owner.tenantId());
        String id = UUID.nameUUIDFromBytes(("point-order:"+tenant.value()+":"+key).getBytes(StandardCharsets.UTF_8)).toString();
        foundation.ensure(tenant.value());
        var existing = orders.findById(tenant,id);
        if (existing.isPresent()) {
            if (!jdbc.queryForList("SELECT sku FROM workspace_point_order WHERE order_id=? AND tenant_id=?",String.class,id,tenant.value()).contains(code))
                throw new BizException(1902,"充值请求已用于其他档位");
            return OrderView.from(existing.get());
        }
        // Resolve the original idempotency key before checking the current catalog or eligibility.
        var subscription = requireRechargeSubscription(tenant);
        var sku = pricing.rechargeOption(code);
        if (orders.findPendingRecharge(tenant).isPresent()) throw new BizException(1902, "请先处理已有的积分充值订单");
        var order = new BillingOrder(id,tenant,subscription.planCode(),null,OrderType.POINT_RECHARGE,OrderStatus.PENDING_PAY,
                sku.priceFen(),sku.priceFen(),"积分充值 · "+sku.points()+" 积分",Instant.now(),null);
        orders.save(order);
        jdbc.update("INSERT INTO workspace_point_order(order_id,tenant_id,actor_user_id,sku,points,validity_months,terms_version) VALUES(?,?,?,?,?,?,?)",
                id,tenant.value(),owner.userId(),sku.code(),sku.points(),sku.validityMonths(),ContractCatalog.TERMS_VERSION);
        return OrderView.from(order);
    }

    @Transactional
    public void settle(BillingOrder order) {
        settle(order,order.paidAt());
    }

    @Transactional
    public void settle(BillingOrder order,Instant paidAt) {
        var record = jdbc.queryForMap("SELECT actor_user_id,points,validity_months,terms_version FROM workspace_point_order WHERE order_id=? AND tenant_id=?",
                order.id(),order.tenantId().value());
        var validity=(Number)record.get("validity_months");
        var granted=record.get("terms_version")==null?paidAt:Instant.now();
        var expires=validity==null?null:ContractCatalog.monthBoundary(granted,ContractCatalog.anchor(granted),validity.intValue());
        wallet.creditRecharge(order.tenantId().value(),"recharge:"+order.id(),BigDecimal.valueOf(((Number) record.get("points")).longValue()),
                (String)record.get("actor_user_id"),expires);
    }

    /** Issue only the current entitlement. The period and tier form a stable key across logins and callbacks. */
    @Transactional
    public void ensureCurrentGrant(String tenant) {
        if (!pricing.isEnabled()) return;
        foundation.ensure(tenant);
        var id = new TenantId(tenant);
        Instant now = Instant.now();
        var sub = subscriptions.effective(id,now);
        if (sub.isPresent()) {
            var current = sub.get();
            if(current.planCode().contractSku()) {
                if(contracts!=null)contracts.refresh(id);
                return;
            }
            String tier = current.planCode().name();
            long points = pricing.points(tier);
            if (current.paidFenThisPeriod() > 0) {
                var paidPrice = jdbc.query("""
                        SELECT list_price_fen FROM billing_order WHERE tenant_id=? AND plan_code=?
                        AND status='PAID' AND type<>'POINT_RECHARGE' AND paid_at>=?
                        ORDER BY paid_at DESC, id DESC LIMIT 1
                        """, (row, i) -> row.getInt(1), tenant, tier, java.sql.Timestamp.from(current.periodStart()));
                if (!paidPrice.isEmpty()) points = pricing.pointsForLegacyPrice(current.planCode(), paidPrice.getFirst());
            }
            grant(tenant,"subscription:"+current.periodStart().getEpochSecond(),tier,points);
        }
    }

    private void grant(String tenant, String period, String tier, long total) {
        String event = period+":"+tier;
        if (jdbc.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE tenant_id=? AND event_key=?",Integer.class,tenant,event) > 0) return;
        var credited = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM point_ledger WHERE tenant_id=? AND event_type='CREDIT' AND event_key LIKE ?",
                BigDecimal.class,tenant,period+":%");
        BigDecimal difference = BigDecimal.valueOf(total).subtract(credited);
        if (difference.signum() > 0) wallet.credit(tenant,event,difference);
    }
}
