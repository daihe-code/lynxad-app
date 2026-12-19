package com.lynx.ad.common.security;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import jakarta.servlet.http.*;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

/** Revalidates membership on every request, including when a JWT still has its old role. */
@Component
public class WorkspaceRequestGuard implements HandlerInterceptor,WebMvcConfigurer {
    private final WorkspaceAccess access;
    private com.lynx.ad.modules.billing.application.EntitlementQueryService entitlements;
    @org.springframework.beans.factory.annotation.Autowired
    public void entitlements(com.lynx.ad.modules.billing.application.EntitlementQueryService service) { entitlements=service; }
    public WorkspaceRequestGuard(WorkspaceAccess access) {this.access=access;}
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/**","/plans","/plans/**","/oauth/accounts","/products/select","/creatives/**");
    }
    @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
        if(TenantContext.current().isEmpty())return true;
        var principal=TenantContext.require();
        if(principal.sysRole()!=SysRole.USER)return true; // Platform admin APIs retain their separate authorization checks.
        if(access.revoked(principal.sessionId().orElse(null)))throw new BizException(401,"登录已退出，请重新登录");
        if(TenantContext.tenantId().isEmpty())return true;
        String path=org.springframework.web.util.UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if(path.startsWith("/api/v1/tenant/workspaces")||path.equals("/api/v1/tenant/auth/logout"))return true;
        if(WorkspaceAftercareRoutes.allows(request)&&access.isStoppingOwner(principal.tenantId().get().value(),principal.userId().value()))return true;
        var member=access.current();
        TenantContext.set(principal.withMemberRole(member.role()));
        if (entitlements!=null && requiresPaid(request.getMethod(),path)) entitlements.requirePaid(TenantContext.requireTenantId());
        if(path.startsWith("/api/v1/billing")) {
            if("GET".equals(request.getMethod())&&Set.of("/api/v1/billing/contracts","/api/v1/billing/contracts/catalog",
                    "/api/v1/billing/subscription").contains(path))return true;
            if ("GET".equals(request.getMethod()) && path.equals("/api/v1/billing/points/generation-access")
                    && (member.role() == MemberRole.MEMBER || member.role() == MemberRole.OPERATOR || member.role() == MemberRole.ADMIN)) return true;
            if(!member.roles().contains(MemberRole.OWNER)&&!member.roles().contains(MemberRole.FINANCE))throw new BizException(403,"没有财务权限");
            if(member.role()!=MemberRole.OWNER&&!"GET".equals(request.getMethod()))throw new BizException(403,"财务成员只能查看账务");
        } else if(path.startsWith("/api/v1/tenant/members")) {
            if(member.role()!=MemberRole.OWNER)throw new BizException(403,"没有成员管理权限");
        } else if(!path.startsWith("/api/v1/tenant/")&&member.role()!=MemberRole.OWNER) {
            boolean planList=path.equals("/api/v1/delivery/plans")||path.equals("/plans");
            boolean planRead="GET".equals(request.getMethod())&&(planList
                    ||path.matches("/api/v1/delivery/plans/[^/]+")
                    ||path.matches("/api/v1/delivery/plans/[^/]+/(optimization/(details|rules)|insights/data)")
                    ||path.equals("/api/v1/delivery/plans/statistics/trend")
                    ||path.matches("/api/v1/delivery/creation/[^/]+")
                    ||path.equals("/api/v1/identity/oauth/accounts")||path.equals("/oauth/accounts"));
            boolean accountRead=path.equals("/api/v1/identity/oauth/accounts")||path.equals("/oauth/accounts");
            if(planRead && (member.roles().contains(MemberRole.VIEWER) || (member.role()==MemberRole.ADMIN && !accountRead))) {
                TenantContext.set(principal.withMemberRole(MemberRole.VIEWER));
                return true;
            }
            if(member.role()!=MemberRole.MEMBER&&member.role()!=MemberRole.OPERATOR&&member.role()!=MemberRole.ADMIN)throw new BizException(403,"当前成员没有业务资源权限");
            if(path.startsWith("/api/v1/identity/accounts/")) {
                String bindingId=path.substring("/api/v1/identity/accounts/".length()).split("/",2)[0];
                access.requireReadableBinding(member.tenantId(),bindingId);
            }
            if(path.startsWith("/api/v1/identity/")||path.equals("/oauth/accounts")||planList
                    ||path.startsWith("/api/v1/delivery/plans/")||path.startsWith("/plans/")
                    ||path.equals("/api/v1/creative/video-remakes")||path.startsWith("/api/v1/creative/video-remakes/")
                    ||path.startsWith("/api/v1/delivery/creation/")||path.equals("/api/v1/delivery/creation"))return true;
            // Legacy tenant-wide surfaces stay closed when they cannot isolate the responsible operator.
            if(!access.ownsBusinessScope(member))throw new BizException(403,"当前成员没有这些业务资源的访问权限");
        }
        return true;
    }

    static boolean requiresPaid(String method,String path) {
        if ("GET".equals(method)) return path.equals("/api/v1/identity/oauth/url")
                || path.equals("/api/v1/delivery/creation/products/suggestions");
        if ("HEAD".equals(method) || "OPTIONS".equals(method)) return false;
        if (path.startsWith("/api/v1/identity/oauth/")) return !path.equals("/api/v1/identity/oauth/callback");
        if (path.matches("/api/v1/identity/accounts/[^/]+/refresh")) return true;
        if (path.startsWith("/api/v1/catalog/") || path.equals("/products/select")) return true;
        if (path.equals("/plans") || path.startsWith("/plans/") || path.startsWith("/api/v1/delivery/")
                || path.startsWith("/api/v1/creative/") || path.startsWith("/creatives/")
                || path.startsWith("/api/v1/optimization/") || path.startsWith("/api/v1/agentops/")) {
            // A local monitoring stop and receipt lookups remain possible without a paid service.
            return !("POST".equals(method) && (path.matches("/api/v1/delivery/plans(?:/[^/]+)?/(sync|sync-detail|audit-refresh)")
                    || path.matches("/api/v1/delivery/plans/[^/]+/optimization/rules/pause(?:/intent)?")
                    || path.matches("/api/v1/delivery/creation/[^/]+/(reconcile|materials/[^/]+/sync/reconcile)")
                    || path.matches("/api/v1/creative/assets/[^/]+/sync/reconcile")
                    || path.matches("/api/v1/optimization/history/[^/]+/(recheck|acknowledge)")));
        }
        return false;
    }
}
