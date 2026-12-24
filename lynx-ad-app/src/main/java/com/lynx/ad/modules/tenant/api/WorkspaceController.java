package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.tenant.application.*;
import com.lynx.ad.modules.billing.application.PointLedgerService;
import com.lynx.ad.modules.billing.application.PointWalletService;
import com.lynx.ad.modules.identity.application.CrossTeamAccountHandoff;
import java.time.LocalDate;
import java.util.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenant/workspaces")
public class WorkspaceController {
    private final WorkspaceQueryService service;private final WorkspaceAccess access;private final PointWalletService points;private final ClientSpaceService clients;
    private final WorkspaceTeamService team;
    private final WorkspaceTeamJoinService join;
    private final PointLedgerService pointLedger;
    @org.springframework.beans.factory.annotation.Autowired private WorkspaceOwnerTransferService ownership;
    @org.springframework.beans.factory.annotation.Autowired private com.lynx.ad.modules.identity.application.AccountBindingRegistry bindings;
    @org.springframework.beans.factory.annotation.Autowired private CrossTeamAccountHandoff crossTeam;
    public WorkspaceController(WorkspaceQueryService service, WorkspaceAccess access, PointWalletService points,
                               ClientSpaceService clients, WorkspaceTeamService team, WorkspaceTeamJoinService join,
                               PointLedgerService pointLedger) {
        this.service = service;
        this.access = access;
        this.points = points;
        this.clients = clients;
        this.team = team;
        this.join = join;
        this.pointLedger = pointLedger;
    }
    @GetMapping public ApiResponse<?> list(@RequestParam(name="switchDetails",defaultValue="false") boolean switchDetails) {
        String user=TenantContext.userId().value();
        return ApiResponse.ok(switchDetails?service.switchOptions(user):service.list(user));
    }
    @PostMapping("/{id}/switch") public ApiResponse<?> switchTo(@PathVariable String id) {return ApiResponse.ok(service.switchTo(id,TenantContext.userId().value()));}
    @GetMapping("/current") public ApiResponse<?> current() {return ApiResponse.ok(service.overview());}
    @GetMapping("/current/accounts") public ApiResponse<?> accounts(@RequestParam(required=false) UUID closure) {
        return ApiResponse.ok(closure==null ? service.bindings() : service.closureBindings(closure));
    }
    @GetMapping("/current/accounts/{id}/plans")
    public ApiResponse<WorkspaceQueryService.AccountPlans> accountPlans(@PathVariable String id, @RequestParam(defaultValue="1") int page) {
        return ApiResponse.ok(service.accountPlans(id,page));
    }
    @GetMapping("/current/accounts/handoff-recipients") public ApiResponse<?> handoffRecipients() {return ApiResponse.ok(service.handoffRecipients());}
    @GetMapping("/current/points") public ApiResponse<?> ledger(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        var member=access.require(MemberRole.OWNER,MemberRole.FINANCE);return ApiResponse.ok(points.ledger(member.tenantId(),page,pageSize));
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
        var member = access.require(MemberRole.OWNER, MemberRole.FINANCE);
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
    public record ChangeMember(MemberRole role, Boolean active, List<MemberRole> roles) {}
    public record JoinPhone(String phone, MemberRole role) {}
    public record JoinCode(String phone, MemberRole role, String code) {}
    public record Recipient(String membershipId) {}
    public record CrossTeamRequest(UUID receivingTeamId) {}
    public record TransferCode(String code) {}
    @GetMapping("/current/team") public ApiResponse<?> team() { return ApiResponse.ok(team.list()); }
    @GetMapping("/current/team/directory") public org.springframework.http.ResponseEntity<ApiResponse<WorkspaceTeamService.Directory>> directory() {
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(ApiResponse.ok(team.directory()));
    }
    @PostMapping("/current/team/leave") public ApiResponse<?> leave() { team.leave(); return ApiResponse.ok(null); }
    @GetMapping("/current/team/ownership") public ApiResponse<?> pendingOwnership() { return ApiResponse.ok(ownership.pending()); }
    @PostMapping("/current/team/ownership") public ApiResponse<?> ownershipCode(@RequestBody Recipient body) {
        return ApiResponse.ok(Map.of("id",ownership.send(body.membershipId())));
    }
    @PostMapping("/current/team/ownership/{id}/confirm") public ApiResponse<?> confirmOwnership(@PathVariable String id,@RequestBody TransferCode body) {
        ownership.confirm(id,body.code()); return ApiResponse.ok(null);
    }
    @PostMapping("/current/team/ownership/{id}/accept") public ApiResponse<?> acceptOwnership(@PathVariable String id) {
        ownership.accept(id); return ApiResponse.ok(null);
    }
    @DeleteMapping("/current/team/ownership/{id}") public ApiResponse<?> cancelOwnership(@PathVariable String id) {
        ownership.cancel(id); return ApiResponse.ok(null);
    }
    public record StopAccount(long bindingVersion) {}
    @PostMapping("/current/accounts/{id}/stop")
    public ApiResponse<?> stopAccount(@PathVariable String id, @RequestBody StopAccount body) {
        team.stopAccount(id, body.bindingVersion());
        return ApiResponse.ok(null);
    }
    @PostMapping("/current/accounts/{id}/handoff") public ApiResponse<?> handoff(@PathVariable String id,@RequestBody Recipient body) {
        var member=access.current();
        return ApiResponse.ok(bindings.requestHandoff(member.tenantId(),id,member.userId(),body.membershipId()));
    }
    @GetMapping("/current/cross-team-handoffs") public ApiResponse<?> crossTeamHandoffs() {return ApiResponse.ok(crossTeam.list());}
    @PostMapping("/current/accounts/{id}/cross-team-handoff")
    public ApiResponse<?> requestCrossTeam(@PathVariable UUID id,@RequestBody CrossTeamRequest body) {
        return ApiResponse.ok(Map.of("id",crossTeam.request(id,body.receivingTeamId())));
    }
    @PostMapping("/current/cross-team-handoffs/{id}/source-confirm")
    public ApiResponse<?> confirmCrossTeam(@PathVariable UUID id){crossTeam.confirmSource(id);return ApiResponse.ok(null);}
    @PostMapping("/current/cross-team-handoffs/{id}/accept")
    public ApiResponse<?> acceptCrossTeam(@PathVariable UUID id,@RequestBody Recipient body){
        crossTeam.accept(id,body.membershipId());return ApiResponse.ok(null);
    }
    @DeleteMapping("/current/cross-team-handoffs/{id}")
    public ApiResponse<?> cancelCrossTeam(@PathVariable UUID id){crossTeam.cancel(id);return ApiResponse.ok(null);}
    @PostMapping("/current/team/join-codes") public ApiResponse<?> sendJoinCode(@RequestBody JoinPhone body) {
        return ApiResponse.ok(join.send(new com.lynx.ad.common.domain.PhoneNumber(body.phone()),body.role()));
    }
    @PostMapping("/current/team/join-codes/{id}/join") public ApiResponse<?> join(@PathVariable String id,@RequestBody JoinCode body) {
        return ApiResponse.ok(Map.of("membershipId",join.join(id,new com.lynx.ad.common.domain.PhoneNumber(body.phone()),body.role(),body.code())));
    }
    @DeleteMapping("/current/team/join-codes/{id}") public ApiResponse<?> cancelJoin(@PathVariable String id) {
        join.cancel(id);
        return ApiResponse.ok(null);
    }
    @RequestMapping(value={"/current/team/invitations","/current/team/invitations/**"})
    public ApiResponse<?> retiredInvitation() {
        throw new com.lynx.ad.common.exception.BizException(1911,"旧邀请已停用，请使用团队加入验证码");
    }
    @DeleteMapping("/current/team/members/{id}") public ApiResponse<?> removeMember(@PathVariable String id) { team.remove(id); return ApiResponse.ok(null); }
    @PutMapping("/current/team/members/{id}") public ApiResponse<?> member(@PathVariable String id,@RequestBody ChangeMember body) {
        if (body.roles() == null) team.update(id,body.role(),body.active());
        else team.updateRoles(id,body.roles(),body.active());
        return ApiResponse.ok(null);
    }
}
