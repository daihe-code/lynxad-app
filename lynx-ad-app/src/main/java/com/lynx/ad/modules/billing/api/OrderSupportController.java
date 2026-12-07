package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.billing.application.OrderSupportCases;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/bills/orders/{order}/support")
public class OrderSupportController {
    private final OrderSupportCases service;
    public OrderSupportController(OrderSupportCases service){this.service=service;}

    @GetMapping
    public ResponseEntity<?> list(@PathVariable UUID order){return response(service.customerList(order));}
    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable UUID order,@PathVariable UUID id){return response(service.customerGet(order,id));}
    @PostMapping
    public ResponseEntity<?> submit(@PathVariable UUID order,@RequestBody OrderSupportCases.Submission form){
        return response(service.submit(order,form));
    }
    @PostMapping("/{id}/reply")
    public ResponseEntity<?> reply(@PathVariable UUID order,@PathVariable UUID id,@RequestBody OrderSupportCases.Reply form){
        return response(service.reply(order,id,form));
    }
    public record Redeem(long version) {}
    @PostMapping("/{id}/redeem-redo")
    public ResponseEntity<?> redeemRedo(@PathVariable UUID order,@PathVariable UUID id,@RequestBody Redeem body){
        return response(service.redeemRedo(order,id,body.version));
    }
    private static <T> ResponseEntity<ApiResponse<T>> response(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(value));
    }
}
