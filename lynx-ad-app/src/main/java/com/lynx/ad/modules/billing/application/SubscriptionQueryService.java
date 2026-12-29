package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.api.dto.BillItemView;
import com.lynx.ad.modules.billing.api.dto.BillsView;
import com.lynx.ad.modules.billing.api.dto.PlanItemView;
import com.lynx.ad.modules.billing.api.dto.PlansView;
import com.lynx.ad.modules.billing.api.dto.SubscriptionView;
import com.lynx.ad.modules.billing.domain.model.BillingOrder;
import com.lynx.ad.modules.billing.domain.model.BillingPlan;
import com.lynx.ad.modules.billing.domain.model.OrderType;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import com.lynx.ad.modules.billing.domain.model.Subscription;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.billing.domain.port.PaymentRepository;
import com.lynx.ad.modules.billing.domain.port.PlanRepository;
import com.lynx.ad.modules.billing.domain.port.SubscriptionRepository;
import com.lynx.ad.modules.billing.domain.service.PeriodPolicy;
import com.lynx.ad.modules.billing.domain.service.PricePolicy;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class SubscriptionQueryService {

    private final PlanRepository planRepository;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final SubscriptionSupport subscriptionSupport;
    private final BillingTrialService billingTrialService;
    private final LynxAdProperties properties;
    private final WorkspacePricing workspacePricing;
    private final PricePolicy pricePolicy = new PricePolicy();
    @org.springframework.beans.factory.annotation.Autowired private PaymentAfterSales afterSales;

    public SubscriptionQueryService(
            PlanRepository planRepository,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            SubscriptionRepository subscriptionRepository,
            SubscriptionSupport subscriptionSupport,
            BillingTrialService billingTrialService,
            LynxAdProperties properties,
            WorkspacePricing workspacePricing) {
        this.planRepository = planRepository;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.subscriptionSupport = subscriptionSupport;
        this.billingTrialService = billingTrialService;
        this.properties = properties;
        this.workspacePricing = workspacePricing;
    }

    public PlansView listPlans(TenantId tenantId) {
        Instant now = Instant.now();
        Optional<Subscription> effective = subscriptionSupport.effective(tenantId, now);
        PlanCode current = effective.map(Subscription::planCode).orElse(null);
        boolean paid = effective.filter(sub -> sub.paidFenThisPeriod() > 0 || "CREDIT".equals(sub.payMethod())).isPresent();
        List<PlanItemView> items = planRepository.findAll().stream()
                .filter(p->!p.code().contractSku())
                .sorted((a, b) -> Integer.compare(a.sortNo(), b.sortNo()))
                .map(p -> toPlanItem(p, current, paid))
                .toList();
        return new PlansView(items);
    }

    public SubscriptionView current(TenantId tenantId) {
        Instant now = Instant.now();
        Optional<Subscription> effective = subscriptionSupport.effective(tenantId, now);
        PeriodPolicy periods = periods();
        if (effective.isPresent()) {
            Subscription sub = effective.get();
            BillingPlan plan = planRepository.findByCode(sub.planCode()).orElseThrow();
            boolean hadPaid = orderRepository.hasPaidPlan(tenantId, sub.planCode());
            int first = pricePolicy.firstMonthPayableFen(plan.listPriceFen(), hadPaid);
            String discount = sub.planCode().contractSku()?null:pricePolicy.firstMonthLabel(plan.listPriceFen(), first);
            return new SubscriptionView(
                    true,
                    false,
                    sub.planCode().name(),
                    plan.name(),
                    MoneyYuan.ofFen(plan.listPriceFen()),
                    discount,
                    sub.periodStart(),
                    sub.periodEnd(),
                    periods.remainingDays(now, sub.periodEnd()),
                    sub.autoRenew(),
                    sub.payMethod(),
                    sub.status().name());
        }
        boolean expired = subscriptionRepository.findByTenant(tenantId).filter(s -> !now.isBefore(s.periodEnd())).isPresent();
        return new SubscriptionView(
                false,
                false,
                "NONE",
                expired ? "套餐已到期" : "未开通套餐",
                0,
                null,
                null,
                null,
                0,
                null,
                null,
                expired ? "EXPIRED" : "NONE");
    }

    @org.springframework.transaction.annotation.Transactional
    public SubscriptionView patchAutoRenew(TenantId tenantId, boolean autoRenew) {
        Instant now = Instant.now();
        Subscription sub = subscriptionSupport
                .effective(tenantId, now)
                .orElseThrow(() -> new BizException(1604, "当前没有有效订阅"));
        if(sub.planCode().contractSku()&&autoRenew)throw new BizException(1603,"新版套餐只按已确认订单续订，不自动扣款");
        if (autoRenew && (properties.getPayment().isAlipay() || PayChannel.ALIPAY.name().equals(sub.payMethod()))) {
            throw new BizException(1603, "支付宝订阅需手动续费");
        }
        sub.setAutoRenew(autoRenew, now);
        subscriptionRepository.save(sub);
        return current(tenantId);
    }

    public BillsView listBills(TenantId tenantId) {
        Instant now = Instant.now();
        List<BillItemView> items = new ArrayList<>();
        List<BillingOrder> orders = orderRepository.findPaidWithAmount(tenantId);
        var channels = paymentRepository.findSucceededChannels(tenantId, orders.stream().map(BillingOrder::id).toList());
        var receipts=afterSales==null?java.util.Map.<String,PaymentAfterSales.BillReceipt>of():afterSales.billReceipts(tenantId);
        for (BillingOrder order : orders) {
            var receipt=receipts.get(order.id());
            items.add(toBill(order,receipt==null?channels.get(order.id()):receipt.channel(),receipt==null?null:receipt.status()));
        }
        Optional<Subscription> effective = subscriptionSupport.effective(tenantId, now);
        if (!properties.getPayment().isAlipay() && effective.isPresent() && effective.get().autoRenew()&&!effective.get().planCode().contractSku()) {
            Subscription sub = effective.get();
            PlanCode next = sub.nextPlanCode() == null ? sub.planCode() : sub.nextPlanCode();
            BillingPlan plan = planRepository.findByCode(next).orElseThrow();
            boolean hadPaid = orderRepository.hasPaidPlan(tenantId, next);
            int payable = pricePolicy.firstMonthPayableFen(plan.listPriceFen(), hadPaid);
            PeriodPolicy periods = periods();
            LocalDate debit = periods.nextDebitDate(sub.periodEnd());
            items.add(new BillItemView(
                    "preview-next",
                    debit.toString(),
                    plan.name() + " · 月度订阅（自动续费）",
                    payable,
                    MoneyYuan.ofFen(payable),
                    null,
                    sub.payMethod(),
                    "PENDING_DEBIT",
                    false));
        }
        return new BillsView(items);
    }

    public Optional<Subscription> effectiveSubscription(TenantId tenantId, Instant now) {
        return subscriptionSupport.effective(tenantId, now);
    }

    private PlanItemView toPlanItem(BillingPlan plan, PlanCode current, boolean paid) {
        boolean isCurrent = current == plan.code();
        String action;
        if (!paid) {
            action = "SUBSCRIBE";
        } else if (isCurrent) {
            action = "CURRENT";
        } else if (plan.code().higherThan(current)) {
            action = "UPGRADE";
        } else {
            action = "DOWNGRADE";
        }
        int capacity = ContractCatalog.accountCapacity(plan.code(), plan.adAccountLimit());
        return new PlanItemView(
                plan.code().name(),
                plan.name(),
                plan.listPriceFen(),
                MoneyYuan.ofFen(plan.listPriceFen()),
                capacity,
                workspacePricing.isEnabled() ? workspacePricing.points(plan.code().name()) : 0,
                plan.suitableFor(),
                benefits(plan.benefits(), capacity),
                isCurrent,
                action);
    }

    private static List<String> benefits(List<String> previous, int capacity) {
        var result = new java.util.LinkedHashSet<String>();
        for (String line : previous) {
            if (line.matches("[0-9]+\\s*个广告账户")) line = capacity + " 个广告账户";
            if (line.contains("商品分析") || line.contains("智能分析") || line.contains("商品深度分析")
                    || line.contains("分析报告") || line.contains("分析次数") || line.matches(".*[0-9]+\\s*次.*分析.*")) continue;
            result.add(switch (line) {
                case "效果数据分析", "投放效果深度分析" -> "投放效果报表";
                default -> line;
            });
        }
        result.add("商品组合推荐（可跳过）");
        return List.copyOf(result);
    }

    private BillItemView toBill(BillingOrder order, PayChannel channel,String receiptStatus) {
        String title;
        if (order.type() == OrderType.POINT_RECHARGE) {
            title = "工作空间积分充值";
        } else if (order.type() == OrderType.UPGRADE) {
            String from = order.fromPlanCode() == null ? "" : order.fromPlanCode().displayName();
            title = from + " → " + order.planCode().displayName() + " · 差价补缴";
        } else if(order.planCode().contractSku()) {
            title=order.planCode().displayName()+" · "+(order.discountLabel()!=null&&order.discountLabel().startsWith("包年")?"包年":"包月");
        } else if (order.discountLabel() != null && !order.discountLabel().isBlank()) {
            title = order.planCode().displayName() + " · 月度订阅";
        } else {
            title = order.planCode().displayName() + " · 首次订阅";
        }
        String date = order.paidAt() == null
                ? ""
                : LocalDate.ofInstant(order.paidAt(), periods().zone()).toString();
        String cash="REFUNDED".equals(receiptStatus)?"REFUNDED":
                receiptStatus!=null&&receiptStatus.startsWith("REFUND_")?"REFUND_PENDING":"PAID";
        return new BillItemView(
                order.id(),
                date,
                title,
                order.payableFen(),
                MoneyYuan.ofFen(order.payableFen()),
                order.discountLabel(),
                channel == null ? null : channel.name(),
                cash,
                "PAID".equals(cash));
    }

    private PeriodPolicy periods() {
        return new PeriodPolicy(ZoneId.of(properties.getPayment().getTimezone()));
    }
}
