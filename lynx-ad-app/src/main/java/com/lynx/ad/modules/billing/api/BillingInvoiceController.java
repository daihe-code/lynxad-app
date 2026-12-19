package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.billing.application.BillingInvoices;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/invoices")
public class BillingInvoiceController {
    private final BillingInvoices service;
    public BillingInvoiceController(BillingInvoices service){this.service=service;}
    @GetMapping public ApiResponse<BillingInvoices.Page> list(@RequestParam(required=false) String search,@RequestParam(defaultValue="1") int page){
        return ApiResponse.ok(service.list(search,page));
    }
    @PostMapping("/profiles") public ApiResponse<String> save(@RequestBody BillingInvoices.Profile body){
        return ApiResponse.ok(service.save(body));
    }
    @DeleteMapping("/profiles/{id}") public ApiResponse<Boolean> remove(@PathVariable String id,@RequestParam int revision){
        service.remove(id,revision);
        return ApiResponse.ok(true);
    }
    @PostMapping("/applications") public ApiResponse<String> apply(@RequestBody BillingInvoices.Application body){
        return ApiResponse.ok(service.apply(body));
    }
}
