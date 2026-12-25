package com.lynx.ad.common.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

/** A stopped-workspace JWT may be used only to recover its receipt or finish global self-closure. */
final class WorkspaceAftercareRoutes {
    private WorkspaceAftercareRoutes() {}
    static boolean allows(HttpServletRequest request) {
        return selfClosure(request);
    }
    static boolean selfClosure(HttpServletRequest request) {
        String path=UrlPathHelper.defaultInstance.getPathWithinApplication(request),method=request.getMethod();
        String closure="/api/v1/tenant/account/closure";
        if("GET".equals(method))return path.equals(closure+"-preview")||path.equals(closure+"/current");
        return "POST".equals(method)&&(path.equals(closure+"/start")||path.equals(closure+"/send")
                ||path.matches(closure+"/[0-9a-f-]{36}/(?:submit|cancel)"));
    }
}
