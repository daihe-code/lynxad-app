package com.lynx.ad.modules.admin.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.admin.application.AdminRefundReviews;
import com.lynx.ad.modules.admin.application.AdminRefundReviews.*;
import com.lynx.ad.modules.billing.application.RefundQuoteQuery.Quote;
import com.lynx.ad.modules.billing.application.ApprovedOriginalRefunds;
import com.lynx.ad.modules.billing.application.AnnualContractBreakdown;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/refund-reviews")
public class AdminRefundReviewsController {
    private final AdminRefundReviews service;
    private final AnnualContractBreakdown breakdown;
    public AdminRefundReviewsController(AdminRefundReviews service,AnnualContractBreakdown breakdown) { this.service=service;this.breakdown=breakdown; }

    @GetMapping("/quote/{orderId}")
    public ApiResponse<Quote> quote(@PathVariable UUID orderId) { return ApiResponse.ok(service.quote(orderId)); }

    @GetMapping("/quote/{orderId}/annual-breakdown")
    public ApiResponse<AnnualContractBreakdown.Breakdown> annualBreakdown(@PathVariable UUID orderId){
        return ApiResponse.ok(breakdown.inspect(orderId));
    }

    @GetMapping("/execution/channels")
    public ApiResponse<java.util.List<com.lynx.ad.modules.billing.domain.model.PayChannel>> enabledChannels() {
        return ApiResponse.ok(service.enabledChannels());
    }

    @GetMapping
    public ApiResponse<Page> list(@RequestParam(required=false) Status status,@RequestParam(required=false) UUID orderId,
                                  @RequestParam(defaultValue="1") int pageNum) {
        return ApiResponse.ok(service.list(status,orderId,pageNum));
    }

    @PostMapping
    public ApiResponse<Review> submit(@RequestBody Submission request) { return ApiResponse.ok(service.submit(request)); }

    @PostMapping("/{id}/decision")
    public ApiResponse<Review> decide(@PathVariable UUID id,@RequestBody Resolution request) {
        return ApiResponse.ok(service.decide(id,request));
    }

    @GetMapping("/{id}/execution")
    public ApiResponse<ApprovedOriginalRefunds.Execution> execution(@PathVariable UUID id) {
        return ApiResponse.ok(service.execution(id));
    }

    @PostMapping("/{id}/execution")
    public ApiResponse<ApprovedOriginalRefunds.Start> execute(@PathVariable UUID id) {
        return ApiResponse.ok(service.execute(id));
    }

    @PostMapping("/{id}/execution/recheck")
    public ApiResponse<ApprovedOriginalRefunds.Execution> recheck(@PathVariable UUID id) {
        return ApiResponse.ok(service.recheck(id));
    }
}
