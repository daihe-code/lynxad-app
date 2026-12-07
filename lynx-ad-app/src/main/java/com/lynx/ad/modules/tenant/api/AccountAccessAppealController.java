package com.lynx.ad.modules.tenant.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.tenant.application.AccountAccessAppeals;
import com.lynx.ad.modules.tenant.application.AccountAccessAppeals.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class AccountAccessAppealController {
    private final AccountAccessAppeals service;
    public AccountAccessAppealController(AccountAccessAppeals service){this.service=service;}
    public record Submission(String phone,Purpose purpose) {@Override public String toString(){return "AppealSubmission[redacted]";}}
    public record Lookup(UUID id,String token) {@Override public String toString(){return "AppealLookup[redacted]";}}
    public record Decision(long version,Action action,String evidenceRef) {}

    @PostMapping("/api/v1/tenant/auth/account-recovery/requests")
    public ResponseEntity<ApiResponse<Receipt>> submit(@RequestBody Submission body,HttpServletRequest request){
        return result(service.submit(body.phone,body.purpose,request.getRemoteAddr()));
    }
    @PostMapping("/api/v1/tenant/auth/account-recovery/progress")
    public ResponseEntity<ApiResponse<Progress>> progress(@RequestBody Lookup body){return result(service.progress(body.id,body.token));}
    @GetMapping("/api/v1/admin/account-appeals")
    public ResponseEntity<ApiResponse<List<Desk>>> desk(@RequestParam(required=false) Status status){return result(service.desk(status));}
    @PostMapping("/api/v1/admin/account-appeals/{id}/decision")
    public ResponseEntity<ApiResponse<Desk>> decide(@PathVariable UUID id,@RequestBody Decision body){
        return result(service.decide(id,body.version,body.action,body.evidenceRef));
    }
    private static <T> ResponseEntity<ApiResponse<T>> result(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(value));}
}
