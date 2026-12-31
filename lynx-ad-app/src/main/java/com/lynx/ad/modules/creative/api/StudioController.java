package com.lynx.ad.modules.creative.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.creative.application.StudioService;
import com.lynx.ad.modules.creative.application.StudioService.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/creative/studio")
public class StudioController {
    private final StudioService service;
    public StudioController(StudioService service) { this.service = service; }

    private Scope scope() {
        return new Scope(TenantContext.requireTenantId().value(), TenantContext.userId().value());
    }

    @GetMapping("/capability")
    public ApiResponse<?> capability() {
        return ApiResponse.ok(Map.of("enabled", service.available(scope().tenant())));
    }

    @GetMapping("/references")
    public ApiResponse<JsonNode> references(@RequestParam String binding) {
        return ApiResponse.ok(service.references(scope(), binding));
    }

    @GetMapping
    public ApiResponse<JsonNode> history(@RequestParam String binding) {
        return ApiResponse.ok(service.history(scope(), binding));
    }

    @PostMapping
    public ApiResponse<JsonNode> create(@RequestBody Start request) {
        return ApiResponse.ok(service.start(scope(), request));
    }

    @GetMapping("/{id}")
    public ApiResponse<JsonNode> detail(@PathVariable String id) {
        return ApiResponse.ok(service.detail(scope(), id));
    }

    @PostMapping("/{id}/quote")
    public ApiResponse<Estimate> quote(@PathVariable String id, @RequestBody Selection selection) {
        return ApiResponse.ok(service.quote(scope(), id, selection));
    }

    @PostMapping("/{id}/confirm")
    public ApiResponse<?> confirm(@PathVariable String id, @RequestBody Accept accept) {
        service.confirm(scope(), id, accept);
        return ApiResponse.ok(Map.of("accepted", true));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<?> cancel(@PathVariable String id) {
        service.cancel(scope(), id);
        return ApiResponse.ok(Map.of("cancelled", true));
    }

    @PostMapping("/{id}/save")
    public ApiResponse<?> save(@PathVariable String id, @RequestParam int cover) {
        return ApiResponse.ok(Map.of("assetId", service.save(scope(), id, cover)));
    }
}
