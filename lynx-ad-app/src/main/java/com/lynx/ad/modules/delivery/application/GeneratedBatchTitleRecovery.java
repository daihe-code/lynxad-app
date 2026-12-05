package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.application.AssetUploadService;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.service.DeliveryInputPolicy;
import com.lynx.ad.modules.delivery.domain.service.ProductTitlePool;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Pure evidence checks for re-reviewing a legacy, unchanged generator title batch. */
final class GeneratedBatchTitleRecovery {
    private GeneratedBatchTitleRecovery() {}

    record Candidate(String productId, String groupId, String oldAssetId, List<String> titles, List<String> materialIds) {
        Candidate {
            titles=List.copyOf(titles);
            materialIds=List.copyOf(materialIds);
        }
        String text() { return String.join("\n",titles); }
    }

    static List<Candidate> candidates(CreationState state) {
        var counts=state.generationRequestedCounts;
        if(!"FAILED".equals(state.generationStatus)||!"succeeded".equals(state.engineTerminalStatus)
                ||blank(state.engineJobId)||blank(state.enginePlanId)||blank(state.tenantId)
                ||!state.engineJobId.equals(state.engineTerminalJobId)||state.generationChargeKey!=null
                ||!Set.of("NONE","FAILED").contains(Objects.toString(state.publishStatus,""))
                ||state.qcPlanId!=null||state.publishedEdit!=null||state.materialEdit!=null||state.pendingAdditionId!=null
                ||state.regeneration!=null||state.pendingRegenerationId!=null||state.generationRetry!=null
                ||state.titleGeneration!=null||counts==null||counts.videos()<1||counts.fixedTitles()<1
                ||counts.fixedTitles()>DeliveryInputPolicy.RULES.customTitleMaximum())
            return List.of();

        var result=new ArrayList<Candidate>();
        for(var entry:state.generationGroupProducts.entrySet()) {
            String group=entry.getKey(),product=entry.getValue();
            if(blank(group)||blank(product)||!state.generationProductIds.contains(product)
                    ||state.products.stream().noneMatch(p->product.equals(p.qcProductId()))
                    ||state.generationGroupProducts.values().stream().filter(product::equals).count()!=1)continue;
            var pool=state.titlePools.get(product);
            if(pool==null||!pool.provenanceRecorded||blank(pool.customTextAssetId)||pool.customTitles==null
                    ||pool.customTitles.isEmpty()||!pool.customTitles.equals(pool.customGeneratedTitles)
                    ||pool.customTitles.size()>counts.fixedTitles()
                    ||!Objects.equals(state.generationImportedTitles.get(product),pool.customTitles.size())
                    ||pool.customTitles.stream().anyMatch(title->blank(title)||!title.equals(DeliveryInputPolicy.text(title))
                            ||title.codePoints().anyMatch(Character::isISOControl)))continue;
            try { ProductTitlePool.validate(pool.customTitles,false); }
            catch(BizException invalid) { continue; }

            var videos=state.activeMaterials().stream().filter(m->"VIDEO".equals(m.type)&&"FAILED".equals(m.status)
                            &&"REVIEW".equals(m.failureStage)&&Objects.equals(1503,m.failureCode)
                            &&m.reviewSourceId==null&&m.separateBatchTitles&&state.engineJobId.equals(m.engineJobId)
                            &&state.enginePlanId.equals(m.enginePlanId)
                            &&product.equals(m.productId)&&group.equals(m.groupId)&&!blank(m.id)&&m.id.equals(m.engineMaterialId)
                            &&!state.removedMaterialIds.contains(m.id)&&!blank(m.videoAssetId)&&!blank(m.coverAssetId))
                    .map(m->m.id).distinct().toList();
            if(!videos.isEmpty())result.add(new Candidate(product,group,pool.customTextAssetId,pool.customTitles,videos));
        }
        return List.copyOf(result);
    }

    static boolean hasOriginalTitles(CreationState state, JsonNode job, Candidate candidate) {
        if(job==null||!job.isObject()||!matches(job,"job_id",state.engineJobId)
                ||!matches(job,"store_id",state.tenantId)||!matches(job,"ai_plan_task_id",state.enginePlanId)
                ||!matches(job,"status","succeeded")||!job.path("groups").isArray()
                ||!candidate.productId().equals(state.generationGroupProducts.get(candidate.groupId())))return false;
        List<String> titles=null;
        for(var group:job.path("groups")) {
            if(!matches(group,"group_id",candidate.groupId()))continue;
            if(titles!=null||!group.path("titles").isArray())return false;
            titles=new ArrayList<>();
            for(var node:group.path("titles")) {
                if(!node.isTextual())return false;
                titles.add(DeliveryInputPolicy.text(node.textValue()));
            }
        }
        return candidate.titles().equals(titles);
    }

    static boolean isLegacyManual(Candidate candidate, AssetUploadService.Detail text) {
        return text!=null&&candidate.oldAssetId().equals(text.id())&&"TEXT".equals(text.kind())
                &&"STORED".equals(text.storageStatus())&&!text.isAigc()&&text.storageMetadata()!=null
                &&"LOCAL_UPLOAD".equals(text.storageMetadata().origin())&&candidate.text().equals(text.textContent())
                &&text.aiReview()!=null&&candidate.oldAssetId().equals(text.aiReview().assetId())
                &&"MANUAL_REVIEW".equals(text.aiReview().status())&&"manual_review".equals(text.aiReview().decision());
    }

    private static boolean matches(JsonNode row,String field,String expected) {
        return !blank(expected)&&row.path(field).isTextual()&&expected.equals(row.path(field).textValue());
    }
    private static boolean blank(String value) { return value==null||value.isBlank(); }
}
