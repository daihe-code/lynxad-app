package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.billing.application.MediaCost;
import java.math.BigDecimal;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.service.ProductTitlePool;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** A frozen engine manifest is bound to the current plan, selected groups and requested slots. */
record PlannedGenerationBudget(String id, Map<String,Integer> requested, Map<String,Integer> videoSeconds) {
    static final int MAX_SECONDS=599;
    private static final int MIN_SECONDS=16;
    static int videoCeiling(int configured) {
        if(configured<MIN_SECONDS)throw invalid();
        return Math.min(configured,MAX_SECONDS);
    }

    static PlannedGenerationBudget read(CreationState state, JsonNode receipt) {
        var id=receipt.path("plan_id").asText("");
        var groups=receipt.path("groups");
        var counts=state.generationRequestedCounts;
        if(!id.matches("[a-f0-9]{64}")||!"pending".equals(receipt.path("state").asText())||!groups.isArray()||counts==null)throw invalid();
        var seenGroups=new HashSet<String>();
        var requested=new HashMap<String,Integer>();
        var videos=new HashMap<String,Integer>();
        int ceiling=state.generationVideoCeilingSeconds==null?60:state.generationVideoCeilingSeconds;
        for(var group:groups) {
            String groupId=group.path("group_id").asText("");
            if(!state.generationProductIds.contains(state.generationGroupProducts.get(groupId))||!seenGroups.add(groupId))throw invalid();
            var titles=group.path("titles");
            // Automatic requests send zero as a placeholder. Validate the returned count
            // independently of the space left for importing new, distinct titles.
            int titleLimit=counts.automaticTitles()?ProductTitlePool.MAX_BATCH_TITLES:counts.fixedTitles();
            if(!titles.isIntegralNumber()||!titles.canConvertToInt()||titles.intValue()<0||titles.intValue()>titleLimit)throw invalid();
            int titleReservation=counts.automaticTitles()?ProductTitlePool.availableBatchSlots(
                    ProductTitlePool.of(state,state.generationGroupProducts.get(groupId))):titles.intValue();
            if(titleReservation>0)requested.merge("title",titleReservation,Integer::sum);
            var slots=group.path("slots");
            if(!slots.isArray())throw invalid();
            var seenSlots=new HashSet<String>();
            for(var slot:slots) {
                var type=slot.path("type").asText("");
                var slotId=slot.path("slot_id").asText("");
                int limit=switch (type) {
                    case "video" -> counts.videos();
                    case "product_card" -> counts.productCards();
                    case "image_text" -> counts.carousels();
                    default -> throw invalid();
                };
                if(!slotId.matches(type+"-[0-9]{2}")||!seenSlots.add(slotId))throw invalid();
                int index=Integer.parseInt(slotId.substring(type.length()+1));
                if(index<1||index>limit)throw invalid();
                if("video".equals(type)) {
                    var seconds=slot.path("seconds");
                    // Only new, versioned storyboards can request the extended hold.
                    boolean extended="storyboard_timeline_v2".equals(slot.path("duration_policy").asText());
                    if((slot.has("duration_policy")&&!extended)||!seconds.isIntegralNumber()||!seconds.canConvertToInt()
                            ||seconds.intValue()<(extended?MIN_SECONDS:1)
                            ||seconds.intValue()>Math.min(ceiling,extended?MAX_SECONDS:60))throw invalid();
                    videos.put(slotKey(groupId,slotId),seconds.intValue());
                    if(slot.has("video_model")) {
                        int resolution=switch(slot.path("resolution").asText()) {
                            case "480p" -> 480;
                            case "720p" -> 720;
                            case "1080p" -> 1080;
                            default -> throw invalid();
                        };
                        try {
                            requested.merge(MediaCost.HAPPY,MediaCost.video(slot.path("video_model").asText(),
                                    resolution,BigDecimal.ZERO,seconds.decimalValue()),Math::addExact);
                        } catch(IllegalArgumentException unknown) { throw invalid(); }
                    } else requested.merge(WorkspacePricing.VIDEO_SECOND,seconds.intValue(),Integer::sum);
                    requested.merge(MediaCost.NARRATION,MediaCost.voiceLimit(seconds.intValue()),Math::addExact);
                } else {
                    MaterialPointUsage.reserve(type,1).forEach((unit,count)->requested.merge(unit,count,Integer::sum));
                }
            }
        }
        if(requested.isEmpty())throw invalid();
        return new PlannedGenerationBudget(id,Map.copyOf(requested),Map.copyOf(videos));
    }

    /** Only a previously failed, still requested image slot may be filled from its original receipt. */
    static int recoveredImageUnits(CreationState state,JsonNode job,CreationState.Material material,
                                   JsonNode detail,Set<String> seen) {
        var trace=detail.path("generation_trace");
        var slot=detail.path("set_id").asText("");
        var counts=state.generationRequestedCounts;
        if(counts==null || !state.hasFailedGenerationSummary() || state.generationBudgetId==null
                || !state.generationBudgetId.matches("[a-f0-9]{64}") || state.pendingRegenerationId!=null
                || state.generationBudgetDeniedReason!=null || state.generationAdmissionKey!=null
                || !state.engineJobId.equals(state.engineTerminalJobId)
                || !state.engineJobId.equals(job.path("job_id").asText())
                || !state.tenantId.equals(job.path("store_id").asText())
                || state.enginePlanId==null || !state.enginePlanId.equals(job.path("ai_plan_task_id").asText())
                || !("succeeded".equals(job.path("status").asText()) || "partial_failed".equals(job.path("status").asText()))
                || !"original_image_receipt_v1".equals(trace.path("recovery").asText())
                || !state.generationBudgetId.equals(trace.path("render_plan_id").asText())
                || !state.engineJobId.equals(trace.path("job_id").asText())
                || !material.id.equals(trace.path("material_id").asText())
                || !material.groupId.equals(trace.path("group_id").asText())
                || !material.productId.equals(state.generationGroupProducts.get(material.groupId))
                || !slot.equals(trace.path("set_id").asText()) || detail.hasNonNull("parent_material_id"))throw invalid();
        boolean card="IMAGE".equals(material.type);
        if(!card && !"CAROUSEL".equals(material.type))throw invalid();
        if(!slot.matches((card?"product_card":"image_text")+"-[0-9]{2}"))throw invalid();
        int index=Integer.parseInt(slot.substring(slot.length()-2));
        if(index<1 || index>(card?counts.productCards():counts.carousels())
                || !seen.add(slotKey(material.groupId,slot))
                || state.generationIssues.stream().noneMatch(issue->Objects.equals(issue.productId(),material.productId)
                    && material.type.equals(issue.type()) && slot.equals(issue.slotId()) && !issue.previewOnly()
                    && !state.generationIssueDismissed(issue)))throw invalid();
        return MaterialPointUsage.reserve(material.type,1).get(WorkspacePricing.IMAGE_UNIT);
    }

    static String slotKey(String group,String slot) { return group+"/"+slot; }
    private static BizException invalid() {return new BizException(8002,"生成任务的规划时长或素材范围无法核对，未启动生成");}
}
