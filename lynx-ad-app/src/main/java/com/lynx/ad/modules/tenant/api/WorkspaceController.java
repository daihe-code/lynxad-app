package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.tenant.application.*;
import com.lynx.ad.modules.billing.application.PointLedgerService;
import com.lynx.ad.modules.billing.application.PointWalletService;
import java.time.LocalDate;
import java.util.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenant/workspaces")
public class WorkspaceController {
    private final WorkspaceQueryService service;private final WorkspaceAccess access;private final PointWalletService points;private final ClientSpaceService clients;
    private final PointLedgerService pointLedger;
    public WorkspaceController(WorkspaceQueryService service, WorkspaceAccess access, PointWalletService points,
                               ClientSpaceService clients,
                               PointLedgerService pointLedger) {
        this.service = service;
        this.access = access;
        this.points = points;
        this.clients = clients;
        this.pointLedger = pointLedger;
    }
    @GetMapping("/current") public ApiResponse<?> current() {return ApiResponse.ok(service.overview());}
    @GetMapping("/current/accounts") public ApiResponse<?> accounts() {
        return ApiResponse.ok(service.bindings());
    }
    @GetMapping("/current/accounts/{id}/plans")
    public ApiResponse<WorkspaceQueryService.AccountPlans> accountPlans(@PathVariable String id, @RequestParam(defaultValue="1") int page) {
        return ApiResponse.ok(service.accountPlans(id,page));
    }
    @GetMapping("/current/points") public ApiResponse<?> ledger(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        var member=access.require(MemberRole.OWNER);return ApiResponse.ok(points.ledger(member.tenantId(),page,pageSize));
    }
    // The admin ledger also carries per-unit settlement details. Only expose the transaction summary here.
    public record LedgerRow(String id, PointLedgerService.Kind kind, String amount, String availableChange,
                            PointLedgerService.Account account, String reference, java.time.Instant createdAt, String advertiserId) {
        static LedgerRow from(PointLedgerService.Entry entry) {
            return new LedgerRow(entry.id(), entry.kind(), entry.amount(), entry.availableChange(), entry.account(),
                    entry.reference(), entry.createdAt(), entry.advertiserId());
        }
    }
    public record LedgerHistory(List<LedgerRow> records, List<PointLedgerService.Account> accounts,
                                int page, boolean hasMore, String netConsumed) {}
    @GetMapping("/current/points/history")
    public ApiResponse<LedgerHistory> pointHistory(@RequestParam(required = false) String account,
            @RequestParam(required = false) PointLedgerService.Kind kind, @RequestParam(defaultValue = "1") int page,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        var member = access.require(MemberRole.OWNER);
        var history = pointLedger.history(member.tenantId(), account, kind, page, from, to);
        return ApiResponse.ok(new LedgerHistory(history.records().stream().map(LedgerRow::from).toList(),
                history.accounts(), history.page(), history.hasMore(), history.netConsumed()));
    }
    public record ClientRequest(String name) {}
    public record AssignRequest(String clientSpaceId) {}
    @PostMapping("/current/clients") public ApiResponse<?> createClient(@RequestBody ClientRequest body) {return ApiResponse.ok(Map.of("id",clients.save(null,body.name())));}
    @PutMapping("/current/clients/{id}") public ApiResponse<?> updateClient(@PathVariable String id,@RequestBody ClientRequest body) {return ApiResponse.ok(Map.of("id",clients.save(id,body.name())));}
    @DeleteMapping("/current/clients/{id}") public ApiResponse<?> deleteClient(@PathVariable String id) {clients.delete(id);return ApiResponse.ok(null);}
    @PutMapping("/current/accounts/{id}/client") public ApiResponse<?> assignClient(@PathVariable String id,@RequestBody AssignRequest body) {clients.assign(id,body.clientSpaceId());return ApiResponse.ok(null);}
}
