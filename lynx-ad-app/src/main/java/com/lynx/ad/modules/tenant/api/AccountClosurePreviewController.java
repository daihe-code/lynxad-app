package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.tenant.application.AccountClosurePreviewService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenant/account")
public class AccountClosurePreviewController {
    private final AccountClosurePreviewService service;
    public AccountClosurePreviewController(AccountClosurePreviewService service) { this.service=service; }

    @GetMapping("/closure-preview")
    public ResponseEntity<ApiResponse<AccountClosurePreviewService.Preview>> preview() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(service.preview()));
    }
}
