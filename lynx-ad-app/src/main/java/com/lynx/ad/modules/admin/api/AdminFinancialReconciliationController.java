package com.lynx.ad.modules.admin.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.admin.application.AdminFinancialReconciliation;
import com.lynx.ad.modules.admin.application.AdminFinancialReconciliation.*;
import com.lynx.ad.modules.admin.application.ReconciliationRunOverview;
import com.lynx.ad.modules.admin.application.AutomaticFinancialReconciliation;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.FinancialReconciliation.Statement;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import java.util.List;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/financial-reconciliation")
public class AdminFinancialReconciliationController {
    private final AdminFinancialReconciliation recon;
    private final ReconciliationRunOverview runs;
    private final ObjectProvider<AutomaticFinancialReconciliation> pulls;
    public AdminFinancialReconciliationController(AdminFinancialReconciliation recon,ReconciliationRunOverview runs,ObjectProvider<AutomaticFinancialReconciliation> pulls) {
        this.recon=recon;this.runs=runs;this.pulls=pulls;
    }

    @PostMapping("/scans")
    public ApiResponse<Run> scan(@RequestBody Statement statement) {
        return ApiResponse.ok(recon.scan(statement));
    }

    @GetMapping("/runs")
    public ApiResponse<ReconciliationRunOverview.Overview> runs() {
        return ApiResponse.ok(runs.recent());
    }

    public record PullStatement(PayChannel channel,LocalDate day) {}
    @PostMapping("/runs/pull")
    public ApiResponse<AutomaticFinancialReconciliation.Pull> pull(@RequestBody PullStatement body){
        var service=pulls.getIfAvailable();
        if(service==null)throw new BizException(409,"渠道账单拉取未启用");
        return ApiResponse.ok(service.request(body.channel(),body.day()));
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
