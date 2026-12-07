package com.lynx.ad.modules.admin.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.billing.application.OrderSupportCases;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/order-support")
public class AdminOrderSupportController {
    private final OrderSupportCases service;
    public AdminOrderSupportController(OrderSupportCases service){this.service=service;}

    @GetMapping
    public ResponseEntity<?> list(@RequestParam(required=false) OrderSupportCases.Status status,
            @RequestParam(required=false) UUID order,@RequestParam(defaultValue="1") int page){
        return response(service.deskList(status,order,page));
    }
    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable UUID id){return response(service.deskGet(id));}
    @PostMapping("/{id}/steps")
    public ResponseEntity<?> advance(@PathVariable UUID id,@RequestBody OrderSupportCases.Step form){
        return response(service.advance(id,form));
    }
    @PostMapping("/{id}/redo-receipt/check")
    public ResponseEntity<?> checkRedoReceipt(@PathVariable UUID id){
        return response(service.checkRedoReceipt(id));
    }
    private static <T> ResponseEntity<ApiResponse<T>> response(T value){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(value));
    }
}
