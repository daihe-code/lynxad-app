package com.lynx.ad.modules.admin.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.admin.application.AdminRefundReviews;
import com.lynx.ad.modules.admin.application.AdminRefundReviews.*;
import com.lynx.ad.modules.billing.application.RefundQuoteQuery.Quote;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/refund-reviews")
public class AdminRefundReviewsController {
    private final AdminRefundReviews service;
    public AdminRefundReviewsController(AdminRefundReviews service) { this.service=service; }

    @GetMapping("/quote/{orderId}")
    public ApiResponse<Quote> quote(@PathVariable UUID orderId) { return ApiResponse.ok(service.quote(orderId)); }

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
}
