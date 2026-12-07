package com.lynx.ad.modules.admin.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.admin.application.AdminFinancialReconciliation;
import com.lynx.ad.modules.admin.application.AdminFinancialReconciliation.*;
import com.lynx.ad.modules.admin.application.ReconciliationRunOverview;
import com.lynx.ad.modules.billing.application.FinancialReconciliation.Statement;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/financial-reconciliation")
public class AdminFinancialReconciliationController {
    private final AdminFinancialReconciliation recon;
    private final ReconciliationRunOverview runs;
    public AdminFinancialReconciliationController(AdminFinancialReconciliation recon,ReconciliationRunOverview runs) {
        this.recon=recon;this.runs=runs;
    }

    @PostMapping("/scans")
    public ApiResponse<Run> scan(@RequestBody Statement statement) {
        return ApiResponse.ok(recon.scan(statement));
    }

    @GetMapping("/runs")
    public ApiResponse<ReconciliationRunOverview.Overview> runs() {
        return ApiResponse.ok(runs.recent());
    }

    @GetMapping("/cases")
    public ApiResponse<Page> cases(@RequestParam(required = false) Status status, @RequestParam(required = false) PayChannel channel,
                                   @RequestParam(required = false) String reference, @RequestParam(defaultValue = "1") int pageNum) {
        return ApiResponse.ok(recon.list(status,channel,reference,pageNum));
    }

    @GetMapping("/handlers")
    public ApiResponse<List<Handler>> handlers() { return ApiResponse.ok(recon.handlers()); }

    @GetMapping("/cases/{id}")
    public ApiResponse<Case> get(@PathVariable UUID id) { return ApiResponse.ok(recon.get(id)); }

    @PostMapping("/cases/{id}/assign")
    public ApiResponse<Case> assign(@PathVariable UUID id,@RequestBody Assignment body) {
        return ApiResponse.ok(recon.assign(id,body.version(),body.assigneeId()));
    }

    @PostMapping("/cases/{id}/review")
    public ApiResponse<Case> review(@PathVariable UUID id, @RequestBody Review review) {
        return ApiResponse.ok(recon.review(id,review.version(),review.resolution(),review.note()));
    }

    public record Assignment(long version,UUID assigneeId) {}
    public record Review(long version,Resolution resolution,String note) {}
}
