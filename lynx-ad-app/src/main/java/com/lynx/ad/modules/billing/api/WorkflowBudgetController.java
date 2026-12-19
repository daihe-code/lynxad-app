package com.lynx.ad.modules.billing.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.modules.billing.application.WorkflowBudgets;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/billing/workflow-budgets")
public class WorkflowBudgetController {
    private final WorkflowBudgets service;
    public WorkflowBudgetController(WorkflowBudgets service){this.service=service;}
    @GetMapping public ApiResponse<?> list(){return ApiResponse.ok(service.list());}
    @PutMapping("/{workflow}") public ApiResponse<?> change(@PathVariable WorkflowBudgets.Flow workflow,
            @RequestBody WorkflowBudgets.Change change) {
        return ApiResponse.ok(service.change(workflow,change));
    }
}
