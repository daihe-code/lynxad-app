package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.billing.application.EntitlementQueryService;
import com.lynx.ad.modules.billing.application.PointLedgerService;
import com.lynx.ad.modules.tenant.domain.port.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkspaceTeamService {
    private final JdbcTemplate jdbc;
    private final WorkspaceAccess access;
    private final EntitlementQueryService limits;
    private final PointLedgerService pointLedger;

    public WorkspaceTeamService(JdbcTemplate jdbc, WorkspaceAccess access, EntitlementQueryService limits, UserRepository users,
                                PointLedgerService pointLedger) {
        this.jdbc = jdbc;
        this.access = access;
        this.limits = limits;
        this.pointLedger = pointLedger;
    }

    public record Child(String id, String phone, String role, String status, Instant expiresAt, List<MemberRole> roles,
                        String userId, String netConsumed) {
        public Child(String id, String phone, String role, String status, Instant expiresAt, List<MemberRole> roles) {
            this(id, phone, role, status, expiresAt, roles, null, null);
        }
    }
    public record Team(int used, int limit, List<Child> members, List<Child> invites) {}
    public record DirectoryMember(String id,String userId,String phone,String nickname,String avatarUrl,String role,
                                  String status,List<MemberRole> roles) {}
    public record Directory(int used,int limit,List<DirectoryMember> members) {}

    /** Read-only roster, separate from the existing management list and its mutation permissions. */
    public Directory directory() {
        var manager = access.require(MemberRole.OWNER, MemberRole.ADMIN);
        String tenant = manager.tenantId();
        var members = jdbc.query("""
                SELECT m.membership_id,m.user_id,u.phone,p.nickname,p.avatar_url,m.member_role,m.status,m.child_roles
                FROM tenant_member m JOIN sys_user u ON u.id=m.user_id
                LEFT JOIN user_profile p ON p.user_id=m.user_id
                WHERE m.tenant_id=? AND m.status IN ('ACTIVE','DISABLED') AND u.status<>'DELETED'
                ORDER BY CASE WHEN m.member_role='OWNER' THEN 0 ELSE 1 END,m.created_at,m.membership_id
                """, (r,i) -> new DirectoryMember(r.getString(1),r.getString(2),mask(r.getString(3)),
                        r.getString(4),r.getString(5),r.getString(6),r.getString(7),
                        readRoles(r.getString(8),r.getString(6))), tenant);
        var scoped = new Directory(used(tenant), limits.childAccountLimit(new TenantId(tenant)), members);
        if (!manager.equals(access.current())) throw new BizException(403,"团队权限已变化，请重新查询");
        return scoped;
    }

    private static String mask(String phone) {
        return phone != null && phone.matches("[0-9]{11}") ? phone.substring(0,3)+"****"+phone.substring(7) : null;
    }

    public Team list() {
        var manager = access.require(MemberRole.OWNER, MemberRole.ADMIN);
        String tenant = manager.tenantId();
        boolean owner = manager.role() == MemberRole.OWNER;
        var usage = owner ? pointLedger.netConsumptionByAccount(tenant) : java.util.Map.<String, String>of();
        return new Team(used(tenant), limits.childAccountLimit(new TenantId(tenant)),
                jdbc.query("SELECT m.membership_id,u.phone,m.member_role,m.status,m.child_roles,m.user_id FROM tenant_member m JOIN sys_user u ON u.id=m.user_id WHERE m.tenant_id=? AND m.status IN ('ACTIVE','DISABLED') AND "
                                + (owner ? "m.member_role<>'OWNER'" : "m.member_role='MEMBER'") + " ORDER BY m.created_at,m.membership_id",
                        (r,i) -> new Child(r.getString(1),r.getString(2),r.getString(3),r.getString(4),null,
                                readRoles(r.getString(5),r.getString(3)),owner ? r.getString(6) : null,owner ? usage.getOrDefault(r.getString(6), "0") : null),tenant),
                List.of());
    }


    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void update(String id, MemberRole role, Boolean active) {
        updateRoles(id, role == null ? null : List.of(role), active);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void updateRoles(String id, List<MemberRole> roles, Boolean active) {
        var manager = lockManager();
        if (roles == null && active == null) throw new BizException(1911,"请选择权限或账户状态");
        if (roles != null && manager.role() != MemberRole.OWNER) throw new BizException(403,"仅主账户可调整成员角色");
        var old = managedMember(manager,id);
        var selected = roles == null ? old.roles() : requireMemberRoles(roles, old.role());
        String status = active == null ? old.status() : active ? "ACTIVE" : "DISABLED";
        if (status.equals(old.status()) && selected.equals(old.roles())) return;
        if ("ACTIVE".equals(status) && !"ACTIVE".equals(old.status())) {
            if (!"ACTIVE".equals(jdbc.queryForObject("SELECT status FROM sys_user WHERE id=?",String.class,old.userId())))
                throw new BizException(1911,"该用户身份不可用，不能恢复");
            requireSeat(manager.tenantId());
        }
        if (roles == null) {
            jdbc.update("UPDATE tenant_member SET status=?,permission_version=permission_version+1 WHERE tenant_id=? AND membership_id=?",
                    status,manager.tenantId(),id);
        } else {
            jdbc.update("UPDATE tenant_member SET member_role=?,child_roles=?,status=?,permission_version=permission_version+1 WHERE tenant_id=? AND membership_id=?",
                    selected.getFirst().name(),fixedRole(selected.getFirst()) ? null : WorkspaceChildRoles.write(selected),status,manager.tenantId(),id);
        }
        if ("DISABLED".equals(status) && "ACTIVE".equals(old.status())) {
            // Keep the claim, provider and history intact. Restoring membership cannot revive an old grant.
            jdbc.update("UPDATE ad_account_binding SET status='MEMBER_SUSPENDED',binding_version=binding_version+1,updated_at=CURRENT_TIMESTAMP,requires_grant_after=CURRENT_TIMESTAMP WHERE tenant_id=? AND bound_user_id=? AND status='ACTIVE'",
                    manager.tenantId(),old.userId());
        } else if ("ACTIVE".equals(status) && "DISABLED".equals(old.status())) {
            // Do not accept sessions started before this membership was restored.
            jdbc.update("UPDATE ad_account_binding SET requires_grant_after=CURRENT_TIMESTAMP WHERE tenant_id=? AND bound_user_id=? AND requires_grant_after IS NOT NULL",
                    manager.tenantId(),old.userId());
        }
        event(manager,id,status.equals(old.status()) ? "UPDATE_MEMBER" : "ACTIVE".equals(status) ? "RESTORE_MEMBER" : "DISABLE_MEMBER");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void remove(String id) {
        var manager = lockManager();
        var target = managedMember(manager,id);
        if (!"DISABLED".equals(target.status())) throw new BizException(1911,"请先停用该成员");
        jdbc.update("UPDATE tenant_member SET status='REMOVED',permission_version=permission_version+1 WHERE tenant_id=? AND membership_id=?",manager.tenantId(),id);
        event(manager,id,"REMOVE_MEMBER");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void leave() {
        var actor = access.current();
        lock(actor.tenantId());
        var member = access.current();
        if (member.role() == MemberRole.OWNER) throw new BizException(1911,"请先完成所有权转让，再退出团队");
        jdbc.update("UPDATE tenant_member SET status='REMOVED',voluntarily_left_at=CURRENT_TIMESTAMP,permission_version=permission_version+1 WHERE tenant_id=? AND membership_id=? AND status='ACTIVE'",
                member.tenantId(),member.id());
        jdbc.update("UPDATE workspace_team_join_code SET status='REVOKED' WHERE tenant_id=? AND actor_membership_id=? AND status IN ('CREATED','SENT')",
                member.tenantId(),member.id());
        jdbc.update("UPDATE workspace_owner_transfer SET status='CANCELLED',code_hash=NULL WHERE tenant_id=? AND recipient_membership_id=? AND status IN ('SENDING','CHALLENGE','PENDING')",
                member.tenantId(),member.id());
        // Leave provider campaigns and already-accepted receipts alone; invalidate only local execution.
        jdbc.update("""
                UPDATE ad_account_binding SET status='MEMBER_SUSPENDED',binding_version=binding_version+1,
                  updated_at=CURRENT_TIMESTAMP,requires_grant_after=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND bound_user_id=? AND status='ACTIVE'
                """,member.tenantId(),member.userId());
        event(member,member.id(),"LEAVE_TEAM");
    }

    /** Stop only this local binding. Keep the platform grant, the slot and the current holder. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void stopAccount(String id, long expectedVersion) {
        var manager = lockManager();
        String tenant = manager.tenantId();
        String membership = jdbc.queryForList("""
                SELECT m.membership_id FROM ad_account_binding b JOIN tenant_member m
                    ON m.tenant_id=b.tenant_id AND m.user_id=b.bound_user_id
                WHERE b.tenant_id=? AND b.id=? AND m.status='ACTIVE'
                """, String.class, tenant, id).stream().findFirst()
                .orElseThrow(() -> new BizException(404, "未找到该团队的账户绑定"));
        var holder = managedMember(manager, membership);
        int changed = jdbc.update("""
                UPDATE ad_account_binding SET status='MEMBER_SUSPENDED',binding_version=binding_version+1,
                    updated_at=CURRENT_TIMESTAMP,requires_grant_after=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND id=? AND bound_user_id=? AND status='ACTIVE' AND binding_version=?
                """, tenant, id, holder.userId(), expectedVersion);
        if (changed == 1) {
            event(manager, id, "STOP_ACCOUNT_SERVICE");
            return;
        }
        if (jdbc.queryForObject("""
                SELECT COUNT(*) FROM ad_account_binding WHERE tenant_id=? AND id=? AND bound_user_id=?
                    AND status='MEMBER_SUSPENDED' AND binding_version=?
                """, Integer.class, tenant, id, holder.userId(), expectedVersion + 1) != 1)
            throw new BizException(409, "账户绑定已变化，请刷新后再操作");
    }

    private record ManagedMember(String userId, MemberRole role, String status, List<MemberRole> roles) {}

    private ManagedMember managedMember(WorkspaceAccess.Membership manager,String id) {
        var target = jdbc.query("""
                SELECT m.user_id,m.member_role,m.status,m.child_roles FROM tenant_member m
                WHERE m.tenant_id=? AND m.membership_id=? AND m.status IN ('ACTIVE','DISABLED') FOR UPDATE
                """, (r,i) -> new ManagedMember(r.getString(1),MemberRole.valueOf(r.getString(2)),r.getString(3),
                        readRoles(r.getString(4),r.getString(2))),manager.tenantId(),id)
                .stream().findFirst().orElseThrow(() -> new BizException(404,"子账户不存在"));
        if (target.userId().equals(manager.userId()) || target.role() == MemberRole.OWNER
                || (manager.role() == MemberRole.ADMIN && target.role() != MemberRole.MEMBER))
            throw new BizException(403,"无权管理该成员");
        return target;
    }

    private static boolean fixedRole(MemberRole role) { return role == MemberRole.ADMIN || role == MemberRole.MEMBER; }

    private static List<MemberRole> requireMemberRoles(List<MemberRole> roles, MemberRole current) {
        if (roles.size() == 1 && fixedRole(roles.getFirst())) return List.copyOf(roles);
        if (fixedRole(current)) throw new BizException(1911,"请选择管理员或协作成员");
        return WorkspaceChildRoles.require(roles);
    }

    private int used(String tenant) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND member_role<>'OWNER' AND status='ACTIVE'",Integer.class,tenant);
    }
    void requireSeat(String tenant) {
        if (used(tenant) >= limits.childAccountLimit(new TenantId(tenant))) throw quota();
    }
    WorkspaceAccess.Membership lockManager() {
        var manager = access.require(MemberRole.OWNER, MemberRole.ADMIN);
        lock(manager.tenantId());
        return access.require(MemberRole.OWNER, MemberRole.ADMIN);
    }
    void lock(String tenant) {
        if (jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,tenant).isEmpty()) throw invalid();
    }
    void event(WorkspaceAccess.Membership m, String id, String type) {
        jdbc.update("INSERT INTO workspace_team_event(id,tenant_id,actor_user_id,target_id,event_type) VALUES(?,?,?,?,?)",
                UUID.randomUUID().toString(),m.tenantId(),m.userId(),id,type);
    }
    private static List<MemberRole> readRoles(String stored, String primary) {
        return WorkspaceChildRoles.read(stored, MemberRole.valueOf(primary));
    }
    private static BizException quota() { return new BizException(1910,"子账户额度已满"); }
    private static BizException invalid() { return new BizException(1911,"工作空间已失效"); }
}
