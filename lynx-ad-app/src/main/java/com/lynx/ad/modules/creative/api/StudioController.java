package com.lynx.ad.modules.creative.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.common.security.RequiresActiveTrial;
import com.lynx.ad.modules.delivery.application.CreationWorkflowService;
import com.lynx.ad.modules.creative.application.StudioService;
import com.lynx.ad.modules.creative.application.StudioService.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/creative/studio")
public class StudioController {
    private final StudioService service;
    private final CreationWorkflowService workflow;
    public StudioController(StudioService service, CreationWorkflowService workflow) {
        this.service = service;
        this.workflow = workflow;
    }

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

    @PostMapping("/templates")
    public ApiResponse<JsonNode> templates(@RequestBody TemplateSearch search) {
        return ApiResponse.ok(service.templates(scope(), search));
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

    @PostMapping("/{id}/recheck")
    public ApiResponse<?> recheck(@PathVariable String id) {
        service.recheck(scope(), id);
        return ApiResponse.ok(Map.of("accepted", true));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<?> cancel(@PathVariable String id) {
        service.cancel(scope(), id);
        return ApiResponse.ok(Map.of("cancelled", true));
    }

    @RequiresActiveTrial
    @GetMapping("/{id}/draft")
    public ApiResponse<?> draft(@PathVariable String id) {
        var s = scope();
        return ApiResponse.ok(workflow.studioDraft(TenantContext.requireTenantId(), s.actor(), service.savedFilm(s, id)));
    }

    @PostMapping("/{id}/save")
    public ApiResponse<?> save(@PathVariable String id, @RequestParam int cover) {
        return ApiResponse.ok(Map.of("assetId", service.save(scope(), id, cover)));
    }
}
