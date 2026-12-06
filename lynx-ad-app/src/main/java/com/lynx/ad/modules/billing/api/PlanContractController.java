package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.billing.application.ContractCatalog;
import com.lynx.ad.modules.billing.application.PlanContractService;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/contracts")
public class PlanContractController {
    private final PlanContractService contracts;
    private final WorkspaceAccess access;
    public PlanContractController(PlanContractService contracts,WorkspaceAccess access){this.contracts=contracts;this.access=access;}

    @GetMapping("/catalog") public ApiResponse<?> catalog(){access.current();return ApiResponse.ok(ContractCatalog.items());}
    @GetMapping public ApiResponse<PlanContractService.State> state(){
        return ApiResponse.ok(contracts.state(TenantContext.requireTenantId(),access.current().role()==MemberRole.OWNER));
    }
    @PostMapping("/quotes") public ApiResponse<PlanContractService.Quote> quote(@RequestBody Choice body){
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(contracts.quote(TenantContext.requireTenantId(),body.planCode(),body.term()));
    }
    @PostMapping("/quotes/{id}/checkout") public ApiResponse<?> checkout(@PathVariable String id,@RequestBody Confirmation body){
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(contracts.checkout(TenantContext.requireTenantId(),id,body.termsVersion()));
    }
    @GetMapping("/orders/{id}") public ApiResponse<PlanContractService.Quote> order(@PathVariable String id) {
        access.require(MemberRole.OWNER);
        return ApiResponse.ok(contracts.orderStatus(TenantContext.requireTenantId(),id));
    }
    @PostMapping("/refresh") public ApiResponse<PlanContractService.State> refresh() {
        access.require(MemberRole.OWNER);
        var tenant=TenantContext.requireTenantId();contracts.refresh(tenant);
        return ApiResponse.ok(contracts.state(tenant,true));
    }
    public record Choice(String planCode,ContractCatalog.Term term) {}
    public record Confirmation(String termsVersion) {}
}
