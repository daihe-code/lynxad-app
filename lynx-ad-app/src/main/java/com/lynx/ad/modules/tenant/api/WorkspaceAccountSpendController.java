package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.delivery.application.PlanStatisticsService;
import com.lynx.ad.modules.delivery.domain.model.PlanStatisticsRange;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenant/workspaces/current/accounts")
public class WorkspaceAccountSpendController {
    private final WorkspaceAccess access;
    private final PlanStatisticsService statistics;

    public WorkspaceAccountSpendController(WorkspaceAccess access, PlanStatisticsService statistics) {
        this.access = access;
        this.statistics = statistics;
    }

    public record Spend(BigDecimal cost, Instant bindingStartedAt, Instant fetchedAt, String warning) {}

    @GetMapping("/{id}/spend")
    public ResponseEntity<ApiResponse<Spend>> spend(@PathVariable String id, @RequestParam String from, @RequestParam String to) {
        var actor = access.current();
        var tenant = new TenantId(actor.tenantId());
        var range = PlanStatisticsRange.optional(from, to);
        var binding = access.requireAccountSummary(actor,id);
        var historical = actor.userId().equals(binding.boundUserId()) ? null : statistics.accountSummaryArchive(tenant,id,range);
        var window = historical==null ? statistics.usageWindow(tenant,id) : historical.window();
        Spend result;
        if (window == null || !window.known()) {
            result = new Spend(null, null, null, "暂无可核实的绑定区间数据。");
        } else {
            var report = historical==null ? statistics.report(tenant,id,range,false) : historical.snapshot();
            var costs = report.plans().values().stream().map(PlanStatisticsService.Metrics::cost).filter(Objects::nonNull).toList();
            BigDecimal cost = costs.isEmpty() ? null : costs.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            String warning = report.warning();
            if (warning == null && costs.size() != report.plans().size()) warning = "部分计划尚无可核实数据，仅显示已确认的消耗。";
            result = new Spend(cost, window.startedAt(), report.fetchedAt(), warning);
        }
        if (!actor.equals(access.current()) || !binding.equals(access.requireAccountSummary(actor,id)))
            throw new BizException(403, "工作空间或广告账户绑定已变化，请重新查询");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(result));
    }
}
