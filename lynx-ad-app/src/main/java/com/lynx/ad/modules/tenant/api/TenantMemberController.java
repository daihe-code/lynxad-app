package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.tenant.api.dto.InviteRequest;
import com.lynx.ad.modules.tenant.api.dto.MemberVo;
import com.lynx.ad.modules.tenant.application.MemberCommandService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenant/members")
public class TenantMemberController {

    private final MemberCommandService memberCommandService;
    public TenantMemberController(MemberCommandService memberCommandService) {
        this.memberCommandService = memberCommandService;
    }

    @GetMapping
    public ApiResponse<List<MemberVo>> list() {
        return ApiResponse.ok(memberCommandService.list(TenantContext.requireTenantId()));
    }

    @PostMapping
    public ApiResponse<?> invite(@RequestBody InviteRequest req) {
        throw new com.lynx.ad.common.exception.BizException(1911,"旧邀请已停用，请使用团队加入验证码");
    }

    @PostMapping("/invite")
    public ApiResponse<?> invitePath(@RequestBody InviteRequest req) {
        return invite(req);
    }
}
