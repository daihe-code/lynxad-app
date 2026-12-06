package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.tenant.application.WorkspaceTerminationService;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class WorkspaceTerminationController {
    private final WorkspaceTerminationService service;
    public WorkspaceTerminationController(WorkspaceTerminationService service) {this.service=service;}

    @GetMapping("/api/v1/tenant/workspaces/{tenant}/termination/preview")
    public ResponseEntity<ApiResponse<WorkspaceTerminationService.Preview>> preview(@PathVariable String tenant) {
        return response(service.preview(tenant));
    }
    @PostMapping("/api/v1/tenant/workspaces/{tenant}/termination")
    public ResponseEntity<ApiResponse<WorkspaceTerminationService.Receipt>> confirm(@PathVariable String tenant,@RequestBody Confirm body) {
        return response(service.confirm(tenant,body.teamName(),body.affectedMembers(),Boolean.TRUE.equals(body.confirmed())));
    }
    @GetMapping("/api/v1/tenant/workspaces/{tenant}/termination")
    public ResponseEntity<ApiResponse<WorkspaceTerminationService.Receipt>> current(@PathVariable String tenant) {return response(service.current(tenant));}

    @GetMapping("/api/v1/tenant/team-termination/{id}/progress")
    public ResponseEntity<ApiResponse<WorkspaceTerminationService.Progress>> progress(@PathVariable String id,
            @RequestHeader(value="X-Termination-Receipt",required=false) String receipt) {return response(service.progress(id,receipt));}

    @GetMapping("/api/v1/admin/workspace-terminations")
    public ResponseEntity<ApiResponse<List<WorkspaceTerminationService.Progress>>> reviewQueue() {return response(service.reviewQueue());}
    @PostMapping("/api/v1/admin/workspace-terminations/{tenant}/review")
    public ResponseEntity<ApiResponse<WorkspaceTerminationService.Progress>> review(@PathVariable String tenant,@RequestBody Review body) {
        return response(service.recordReview(tenant,body.reference()));
    }

    public record Confirm(String teamName,Integer affectedMembers,Boolean confirmed) {}
    public record Review(String reference) {}
    private static <T> ResponseEntity<ApiResponse<T>> response(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(result));
    }
}
