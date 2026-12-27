package com.lynx.ad.modules.identity.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.domain.Ids.AccountId;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.identity.api.dto.AccountVo;
import com.lynx.ad.modules.identity.api.dto.OauthUrlResponse;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.modules.identity.application.OauthCallbackResult;
import com.lynx.ad.modules.identity.application.OauthCommandService;
import com.lynx.ad.modules.identity.application.OauthQueryService;
import com.lynx.ad.modules.identity.domain.model.Platform;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.view.RedirectView;

@RestController
public class IdentityOauthController {

    private final OauthCommandService commandService;
    private final OauthQueryService queryService;
    private final LynxAdProperties properties;
    @org.springframework.beans.factory.annotation.Autowired
    private com.lynx.ad.modules.tenant.application.WorkspaceAccess workspace;
    private void requireBinding(String id) { if(workspace!=null)workspace.requireReadableBinding(TenantContext.requireTenantId().value(),id); }
    @org.springframework.beans.factory.annotation.Autowired
    private com.lynx.ad.modules.identity.application.AccountBindingRegistry bindings;
    private void requireResponsible(String id) {
        if (bindings != null) bindings.requireRuleOperator(TenantContext.requireTenantId().value(),id,TenantContext.userId().value());
    }
    @org.springframework.beans.factory.annotation.Autowired
    private com.lynx.ad.modules.identity.application.LiveQianchuanAuthorizationService liveAuthorization;

    public IdentityOauthController(
            OauthCommandService commandService, OauthQueryService queryService, LynxAdProperties properties) {
        this.commandService = commandService;
        this.queryService = queryService;
        this.properties = properties;
    }

    @GetMapping("/api/v1/identity/oauth/url")
    public ApiResponse<OauthUrlResponse> authorizeUrl(@RequestParam(defaultValue = "QIANCHUAN") String platform,
            @RequestParam(defaultValue = "/campaigns") String returnPath,@RequestParam(required=false) String handoff) {
        if(handoff!=null) throw new com.lynx.ad.common.exception.BizException(1211,"仅可授权本人账户");
        if (properties.getOauth().getQianchuan().isLive()) {
            if (!"QIANCHUAN".equals(platform)) throw new com.lynx.ad.common.exception.BizException(1204, "该广告平台授权尚未开放");
            return ApiResponse.ok(liveAuthorization.start(TenantContext.requireTenantId(), TenantContext.userId(), returnPath));
        }
        return ApiResponse.ok(commandService.buildAuthorizeUrl(TenantContext.requireTenantId(), Platform.valueOf(platform)));
    }

    @GetMapping("/api/v1/identity/oauth/callback")
    public RedirectView callback(
            @RequestParam(name = "auth_code", required = false) String authCode,
            @RequestParam(required = false) String state) {
        if (properties.getOauth().getQianchuan().isLive()) {
            var result = liveAuthorization.callback(authCode, state);
            String query = result.ok() ? "?ok=1&authorization_id=" + result.sessionId()
                    : "?ok=0&message=" + URLEncoder.encode(result.error(), StandardCharsets.UTF_8);
            RedirectView redirect = new RedirectView(properties.getOauth().getWebCallbackUri() + query);
            redirect.setExposeModelAttributes(false);
            return redirect;
        }
        OauthCallbackResult result = commandService.handleCallback(authCode, state);
        String base = properties.getOauth().getWebCallbackUri();
        RedirectView view;
        if (result.ok()) {
            view = new RedirectView(base + "?ok=1");
        } else {
            String message = URLEncoder.encode(result.message(), StandardCharsets.UTF_8);
            view = new RedirectView(base + "?ok=0&status=fail&message=" + message);
        }
        view.setExposeModelAttributes(false);
        return view;
    }

    @PostMapping("/api/v1/identity/oauth/accounts/mock-bind")
    public ApiResponse<AccountVo> mockBind() {
        return ApiResponse.ok(commandService.mockBind(TenantContext.requireTenantId()));
    }

    @GetMapping({"/api/v1/identity/oauth/accounts", "/oauth/accounts"})
    public ApiResponse<List<AccountVo>> accounts() {
        return ApiResponse.ok(queryService.list(TenantContext.requireTenantId()));
    }

    @GetMapping("/api/v1/identity/oauth/sessions/{id}")
    public ApiResponse<com.lynx.ad.modules.identity.application.LiveQianchuanAuthorizationService.SessionView> session(@PathVariable String id) {
        return ApiResponse.ok(liveAuthorization.view(id, TenantContext.requireTenantId(), TenantContext.userId()));
    }
    @PostMapping("/api/v1/identity/oauth/sessions/{id}/retry")
    public ApiResponse<com.lynx.ad.modules.identity.application.LiveQianchuanAuthorizationService.SessionView> retry(@PathVariable String id) {
        return ApiResponse.ok(liveAuthorization.retry(id, TenantContext.requireTenantId(), TenantContext.userId()));
    }
    public record BindRequest(@jakarta.validation.constraints.NotEmpty List<@jakarta.validation.constraints.NotBlank String> advertiserIds) {}
    @PostMapping("/api/v1/identity/oauth/sessions/{id}/bind")
    public ApiResponse<List<AccountVo>> bind(@PathVariable String id, @jakarta.validation.Valid @org.springframework.web.bind.annotation.RequestBody BindRequest request) {
        return ApiResponse.ok(liveAuthorization.bind(id, TenantContext.requireTenantId(), TenantContext.userId(), request.advertiserIds()));
    }

    @PostMapping("/api/v1/identity/accounts/{id}/resume-plan")
    public ApiResponse<Void> resumePlanAccount(@PathVariable String id) {
        requireBinding(id);
        bindings.resumePlanAccount(TenantContext.requireTenantId().value(),id,TenantContext.userId().value());
        return ApiResponse.ok(null);
    }
    @PostMapping("/api/v1/identity/accounts/{id}/refresh")
    public ApiResponse<AccountVo> refresh(@PathVariable String id) {
        requireBinding(id);
        requireResponsible(id);
        commandService.refresh(TenantContext.requireTenantId(), new AccountId(id));
        return accounts().data().stream()
                .filter(a -> a.accountId().equals(id))
                .findFirst()
                .map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.ok(null));
    }
    @GetMapping("/api/v1/identity/accounts/{id}")
    public ApiResponse<com.lynx.ad.modules.identity.api.dto.AccountAuthorizationDetailVo> detail(@PathVariable String id) {
        return ApiResponse.ok(queryService.detail(TenantContext.requireTenantId(),new AccountId(id)));
    }

    @DeleteMapping("/api/v1/identity/accounts/{id}")
    public ApiResponse<Void> unbind(@PathVariable String id) {
        requireBinding(id);
        requireResponsible(id);
        commandService.unbind(TenantContext.requireTenantId(), new AccountId(id));
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/v1/identity/accounts/{id}/remove")
    public ApiResponse<Void> remove(@PathVariable String id) {
        requireBinding(id);
        requireResponsible(id);
        commandService.remove(TenantContext.requireTenantId(), new AccountId(id));
        return ApiResponse.ok(null);
    }
}
