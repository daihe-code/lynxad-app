package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.billing.application.PointBatchQuery;
import com.lynx.ad.modules.billing.application.PointTaskReport;
import com.lynx.ad.modules.billing.application.PointTaskReport.*;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenant/workspaces/current/points")
public class PointTaskReportController {
    private final PointTaskReport report;
    private final PointBatchQuery batches;
    private final WorkspaceAccess access;
    public PointTaskReportController(PointTaskReport report,PointBatchQuery batches,WorkspaceAccess access){
        this.report=report;this.batches=batches;this.access=access;
    }

    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<Summary>> summary(){
        var member=access.current();
        var data=report.summary(scope(member));
        verify(member);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(data));
    }
    @GetMapping("/tasks")
    public ResponseEntity<ApiResponse<Page>> list(@RequestParam(required=false) String binding,@RequestParam(required=false) String actor,
            @RequestParam(defaultValue="false") boolean serviceMonth,
            @RequestParam(required=false) Type type,@RequestParam(required=false) Status status,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int pageSize) {
        var member=access.current();
        var result=report.list(scope(member),new Filter(binding,actor,type,status,from,to,serviceMonth),page,pageSize);
        verify(member);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(result));
    }

    @GetMapping("/tasks/export")
    public ResponseEntity<ApiResponse<List<Row>>> export(@RequestParam(required=false) String binding,@RequestParam(required=false) String actor,
            @RequestParam(defaultValue="false") boolean serviceMonth,
            @RequestParam(required=false) Type type,@RequestParam(required=false) Status status,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to) {
        var member=access.current();
        var rows=report.export(scope(member),new Filter(binding,actor,type,status,from,to,serviceMonth));
        verify(member);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(rows));
    }

    @GetMapping("/batches")
    public ResponseEntity<ApiResponse<PointBatchQuery.WalletBatches>> batches(){
        var member=access.require(MemberRole.OWNER,MemberRole.FINANCE);
        var result=batches.wallet(member.tenantId());
        verify(member);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(result));
    }

    @GetMapping("/tasks/{id}/batches")
    public ResponseEntity<ApiResponse<PointBatchQuery.TaskBatches>> taskBatches(@PathVariable String id){
        var member=access.current();
        var result=batches.task(scope(member),id);
        verify(member);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(result));
    }

    private static Scope scope(WorkspaceAccess.Membership member){
        boolean teamRead = member.role()==MemberRole.OWNER || member.role()==MemberRole.ADMIN;
        return new Scope(member.tenantId(),teamRead?null:member.userId());
    }
    private void verify(WorkspaceAccess.Membership member){
        if(!member.equals(access.current())||access.revoked(TenantContext.require().sessionId().orElse(null)))
            throw new BizException(403,"工作空间权限已变化，请重新查询");
    }
}
