package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.tenant.application.AccountClosureService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenant/account/closure")
public class AccountClosureController {
    private final AccountClosureService service;
    public AccountClosureController(AccountClosureService service) { this.service = service; }

    @GetMapping("/current")
    public ResponseEntity<ApiResponse<AccountClosureService.Receipt>> current() { return noStore(service.current()); }

    @PostMapping("/start")
    public ResponseEntity<ApiResponse<AccountClosureService.Receipt>> start(@RequestBody ScopeConfirmation body) {
        return noStore(service.start(body.scopeRevision()));
    }

    @PostMapping("/send")
    public ResponseEntity<ApiResponse<AccountClosureService.Receipt>> send(@RequestBody ScopeConfirmation body) {
        return noStore(service.send(body.scopeRevision()));
    }

    @PostMapping("/{id}/submit")
    public ResponseEntity<ApiResponse<AccountClosureService.Progress>> submit(@PathVariable String id,@RequestBody Submit body) {
        return noStore(service.submit(id,body.code(),Boolean.TRUE.equals(body.confirmed())));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<ApiResponse<Void>> cancel(@PathVariable String id) {
        service.cancel(id);
        return noStore(null);
    }

    // Receipt possession allows read-only status after the ordinary session has been revoked.
    @GetMapping("/{id}/progress")
    public ResponseEntity<ApiResponse<AccountClosureService.Progress>> progress(@PathVariable String id,
            @RequestHeader(value="X-Closure-Receipt",required=false) String receipt) {
        return noStore(service.readReceipt(id,receipt));
    }

    public record ScopeConfirmation(String scopeRevision) {}
    public record Submit(String code,Boolean confirmed) {
        @Override public String toString() { return "AccountClosureSubmit[confirmed=" + confirmed + "]"; }
    }
    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(value));
    }
}
