package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.billing.application.*;
import com.lynx.ad.modules.tenant.api.dto.LoginResponse;
import com.lynx.ad.modules.tenant.domain.port.UserRepository;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.modules.delivery.application.PlanStatisticsService;
import com.lynx.ad.modules.delivery.domain.model.PlanStatisticsRange;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkspaceQueryService {
    private final JdbcTemplate jdbc; private final WorkspaceAccess access; private final WorkspaceFoundation foundation;
    private final UserRepository users; private final JwtService jwt; private final LynxAdProperties properties;
    private final EntitlementQueryService entitlements; private final PointWalletService points;
    @org.springframework.beans.factory.annotation.Autowired private WorkspacePointOrders pointOrders;
    @org.springframework.beans.factory.annotation.Autowired private WorkspaceTeamIdentity teams;
    @org.springframework.beans.factory.annotation.Autowired private com.lynx.ad.modules.identity.application.AccountBindingRegistry bindingRegistry;
    public WorkspaceQueryService(JdbcTemplate jdbc,WorkspaceAccess access,WorkspaceFoundation foundation,UserRepository users,JwtService jwt,LynxAdProperties properties,EntitlementQueryService entitlements,PointWalletService points) {
        this.jdbc=jdbc;this.access=access;this.foundation=foundation;this.users=users;this.jwt=jwt;this.properties=properties;this.entitlements=entitlements;this.points=points;
    }
    public record Workspace(String tenantId,String name,String membershipId,String role) {}
    public List<Workspace> list(String user) {
        return jdbc.query("SELECT t.id,t.name,m.membership_id,m.member_role FROM sys_tenant t JOIN tenant_member m ON m.tenant_id=t.id JOIN sys_user u ON u.id=m.user_id WHERE m.user_id=? AND m.status='ACTIVE' AND t.status='ACTIVE' AND u.status='ACTIVE' ORDER BY m.created_at,t.id",(r,i)->new Workspace(r.getString("id"),r.getString("name"),r.getString("membership_id"),r.getString("member_role")),user);
    }
    public record SwitchOption(String tenantId,String name,String membershipId,String role,
                               boolean isTeam,String displayPlanName,int memberLimit,int accountLimit) {}
    @Transactional(readOnly = true)
    public List<SwitchOption> switchOptions(String user) {
        return list(user).stream().map(space -> {
            boolean isTeam=teams.isTeam(space.tenantId());
            var plan=entitlements.workspacePlan(new TenantId(space.tenantId()));
            return new SwitchOption(space.tenantId(),space.name(),space.membershipId(),space.role(),
                    isTeam,plan.displayName(),isTeam?plan.childAccountLimit()+1:1,plan.accountLimit());
        }).toList();
    }
    public LoginResponse switchTo(String tenant,String user) {
        var member=access.member(tenant,user);
        var person=users.findById(new UserId(user)).orElseThrow(()->new BizException(401,"未登录"));
        return new LoginResponse(jwt.issueForUser(person,Optional.of(new TenantId(tenant)),member.role()),properties.getJwt().getTtlSec(),false,properties.isDemoMode());
    }
    @Transactional
    public Map<String,Object> overview() {
        var member=access.current();String tenant=member.tenantId();foundation.ensure(tenant);
        var result=new LinkedHashMap<String,Object>();
        result.put("tenantId",tenant);result.put("membershipId",member.id());result.put("role",member.role());
        result.put("name",jdbc.queryForObject("SELECT name FROM sys_tenant WHERE id=?",String.class,tenant));
        result.put("isTeam",teams.isTeam(tenant));
        result.put("accountLimit",entitlements.adAccountLimit(new TenantId(tenant)));
        result.put("accountsUsed",bindingRegistry==null?jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE tenant_id=? AND status IN ('ACTIVE','REVIEW_REQUIRED','MEMBER_SUSPENDED','RELEASING','HANDOFF_PENDING')",Integer.class,tenant):bindingRegistry.releaseAndCount(tenant));
        result.put("clientSpaces",jdbc.queryForList("SELECT id,name,is_default FROM client_space WHERE tenant_id=? ORDER BY is_default DESC,name",tenant));
        if(member.role()==MemberRole.OWNER||member.roles().contains(MemberRole.FINANCE)) {
            if (pointOrders != null) pointOrders.ensureCurrentGrant(tenant);
            result.put("wallet",points.balance(tenant));
        } else {
            // Shared balance only; no wallet batches, purchases or financial actions.
            result.put("availablePoints",points.balance(tenant).available());
        }
        return result;
    }
    private static final com.fasterxml.jackson.databind.ObjectMapper CATALOG = new com.fasterxml.jackson.databind.ObjectMapper();

    // Only return the matching role, never the access path or the rest of the discovery catalogue.
    static String accountRole(String catalog, String advertiser) {
        if (catalog == null || advertiser == null) return null;
        try {
            var entries = CATALOG.readTree(catalog);
            if (entries != null && entries.isArray()) for (var entry : entries)
                if (advertiser.equals(entry.path("advertiserId").asText()))
                    return entry.path("accountRole").asText(null);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // Old authorizations without usable metadata remain visible.
        }
        return null;
    }

    public List<Map<String,Object>> closureBindings(UUID requestId) {
        var actor=access.require(MemberRole.OWNER,MemberRole.ADMIN);
        String holder=jdbc.queryForList("""
                SELECT c.user_id FROM account_closure_notice n JOIN account_closure c ON n.request_id=c.id
                WHERE n.tenant_id=? AND n.recipient_user_id=? AND n.request_id=?
                """,String.class,actor.tenantId(),actor.userId(),requestId.toString())
                .stream().findFirst().orElseThrow(()->new BizException(403,"无权查看该通知的关联账户"));
        return bindings().stream().filter(b->holder.equals(b.get("bound_user_id"))).toList();
    }

    public List<Map<String,Object>> bindings() {
        var m=access.current();boolean governance=m.role()==MemberRole.OWNER||m.role()==MemberRole.ADMIN;
        var rows = jdbc.queryForList("""
                SELECT b.id,b.bound_user_id,b.client_space_id,b.status,b.binding_version,b.reusable_at,b.handoff_membership_id,
                (SELECT s.catalog_json FROM oauth_authorization_session s
                    WHERE s.tenant_id=a.tenant_id AND s.grant_id=a.grant_id
                    ORDER BY s.created_at DESC,s.id DESC LIMIT 1) AS discovery_catalog,
                a.platform,a.advertiser_id,a.account_name,a.status AS authorization_status,a.authorized_at,
                CASE WHEN a.refresh_expires_at <= CURRENT_TIMESTAMP THEN 1 ELSE 0 END AS grant_expired,
                CASE WHEN EXISTS (SELECT 1 FROM sys_user u WHERE u.id=b.bound_user_id AND u.status='DELETED')
                    THEN 1 ELSE 0 END AS holder_deleted,
                (SELECT COUNT(*) FROM account_grant_path p WHERE p.binding_id=b.id) AS authorization_paths,
                (SELECT COUNT(*) FROM workspace_cross_team_handoff h WHERE h.source_binding_id=b.id
                    AND h.source_tenant_id=b.tenant_id AND h.status='PROTECTED') AS cross_team_pending
                FROM ad_account_binding b JOIN oauth_account a ON a.id=b.id AND a.tenant_id=b.tenant_id WHERE b.tenant_id=?
                """+(governance?"":" AND (b.bound_user_id=? OR b.handoff_membership_id=?)")+" ORDER BY a.authorized_at DESC,b.id",governance?new Object[]{m.tenantId()}:new Object[]{m.tenantId(),m.userId(),m.id()});
        for (var row : rows) {
            var catalog = row.remove("discovery_catalog");
            row.put("account_role",accountRole(Objects.toString(catalog,null),Objects.toString(row.get("advertiser_id"),null)));
        }
        if (!m.equals(access.current())) throw new BizException(403,"团队权限已变化，请重新查询");
        return rows;
    }
    @org.springframework.beans.factory.annotation.Autowired private PlanStatisticsService statistics;

    public record AccountPlan(String planId, String qcPlanId, String name, String status, String qcStatus,
                              Instant createdAt, BigDecimal budget, BigDecimal todayCost) {}
    public record AccountPlans(List<AccountPlan> records, long total, Instant fetchedAt) {}

    /** A local, read-only projection: viewing another member's plans grants no delivery credentials or actions. */
    public AccountPlans accountPlans(String account, int page) {
        if (page < 1) throw new BizException(400,"页码必须为正数");
        var actor=access.require(MemberRole.OWNER,MemberRole.ADMIN,MemberRole.MEMBER,MemberRole.OPERATOR);
        String tenant=actor.tenantId();
        var binding=access.requireAccountSummary(actor,account);
        String scope="""
                 FROM ad_plan p JOIN ad_account_binding b ON b.tenant_id=p.tenant_id AND b.id=p.oauth_account_id
                 WHERE p.tenant_id=? AND b.id=? AND b.binding_version=? AND b.status<>'RELEASED'
                """;
        long total=jdbc.queryForObject("SELECT COUNT(*)"+scope,Long.class,tenant,account,binding.version());
        var today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        var snapshot = total == 0 ? null : statistics.accountSummaryArchive(
                new TenantId(tenant), account, new PlanStatisticsRange(today, today)).snapshot();
        var records=jdbc.query("SELECT p.id,p.qc_plan_id,p.name,p.status,p.qc_status,p.created_at,p.budget"+scope+
                " ORDER BY p.created_at DESC,p.id DESC LIMIT 20 OFFSET ?",
                (r,i)-> {
                    String qcId = r.getString("qc_plan_id");
                    var metrics = snapshot == null || qcId == null ? null : snapshot.plans().get(qcId);
                    return new AccountPlan(r.getString("id"), qcId, r.getString("name"), r.getString("status"),
                            r.getString("qc_status"), r.getTimestamp("created_at").toInstant(),
                            r.getBigDecimal("budget"), metrics == null ? null : metrics.cost());
                },tenant,account,binding.version(),(page-1L)*20);
        if (!actor.equals(access.current()) || !binding.equals(access.requireAccountSummary(actor, account)))
            throw new BizException(403,"账户权限已变化，请重新查询");
        // Audit successful supervisory opens only. Paging does not start a new viewing session.
        if (page == 1 && !actor.userId().equals(binding.boundUserId())) {
            jdbc.update("INSERT INTO workspace_team_event(id,tenant_id,actor_user_id,target_id,event_type) VALUES(?,?,?,?,?)",
                    UUID.randomUUID().toString(),tenant,actor.userId(),account,"VIEW_TEAM_PLANS");
        }
        return new AccountPlans(records,total,snapshot == null ? null : snapshot.fetchedAt());
    }

    public List<Map<String,Object>> handoffRecipients() {
        var m=access.require(MemberRole.OWNER,MemberRole.ADMIN,MemberRole.MEMBER,MemberRole.OPERATOR);
        return jdbc.queryForList("""
                SELECT m.membership_id,m.user_id,CONCAT(SUBSTRING(u.phone,1,3),'****',SUBSTRING(u.phone,8,4)) AS phone,
                COALESCE(p.nickname,'') AS nickname FROM tenant_member m
                JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE' LEFT JOIN user_profile p ON p.user_id=u.id
                WHERE m.tenant_id=? AND m.status='ACTIVE' AND m.member_role IN ('OWNER','ADMIN','MEMBER','OPERATOR')
                ORDER BY m.created_at,m.membership_id
                """,m.tenantId());
    }
}
