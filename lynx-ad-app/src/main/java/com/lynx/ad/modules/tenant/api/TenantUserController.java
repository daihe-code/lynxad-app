package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.tenant.api.dto.CurrentUserResponse;
import com.lynx.ad.modules.tenant.api.dto.LoginResponse;
import com.lynx.ad.modules.tenant.api.dto.OnboardingRequest;
import com.lynx.ad.modules.tenant.api.dto.UpdatePasswordRequest;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import com.lynx.ad.modules.tenant.api.dto.UpdateProfileRequest;
import com.lynx.ad.modules.tenant.application.AccountCommandService;
import com.lynx.ad.modules.tenant.application.AuthCommandService;
import com.lynx.ad.modules.tenant.application.OnboardingCommandService;
import com.lynx.ad.modules.tenant.application.TenantQuerySupport;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenant/users")
public class TenantUserController {

    private final TenantQuerySupport querySupport;
    private final OnboardingCommandService onboardingCommandService;
    private final AccountCommandService accountCommandService;
    private final AuthCommandService authCommandService;

    public TenantUserController(
            TenantQuerySupport querySupport,
            OnboardingCommandService onboardingCommandService,
            AccountCommandService accountCommandService,
            AuthCommandService authCommandService) {
        this.querySupport = querySupport;
        this.onboardingCommandService = onboardingCommandService;
        this.accountCommandService = accountCommandService;
        this.authCommandService = authCommandService;
    }

    @GetMapping("/me")
    public ApiResponse<CurrentUserResponse> me() {
        return ApiResponse.ok(querySupport.current(TenantContext.userId()));
    }

    @PostMapping("/me/initialize")
    public ApiResponse<LoginResponse> initialize() {
        return ApiResponse.ok(authCommandService.initializeAccount(TenantContext.userId()));
    }

    @PutMapping("/me")
    public ApiResponse<CurrentUserResponse> onboarding(@RequestBody OnboardingRequest req, jakarta.servlet.http.HttpServletResponse response) {
        var updated = onboardingCommandService.complete(TenantContext.userId(), req);
        response.setHeader("X-Auth-Token", updated.token());
        return ApiResponse.ok(updated.currentUser());
    }

    @PutMapping("/me/onboarding")
    public ApiResponse<CurrentUserResponse> onboardingAlias(@RequestBody OnboardingRequest req, jakarta.servlet.http.HttpServletResponse response) {
        return onboarding(req, response);
    }

    private static final Set<String> PROFILE_FIELDS = Set.of("nickname","email","companyName","industry","companyScale");

    @PutMapping("/me/profile")
    public ResponseEntity<ApiResponse<CurrentUserResponse>> profile(@RequestBody JsonNode body) {
        if (!allowedFields(body, PROFILE_FIELDS)) return invalidProfile();
        var req = new UpdateProfileRequest(body.path("nickname").asText(null),body.path("email").asText(null),
                body.path("companyName").asText(null),body.path("industry").asText(null),body.path("companyScale").asText(null));
        return ResponseEntity.ok(ApiResponse.ok(accountCommandService.updateProfile(TenantContext.userId(),req)));
    }

    @PatchMapping("/me/profile")
    public ResponseEntity<ApiResponse<CurrentUserResponse>> nickname(@RequestBody JsonNode body) {
        String value = body.path("nickname").asText("").strip();
        if (!allowedFields(body,Set.of("nickname")) || value.isBlank() || value.length()>32) return invalidProfile();
        return ResponseEntity.ok(ApiResponse.ok(accountCommandService.updateNickname(TenantContext.userId(),value)));
    }

    private static boolean allowedFields(JsonNode body, Set<String> allowed) {
        if (!body.isObject() || body.isEmpty()) return false;
        for (var field : body.properties())
            if (!allowed.contains(field.getKey()) || !(field.getValue().isTextual() || field.getValue().isNull())) return false;
        return true;
    }

    private static ResponseEntity<ApiResponse<CurrentUserResponse>> invalidProfile() {
        return ResponseEntity.unprocessableEntity().body(ApiResponse.fail(422,"请检查个人资料字段；绑定手机暂不支持更换"));
    }

    @PutMapping("/me/password")
    public ApiResponse<CurrentUserResponse> password(@RequestBody UpdatePasswordRequest req, jakarta.servlet.http.HttpServletResponse response) {
        var updated = accountCommandService.updatePassword(TenantContext.userId(), req);
        response.setHeader("X-Auth-Token", updated.token());
        return ApiResponse.ok(updated.currentUser());
    }

    @PutMapping("/me/phone")
    public ApiResponse<CurrentUserResponse> phone() {
        return ApiResponse.failWithReason(403, "绑定手机暂不支持更换", "FEATURE_NOT_AVAILABLE");
    }
}
