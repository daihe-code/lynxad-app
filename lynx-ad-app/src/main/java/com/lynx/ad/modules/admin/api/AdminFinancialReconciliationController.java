package com.lynx.ad.modules.admin.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.admin.application.AdminFinancialReconciliation;
import com.lynx.ad.modules.admin.application.AdminFinancialReconciliation.*;
import com.lynx.ad.modules.billing.application.FinancialReconciliation.Statement;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/financial-reconciliation")
public class AdminFinancialReconciliationController {
    private final AdminFinancialReconciliation recon;
    public AdminFinancialReconciliationController(AdminFinancialReconciliation recon) { this.recon = recon; }

    @PostMapping("/scans")
    public ApiResponse<Run> scan(@RequestBody Statement statement) {
        return ApiResponse.ok(recon.scan(statement));
    }

    @GetMapping("/runs")
    public ApiResponse<List<ChannelRun>> runs() {
        return ApiResponse.ok(recon.recentChannelRuns());
    }

    @GetMapping("/cases")
    public ApiResponse<Page> cases(@RequestParam(required = false) Status status, @RequestParam(required = false) PayChannel channel,
                                   @RequestParam(required = false) String reference, @RequestParam(defaultValue = "1") int pageNum) {
        return ApiResponse.ok(recon.list(status,channel,reference,pageNum));
    }

    @PostMapping("/cases/{id}/review")
    public ApiResponse<Case> review(@PathVariable UUID id, @RequestBody Review review) {
        return ApiResponse.ok(recon.review(id,review.version(),review.note()));
    }

    public record Review(long version, String note) {}
}
