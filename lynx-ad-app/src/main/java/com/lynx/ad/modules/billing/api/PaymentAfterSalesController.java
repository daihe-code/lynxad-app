package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.billing.application.PaymentAfterSales;
import com.lynx.ad.modules.billing.application.PaymentCommandService;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/orders/{orderId}/after-sales")
public class PaymentAfterSalesController {
    private final PaymentAfterSales cases;
    private final PaymentCommandService payments;
    private final WorkspaceAccess access;
    public PaymentAfterSalesController(PaymentAfterSales cases,PaymentCommandService payments,WorkspaceAccess access) {
        this.cases=cases;this.payments=payments;this.access=access;
    }
    @GetMapping
    public ApiResponse<PaymentAfterSales.View> view(@PathVariable String orderId) {
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(cases.view(TenantContext.requireTenantId(),orderId));
    }
    @PostMapping("/reconcile")
    public ApiResponse<PaymentAfterSales.View> reconcile(@PathVariable String orderId) {
        access.require(MemberRole.OWNER);
        var tenant=TenantContext.requireTenantId();
        payments.verifyOriginal(tenant,orderId);
        return ApiResponse.ok(cases.reconcile(tenant,orderId));
    }
    @PostMapping("/{paymentId}/refund")
    public ApiResponse<PaymentAfterSales.View> refund(@PathVariable String orderId,@PathVariable String paymentId) {
        var owner=access.require(MemberRole.OWNER);
        return ApiResponse.ok(cases.requestRefund(TenantContext.requireTenantId(),orderId,paymentId,owner.userId()));
    }
}
