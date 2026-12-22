package com.lynx.ad.modules.delivery.api.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.model.ProductBasicAnalysis;
import com.lynx.ad.modules.delivery.domain.service.ProductBasicAnalysisService;
import com.lynx.ad.modules.delivery.domain.model.MaterialProcessing;
import com.lynx.ad.modules.delivery.domain.service.CreationSyncRecovery;
import com.lynx.ad.modules.delivery.domain.service.PublishedEditTitles;
import java.math.BigDecimal;
import java.util.List;

/** Browser-facing state; worker receipts, engine download URLs and feedback stay on the server. */
public record CreationView(
        String planId, String accountId, String awemeId, String name, int revision, int step,
        int packageVersion, Integer confirmedVersion, String smartBidType, BigDecimal budget,
        BigDecimal roi2Goal, String scheduleType, String startDate, String endDate, boolean hideInAweme,
        List<CreationState.Product> products, boolean skipProductAnalysis, String analysisStatus, String analysisError,
        JsonNode analysis, JsonNode recommendations, String generationStatus,
        String generationMessage, int progress, List<String> generationProductIds,
        String generationStage, List<CreationState.GenerationCount> generationCounts,
        List<CreationState.GenerationIssue> generationIssues,
        List<MaterialView> materials, String publishStatus, String publishKey,
        String qcPlanId, String publishError, List<AdditionView> generationAdditions,
        ProductBasicAnalysis basicAnalysis, long analysisStartedAt, String generationResultStatus, long regenerationRetryAt,
        java.util.Map<String,TitlePoolView> titlePools,String publishRecovery,String groupingDecision,MaterialEditView materialEdit,
        List<String> generationSelection,int reachedStep,List<String> generationPendingProductIds,CreationState.SelectionChange selectionChange,
        ContentEditView contentEdit,String contentEditDraftId,boolean productSelectionLocked,
        List<MaterialVersionView> materialVersions,RevisionView materialRevision,TitleGenerationView titleGeneration,MaterialOutcome materialOutcome,Boolean publishedMaterialsCurrent,
        CreationState.VideoStyle generationVideoStyle,CreationState.BatchGenerationCounts generationRequestedCounts,boolean supportRedoActive,
        List<ProductProgress> productProgress,List<MaterialView> heldMaterials,boolean batchPreviewReady) {

    public record ProductProgress(String productId,String status,int progress,List<String> readyIds){}
    private static List<ProductProgress> progressForProducts(CreationState s){
        if(!s.productRunsActive)return List.of();
        return s.productRuns.entrySet().stream().map(entry->{
            var run=entry.getValue();
            var ids=s.materials.stream().filter(m->entry.getKey().equals(m.productId)
                    &&run.job!=null&&run.job.equals(m.engineJobId)&&!m.pendingVersion()
                    &&(("READY".equals(m.status)&&!m.excludedFromDelivery)||syncPreview(s,m)))
                    .map(m->m.id).toList();
            return new ProductProgress(entry.getKey(),run.status,run.progress,ids);
        }).toList();
    }

    private static final String GENERATION_FAILED="生成失败";

    public static CreationView of(CreationState s) {
        var names=com.lynx.ad.modules.delivery.domain.service.MaterialDisplayNames.of(s);
        boolean previewReady=completedBatch(s);
        boolean generated=previewReady&&"FAILED".equals(s.generationStatus);
        String message=previewReady?(s.materials.stream().anyMatch(m->syncPreview(s,m))?"生成完成":"素材已就绪"):customerMessage(s);
        return new CreationView(s.planId, s.accountId, s.awemeId, s.name, s.revision, s.step,
                s.packageVersion, s.confirmedVersion, s.smartBidType, s.budget, s.roi2Goal,
                s.scheduleType, s.startDate, s.endDate, s.hideInAweme, List.copyOf(s.products), true,
                "NONE", null, null, s.recommendations,
                generated?"SUCCEEDED":s.generationStatus, message, generated?100:s.progress,
                List.copyOf(s.generationProductIds), internalVideoStage(s.generationStage)?"media_generation":s.generationStage, List.copyOf(s.generationCounts),
                s.generationIssues.stream().filter(i->!systemIssue(s,i.materialId())).map(CreationView::customerIssue).toList(), s.activeMaterials().stream()
                        .filter(material->!s.awaitingBatchDelivery()||!s.engineJobId.equals(material.engineJobId))
                        .map(material->MaterialView.of(material,names.get(material.id),s)).toList(),
                s.publishStatus, s.publishKey, s.qcPlanId, s.publishError,
                s.generationAdditions.stream().map(r->AdditionView.of(r,systemIssue(s,r.materialId))).toList(),
                ProductBasicAnalysisService.analyze(s.products), 0, generated?"SUCCEEDED":MaterialProcessing.generationResult(s),s.regenerationRetryAt,titlePools(s),s.publishRecovery,null,s.materialEdit==null?null:new MaterialEditView(s.materialEdit.status,s.materialEdit.message),
                s.generationSelection==null?null:List.copyOf(s.generationSelection),s.reachedStep(),List.copyOf(s.generationPendingProductIds),s.selectionChange,
                contentEdit(s),s.publishedEditDraftId,
                com.lynx.ad.modules.delivery.domain.service.CreationProductSelection.locked(s),
                s.materials.stream().filter(CreationState.Material::pendingVersion).map(m->new MaterialVersionView(m.reviewSourceId,MaterialView.of(m,names.get(m.id),s),m.versionDecision)).toList(),
                RevisionView.of(s),
                s.titleGeneration==null?null:new TitleGenerationView(s.titleGeneration.status,
                        "FAILED".equals(s.titleGeneration.status)?GENERATION_FAILED:s.titleGeneration.message,
                        s.titleGeneration.requestId,s.titleGeneration.productId,s.titleGeneration.kind,s.titleGeneration.addition,s.titleGeneration.addition?null:s.titleGeneration.original),outcome(s),s.publishedMaterialsCurrent,s.generationVideoStyle,s.generationRequestedCounts,
                s.generationRetry!=null&&s.generationRetry.supportCaseId!=null
                        &&java.util.Set.of("SUPPORT_QUEUED","SENDING","ACCEPTED").contains(s.generationRetry.status),progressForProducts(s),
                s.materials.stream().filter(m->CreationSyncRecovery.held(s,m))
                        .filter(m->!s.awaitingBatchDelivery()||!s.engineJobId.equals(m.engineJobId))
                        .map(m->MaterialView.of(m,names.get(m.id),s)).toList(),previewReady);
    }
    private static boolean systemIssue(CreationState s,String id){return id!=null&&s.materials.stream().anyMatch(m->id.equals(m.id)&&CreationSyncRecovery.systemIssue(m));}
    // A terminal generation receipt is not a delivery receipt. Do not change
    // the worker/settlement state or hide a real failed slot, edit or retry.
    private static boolean syncPreview(CreationState s,CreationState.Material m){
        return CreationSyncRecovery.held(s,m) || !m.excludedFromDelivery&&m.engineMaterialId!=null
                &&CreationSyncRecovery.storedAndReviewed(m)&&"SYNC".equals(m.processing.stage());
    }
    private static boolean completedBatch(CreationState s){
        if((!java.util.Set.of("FAILED","IMPORTING").contains(s.generationStatus)&&!s.productRunsActive)||s.pendingAdditionId!=null
                ||s.regeneration!=null||s.generationRetry!=null||s.pendingRegenerationId!=null
                ||s.generationBudgetDeniedReason!=null||!s.generationIssues.isEmpty()||s.generationCounts.isEmpty()
                ||s.publishedEdit!=null||s.qcPlanId!=null)return false;
        if(s.productRuns.isEmpty()){
            if(s.engineJobId==null||!"succeeded".equals(s.engineTerminalStatus)
                    ||!s.engineJobId.equals(s.engineTerminalJobId))return false;
        }else if(s.productRuns.values().stream().anyMatch(r->r.job==null||!"succeeded".equals(r.terminal)
                ||!r.job.equals(r.terminalJob)||r.denied!=null||r.retry!=null))return false;
        boolean media=false;
        for(var count:s.generationCounts){
            if(count.failed()!=0||count.total()==null||count.completed()!=count.total())return false;
            if("TITLE".equals(count.type())||count.completed()==0)continue;
            media=true;
            long available=s.materials.stream().filter(m->count.type().equals(m.type)&&!m.pendingVersion())
                    .filter(m->{var run=s.productRuns.get(m.productId);
                        return m.engineJobId!=null&&m.engineJobId.equals(run==null?s.engineJobId:run.job);})
                    .filter(m->syncPreview(s,m)||!m.excludedFromDelivery&&"READY".equals(m.status)
                            &&m.processing!=null&&"READY".equals(m.processing.stage())).count();
            if(available!=count.completed())return false;
        }
        return media;
    }
    private static boolean internalVideoStage(String stage) {
        return "waiting_muse_account".equals(stage)||"waiting_muse_receipt".equals(stage)||"video_slot_resume".equals(stage);
    }
    private static String customerMessage(CreationState s) {
        if(!s.productRuns.isEmpty()&&"partial_failed".equals(s.engineTerminalStatus))return "部分素材生成失败，已完成的素材可继续使用";
        if("FAILED".equals(s.generationStatus))return GENERATION_FAILED;
        if("RUNNING".equals(s.generationStatus)&&internalVideoStage(s.generationStage))return "正在生成投放素材";
        if(s.materials.stream().anyMatch(CreationSyncRecovery::systemIssue))return s.needsMaterialRecovery()?"素材处理中":"部分素材暂未完成";
        return s.generationMessage;
    }
    private static CreationState.GenerationIssue customerIssue(CreationState.GenerationIssue issue) {
        return new CreationState.GenerationIssue(issue.productId(),issue.productName(),issue.previewOnly()?"音轨待复核":GENERATION_FAILED,
                issue.type(),issue.materialId(),issue.title(),issue.slotId(),issue.previewOnly());
    }
    public record MaterialOutcome(long ready,long recovering,long failed,boolean generatedFailure) {}
    private static MaterialOutcome outcome(CreationState s){
        return new MaterialOutcome(s.activeMaterials().stream().filter(m->"READY".equals(m.status)&&(m.processing==null||"READY".equals(m.processing.stage()))).count(),
                s.activeMaterials().stream().filter(m->!"READY".equals(m.status)&&CreationSyncRecovery.systemIssue(m)).count(),
                s.materials.stream().filter(m->!m.pendingVersion()&&m.excludedFromDelivery&&!CreationSyncRecovery.held(s,m)).count(),
                s.materials.stream().anyMatch(m->!m.pendingVersion()&&m.excludedFromDelivery&&!CreationSyncRecovery.held(s,m)&&(m.engineMaterialId!=null||"LYNX".equals(m.source))));
    }
    public record MaterialVersionView(String sourceId,MaterialView material,String decision) {}
    public record RevisionView(String requestId,String sourceId,String materialId,String status,java.math.BigDecimal chargedPoints,String error) {
        static RevisionView of(CreationState state) {
            var r=state.regeneration;
            if(r==null)return null;
            String error="FAILED".equals(r.status)?state.generationIssues.stream()
                    .filter(issue->("revision:"+r.requestId).equals(issue.slotId()))
                    .map(issue->AdditionView.failureReason(issue.message())).findFirst().orElse(GENERATION_FAILED):null;
            return new RevisionView(r.requestId,r.sourceId,r.resultMaterialId,r.status,r.chargedPoints,error);
        }
    }
    public record ContentEditView(String targetPlanId,String status,String message,String planStatus,
                                  java.util.Set<String> retainedMaterialIds,List<PublishedEditTitles.Issue> titleIssues) {}
    private static ContentEditView contentEdit(CreationState s) {
        var e=s.publishedEdit;if(e==null)return null;
        var original=PublishedEditTitles.original(s);
        return new ContentEditView(e.targetPlanId,e.status,e.message,e.planStatus,
                PublishedEditTitles.retainedMedia(original,s),PublishedEditTitles.issues(original,s));
    }
    public record MaterialEditView(String status,String message) {}
    public record TitlePoolView(List<String> customTitles,List<String> cardTitles,List<String> customGeneratedTitles,List<String> cardGeneratedTitles) {}
    public record TitleGenerationView(String status,String message,String requestId,String productId,String kind,boolean addition,String original) {}
    private static java.util.Map<String,TitlePoolView> titlePools(CreationState s) {
        var result=new java.util.LinkedHashMap<String,TitlePoolView>();
        for(var product:s.products){var pool=com.lynx.ad.modules.delivery.domain.service.ProductTitlePool.of(s,product.qcProductId());result.put(product.qcProductId(),new TitlePoolView(List.copyOf(pool.customTitles),List.copyOf(pool.cardTitles),List.copyOf(pool.customGeneratedTitles),List.copyOf(pool.cardGeneratedTitles)));}
        return java.util.Map.copyOf(result);
    }
    public record AdditionView(String id,String productId,String type,String description,String status,
                               String createdAt,String materialId,String error,java.math.BigDecimal chargedPoints,
                               Integer billedSeconds,String pointsPerSecond) {
        static AdditionView of(CreationState.GenerationAddition r,boolean systemIssue){return new AdditionView(r.id,r.productId,r.type,r.description,r.status,r.createdAt,r.materialId,
                systemIssue?null:"FAILED".equals(r.status)?failureReason(r.error):r.error,r.chargedPoints,r.billedSeconds,r.pointsPerSecond);}
        private static String failureReason(String error) {
            if(error==null)return GENERATION_FAILED;
            if(error.contains("积分不足")||error.contains("余额不足"))return "可用积分不足";
            if(error.contains("审核未通过")||error.contains("质检未通过"))return "素材未通过检查";
            if(error.contains("授权失效")||error.contains("授权过期"))return "广告账户授权已失效";
            if(error.contains("不可用")||error.contains("服务繁忙")||error.contains("初始化失败"))return "生成服务暂时不可用";
            return GENERATION_FAILED;
        }
    }

    public record MaterialView(String id, String productId, String type, String title, String text,
            String status, String error, String previewUrl, String posterUrl,
            String engineMaterialId, List<String> titles, List<String> imageUrls,
            String generationRequestId,String generationDescription,JsonNode creativeProfile,String creativeProfileStatus,
            String deliverySource,String deliveryMode,String deliveryFamilyId,String typographyStatus, MaterialProcessing processing,String displayName,
            Integer width,Integer height,Double durationSec,String source,String addedVia,boolean enginePreviewAvailable) {
        static MaterialView of(CreationState.Material m,String displayName,CreationState state) {
            boolean systemIssue=CreationSyncRecovery.systemIssue(m);
            var run=state.productRuns.get(m.productId);
            String job=run==null?state.engineJobId:run.job;
            String plan=run==null?state.enginePlanId:run.plan;
            boolean currentGeneration=job!=null&&job.equals(m.engineJobId)&&plan!=null&&plan.equals(m.enginePlanId);
            boolean preview=currentGeneration&&m.enginePreviewAvailable&&!m.excludedFromDelivery&&!m.pendingVersion()&&!state.removedMaterialIds.contains(m.id);
            var processing=CreationSyncRecovery.customerProgress(m);
            if(CreationSyncRecovery.held(state,m)){
                String sync=m.processing.syncStatus();
                processing=new MaterialProcessing("SUCCEEDED","SUCCEEDED","SUCCEEDED",sync,"SYNC",null,false,List.of());
            }
            boolean failed=!systemIssue&&"FAILED".equals(m.status)&&("GENERATION".equals(m.failureStage)
                    ||"GENERATION".equals(processing.stage())
                    ||m.failureStage==null&&(m.engineJobId!=null||m.engineMaterialId!=null));
            if(failed)processing=new MaterialProcessing(processing.generationStatus(),processing.storageStatus(),processing.reviewStatus(),
                    processing.syncStatus(),processing.stage(),GENERATION_FAILED,processing.canRetrySync(),processing.components()==null?List.of():processing.components().stream().map(component->
                    new MaterialProcessing.Component(component.component(),component.storageStatus(),component.reviewStatus(),component.syncStatus(),null)).toList());
            return new MaterialView(m.id, m.productId, m.type, m.title, m.text, systemIssue&&!m.excludedFromDelivery?"PROCESSING":m.status,
                    systemIssue?null:failed?GENERATION_FAILED:m.error,
                    m.previewUrl, m.posterUrl, m.engineMaterialId, List.copyOf(m.titles),
                    List.copyOf(m.imageUrls),m.generationRequestId,m.generationDescription,m.creativeProfile,m.creativeProfileStatus,
                    m.deliverySource,m.deliveryMode,m.deliveryFamilyId,m.typographyStatus,processing,displayName,
                    m.width,m.height,m.durationSec,m.source!=null?m.source:m.engineMaterialId!=null?"LYNX":"UPLOAD",m.addedVia,preview);
        }
    }
}
