package com.lynx.ad.common.security;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import jakarta.servlet.http.*;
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
        if(path.equals("/api/v1/tenant/auth/logout"))return true;
        if(WorkspaceAftercareRoutes.allows(request)&&access.isStoppingOwner(principal.tenantId().get().value(),principal.userId().value()))return true;
        var member=access.current();
        access.requirePersonal(member);
        TenantContext.set(principal.withMemberRole(member.role()));
        if (entitlements!=null) {
            String method=request.getMethod();
            if (requiresAuthorization(method,path)) entitlements.requireAuthorization(TenantContext.requireTenantId());
            else if (requiresPaid(method,path)) entitlements.requirePaid(TenantContext.requireTenantId());
        }
        return true;
    }

    static boolean requiresAuthorization(String method,String path) {
        if ("GET".equals(method)) return path.equals("/api/v1/identity/oauth/url");
        return "POST".equals(method) && (path.matches("/api/v1/identity/oauth/sessions/[^/]+/(bind|retry)")
                || path.equals("/api/v1/identity/oauth/accounts/mock-bind")
                || path.matches("/api/v1/identity/accounts/[^/]+/refresh"));
    }

    static boolean requiresPaid(String method,String path) {
        if ("GET".equals(method)) return path.equals("/api/v1/delivery/creation/products/suggestions")
                || path.matches("/api/v1/delivery/plans/[^/]+/(optimization|control-tasks)(/.*)?")
                || path.equals("/api/v1/optimization/statuses");
        if ("HEAD".equals(method) || "OPTIONS".equals(method)) return false;
        if (path.startsWith("/api/v1/identity/oauth/")) return !path.equals("/api/v1/identity/oauth/callback");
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
