package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.billing.api.dto.OrderView;
import com.lynx.ad.modules.billing.application.OrderReconciliationProgress;
import com.lynx.ad.modules.billing.application.PaymentBillQuery;
import com.lynx.ad.modules.billing.application.PaymentBillQuery.*;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/bills")
public class PaymentBillController {
    private final PaymentBillQuery query;
    private final WorkspaceAccess workspace;
    private final OrderRepository orders;
    private final OrderReconciliationProgress progress;
    public PaymentBillController(PaymentBillQuery query,WorkspaceAccess workspace,OrderRepository orders,OrderReconciliationProgress progress){
        this.query=query;this.workspace=workspace;this.orders=orders;this.progress=progress;
    }

    @GetMapping("/history")
    public ResponseEntity<ApiResponse<Page>> history(@RequestParam(required=false) Project project,@RequestParam(required=false) Status status,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required=false) String search,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int pageSize) {
        var tenant=owner();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(query.list(tenant,new Filter(project,status,from,to,search),page,pageSize)));
    }

    @GetMapping("/export")
    public ResponseEntity<ApiResponse<List<Row>>> export(@RequestParam(required=false) Project project,@RequestParam(required=false) Status status,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to,@RequestParam(required=false) String search) {
        var tenant=owner();
        var rows=query.export(tenant,new Filter(project,status,from,to,search));
        if(!tenant.equals(owner()))throw new BizException(403,"工作空间已变化，请重新查询");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(rows));
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<ApiResponse<OrderView>> order(@PathVariable String id) {
        var tenant=owner();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(findOrder(tenant,id)));
    }

    @GetMapping("/orders/{id}/reconciliation")
    public ResponseEntity<ApiResponse<List<OrderReconciliationProgress.Ticket>>> reconciliation(@PathVariable String id) {
        var tenant=owner();
        findOrder(tenant,id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(progress.list(tenant,id)));
    }

    private OrderView findOrder(TenantId tenant,String id) {
        if(!id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))throw new BizException(1604,"原订单不存在");
        return orders.findById(tenant,id).map(OrderView::from).orElseThrow(()->new BizException(1604,"原订单不存在"));
    }

    private TenantId owner() {
        var member=workspace.current();
        if(member.role()!=MemberRole.OWNER)throw new BizException(403,"支付账单由工作空间所有者管理");
        return new TenantId(member.tenantId());
    }
}
