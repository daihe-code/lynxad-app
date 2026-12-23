package com.lynx.ad.modules.billing.api.dto;

import com.lynx.ad.modules.billing.application.MoneyYuan;
import com.lynx.ad.modules.billing.domain.model.BillingOrder;
import com.lynx.ad.modules.billing.domain.model.OrderStatus;
import java.time.Instant;

public record OrderView(
        String orderId,
        String type,
        String planCode,
        String fromPlanCode,
        int payableFen,
        double payableYuan,
        String discountLabel,
        String status,
        Instant paymentExpiresAt,
        boolean paymentExpired,
        String cancellationNotice,
        boolean cancellationRequested) {

    public OrderView(String orderId, String type, String planCode, String fromPlanCode, int payableFen,
                     double payableYuan, String discountLabel, String status) {
        this(orderId, type, planCode, fromPlanCode, payableFen, payableYuan, discountLabel, status, null, false, null, false);
    }

    public static OrderView from(BillingOrder order) {
        return from(order, null);
    }

    public static OrderView from(BillingOrder order, Instant paymentExpiresAt) {
        return from(order, paymentExpiresAt, null);
    }

    public static OrderView from(BillingOrder order, Instant paymentExpiresAt, String cancellationNotice) {
        boolean expired = order.status() == OrderStatus.PENDING_PAY && paymentExpiresAt != null
                && !paymentExpiresAt.isAfter(Instant.now());
        return from(order, paymentExpiresAt, cancellationNotice, expired);
    }

    public static OrderView expiredPayment(BillingOrder order, Instant endedAt) {
        return from(order, endedAt, null, true);
    }

    private static OrderView from(BillingOrder order, Instant paymentExpiresAt, String cancellationNotice, boolean expired) {
        return new OrderView(
                order.id(),
                order.type().name(),
                order.planCode().name(),
                order.fromPlanCode() == null ? null : order.fromPlanCode().name(),
                order.payableFen(),
                MoneyYuan.ofFen(order.payableFen()),
                order.discountLabel(),
                order.status().name(),
                paymentExpiresAt,
                expired,
                cancellationNotice,
                order.cancellationRequested());
    }
}
