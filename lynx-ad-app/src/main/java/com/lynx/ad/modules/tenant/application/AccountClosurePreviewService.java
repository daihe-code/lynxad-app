package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** A snapshot of the authenticated user's account relationships; never starts a closure request. */
@Service
public class AccountClosurePreviewService {
    private final JdbcTemplate jdbc;
    public AccountClosurePreviewService(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public enum Kind { PERSONAL, TEAM_OWNER, JOINED_TEAM }
    public record PersonalBilling(String planCode, Instant periodEnd, boolean effective, BigDecimal availablePoints, BigDecimal frozenPoints) {
        @com.fasterxml.jackson.annotation.JsonProperty("planName")
        public String planName() {
            if (planCode == null) return null;
            try { return PlanCode.valueOf(planCode).displayName(); }
            catch (IllegalArgumentException unknown) { return null; }
        }
    }
    public record ServiceImpact(String tenantId, String name, Kind kind, String tenantStatus, String role, String membershipStatus,
                                int ownBindings, Integer activeColleagues, boolean requiresOwnerDisposition, PersonalBilling personalBilling) {}
    public record Preview(String maskedPhone, List<ServiceImpact> services, int detachedBindings,
                          boolean automaticallyPausesAds, String scopeRevision, Instant recentSmsLoginUntil) {}

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Preview preview() {
        var principal=TenantContext.require();
        if (principal.sysRole()!=SysRole.USER) throw new BizException(403,"仅本人可查看账号注销范围");
        String user=principal.userId().value();
        String phone=jdbc.query("SELECT phone FROM sys_user WHERE id=? AND status='ACTIVE'",(r,i)->r.getString(1),user)
                .stream().findFirst().orElseThrow(()->new BizException(401,"账号身份不可用"));
        Instant now=Instant.now();
        // The current schema has no dedicated tenant kind; the same recorded member history as ownership transfer distinguishes teams.
        var services=jdbc.query("""
                SELECT t.id,t.name,t.status AS tenant_status,m.member_role,m.status AS member_status,
                  CASE WHEN m.member_role<>'OWNER' THEN 'JOINED_TEAM'
                       WHEN t.workspace_kind='TEAM' OR EXISTS (SELECT 1 FROM tenant_member h WHERE h.tenant_id=m.tenant_id AND h.user_id<>m.user_id AND h.member_role<>'OWNER') THEN 'TEAM_OWNER'
                       ELSE 'PERSONAL' END AS scope_kind,
                  (SELECT COUNT(*) FROM ad_account_binding b WHERE b.tenant_id=m.tenant_id AND b.bound_user_id=m.user_id AND b.status<>'RELEASED') AS own_bindings,
                  (SELECT COUNT(*) FROM tenant_member c JOIN sys_user cu ON cu.id=c.user_id AND cu.status='ACTIVE'
                   WHERE c.tenant_id=m.tenant_id AND c.user_id<>m.user_id AND c.status='ACTIVE') AS active_colleagues
                FROM tenant_member m JOIN sys_tenant t ON t.id=m.tenant_id
                WHERE m.user_id=? AND m.status IN ('ACTIVE','DISABLED')
                ORDER BY m.created_at,t.id
                """,(r,i)->{
            var kind=Kind.valueOf(r.getString("scope_kind"));
            String status=r.getString("tenant_status");
            boolean ownerDisposition=kind==Kind.TEAM_OWNER && !List.of("TERMINATED","DELETED").contains(status);
            return new ServiceImpact(r.getString("id"),r.getString("name"),kind,status,r.getString("member_role"),r.getString("member_status"),
                    r.getInt("own_bindings"),kind==Kind.TEAM_OWNER?r.getInt("active_colleagues"):null,ownerDisposition,null);
        },user);
        var result=new ArrayList<ServiceImpact>();
        for (var service:services) {
            if (service.kind()!=Kind.PERSONAL) { result.add(service); continue; }
            var billing=personalBilling(service.tenantId(),now);
            result.add(new ServiceImpact(service.tenantId(),service.name(),service.kind(),service.tenantStatus(),service.role(),service.membershipStatus(),
                    service.ownBindings(),service.activeColleagues(),service.requiresOwnerDisposition(),billing));
        }
        // List only a count for retired relationships; do not disclose team information after departure.
        int detached=jdbc.queryForObject("""
                SELECT COUNT(*) FROM ad_account_binding b WHERE b.bound_user_id=? AND b.status<>'RELEASED'
                  AND NOT EXISTS (SELECT 1 FROM tenant_member m WHERE m.tenant_id=b.tenant_id AND m.user_id=b.bound_user_id AND m.status IN ('ACTIVE','DISABLED'))
                """,Integer.class,user);
        return new Preview(AuthCommandService.maskPhone(phone),List.copyOf(result),detached,false,
                AccountClosureService.scopeRevision(jdbc,user),AccountClosureService.availableSmsLoginUntil(jdbc,principal,now));
    }

    private PersonalBilling personalBilling(String tenant,Instant now) {
        return jdbc.query("""
                SELECT s.plan_code,s.status,s.period_end,w.available,w.debt,w.frozen
                FROM sys_tenant t LEFT JOIN billing_subscription s ON s.tenant_id=t.id
                  LEFT JOIN point_wallet w ON w.tenant_id=t.id WHERE t.id=?
                """,(r,i)->{
            String code=r.getString("plan_code");
            Timestamp end=r.getTimestamp("period_end");
            BigDecimal available=r.getBigDecimal("available"), debt=r.getBigDecimal("debt"), frozen=r.getBigDecimal("frozen");
            if (code==null && (available==null||available.signum()==0) && (debt==null||debt.signum()==0) && (frozen==null||frozen.signum()==0)) return null;
            Instant periodEnd=end==null?null:end.toInstant();
            boolean effective=periodEnd!=null && now.isBefore(periodEnd) && List.of("ACTIVE","PENDING_DOWNGRADE").contains(r.getString("status"));
            return new PersonalBilling(code,periodEnd,effective,available==null?null:available.subtract(debt==null?BigDecimal.ZERO:debt),frozen);
        },tenant).stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }
}
