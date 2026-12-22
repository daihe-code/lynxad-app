package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.billing.application.BillingInvoices;
import com.lynx.ad.modules.billing.application.InvoiceDispatch;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/invoices")
public class BillingInvoiceController {
    private final BillingInvoices service;
    private final InvoiceDispatch dispatch;
    public BillingInvoiceController(BillingInvoices service,InvoiceDispatch dispatch){this.service=service;this.dispatch=dispatch;}
    @GetMapping("/applications")
    public ApiResponse<BillingInvoices.Applications> applications(@RequestParam(required=false) String status,
            @RequestParam(required=false) java.time.LocalDate from,@RequestParam(required=false) java.time.LocalDate to,
            @RequestParam(required=false) String search,@RequestParam(defaultValue="1") int page){
        return ApiResponse.ok(service.applications(status,from,to,search,page));
    }
    @GetMapping("/history")
    public ApiResponse<?> history(@RequestParam String orderId){return ApiResponse.ok(dispatch.history(orderId));}
    public record Resend(String email) {}
    @PostMapping("/documents/{id}/resend")
    public ApiResponse<Boolean> resend(@PathVariable String id,@RequestBody Resend request){
        dispatch.resend(id,request.email());
        return ApiResponse.ok(true);
    }
    @PostMapping("/documents/{id}")
    public ApiResponse<String> download(@PathVariable String id){return ApiResponse.ok(dispatch.download(id));}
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
