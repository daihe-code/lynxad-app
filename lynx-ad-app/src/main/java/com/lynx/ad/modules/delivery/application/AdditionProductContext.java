package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import java.util.List;
import java.util.Map;

/** Confirming products resets grouping, so only repair an unused registration owned by this draft. */
final class AdditionProductContext {
    private AdditionProductContext() {}

    static boolean ensure(CreationEngineClient engine, CreationState draft, CreationState.GenerationAddition request,
                          List<Map<String,Object>> products) {
        String task = draft.enginePlanId;
        if (!task.equals(request.engineRequest.path("ai_plan_task_id").asText(task))
                || !request.id.equals(request.engineRequest.path("request_id").asText())
                || !draft.tenantId.equals(request.engineRequest.path("store_id").asText())
                || !request.productId.equals(request.engineRequest.path("product_id").asText())
                || !request.productId.equals(request.engineRequest.path("product").path("id").asText())
                || products.stream().noneMatch(p -> request.productId.equals(p.get("id")))) return false;
        JsonNode plan = engine.findForCheck("/api/v1/plan-tasks/" + CreationEngineClient.query(task));
        if (!belongsTo(plan, draft)) return false;
        JsonNode context = plan.path("context");
        JsonNode registered = context.path("products");
        if (registered.isArray() && !registered.isEmpty()) return contains(registered, request.productId);
        if ((!registered.isMissingNode() && !registered.isArray())
                || !"registered".equals(plan.path("status").asText()) || plan.path("context_version").asInt() != 1
                || context.hasNonNull("current_generation_job_id") || context.hasNonNull("creative_strategy")
                || context.hasNonNull("product_analysis") || context.path("products_confirmed").asBoolean()
                || !context.path("product_groups").isEmpty()
                || !draft.planId.equals(context.path("metadata").path("lingtou_plan_id").asText())
                || !draft.accountId.equals(context.path("account").path("account_id").asText())
                || draft.awemeId == null || !draft.awemeId.equals(context.path("account").path("aweme_id").asText())) return false;
        JsonNode confirmed = engine.confirmPlanProducts(draft.tenantId, draft.accountId, task, 1, products);
        if (!belongsTo(confirmed, draft) || !contains(confirmed.path("context").path("products"), request.productId))
            throw new BizException(8003, "商品同步结果待核实");
        return true;
    }

    private static boolean belongsTo(JsonNode plan, CreationState draft) {
        return plan != null && draft.enginePlanId.equals(plan.path("ai_plan_task_id").asText())
                && draft.tenantId.equals(plan.path("store_id").asText()) && "douyin".equals(plan.path("platform").asText());
    }

    private static boolean contains(JsonNode products, String id) {
        if (products.isArray()) for (JsonNode product : products) if (id.equals(product.path("id").asText())) return true;
        return false;
    }
}
