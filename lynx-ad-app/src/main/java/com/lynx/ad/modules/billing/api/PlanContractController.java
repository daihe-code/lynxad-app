package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.billing.application.ContractCatalog;
import com.lynx.ad.modules.billing.application.ContractRetention;
import com.lynx.ad.modules.billing.application.PlanContractService;
import com.lynx.ad.modules.billing.application.ScheduledPlanCancellation;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/contracts")
public class PlanContractController {
    private final PlanContractService contracts;
    private final WorkspaceAccess access;
    private final ScheduledPlanCancellation cancellation;
    public PlanContractController(PlanContractService contracts,WorkspaceAccess access,ScheduledPlanCancellation cancellation){
        this.contracts=contracts;this.access=access;this.cancellation=cancellation;
    }

    @GetMapping("/catalog") public ApiResponse<?> catalog(){var m=access.current();return ApiResponse.ok(contracts.catalog(TenantContext.requireTenantId(),m.role()==MemberRole.OWNER?m.userId():null));}
    @GetMapping public ApiResponse<PlanContractService.State> state(){
        var member=access.current();
        return ApiResponse.ok(contracts.state(TenantContext.requireTenantId(),member.role()==MemberRole.OWNER,member.userId()));
    }
    @PostMapping("/quotes") public ApiResponse<PlanContractService.Quote> quote(@RequestBody Choice body){
        var member=access.require(MemberRole.OWNER);
        if(body.newTeamName()!=null)throw new com.lynx.ad.common.exception.BizException(400,"仅支持个人套餐");
        return ApiResponse.ok(contracts.quoteForOwner(TenantContext.requireTenantId(),member.userId(),body.planCode(),body.term(),body.retention()));
    }
    @PostMapping("/quotes/{id}/checkout") public ApiResponse<?> checkout(@PathVariable String id,@RequestBody Confirmation body){
        var member=access.require(MemberRole.OWNER);
        return ApiResponse.ok(contracts.checkout(TenantContext.requireTenantId(),id,body.termsVersion(),member.userId(),body.confirmedPointsExpiryMs()));
    }
    @GetMapping("/orders/{id}") public ApiResponse<PlanContractService.Quote> order(@PathVariable String id) {
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(contracts.orderStatus(TenantContext.requireTenantId(),id));
    }
    @GetMapping("/retention-options") public ApiResponse<ContractRetention.Options> retentionOptions(@RequestParam String planCode) {
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(contracts.retentionOptions(TenantContext.requireTenantId(),planCode));
    }
    @GetMapping("/orders/{id}/retention") public ApiResponse<ContractRetention.Options> scheduledRetention(@PathVariable UUID id) {
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(contracts.scheduledRetention(TenantContext.requireTenantId(),id.toString()));
    }
    @PutMapping("/orders/{id}/retention") public ApiResponse<?> updateRetention(@PathVariable UUID id,@RequestBody ContractRetention.Choice keep) {
        var member=access.require(MemberRole.OWNER);
        var tenant=TenantContext.requireTenantId();
        contracts.updateRetention(tenant,id.toString(),member.userId(),keep);
        return ApiResponse.ok(contracts.state(tenant,true,member.userId()));
    }
    @GetMapping("/orders/{id}/cancellation") public ApiResponse<ScheduledPlanCancellation.Progress> cancellation(@PathVariable UUID id) {
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(cancellation.progress(TenantContext.requireTenantId(),id));
    }
    @PostMapping("/orders/{id}/cancellation") public ApiResponse<ScheduledPlanCancellation.Progress> requestCancellation(@PathVariable UUID id) {
        var member=access.require(MemberRole.OWNER);
        return ApiResponse.ok(cancellation.request(TenantContext.requireTenantId(),id,member.userId()));
    }
    @PostMapping("/refresh") public ApiResponse<PlanContractService.State> refresh() {
        var member=access.require(MemberRole.OWNER);
        var tenant=TenantContext.requireTenantId();contracts.refresh(tenant);
        return ApiResponse.ok(contracts.state(tenant,true,member.userId()));
    }
    public record Choice(String planCode,ContractCatalog.Term term,String newTeamName,ContractRetention.Choice retention) {}
    public record Confirmation(String termsVersion,Long confirmedPointsExpiryMs) {}
}
