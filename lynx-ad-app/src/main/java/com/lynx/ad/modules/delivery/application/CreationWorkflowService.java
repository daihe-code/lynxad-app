package com.lynx.ad.modules.delivery.application;

import com.lynx.ad.modules.delivery.domain.service.DeliveryInputPolicy;

import com.fasterxml.jackson.databind.*;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.domain.Money;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.billing.application.BillingTrialService;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.billing.domain.model.WriteAction;
import com.lynx.ad.modules.creative.application.*;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.domain.model.*;
import com.lynx.ad.modules.delivery.domain.service.ProductBasicAnalysisService;
import com.lynx.ad.modules.delivery.domain.service.ProductTitlePool;
import com.lynx.ad.modules.delivery.domain.service.PublishedEditTitles;
import com.lynx.ad.modules.delivery.domain.service.CreationRecommendationPolicy;
import com.lynx.ad.modules.delivery.domain.service.CreationDraftSchedule;
import com.lynx.ad.modules.delivery.domain.service.CreationSyncRecovery;
import com.lynx.ad.modules.delivery.domain.service.PublishFailureRecovery;
import com.lynx.ad.modules.delivery.domain.port.AdPlanRepository;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.delivery.infrastructure.persistence.*;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CreationWorkflowService {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(CreationWorkflowService.class);
    private static final CreationState.BatchGenerationCounts DEFAULT_BATCH_COUNTS = new CreationState.BatchGenerationCounts(1, 1, 1, 1);
    private static final String TITLE_RECHECK="TITLE_RECHECK";
    @org.springframework.beans.factory.annotation.Value("${lynx.delivery.muse-director-video-ceiling:30}")
    private int directorVideoCeiling=30;
    @org.springframework.beans.factory.annotation.Value("${lynx.delivery.plan-first-video-ceiling:599}")
    private int planFirstVideoCeiling=PlannedGenerationBudget.MAX_SECONDS;
    private com.lynx.ad.modules.billing.application.GenerationCharges charges;
    @org.springframework.beans.factory.annotation.Autowired
    private com.lynx.ad.modules.tenant.application.WorkspaceFoundation workspaceLifecycle;
    @org.springframework.beans.factory.annotation.Autowired
    public void generationCharges(com.lynx.ad.modules.billing.application.GenerationCharges value) { charges=value; regeneration.generationCharges(value); }

    private void holdGeneration(CreationState s, String key, Map<String,Integer> counts, java.util.Collection<String> reportTypes) {
        var submitted=key.startsWith("initial:")&&s.generationReportSubmittedAt!=null?s.generationReportSubmittedAt:java.time.Instant.now();
        if (charges == null || !charges.beginDelivery(s.tenantId,key,s.accountId,s.userId,counts)) return;
        charges.describeTask(s.tenantId,key,submitted,reportTypes);
        s.generationChargeKey=key;
        s.generationChargeBaseline=s.materials.stream().map(m->m.id).toList();
    }
    private void releasePlanningAdmission(CreationState s) {
        if(charges==null||s.generationAdmissionKey==null)return;
        // The admission is consumed when we register the approved storyboard.
        charges.releasePlanningAdmission(s.tenantId,s.generationAdmissionKey);
        s.generationAdmissionKey=null;
    }
    private void finishGeneration(CreationState s, boolean rejected) {
        finishGeneration(s,rejected,false);
    }
    private void finishGeneration(CreationState s, boolean rejected,boolean deliveryUnknown) {
        releasePlanningAdmission(s);
        if (charges==null || s.generationChargeKey==null) return;
        var delivered = new ArrayList<CreationState.Material>();
        if (!rejected) for (var m:s.materials) {
            if(s.generationChargeBaseline.contains(m.id))continue;
            if(s.runProduct!=null&&!Objects.equals(s.engineJobId,m.engineJobId))continue;
            if (s.regeneration!=null && !Objects.equals(s.regeneration.resultMaterialId,m.id)) continue;
            if (s.generationRetry==null && s.regeneration==null && !Objects.equals(s.engineJobId,m.engineJobId)) continue;
            if("READY".equals(m.status)&&!m.excludedFromDelivery)delivered.add(m);
            else if(m.processing!=null&&"UNCERTAIN".equals(m.processing.syncStatus()))deliveryUnknown=true;
        }
        var quote = charges.quote(s.tenantId, s.generationChargeKey);
        var usage=MaterialPointUsage.meter(quote,delivered);
        if(!rejected&&quote!=null&&quote.requested().containsKey("title"))
            usage.verified().put("title",s.generationImportedTitles.values().stream().mapToInt(Integer::intValue).sum());
        if(deliveryUnknown)usage.missing().add(new GenerationCharges.UsageProbe("unconfirmed_delivery",null));
        charges.finishMeasured(s.tenantId,s.generationChargeKey,usage);
        boolean batch=s.generationChargeKey.startsWith("initial:")||s.generationChargeKey.startsWith("planned:");
        if((!usage.verified().isEmpty()||!usage.missing().isEmpty())&&!rejected && ("partial_failed".equals(s.engineTerminalStatus)
                ||batch&&s.generationCounts.stream().anyMatch(c->c.failed()>0)))
            charges.describePartialDelivery(s.tenantId,s.generationChargeKey);
        if(!rejected&&s.generationChargeKey.startsWith("initial:"+s.planId+":")&&s.engineJobId!=null
                &&s.engineJobId.equals(s.engineTerminalJobId)&&s.generationRetry==null&&s.regeneration==null&&s.pendingAdditionId==null){
            s.directGenerationOriginCharge=s.generationChargeKey;s.directGenerationOriginJob=s.engineJobId;
        }
        s.generationChargeKey=null;s.generationChargeBaseline=new ArrayList<>();
    }

    private static boolean plannedBatch(CreationState s) {
        return s.generationPlanFirst&&s.generationRetry==null&&s.regeneration==null&&s.pendingAdditionId==null;
    }

    private boolean dispatchPlannedBudget(CreationState current,JsonNode job) {
        if(!plannedBatch(current)||!"awaiting_render_budget".equals(job.path("status").asText()))return false;
        if(!current.tenantId.equals(job.path("store_id").asText())
                ||!current.enginePlanId.equals(job.path("ai_plan_task_id").asText()))throw new BizException(8002,"分镜预算归属不匹配");
        var frozen=PlannedGenerationBudget.read(current,job.path("render_budget"));
        var chargeKey="planned:"+current.planId+":"+current.engineJobId;
        CreationState saved;
        try {
            saved=changeRun(current,s->{
                if(!samePlannedBatch(s,current))return;
                if(s.generationBudgetId!=null&&!s.generationBudgetId.equals(frozen.id()))
                    throw new BizException(8002,"任务已绑定其他分镜预算");
                if(s.generationBudgetDeniedReason!=null)return;
                if(charges==null)throw new BizException(1904,"规划计费暂不可用");
                if(s.generationChargeKey==null) {
                    boolean held=s.generationAdmissionKey==null
                            ? charges.holdPlanned(s.tenantId,chargeKey,s.accountId,s.generationPlanningActor,frozen.requested())
                            : charges.holdAdmittedPlanned(s.tenantId,chargeKey,s.accountId,s.generationPlanningActor,
                                    frozen.requested(),s.generationAdmissionKey);
                    if(!held)
                        throw new BizException(1904,"未能登记生成任务");
                    charges.describeTask(s.tenantId,chargeKey,s.generationReportSubmittedAt,s.generationReportTypes);
                    s.generationChargeKey=chargeKey;
                    s.generationChargeBaseline=s.materials.stream().map(m->m.id).toList();
                    s.generationBudgetId=frozen.id();
                    s.generationBudgetVideoSeconds=new LinkedHashMap<>(frozen.videoSeconds());
                } else if(!chargeKey.equals(s.generationChargeKey)||!frozen.id().equals(s.generationBudgetId)) {
                    throw new BizException(8002,"生成任务计费记录不匹配");
                }
            });
        } catch(BizException denied) {
            if(!Set.of(1903,1904,403).contains(denied.code()))throw denied;
            // The attempted hold transaction has rolled back. Persist a single
            // decision before sending it, so a lost engine reply is safe to repeat.
            saved=changeRun(current,s->{
                if(samePlannedBatch(s,current)&&s.generationChargeKey==null) {
                    releasePlanningAdmission(s);
                    s.generationBudgetId=frozen.id();
                    s.generationBudgetDeniedReason=denied.getMessage()+"，本次未生成素材";
                }
            });
        }
        if(!samePlannedBatch(saved,current)||!frozen.id().equals(saved.generationBudgetId))return true;
        boolean approved=saved.generationBudgetDeniedReason==null;
        if(approved&&!chargeKey.equals(saved.generationChargeKey))return true;
        // A reserved approval may already have reached the engine. After termination only poll its original receipt.
        if(approved&&teamStopping(saved.tenantId))return true;
        engine.post("/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(current.engineJobId)+"/render-budget",
                Map.of("store_id",saved.tenantId,"ai_plan_task_id",saved.enginePlanId,
                        "plan_id",frozen.id(),"decision",approved?"approve":"decline"));
        return true;
    }

    private static boolean samePlannedBatch(CreationState s,CreationState expected) {
        return plannedBatch(s)&&"RUNNING".equals(s.generationStatus)
                &&Objects.equals(s.engineJobId,expected.engineJobId)&&Objects.equals(s.enginePlanId,expected.enginePlanId);
    }
    private final CreationStore store;
    @org.springframework.beans.factory.annotation.Autowired
    private SupportRedoQueue supportRedo;
    private final AdPlanRepository plans;
    private final AdPlanCreativeBindingStore bindings;
    private final CreationQianchuanGateway qc;
    private final CreationEngineClient engine;
    private final ObjectMapper json;
    private final CreationAssetImporter importer;
    @org.springframework.beans.factory.annotation.Autowired
    private com.lynx.ad.modules.creative.application.StudioMaterials studioMaterials;
    private final AssetUploadService assets;
    private final CarouselService carousels;
    private final CreationPayloadBuilder payloads;
    private final BillingTrialService billing;
    private final TransactionTemplate tx;
    private final CreationMaterialProcessing materialProcessing;
    private final CreationRegeneration regeneration;
    private final Object[] recommendationLocks=java.util.stream.IntStream.range(0,64).mapToObj(i->new Object()).toArray();
    private PlanTransferStore transfers;
    private MaterialCreativeContextService creativeContexts;
    private AssetSyncReconciliationService assetReconciliation;
    private GenerationResultNotice generationNotices;
    @org.springframework.beans.factory.annotation.Autowired public void generationNotices(GenerationResultNotice value){
        generationNotices=value;
        regeneration.generationNotices(value);
    }
    private com.lynx.ad.modules.identity.application.AuthorizationCapabilityService authorizationCapabilities;
    @org.springframework.beans.factory.annotation.Autowired public void authorizationCapabilities(com.lynx.ad.modules.identity.application.AuthorizationCapabilityService value){authorizationCapabilities=value;}
    private com.lynx.ad.modules.delivery.infrastructure.persistence.DraftProductStore draftProducts;
    @org.springframework.beans.factory.annotation.Autowired public void draftProducts(com.lynx.ad.modules.delivery.infrastructure.persistence.DraftProductStore value){draftProducts=value;}
    @org.springframework.beans.factory.annotation.Autowired public void assetReconciliation(AssetSyncReconciliationService value){assetReconciliation=value;}
    @org.springframework.beans.factory.annotation.Autowired public void creativeContexts(MaterialCreativeContextService value){creativeContexts=value;}
    @org.springframework.beans.factory.annotation.Autowired public void transferStore(PlanTransferStore value){transfers=value;}
    private PublishedCompositionService compositions;
    @org.springframework.beans.factory.annotation.Autowired public void compositions(PublishedCompositionService value){compositions=value;}
    private PublishedMaterialService publishedMaterials;
    private PublishedMaterialPreview publishedPreview;
    @org.springframework.beans.factory.annotation.Autowired public void publishedPreview(PublishedMaterialPreview value){publishedPreview=value;}
    private CreationTitleRegeneration titleRegeneration;
    @org.springframework.beans.factory.annotation.Autowired public void titleRegeneration(CreationTitleRegeneration value){titleRegeneration=value;}
    private PublishedVideoAudits publishedVideoAudits;
    @org.springframework.beans.factory.annotation.Autowired public void publishedVideoAudits(PublishedVideoAudits value){publishedVideoAudits=value;}
    public Map<String,String> videoAudits(TenantId tenant,String requested) {
        return publishedVideoAudits.read(tenant,requested,store.get(tenant.value(),sharedId(tenant,requested,false)));
    }
    @org.springframework.beans.factory.annotation.Autowired public void publishedMaterials(PublishedMaterialService value){publishedMaterials=value;}
    @org.springframework.beans.factory.annotation.Autowired public void carouselPlatform(CarouselPlatformService value){materialProcessing.carouselPlatform(value);}
    /** Products, titles and media have one canonical state for both physical mode plans. */
    private String sharedId(TenantId tenant,String id,boolean write) {
        if(id==null || id.isBlank() || transfers==null)return id;
        var g=transfers.group(tenant,new PlanId(id));if(g==null)return id;
        var member=plans.findById(tenant,new PlanId(id)).orElseThrow(()->new BizException(1403,"计划不存在或不属于当前账户"));
        var root=plans.findById(tenant,new PlanId(g.root())).orElseThrow(()->new BizException(1403,"共享素材所属计划不存在"));
        if(!member.accountId().equals(root.accountId()) || !member.awemeId().equals(root.awemeId()) || !id.equals(g.target(member.setting().bidType())))
            throw new BizException(1403,"共享素材的账户或投放方式关联不一致");
        if(write)transfers.assertIdle(tenant,new PlanId(id));
        return g.root();
    }
    public CreationWorkflowService(CreationStore store,AdPlanRepository plans,AdPlanCreativeBindingStore bindings,
            CreationQianchuanGateway qc,CreationEngineClient engine,ObjectMapper json,CreationAssetImporter importer,
            AssetUploadService assets,CarouselService carousels,CreationPayloadBuilder payloads,BillingTrialService billing,PlatformTransactionManager manager) {
        this.store=store;this.plans=plans;this.bindings=bindings;this.qc=qc;this.engine=engine;this.json=json;this.importer=importer;this.assets=assets;this.carousels=carousels;this.payloads=payloads;this.billing=billing;this.tx=new TransactionTemplate(manager);this.materialProcessing=new CreationMaterialProcessing(assets,carousels);this.regeneration=new CreationRegeneration(store,engine);
    }
    public record Selection(String planId,Integer revision,String accountId,String awemeId,List<String> productIds) {}
    public record Goal(int revision,String name,String smartBidType,BigDecimal budget,BigDecimal roi2Goal,String scheduleType,String startDate,String endDate) {}
    public record Version(int revision) {}
    public record Analysis(int revision, boolean refresh) {}
    public record Step(int revision,Integer step) {}
    public record Visibility(int revision,Boolean hideInAweme) {}
    public record Generate(int revision,List<String> productIds,CreationState.VideoStyle videoStyle,
                           CreationState.BatchGenerationCounts counts) {
        public Generate(int revision,List<String> productIds) { this(revision,productIds,null,null); }
        public Generate(int revision,List<String> productIds,CreationState.VideoStyle style) { this(revision,productIds,style,null); }
    }
    public record Addition(int revision,String productId,String type,String description,String requestId) {}
    public record MaterialSelection(int revision,String productId,String type,String videoAssetId,String coverAssetId,List<String> imageAssetIds,String carouselId,List<String> titles,String addedVia) {
        public MaterialSelection(int revision,String productId,String type,String videoAssetId,String coverAssetId,List<String> imageAssetIds,String carouselId,List<String> titles){this(revision,productId,type,videoAssetId,coverAssetId,imageAssetIds,carouselId,titles,null);}
    }
    public record Feedback(int revision,List<String> reasons,String description) {}
    public record VersionDecision(int revision,String decision,String sourceId) {
        public VersionDecision(int revision,String decision){this(revision,decision,null);}
    }
    public record Publish(int revision,int packageVersion,String requestKey) {}
    public record Titles(int revision,List<String> titles) {}
    public record Reconcile(String qcPlanId) {}
    public CreationState get(TenantId tenant,String requestedId) {
        String id=sharedId(tenant,requestedId,false);
        var s=store.get(tenant.value(),id);
        s=reconcileDraftSchedule(tenant,s);
        if(titleRegeneration!=null)s=titleRegeneration.refresh(s);
        // This changes only an unpublished draft's selection. Engine history,
        // OSS objects and already uploaded platform assets remain available.
        if(s.materials.stream().anyMatch(m->"product_reference".equals(m.deliverySource))) {
            var selection=json.convertValue(s,CreationState.class);
            if(!isSupportRedo(selection)&&selection.retireReferenceAlternatives()) {
                try{s=store.mutate(tenant.value(),id,s.revision,state->{if(!isSupportRedo(state))state.retireReferenceAlternatives();});}
                catch(BizException conflict){if(conflict.code()!=1404)throw conflict;s=store.get(tenant.value(),id);}
            }
        }
        s=recheckLegacyBatchTitlesOnRead(s);
        s=reconcileGenerationOnRead(s);
        s=refreshGeneratedFiles(tenant,s);
        s.products=new ArrayList<>(currentProductPrices(tenant,s));
        var assetDetails=materialProcessing.hydrate(tenant,s);
        // Reactivate older drafts whose aggregate FAILED status previously stopped all polling.
        var recovering=s.materials.stream().filter(m->!m.excludedFromDelivery&&m.syncRecoveryStartedAt==0&&CreationSyncRecovery.systemIssue(m)
                &&!Set.of("REJECTED","FAILED").contains(m.processing.reviewStatus())).collect(java.util.stream.Collectors.toMap(m->m.id,m->m.status));
        if(!recovering.isEmpty()&&s.accountId!=null&&Set.of("NONE","FAILED").contains(s.publishStatus)) {
            s=store.mutate(tenant.value(),id,null,state->{
                if(!Set.of("NONE","FAILED").contains(state.publishStatus))return;
                for(var m:state.materials)if(recovering.containsKey(m.id)&&!m.excludedFromDelivery&&Objects.equals(m.status,recovering.get(m.id))&&m.syncRecoveryStartedAt==0){m.failureStage="SYNC";m.syncRecoveryStartedAt=System.currentTimeMillis();m.status="PROCESSING";}
            });
            assetDetails=materialProcessing.hydrate(tenant,s);
        }
        var repaired=reconcileDuplicateSelections(tenant,s,assetDetails);
        if(repaired!=s){s=repaired;assetDetails=materialProcessing.hydrate(tenant,s);}
        boolean refreshedFiles=canRefreshGeneratedFiles(s);
        for(var m:s.materials) {
            if(refreshedFiles&&"READY".equals(m.status)&&m.generatedAt==null&&m.engineJobId!=null&&m.engineMaterialId!=null)
                m.generatedAt=importer.cachedGeneratedAt(tenant,m.engineJobId,m.engineMaterialId);
            m.previewUrl=previewUrl(tenant,m.videoAssetId!=null?m.videoAssetId:m.audioAssetId,assetDetails);
            if("VIDEO".equals(m.type)) {
                var video=m.videoAssetId==null?null:assetDetails.get(m.videoAssetId);
                m.width=video!=null&&video.width()!=null&&video.width()>0?video.width():null;
                m.height=video!=null&&video.height()!=null&&video.height()>0?video.height():null;
                var duration=video==null||video.storageMetadata()==null?null:video.storageMetadata().durationMs();
                m.durationSec=duration!=null&&duration>0?duration/1000.0:null;
            }
            m.posterUrl=previewUrl(tenant,m.coverAssetId,assetDetails);
            m.imageUrls=new ArrayList<>();
            for(String ref:m.imageAssetIds){String url=previewUrl(tenant,ref,assetDetails);if(url!=null&&!url.isBlank())m.imageUrls.add(url);}
            if(m.posterUrl==null&&!m.imageUrls.isEmpty())m.posterUrl=m.imageUrls.getFirst();
            // Signed engine download URLs are never returned to the browser.
            m.sourceUrls.clear();m.importedAssets.clear();
        }
        if(creativeContexts!=null)creativeContexts.hydrate(s);
        if(publishedPreview!=null)publishedPreview.project(tenant,requestedId,s,assetDetails);
        if(charges!=null&&s.regeneration!=null&&s.regeneration.chargeKey!=null&&"FAILED".equals(s.generationStatus)) {
            var receipt=charges.receipt(tenant.value(),s.regeneration.chargeKey);
            if(receipt!=null)s.regeneration.chargedPoints=receipt.points();
        }
        if(charges!=null&&!s.generationAdditions.isEmpty()) {
            var last=s.generationAdditions.getLast();
            if("SUCCEEDED".equals(last.status)||"FAILED".equals(last.status)) {
                var receipt=charges.receipt(tenant.value(),"addition:"+s.planId+":"+last.id);
                if(receipt!=null) {
                    last.chargedPoints=receipt.points();
                }
            }
        }
        return s;
    }
    private CreationState reconcileDraftSchedule(TenantId tenant,CreationState snapshot) {
        if(CreationDraftSchedule.correction(snapshot,LocalDate.now(ZoneId.of("Asia/Shanghai")))==null)return snapshot;
        try{return store.mutate(tenant.value(),snapshot.planId,snapshot.revision,s->{if(refreshDraftSchedule(s))s.changed();});}
        catch(BizException conflict){if(conflict.code()!=1404)throw conflict;return store.get(tenant.value(),snapshot.planId);}
    }
    private boolean refreshDraftSchedule(CreationState s) {
        var schedule=CreationDraftSchedule.correction(s,LocalDate.now(ZoneId.of("Asia/Shanghai")));
        if(schedule==null)return false;
        s.startDate=schedule.startDate().toString();s.endDate=schedule.endDate().toString();
        if(plans!=null)plans.findById(new TenantId(s.tenantId),new PlanId(s.planId))
                .filter(p->p.qcPlanId().isEmpty()&&p.status()==PlanStatus.DRAFT).ifPresent(p->{
                    var previous=p.setting();p.updateSetting(new DeliverySetting(previous.bidType(),previous.dailyBudget(),previous.roi2Goal(),schedule,previous.audience()));plans.save(p);
                });
        return true;
    }
    // Only the asset queue may resume proven failures. Never restart generation,
    // assemble a carousel, publish or settle a charge during receipt recovery.
    public void recoverConfirmedMedia(CreationState s) {
        if(s.accountId==null||!CreationMaterialSelections.repairable(s)||s.productRunsActive
                ||isSupportRedo(s)||!Set.of("FAILED","SUCCEEDED","NONE").contains(s.generationStatus)
                ||s.materials.stream().noneMatch(m->CreationSyncRecovery.recoveryCandidate(s,m))||teamStopping(s.tenantId))return;
        try{store.assertRecoveryAllowed(s);}catch(BizException denied){return;}
        var tenant=new TenantId(s.tenantId);
        var hydrated=materialProcessing.hydrate(tenant,s);
        var confirmed=new HashSet<String>();
        var selections=new CreationMaterialSelections(assets,tenant,hydrated);
        for(var m:s.materials){
            if(!CreationSyncRecovery.recoveryCandidate(s,m)||!CreationSyncRecovery.storedAndReviewed(m))continue;
            if(!m.pendingVersion()&&(s.activeMaterials().size()>=100||selections.contains(s,m)))continue;
            if(!"SUCCEEDED".equals(m.processing.syncStatus())) {
                if("VIDEO".equals(m.type)) {
                    assets.resumeGeneratedSync(tenant,hydrated.get(m.videoAssetId),s.accountId);
                    assets.resumeGeneratedSync(tenant,hydrated.get(m.coverAssetId),s.accountId);
                }
                continue;
            }
            try{payloads.validateReceipt(s,m,false);confirmed.add(m.id);}
            catch(BizException notReady){/* Keep the preview separate from the publishable set. */}
        }
        if(confirmed.isEmpty())return;
        try{store.mutate(tenant.value(),s.planId,s.revision,current->{
            store.assertRecoveryAllowed(current);
            if(!CreationMaterialSelections.repairable(current)||current.productRunsActive||isSupportRedo(current)
                    ||current.publishedEdit!=null||!Objects.equals(current.accountId,s.accountId))return;
            boolean added=false,versionReady=false;
            for(var m:current.materials){
                if(!confirmed.contains(m.id)||!CreationSyncRecovery.recoveryCandidate(current,m))continue;
                if(!m.pendingVersion()&&(current.activeMaterials().size()>=100||selections.contains(current,m)))continue;
                m.excludedFromDelivery=false;m.status="READY";m.error=null;
                CreationSyncRecovery.settle(m,MaterialProcessing.legacy(m),false,System.currentTimeMillis());
                if(m.pendingVersion())versionReady=true;else added=true;
            }
            if(added)current.mediaChanged();
            else if(versionReady)current.changed(); // Pending alternatives still require the user's decision.
        });}catch(BizException conflict){if(conflict.code()!=1404)throw conflict;}
    }
    private CreationState reconcileDuplicateSelections(TenantId tenant,CreationState snapshot,Map<String,AssetUploadService.Detail> hydrated) {
        if(!CreationMaterialSelections.repairable(snapshot))return snapshot;
        var selections=new CreationMaterialSelections(assets,tenant,hydrated);
        if(selections.duplicateIds(snapshot).isEmpty())return snapshot;
        try{return store.mutate(tenant.value(),snapshot.planId,snapshot.revision,s->{
            if(!CreationMaterialSelections.repairable(s))return;
            var duplicates=selections.duplicateIds(s);
            if(s.materials.removeIf(m->duplicates.contains(m.id))){
                for(String id:duplicates)if(!s.removedMaterialIds.contains(id))s.removedMaterialIds.add(id);
                s.mediaChanged();
            }
        });}catch(BizException conflict){if(conflict.code()!=1404)throw conflict;return store.get(tenant.value(),snapshot.planId);}
    }
    private CreationState reconcileGenerationOnRead(CreationState s) {
        if(s.publishedEdit!=null&&"SUCCEEDED".equals(s.publishedEdit.status))return s;
        // This also repairs legacy rows with work_pending=0. The existing lease
        // prevents a page read and the background worker from importing twice.
        if(engine==null||Set.of("QUEUED","RUNNING").contains(s.analysisStatus)||!s.hasFailedGenerationSummary()
                ||System.currentTimeMillis()-s.generationReconciledAt<30000||!store.claim(s))return s;
        try {
            // Reopening a draft after the background budget expires still gets
            // one throttled result read, without restarting automatic retries.
            if(s.generationReconciliationAttempts>=10)store.mutate(s.tenantId,s.planId,null,current->{
                if(Objects.equals(current.engineJobId,s.engineJobId)&&current.hasFailedGenerationSummary())current.generationReconciliationAttempts=9;
            });
            process(s);
            return store.get(s.tenantId,s.planId);
        }catch(BizException unavailable){return store.get(s.tenantId,s.planId);}
        catch(RuntimeException unavailable){
            // The failed outcome/notice transaction has already rolled back. Optional
            // reconciliation must not prevent reading the durable plan and previews.
            log.warn("Generation reconciliation failed while reading plan {}; returning saved state",s.planId,unavailable);
            return store.get(s.tenantId,s.planId);
        }
        finally{store.release(s);}
    }

    private CreationState recheckLegacyBatchTitlesOnRead(CreationState snapshot) {
        if(engine==null||assets==null||importer==null)return snapshot;
        var candidates=GeneratedBatchTitleRecovery.candidates(snapshot);
        if(candidates.isEmpty()||!store.claim(snapshot))return snapshot;
        try {
            store.assertExecutionAllowed(snapshot);
            var tenant=new TenantId(snapshot.tenantId);
            var eligible=candidates.stream().filter(candidate->GeneratedBatchTitleRecovery.isLegacyManual(candidate,
                    assets.detail(tenant,candidate.oldAssetId()))).toList();
            if(eligible.isEmpty())return snapshot; // Includes new-profile results: do not submit another review.
            var job=engine.get("/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(snapshot.engineJobId)
                    +"?store_id="+CreationEngineClient.query(snapshot.tenantId));
            var replacements=new LinkedHashMap<GeneratedBatchTitleRecovery.Candidate,String>();
            for(var candidate:eligible)if(GeneratedBatchTitleRecovery.hasOriginalTitles(snapshot,job,candidate)) {
                String key=snapshot.planId+":batch-titles:"+snapshot.engineJobId+":"+candidate.productId()+":"+hash(candidate.text());
                String asset=importer.ingestGeneratedBatchTitles(tenant,new UserId(snapshot.userId),key,candidate.text());
                if(asset!=null&&!asset.equals(candidate.oldAssetId()))replacements.put(candidate,asset);
            }
            if(replacements.isEmpty())return snapshot;
            return store.mutate(snapshot.tenantId,snapshot.planId,snapshot.revision,state->{
                if(!Objects.equals(snapshot.engineJobId,state.engineJobId))return;
                var current=GeneratedBatchTitleRecovery.candidates(state);
                for(var entry:replacements.entrySet()) {
                    var candidate=entry.getKey();if(!current.contains(candidate))continue;
                    String newAsset=entry.getValue();
                    state.titlePools.get(candidate.productId()).customTextAssetId=newAsset;
                    for(var material:state.materials)if(candidate.materialIds().contains(material.id)) {
                        material.status="PROCESSING";material.failureStage=null;material.failureCode=null;
                        material.error=null;material.processing=null;
                        state.batchTitleRecheckTargets.put(material.id,newAsset);
                    }
                }
                if(!state.batchTitleRecheckTargets.isEmpty()) {
                    state.generationStatus=TITLE_RECHECK;
                    state.generationMessage="素材已生成，正在重新核验标题";
                    state.changed();
                }
            });
        }catch(BizException unavailable){return store.get(snapshot.tenantId,snapshot.planId);}
        catch(RuntimeException unavailable){
            log.warn("Generated title recovery was not applied for plan {}",snapshot.planId,unavailable);
            return store.get(snapshot.tenantId,snapshot.planId);
        }finally{store.release(snapshot);}
    }

    /** Recheck the text result against the existing media references, never import, upload, generate or settle again. */
    private void finishLegacyBatchTitleRechecks(CreationState snapshot) {
        if(!"succeeded".equals(snapshot.engineTerminalStatus)||!Objects.equals(snapshot.engineJobId,snapshot.engineTerminalJobId)
                ||snapshot.generationChargeKey!=null||!Set.of("NONE","FAILED").contains(snapshot.publishStatus))return;
        record Outcome(String asset,String stage,String error) {}
        var tenant=new TenantId(snapshot.tenantId);
        var outcomes=new LinkedHashMap<String,Outcome>();
        for(var material:snapshot.materials) {
            String asset=snapshot.batchTitleRecheckTargets.get(material.id);
            if(asset==null||!asset.equals(CreationPayloadBuilder.effectiveTitleAssetId(snapshot,material)))continue;
            var title=assets.detail(tenant,asset).aiReview();
            if(title==null||Set.of("QUEUED","RUNNING","PENDING").contains(title.status()))continue;
            if(!"APPROVED".equals(title.status())) {
                outcomes.put(material.id,new Outcome(asset,"REVIEW",title.summary()==null?title.errorMessage():title.summary()));
                continue;
            }
            try {
                payloads.materialReady(snapshot,material);
                outcomes.put(material.id,new Outcome(asset,null,null));
            }catch(BizException notReady){
                var progress=materialProcessing.inspect(snapshot,material).progress();
                // A title approval must not turn an already queued media upload into a failure.
                if("SYNC".equals(progress.stage())&&Set.of("PENDING","RUNNING").contains(progress.syncStatus())
                        &&videoUploadPending(snapshot,material))continue;
                String stage=Set.of("REGISTRATION","REVIEW","SYNC").contains(progress.stage())?progress.stage():"VALIDATION";
                outcomes.put(material.id,new Outcome(asset,stage,notReady.getMessage()));
            }
        }
        if(outcomes.isEmpty())return;
        store.mutate(snapshot.tenantId,snapshot.planId,snapshot.revision,state->{
            if(!TITLE_RECHECK.equals(state.generationStatus)||!Objects.equals(snapshot.engineJobId,state.engineJobId))return;
            for(var material:state.materials) {
                var result=outcomes.get(material.id);
                if(result==null||!Objects.equals(result.asset(),state.batchTitleRecheckTargets.get(material.id))
                        ||!Objects.equals(result.asset(),CreationPayloadBuilder.effectiveTitleAssetId(state,material)))continue;
                material.status=result.stage()==null?"READY":"FAILED";
                material.failureStage=result.stage();material.error=result.error();material.processing=null;
                state.batchTitleRecheckTargets.remove(material.id);
            }
            if(state.batchTitleRecheckTargets.isEmpty()) {
                boolean ready=!state.materials.isEmpty()&&state.materials.stream().allMatch(m->"READY".equals(m.status))
                        &&state.generationCounts.stream().allMatch(c->c.total()==null||c.completed()>=c.total());
                state.generationStatus=ready?"SUCCEEDED":"FAILED";
                state.generationMessage=ready?"素材已就绪":"部分素材暂不可用，可继续使用已就绪素材";
                state.generationStage="finished";
                if(ready)state.progress=100;
            }
            state.changed();
        });
    }
    private boolean videoUploadPending(CreationState state,CreationState.Material material) {
        var tenant=new TenantId(state.tenantId);
        return List.of(material.videoAssetId,material.coverAssetId).stream().anyMatch(id->assets.detail(tenant,id).syncs().stream()
                .anyMatch(sync->Objects.equals(state.accountId,sync.accountId())&&Set.of("QUEUED","RUNNING").contains(sync.status())));
    }
    private boolean canRefreshGeneratedFiles(CreationState snapshot) {
        return importer!=null&&Set.of("NONE","FAILED").contains(snapshot.publishStatus)
                &&Set.of("SUCCEEDED","FAILED").contains(snapshot.generationStatus);
    }
    private CreationState refreshGeneratedFiles(TenantId tenant,CreationState snapshot) {
        if(!canRefreshGeneratedFiles(snapshot))return snapshot;
        var replacements=new LinkedHashMap<String,CreationState.Material>();
        for(var old:snapshot.materials) {
            if(old.engineJobId==null||old.engineMaterialId==null)continue;
            try {
                var next=json.convertValue(old,CreationState.Material.class);
                if(old.videoAssetId!=null)next.videoAssetId=latestFile(tenant,snapshot,old,"VIDEO","VIDEO");
                if(old.coverAssetId!=null)next.coverAssetId=latestFile(tenant,snapshot,old,"COVER","IMAGE");
                if(old.audioAssetId!=null)next.audioAssetId=latestFile(tenant,snapshot,old,"AUDIO","AUDIO");
                for(int i=0;i<old.imageAssetIds.size();i++)next.imageAssetIds.set(i,latestFile(tenant,snapshot,old,"IMAGE_"+i,"IMAGE"));
                boolean changed=!Objects.equals(old.videoAssetId,next.videoAssetId)||!Objects.equals(old.coverAssetId,next.coverAssetId)
                        ||!Objects.equals(old.audioAssetId,next.audioAssetId)||!old.imageAssetIds.equals(next.imageAssetIds);
                if(!changed)continue;
                next.importedAssets.clear();
                if(next.videoAssetId!=null)next.importedAssets.put("VIDEO",next.videoAssetId);
                if(next.coverAssetId!=null)next.importedAssets.put("COVER",next.coverAssetId);
                if(next.audioAssetId!=null)next.importedAssets.put("AUDIO",next.audioAssetId);
                for(int i=0;i<next.imageAssetIds.size();i++)next.importedAssets.put("IMAGE_"+i,next.imageAssetIds.get(i));
                if("CAROUSEL".equals(next.type))next.carouselId=null;
                next.status="PROCESSING";next.error=null;
                next.failureStage=null;next.failureCode=null;next.excludedFromDelivery=false;
                next.syncRecoveryStartedAt=0;next.syncRecoveryNextAt=0;next.syncRecoveryFailures=0;
                replacements.put(old.id,next);
            }catch(BizException unavailable){/* Keep durable previews when the engine is temporarily unavailable. */}
        }
        if(replacements.isEmpty())return snapshot;
        try {
            return store.mutate(tenant.value(),snapshot.planId,snapshot.revision,state->{
                if(!Set.of("NONE","FAILED").contains(state.publishStatus))return;
                for(int i=0;i<state.materials.size();i++) {
                    var updated=replacements.get(state.materials.get(i).id);
                    if(updated!=null)state.materials.set(i,updated);
                }
                state.mediaChanged();
            });
        }catch(BizException conflict){if(conflict.code()!=1404)throw conflict;return store.get(tenant.value(),snapshot.planId);}
    }
    private String latestFile(TenantId tenant,CreationState state,CreationState.Material material,String component,String kind) {
        return importer.reference(tenant,new UserId(state.userId),state.planId+":"+material.id+":"+component,
                material.engineJobId,material.engineMaterialId,component,kind,"CAROUSEL".equals(material.type)?null:state.accountId,"CAROUSEL".equals(material.type));
    }
    private String previewUrl(TenantId tenant,String asset,Map<String,AssetUploadService.Detail> cache) {
        if(asset==null)return null;
        try{var detail=cache.computeIfAbsent(asset,id->assets.detail(tenant,id));return detail==null?null:detail.url();}catch(BizException ignored){return null;}
    }
    private List<CreationState.Product> currentProductPrices(TenantId tenant,CreationState state) {
        if(qc==null || state.products.isEmpty())return state.products;
        try {
            var next=qc.refreshPrices(tenant,state.accountId,state.awemeId,state.products);
            // A metadata refresh must never change the saved product membership.
            if(next!=null && next.stream().map(CreationState.Product::qcProductId).toList().equals(ids(state)))return next;
        }catch(BizException unavailable){/* Saved plans remain readable after authorization expires. */}
        return state.products.stream().map(p->new CreationState.Product(p.productId(),p.qcProductId(),p.name(),p.price(),p.userPrice(),p.imageUrl(),p.category(),p.stock(),p.tags(),p.unavailableReasons(),p.priceInfo()==null?null:p.priceInfo().staleCopy(),p.channelId(),p.draft(),p.sales(),p.imageUrls(),p.brandName())).toList();
    }
    public CreationState select(TenantId tenant,Selection requested) {
        var request=new Selection(sharedId(tenant,requested.planId,true),requested.revision,requested.accountId,requested.awemeId,requested.productIds);
        writable(tenant,WriteAction.SAVE_PLAN);
        var selected=qc.selected(tenant,request.accountId,request.awemeId,request.productIds);
        return tx.execute(status->{
            if(draftProducts!=null)draftProducts.assertAvailable(tenant.value(),request.accountId,request.productIds,request.planId);
            if(request.planId==null||request.planId.isBlank()) {
                var setting=new DeliverySetting(SmartBidType.CUSTOM,Money.zero(),Optional.empty(),Schedule.fromNow(),AudienceJson.empty());
                String name=LocalDateTime.now(ZoneId.of("Asia/Shanghai")).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_商品全域投放_HH:mm:ss"))+"_"+UUID.randomUUID().toString().substring(0,3);
                var plan=AdPlan.draft(tenant,new AccountId(request.accountId),new AwemeId(request.awemeId),new PlanName(name),setting,request.productIds.stream().map(QcProductId::new).toList());
                plans.save(plan);bindProducts(plan);
                var s=new CreationState();s.planId=plan.id().value();s.tenantId=tenant.value();s.userId=TenantContext.userId().value();
                s.accountId=request.accountId;s.awemeId=request.awemeId;s.name=name;s.products=new ArrayList<>(selected);
                s.skipProductAnalysis=true;
                s.basicAnalysis=ProductBasicAnalysisService.analyze(s.products);store.insert(s);return s;
            }
            return store.mutate(tenant.value(),request.planId,request.revision,s->{
                selectionEditable(s);if(!s.accountId.equals(request.accountId)||!s.awemeId.equals(request.awemeId))throw new BizException(1403,"切换账户后请建立新的草稿");
                var next=selected.stream().map(CreationState.Product::qcProductId).toList();var previous=s.products.stream().map(CreationState.Product::qcProductId).toList();
                if(!ProductBasicAnalysisService.fingerprint(s.products).equals(ProductBasicAnalysisService.fingerprint(selected))) {
                    releaseRetiredAnalysis(s);
                    s.reachedStep=s.reachedStep();
                    s.groupingDecision=null;s.analysisStatus="NONE";s.analysis=null;s.analysisConfirmation=null;s.analysisRequestId=null;s.analysisStartedAt=0;s.analysisError=null;s.analysisRefreshRequested=false;
                }
                if(!new HashSet<>(previous).equals(new HashSet<>(next)))
                    com.lynx.ad.modules.delivery.domain.service.CreationProductSelection.apply(s,selected);
                if(s.engineJobId!=null&&s.generationGroupProducts.isEmpty())for(int n=0;n<s.products.size();n++)s.generationGroupProducts.put("group-"+(n+1),s.products.get(n).qcProductId());
                s.products=new ArrayList<>(selected);s.basicAnalysis=ProductBasicAnalysisService.analyze(s.products);
                if(s.publishedEdit!=null)return;
                var p=plan(s);p.replaceProducts(request.productIds.stream().map(QcProductId::new).toList());plans.save(p);bindProducts(p);
            });
        });
    }
    public CreationState analyze(TenantId tenant,String requestedId,Version v) {
        return analyze(tenant,requestedId,new Analysis(v.revision,false));
    }
    public CreationState analyze(TenantId tenant,String requestedId,Analysis v) {
        throw new BizException(1403,"商品智能分析已停用，选好商品即可继续，组合推荐可跳过");
    }
    public CreationState recommendations(TenantId tenant,String requestedId) {
        return recommendations(tenant,requestedId,false);
    }
    public CreationState recommendations(TenantId tenant,String requestedId,boolean force) {
        String id=sharedId(tenant,requestedId,true);
        synchronized(recommendationLocks[Math.floorMod(Objects.hash(tenant.value(),id),recommendationLocks.length)]) {
            var s=store.get(tenant.value(),id);
            if(CreationRecommendationPolicy.reusable(s.recommendations,s,Instant.now(),force))return s;
            var response=qc.recommendations(tenant,s.accountId,s.awemeId,ids(s));
            return store.mutate(tenant.value(),id,null,state->{
                if(!CreationRecommendationPolicy.sameScope(s,state))throw new BizException(1404,"商品或账户已调整，请重新获取平台推荐");
                if(!Objects.equals(s.recommendations,state.recommendations))return;
                state.recommendations=CreationRecommendationPolicy.withLastBudget(s.recommendations,response,state,Instant.now());
                state.changed();
            });
        }
    }
    public CreationState goal(TenantId tenant,String requestedId,Goal g) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);
        return store.mutate(tenant.value(),id,g.revision,s->{
            editable(s);requireBasicAnalysis(s);
            if(s.publishedEdit!=null)throw new BizException(1403,"商品素材调整中沿用原投放目标，请返回计划修改页调整预算、ROI、日期或名称");
            if(g.smartBidType==null||!Set.of("CUSTOM","CONSERVATIVE","SMART_BID_CUSTOM","SMART_BID_CONSERVATIVE").contains(g.smartBidType))throw new BizException(1402,"请选择有效的投放方式");
            int previousReached=s.reachedStep();
            s.name=DeliveryInputPolicy.text(g.name);s.smartBidType=SmartBidType.fromOcean(g.smartBidType).name();s.budget=g.budget;
            s.roi2Goal="CUSTOM".equals(s.smartBidType)?g.roi2Goal:null;s.scheduleType=g.scheduleType;s.startDate=g.startDate;s.endDate=g.endDate;
            CreationPayloadBuilder.settings(s);
            // Goal edits retain visited steps; settings validation still guards entry to materials.
            s.reachedStep=previousReached;
            var p=plan(s);var name=new PlanName(s.name);
            if(plans.existsUnfinishedName(tenant,p.awemeId(),name,Optional.of(p.id())))throw new BizException(1402,"同一抖音号已有同名计划，请修改计划名称");
            p.rename(name);p.updateSetting(new DeliverySetting(SmartBidType.fromOcean(s.smartBidType),Money.ofYuan(s.budget),Optional.ofNullable(s.roi2Goal).map(RoiGoal::new),
                    "DATE_RANGE".equals(s.scheduleType)?new Schedule(ScheduleType.DATE_RANGE,LocalDate.parse(s.startDate),LocalDate.parse(s.endDate)):Schedule.fromNow(),AudienceJson.empty()));
            plans.save(p);s.step=3;s.changed();
        });
    }
    public CreationState step(TenantId tenant,String requestedId,Step request) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);
        if(request.step==null||request.step<1||request.step>3)throw new BizException(1402,"草稿编辑步骤须为 1–3");
        return store.mutate(tenant.value(),id,request.revision,s->{
            if(s.publishedEdit!=null&&!"DRAFT".equals(s.publishedEdit.status))throw new BizException(1403,"保存结果待核查，请先核查原计划");
            if(s.qcPlanId!=null||!Set.of("NONE","FAILED").contains(s.publishStatus))throw new BizException(1403,"计划正在发布或已发布，不可修改草稿");
            if(request.step>=2)requireBasicAnalysis(s);
            boolean refreshed=request.step==3&&refreshDraftSchedule(s);
            if(request.step==3&&(s.step!=3||refreshed))CreationPayloadBuilder.settings(s);
            // Navigation changes no creative content and must preserve an already confirmed package.
            int reached=s.reachedStep();
            if(s.step!=request.step||reached<request.step||refreshed){s.reachedStep=Math.max(reached,request.step);s.step=request.step;s.revision++;}
        });
    }
    public CreationState visibility(TenantId tenant,String requestedId,Visibility request) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);
        if(request.hideInAweme==null)throw new BizException(1402,"请选择素材可见性");
        return store.mutate(tenant.value(),id,request.revision,s->{
            editable(s);
            if(s.hideInAweme!=request.hideInAweme){s.hideInAweme=request.hideInAweme;s.mediaChanged();}
        });
    }
    public CreationState generate(TenantId tenant,String requestedId,Generate g) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,g.productIds != null && !g.productIds.isEmpty() ? WriteAction.GENERATE_CREATIVE : WriteAction.SAVE_PLAN);
        if(authorizationCapabilities!=null && g.productIds!=null && !g.productIds.isEmpty())authorizationCapabilities.requireMaterials(tenant,store.get(tenant.value(),id).accountId);
        return store.mutate(tenant.value(),id,g.revision,s->{
            editable(s);refreshDraftSchedule(s);CreationPayloadBuilder.settings(s);
            requireBasicAnalysis(s);
            if(g.productIds==null||!ids(s).containsAll(g.productIds))throw new BizException(1503,"请选择当前计划中的商品生成素材");
            var decisions=new LinkedHashSet<>(s.generationSelection==null?List.<String>of():s.generationSelection);decisions.addAll(g.productIds);
            s.generationSelection=new ArrayList<>(decisions);s.generationPendingProductIds.clear();
            if(g.productIds.isEmpty()) { s.step=3;s.revision++;return; }
            s.generationVideoStyle=g.videoStyle;
            var selected=new LinkedHashSet<>(g.productIds);
            var counts=g.counts==null?DEFAULT_BATCH_COUNTS:g.counts;
            validateBatchCounts(s,selected,counts);
            releasePlanningAdmission(s);
            s.generationRequestedCounts=counts;
            s.generationPlanFirst=counts.videos()>0&&charges!=null&&engine.plannedGenerationEnabled();
            if(s.generationPlanFirst)s.pendingAdditionId=null;
            // The queued dispatcher has no browser session; retain the actual submitting user for any asset mix.
            s.generationPlanningActor=TenantContext.current().map(p->p.userId().value()).orElse(s.userId);
            s.generationBudgetId=null;s.generationBudgetDeniedReason=null;s.generationBudgetVideoSeconds.clear();
            s.generationVideoCeilingSeconds=counts.videos()==0?null:
                    s.generationPlanFirst?PlannedGenerationBudget.videoCeiling(planFirstVideoCeiling):
                    MaterialPointUsage.videoCeiling(directorVideoCeiling);
            s.generationReportSubmittedAt=Instant.now();
            s.generationSubmissionId=null;
            s.productRuns.clear();s.productBatchKey=null;s.productRunsActive=false;
            s.pendingAdditionId=null;
            s.generationGroupProducts.clear();for(int n=0;n<s.products.size();n++)s.generationGroupProducts.put("group-"+(n+1),s.products.get(n).qcProductId());
            s.generationRetry=null;s.regeneration=null;s.generationProductIds=new ArrayList<>(new LinkedHashSet<>(g.productIds));s.generationStatus="QUEUED";s.generationMessage="等待 AI 引擎生成";s.previousEngineJobId=s.engineJobId;s.engineJobId=null;s.engineTerminalStatus=null;s.engineTerminalJobId=null;s.pendingRegenerationId=null;s.progress=0;s.changed();
            s.directGenerationOriginCharge=null;s.directGenerationOriginJob=null;
            s.generationStage="queued";s.generationCounts.clear();s.generationIssues.clear();s.generationImportedTitles.clear();s.resetGenerationReconciliation();
            String batch=id+":"+(s.revision-1);
            if(selected.size()==1){
                admitProduct(s,batch);
                return;
            }
            // All admissions are made in this one draft transaction, before any
            // child can settle. Each child gets its own engine plan for recovery.
            s.productBatchKey=UUID.randomUUID().toString();s.enginePlanId=null;s.previousEngineJobId=null;
            for(var entry:s.generationGroupProducts.entrySet()){
                String product=entry.getValue();
                if(!selected.contains(product))continue;
                var run=new ProductGeneration();run.groupId=entry.getKey();
                var child=run.view(s,product);
                admitProduct(child,batch+":"+run.groupId);
                run.save(s,child);s.productRuns.put(product,run);
            }
            s.generationReportTypes=s.productRuns.values().stream().flatMap(run->run.reportTypes.stream()).distinct().toList();
            ProductGeneration.summarize(s);
        });
    }

    private void admitProduct(CreationState s,String key){
        var counts=s.generationRequestedCounts;
        var requested=new HashMap<String,Integer>();
        var media=Map.of("VIDEO",counts.videos(),"IMAGE",counts.productCards(),"CAROUSEL",counts.carousels());
        s.generationReportTypes=new ArrayList<>();
        media.forEach((type,count)->{
            s.generationCounts.add(new CreationState.GenerationCount(type,0,count));
            if(count<=0)return;
            s.generationReportTypes.add(type);
            MaterialPointUsage.reserve(type,count,Objects.requireNonNullElse(s.generationVideoCeilingSeconds,30))
                    .forEach((kind,quantity)->requested.merge(kind,quantity,Integer::sum));
        });
        int titles=counts.automaticTitles()?ProductTitlePool.availableBatchSlots(ProductTitlePool.of(s,s.generationProductIds.getFirst())):counts.fixedTitles();
        if(titles>0){requested.put("title",titles);s.generationReportTypes.add("TITLE");}
        if(!counts.automaticTitles())s.generationCounts.add(new CreationState.GenerationCount("TITLE",0,titles));
        if(s.generationPlanFirst){
            s.generationSubmissionId=UUID.randomUUID().toString();
            s.generationAdmissionKey="postpaid:plan:"+key;
            charges.admitPlanning(s.tenantId,s.generationAdmissionKey,s.accountId,s.generationPlanningActor);
        }else holdGeneration(s,"initial:"+key,requested,s.generationReportTypes);
    }

    private static void validateBatchCounts(CreationState state,Set<String> products,CreationState.BatchGenerationCounts counts) {
        if(List.of(counts.videos(),counts.productCards(),counts.carousels()).stream().anyMatch(n->n<0||n>5)
                ||counts.fixedTitles()<0||counts.fixedTitles()>10
                ||counts.media()+counts.fixedTitles()==0)
            throw new BizException(1503,"每款商品最多生成 5 条视频、5 套商品卡片、5 套图文"
                    +(counts.automaticTitles()?"":"、10 个标题")+"，至少生成一项");
        if(state.activeMaterials().size()+counts.media()*products.size()>100)
            throw new BizException(1503,"本次生成与已有素材合计不能超过 100 条");
        for(String product:products) {
            if(counts.fixedTitles()>0&&counts.fixedTitles()>ProductTitlePool.availableCustomSlots(ProductTitlePool.of(state,product)))
                throw new BizException(1503,"本次生成与商品已有标题合计超过上限，请减少标题数量");
        }
    }
    public CreationState addition(TenantId tenant,String requestedId,Addition request) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.GENERATE_CREATIVE);
        String description=request.description==null?"":request.description.strip();
        if(request.requestId==null||!request.requestId.matches("[A-Za-z0-9_-]{1,64}")||request.type==null||!Set.of("VIDEO","IMAGE","CAROUSEL").contains(request.type)
                ||description.codePointCount(0,description.length())>50)throw new BizException(1503,"请选择素材类型，生成描述最多50字，并提供有效请求ID");
        return store.mutate(tenant.value(),id,null,s->{
            var existing=s.generationAdditions.stream().filter(r->request.requestId.equals(r.id)).findFirst();
            if(existing.isPresent()) {
                var r=existing.get();
                if(!Objects.equals(r.productId,request.productId)||!r.type.equals(request.type)||!r.description.equals(description))throw new BizException(1404,"同一请求ID不能用于不同的生成要求");
                return;
            }
            if(authorizationCapabilities!=null)authorizationCapabilities.requireMaterials(tenant,s.accountId);
            if(s.revision!=request.revision)throw new BizException(1404,"草稿已更新，请刷新后重试");
            editable(s);refreshDraftSchedule(s);CreationPayloadBuilder.settings(s);
            requireBasicAnalysis(s);
            var product=s.products.stream().filter(p->Objects.equals(p.qcProductId(),request.productId)).findFirst().orElseThrow(()->new BizException(1503,"商品不属于当前计划"));
            if(product.imageUrl()==null||product.imageUrl().isBlank())throw new BizException(1503,"商品主图缺失，无法生成素材");
            if(s.activeMaterials().size()>=100)throw new BizException(1503,"每个计划最多使用100个素材");
            holdGeneration(s,"addition:"+id+":"+request.requestId,MaterialPointUsage.reserve(request.type,1),List.of(request.type));
            var body=new LinkedHashMap<String,Object>();body.put("store_id",s.tenantId);body.put("ai_plan_task_id",s.enginePlanId);body.put("request_id",request.requestId);
            String actor=TenantContext.current().map(p->p.userId().value()).orElse(s.userId);
            if(actor!=null&&!actor.isBlank())body.put("generation_actor",Map.of("user_id",actor,"delivery_plan_id",id));
            body.put("product_id",request.productId);body.put("target",additionTarget(request.type));body.put("instruction",description);
            body.put("budget",s.budget);if(s.roi2Goal!=null)body.put("roi",s.roi2Goal);
            var p=engineProduct(product);p.put("image_urls",generationImages(product));body.put("product",p);
            if(creativeContexts!=null)creativeContexts.hydrate(s);
            body.put("existing_materials",s.materials.stream().filter(m->request.productId.equals(m.productId)).map(m->{var previous=new LinkedHashMap<String,Object>();previous.put("product_id",m.productId);previous.put("material_id",m.engineMaterialId==null?m.id:m.engineMaterialId);previous.put("material_type",additionTarget(m.type));previous.put("title",m.title==null?"":m.title);if(m.creativeProfile!=null)previous.put("creative_profile",m.creativeProfile);previous.put("copy_excerpt",m.text==null?"":m.text.substring(0,Math.min(500,m.text.length())));return previous;}).toList());
            for(int n=s.materials.size()-1;n>=0;n--){var m=s.materials.get(n);if(request.productId.equals(m.productId)&&m.engineJobId!=null&&m.groupId!=null){body.put("job_id",m.engineJobId);body.put("group_id",m.groupId);if(m.enginePlanId!=null){body.put("ai_plan_task_id",m.enginePlanId);s.enginePlanId=m.enginePlanId;}break;}}
            var r=new CreationState.GenerationAddition();r.id=request.requestId;r.productId=request.productId;r.type=request.type;r.description=description;r.status="QUEUED";r.createdAt=Instant.now().toString();r.engineRequest=json.valueToTree(body);
            s.regeneration=null;s.generationAdditions.add(r);s.pendingAdditionId=r.id;s.engineTerminalStatus=null;s.engineTerminalJobId=null;s.generationProductIds=new ArrayList<>(List.of(r.productId));s.generationStatus="QUEUED";s.generationMessage="等待生成新增素材";s.generationStage="queued";s.progress=0;
            s.productRuns.clear();s.productBatchKey=null;
            s.generationCounts=new ArrayList<>(List.of(new CreationState.GenerationCount(r.type,0,1)));s.generationIssues.clear();s.resetGenerationReconciliation();s.revision++;
        });
    }
    public record RetryGeneration(int revision,String type,String productId,String slotId) {
        public RetryGeneration(int revision,String type){this(revision,type,null,null);}
    }
    public record DeleteGenerationFailure(int revision,String productId,String type,String slotId) {}
    private static CreationState.GenerationIssue failure(CreationState s,String productId,String type,String slotId) {
        if(productId==null||slotId==null||slotId.isBlank())throw new BizException(1503,"请选择失败的素材");
        return s.generationIssues.stream().filter(i->Objects.equals(productId,i.productId())&&Objects.equals(type,i.type())&&slotId.equals(i.slotId()))
                .filter(i->!s.generationIssueDismissed(i))
                .filter(i->s.materials.stream().noneMatch(m->Objects.equals(m.id,i.materialId())))
                .findFirst().orElseThrow(()->new BizException(1503,"失败项已更新，请刷新后重试"));
    }
    public CreationState deleteGenerationFailure(TenantId tenant,String requestedId,DeleteGenerationFailure request) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.SAVE_PLAN);
        return store.mutate(tenant.value(),id,request.revision,root->{
            editable(root);
            var run=root.productRuns.get(request.productId);
            var s=run==null?root:run.view(root,request.productId);
            var issue=failure(s,request.productId,request.type,request.slotId);
            s.dismissedGenerationIssues.add(new CreationState.GenerationIssueDismissal(s.engineJobId,issue.productId(),issue.type(),issue.slotId()));
            s.generationIssues.remove(issue);
            s.generationCounts.replaceAll(c->c.type().equals(issue.type())?new CreationState.GenerationCount(c.type(),c.completed(),
                    c.total()==null?null:Math.max(c.completed(),c.total()-1),Math.max(0,c.failed()-1)):c);
            s.changed();
            if(run!=null){run.save(root,s);ProductGeneration.summarize(root);}
        });
    }
    public CreationState retryGeneration(TenantId tenant,String requestedId,RetryGeneration request) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.GENERATE_CREATIVE);
        if(!Set.of("VIDEO","IMAGE","CAROUSEL").contains(Objects.toString(request.type,"")))throw new BizException(1503,"请选择重试的素材类型");
        if(authorizationCapabilities!=null)authorizationCapabilities.requireMaterials(tenant,store.get(tenant.value(),id).accountId);
        var reserved=store.mutate(tenant.value(),id,request.revision,root->{
            editable(root);
            if(root.productRuns.isEmpty()){
                reserveRetry(root,id,request);
                return;
            }
            int selected=0;
            for(var entry:root.productRuns.entrySet()){
                String product=entry.getKey();
                var run=entry.getValue();
                if(request.productId!=null&&!product.equals(request.productId))continue;
                if(run.job==null||run.counts.stream().noneMatch(c->request.type.equals(c.type())&&c.failed()>0))continue;
                var child=run.view(root,product);
                if(request.productId==null&&run.issues.stream().noneMatch(i->request.type.equals(i.type())
                        &&i.slotId()!=null&&!i.previewOnly()&&!child.generationIssueDismissed(i)
                        &&!SupportRedoIsolation.blocksRetry(child,i)))continue;
                reserveRetry(child,id,request);
                child.generationRetry.status="QUEUED";child.generationStatus="QUEUED";child.progress=0;
                run.save(root,child);
                selected++;
            }
            if(selected==0)throw new BizException(1503,"当前类型没有已确认的失败生成项");
            root.productBatchKey=UUID.randomUUID().toString();
            ProductGeneration.summarize(root);
        });
        if(reserved.productRuns.isEmpty())sendRetry(reserved);
        return get(tenant,id);
    }
    private void reserveRetry(CreationState s,String id,RetryGeneration request){
        if(s.engineJobId==null||s.enginePlanId==null||s.generationCounts.stream().noneMatch(c->c.type().equals(request.type)&&c.failed()>0))throw new BizException(1503,"当前类型没有已确认的失败生成项");
        var retry=new CreationState.GenerationRetry();retry.requestId=UUID.randomUUID().toString();retry.type=request.type;retry.status="SENDING";
        var issues=request.productId!=null||request.slotId!=null?List.of(failure(s,request.productId,request.type,request.slotId)):
                s.generationIssues.stream().filter(i->request.type.equals(i.type())&&!s.generationIssueDismissed(i)&&i.slotId()!=null).toList();
        var eligible=issues.stream().filter(i->!SupportRedoIsolation.blocksRetry(s,i)).toList();
        if((request.slotId!=null||request.productId!=null)&&eligible.size()!=issues.size())
            throw new BizException(1503,"该失败位置已结束补做等待，请从原订单查看核对结果");
        var failed=eligible.stream().filter(i->!i.previewOnly()).toList();
        if(failed.isEmpty()&&issues.stream().anyMatch(CreationState.GenerationIssue::previewOnly))
            throw new BizException(1503,"素材已生成，音轨待复核，不应重新生成画面");
        retry.targets=failed.stream().map(i->new CreationState.GenerationRetryTarget(i.productId(),i.slotId())).distinct().toList();
        if(retry.targets.isEmpty()&&SupportRedoIsolation.hasClosedSlot(s,retry.type))
            throw new BizException(1503,"此类型没有可单独核实的其他失败项，不会重试已结束等待的素材");
        if(retry.targets.isEmpty()&&s.dismissedGenerationIssues.stream().anyMatch(d->Objects.equals(s.engineJobId,d.jobId())))throw new BizException(1503,"当前没有可重试的失败项，请刷新后重试");
        int count=retry.targets.isEmpty()?s.generationCounts.stream().filter(c->c.type().equals(request.type)).mapToInt(CreationState.GenerationCount::failed).sum():retry.targets.size();
        holdGeneration(s,"retry:"+id+":"+retry.requestId,MaterialPointUsage.reserve(request.type,count),List.of(request.type));
        s.generationRetry=retry;
        s.generationStatus="UNCERTAIN";s.generationMessage="正在提交失败项重试，成功素材已保留";s.changed();
    }
    private void sendRetry(CreationState reserved){
        try {
            if (charges!=null) charges.validate(reserved.tenantId,reserved.generationChargeKey);
            var body=new LinkedHashMap<String,Object>();body.put("store_id",reserved.tenantId);body.put("ai_plan_task_id",reserved.enginePlanId);body.put("type",reserved.generationRetry.type);body.put("request_id",reserved.generationRetry.requestId);
            if(!reserved.generationRetry.targets.isEmpty())body.put("targets",reserved.generationRetry.targets);
            var response=engine.post("/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(reserved.engineJobId)+"/retry-failed",body);
            acceptGenerationRetry(reserved,response);
        }catch(BizException error){
            if(error.code()!=8003)changeRun(reserved,s->{finishGeneration(s,true);s.generationRetry.status="FAILED";s.generationStatus="FAILED";s.generationMessage=error.getMessage();});
        }
    }
    private void acceptGenerationRetry(CreationState snapshot,JsonNode receipt) {
        var retry=snapshot.generationRetry;
        if(receipt==null||!snapshot.engineJobId.equals(receipt.path("job_id").asText())||!snapshot.tenantId.equals(receipt.path("store_id").asText())||!retry.type.equals(receipt.path("type").asText())||!retry.requestId.equals(receipt.path("request_id").asText()))return;
        if(!retry.targets.isEmpty()&&!json.valueToTree(retry.targets).equals(receipt.path("targets")))return;
        String status=receipt.path("status").asText();
        changeRun(snapshot,s->{
            if(s.generationRetry==null||!retry.requestId.equals(s.generationRetry.requestId))return;
            if("ACCEPTED".equals(status)){s.generationRetry.status="ACCEPTED";s.regeneration=null;s.pendingRegenerationId=null;s.engineTerminalStatus=null;s.engineTerminalJobId=null;s.generationStatus="RUNNING";s.generationMessage="失败项重试已提交，成功素材已保留";s.resetGenerationReconciliation();}
            else if("FAILED".equals(status)){finishGeneration(s,true);s.generationRetry.status="FAILED";s.generationStatus="FAILED";s.generationMessage="失败项未能提交，请核对原任务与失败原因";}
        });
    }
    public CreationState keepProductGroup(TenantId tenant,String requestedId,Version request) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.SAVE_PLAN);
        return store.mutate(tenant.value(),id,request.revision,s->{editable(s);requireBasicAnalysis(s);if(!"KEEP_CURRENT".equals(s.groupingDecision)){s.groupingDecision="KEEP_CURRENT";s.revision++;}});
    }
    private static String additionTarget(String type){return switch(type){case "VIDEO"->"video";case "IMAGE"->"product_card";case "CAROUSEL"->"image_text";default->throw new BizException(1503,"不支持的素材类型");};}
    private static CreationState.GenerationAddition additionRecord(CreationState s,String id){return s.generationAdditions.stream().filter(r->r.id.equals(id)).findFirst().orElseThrow(()->new BizException(1503,"新增素材任务不存在"));}
    public record DraftTarget(String planId,String planName,int revision,String productId,String videoAssetId,
                              String coverAssetId,String title,boolean alreadyAdded) {}
    public record DraftOption(DraftTarget target) {}

    public DraftOption studioDraft(TenantId tenant,String actor,StudioService.SavedFilm film) {
        var usage=draftProducts.forProduct(tenant.value(),film.binding(),film.product());
        if(usage.isEmpty())return new DraftOption(null);
        String id=usage.get().planId();
        if(!id.equals(sharedId(tenant,id,false)))return new DraftOption(null);
        var state=store.get(tenant.value(),id);
        if(!actor.equals(state.userId)||!film.binding().equals(state.accountId)||!film.aweme().equals(state.awemeId)
                || !ids(state).contains(film.product()))return new DraftOption(null);
        studioEditable(state,film.aweme());
        var video=new CreationState.Material();
        video.type="VIDEO";video.videoAssetId=film.video();video.productId=film.product();
        boolean present=new CreationMaterialSelections(assets,tenant).contains(state,video);
        return new DraftOption(new DraftTarget(id,usage.get().planName(),state.revision,film.product(),film.video(),
                film.cover(),film.title(),present));
    }

    private static void studioEditable(CreationState s,String aweme) {
        editable(s);
        if(s.qcPlanId!=null||s.publishedEdit!=null||s.materialEditPending()||aweme!=null&&!aweme.equals(s.awemeId))
            throw new BizException(1503,"工作台成片只能加入同一抖音号下可编辑的未发布草稿");
    }

    private void checkStudioSync(TenantId tenant,String asset,String account) {
        var detail=assets.detail(tenant,asset);
        if(!detail.isAigc())throw new BizException(1503,"工作台素材来源异常，请先核对视频和封面");
        if(!"STORED".equals(detail.storageStatus())||detail.syncs().stream().anyMatch(row->
                account.equals(row.accountId())&&("FAILED".equals(row.status())||"REJECTED".equals(row.reviewStatus()))))
            throw new BizException(1503,"工作台素材同步或审核异常，请先在素材中心处理");
    }

    public CreationState add(TenantId tenant,String requestedId,MaterialSelection request) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);var initial=store.get(tenant.value(),id);appendable(initial);
        if(!ids(initial).contains(request.productId))throw new BizException(1503,"素材对应商品不属于当前计划");
        if(request.addedVia!=null&&!Set.of("LIBRARY","UPLOAD").contains(request.addedVia))throw new BizException(1503,"不支持的素材添加方式");
        var m=new CreationState.Material();m.id=UUID.randomUUID().toString();m.productId=request.productId;m.type=request.type;
        m.addedVia=request.addedVia;
        m.videoAssetId=request.videoAssetId;m.coverAssetId=request.coverAssetId;m.imageAssetIds=request.imageAssetIds==null?new ArrayList<>():new ArrayList<>(request.imageAssetIds);
        m.carouselId=request.carouselId;
        var selections=new CreationMaterialSelections(assets,tenant);
        if(selections.contains(initial,m))return initial;
        if(initial.revision!=request.revision)throw new BizException(1404,"草稿已更新，请刷新后重试");
        var studio = studioMaterials != null && "VIDEO".equals(m.type) && m.videoAssetId != null
                ? studioMaterials.resolve(tenant.value(), initial.accountId, m.productId, m.videoAssetId) : null;
        if (studio != null) {
            studioEditable(initial,studio.aweme());
            checkStudioSync(tenant,m.videoAssetId,initial.accountId);
            checkStudioSync(tenant,studio.cover(),initial.accountId);
            m.coverAssetId=studio.cover();
            m.addedVia="LIBRARY";
        }
        var supplied = studio == null ? request.titles : List.of(studio.title());
        m.titles=CreationManualSelectionPolicy.titles(initial,request.productId,request.type,supplied).stream().filter(Objects::nonNull).map(DeliveryInputPolicy::text).filter(x->!x.isEmpty()).distinct().toList();
        DeliveryInputPolicy.titles(m.titles,true);
        m.title=m.titles.getFirst();
        List<String> targetAssets=new ArrayList<>();
        if("VIDEO".equals(m.type)){requireKind(tenant,m.videoAssetId,"VIDEO");if(m.coverAssetId==null||m.coverAssetId.isBlank())m.coverAssetId=assets.videoCover(tenant,new UserId(initial.userId),m.videoAssetId);requireKind(tenant,m.coverAssetId,"IMAGE");assets.attachPreview(tenant,m.videoAssetId,m.coverAssetId);targetAssets.addAll(List.of(m.videoAssetId,m.coverAssetId));}
        else if("IMAGE".equals(m.type)){if(m.imageAssetIds.isEmpty())throw new BizException(1503,"请选择图片");for(String a:m.imageAssetIds){requireKind(tenant,a,"IMAGE");CreationPayloadBuilder.cardImage(assets.detail(tenant,a));targetAssets.add(a);}}
        else if("CAROUSEL".equals(m.type)){
            var b=carousels.detail(tenant,m.carouselId);
            if(!Set.of("APPROVED","NOT_REQUIRED").contains(b.aiReview().status()))throw new BizException(1503,"图文质检未通过或引擎图文尚未就绪");
            m.imageAssetIds=b.parts().stream().filter(p->p.role().equals("IMAGE")).map(p->p.asset().id()).toList();
            m.audioAssetId=b.parts().stream().filter(p->p.role().equals("AUDIO")).map(p->p.asset().id()).findFirst().orElse(null);
            targetAssets.addAll(b.parts().stream().filter(p->!p.role().equals("TEXT")).map(p->p.asset().id()).toList());
        }
        else throw new BizException(1503,"不支持的素材类型");
        for(String a:targetAssets)assets.ensureTarget(tenant,a,initial.accountId);
        m.textAssetId=importer.ingest(tenant,new UserId(initial.userId),id+":"+m.id+":text",String.join("\n",m.titles),"TEXT",null,false);
        return store.mutate(tenant.value(),id,null,s->{appendable(s);
            // Check again under the row lock, including retries whose response was lost.
            if(selections.contains(s,m))return;
            if(s.revision!=request.revision)throw new BizException(1404,"草稿已更新，请刷新后重试");
            if(studio!=null) {
                studioEditable(s,studio.aweme());
                if(!initial.accountId.equals(s.accountId)||!ids(s).contains(m.productId))
                    throw new BizException(1404,"草稿账户或商品已变化，请重新选择");
            }
            if(s.activeMaterials().size()>=100)throw new BizException(1503,"每个计划最多使用 100 个素材");s.materials.add(m);s.mediaChanged();});
    }
    public CreationState remove(TenantId tenant,String requestedId,String material,Feedback feedback) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);
        var result=store.mutate(tenant.value(),id,feedback.revision,s->{
            var m=find(s,material);
            if(m.pendingVersion()||s.materials.stream().anyMatch(v->m.id.equals(v.reviewSourceId)&&v.pendingVersion()))throw new BizException(1503,"请先处理该素材的新版本，再删除素材");
            if("CREATED".equals(s.publishStatus)&&publishedMaterials!=null) {
                publishedMaterials.reserve(tenant,requestedId,s,m,"delete");recordFeedback(s,material,"delete",feedback);s.changed();
            } else {editable(s);recordFeedback(s,material,"delete",feedback);if(creativeContexts!=null)creativeContexts.removed(s,m);s.removedMaterialIds.add(m.id);s.materials.remove(m);s.mediaChanged();}
        });
        return PublishedMaterialService.pending(result)&&publishedMaterials!=null?publishedMaterials.process(result):result;
    }
    public CreationState retryContext(TenantId tenant,String requestedId,String material){
        String id=sharedId(tenant,requestedId,false);writable(tenant,WriteAction.SAVE_PLAN);
        var s=store.get(tenant.value(),id);var m=find(s,material);
        if(!"READY".equals(m.status))throw new BizException(1503,"素材就绪后才能分析场景");
        creativeContexts.retry(s,m);return s;
    }
    public CreationState titles(TenantId tenant,String requestedId,String material,Titles request) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);var s=store.get(tenant.value(),id);editable(s);find(s,material);
        var titles=request.titles==null?List.<String>of():request.titles.stream().filter(Objects::nonNull).map(DeliveryInputPolicy::text).filter(x->!x.isBlank()).distinct().toList();
        DeliveryInputPolicy.titles(titles,true);
        String key=id+":"+material+":titles:"+hash(String.join("\n",titles));
        String text=importer.ingest(tenant,new UserId(s.userId),key,String.join("\n",titles),"TEXT",null,false);
        return store.mutate(tenant.value(),id,request.revision,state->{editable(state);var m=find(state,material);m.titles=new ArrayList<>(titles);m.title=titles.getFirst();m.textAssetId=text;m.status="PROCESSING";m.error=null;state.mediaChanged();});
    }
    public record ProductTitles(int revision,String kind,List<String> titles) {}
    public record RegenerateTitle(int revision,String kind,int index,String original) {}
    public record GenerateTitle(int revision,String kind,String requestId) {}
    public CreationState generateTitle(TenantId tenant,String requestedId,String product,GenerateTitle request) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.GENERATE_CREATIVE);
        var s=store.get(tenant.value(),id);
        if(!Set.of("CUSTOM","CARD").contains(Objects.toString(request.kind,"")))throw new BizException(1503,"标题类型不合法");
        if(request.requestId==null||!request.requestId.matches("[A-Za-z0-9_-]{1,64}"))throw new BizException(1503,"标题请求标识不合法");
        if(s.titleGeneration!=null&&request.requestId.equals(s.titleGeneration.requestId)) {
            if(!s.titleGeneration.addition||!product.equals(s.titleGeneration.productId)||!request.kind.equals(s.titleGeneration.kind))throw new BizException(1404,"标题请求标识已用于其他操作");
            return s;
        }
        editable(s);
        if(s.revision!=request.revision)throw new BizException(1404,"草稿版本已变化，请刷新后新增标题");
        return titleRegeneration.add(s,product,request.kind,request.requestId);
    }
    public CreationState regenerateTitle(TenantId tenant,String requestedId,String product,RegenerateTitle request) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.GENERATE_CREATIVE);
        var s=store.get(tenant.value(),id);editable(s);
        if(s.revision!=request.revision)throw new BizException(1404,"草稿版本已变化，请刷新后修改标题");
        if(!Set.of("CUSTOM","CARD").contains(Objects.toString(request.kind,"")))throw new BizException(1503,"标题类型不合法");
        return titleRegeneration.submit(s,product,request.kind,request.index,request.original);
    }
    /** Ad copy belongs to a product pool; editing it never reuploads or regenerates visual files. */
    public CreationState productTitles(TenantId tenant,String requestedId,String product,ProductTitles request) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.SAVE_PLAN);
        var s=store.get(tenant.value(),id);
        if(s.revision!=request.revision)throw new BizException(1404,"草稿版本已变化，请刷新后修改标题");
        if(s.products.stream().noneMatch(p->p.qcProductId().equals(product)))throw new BizException(1503,"商品不属于当前草稿");
        if(!Set.of("CUSTOM","CARD").contains(Objects.toString(request.kind,"")))throw new BizException(1503,"标题类型不合法");
        var titles=request.titles==null?List.<String>of():request.titles.stream().map(DeliveryInputPolicy::text).toList();
        boolean card="CARD".equals(request.kind);
        editableTitlePool(s,product,request.kind,titles);
        var pool=ProductTitlePool.of(s,product);var previous=ProductTitlePool.values(pool,card);
        if(previous.equals(titles))return s;
        if(s.publishedEdit==null)ProductTitlePool.validate(titles,card);
        else {
            if(titles.isEmpty())throw new BizException(1503,"当前类型至少保留一条投放标题");
            PublishedEditTitles.requireValid(PublishedEditTitles.rows(product,card,previous,titles));
        }
        var all=new HashSet<>(card?pool.customTitles:pool.cardTitles);all.addAll(titles);
        if(all.size()>30&&(s.publishedEdit==null||all.size()>PublishedEditTitles.unique(pool)))throw new BizException(1503,"每个商品最多使用30条不同标题");
        String content=String.join("\n",titles),key=id+":"+product+":"+request.kind+":titles:"+hash(content);
        var user=new UserId(s.userId);
        String text=s.publishedEdit==null?importer.ingest(tenant,user,key,content,"TEXT",null,false):importer.storePublishedTitleEdit(tenant,user,key,content);
        var updated=pool;
        return store.mutate(tenant.value(),id,request.revision,state->{
            editableTitlePool(state,product,request.kind,titles);
            com.lynx.ad.modules.delivery.domain.service.ProductTitlePool.generated(updated,card).retainAll(titles);
            if(card){updated.cardTitles=new ArrayList<>(titles);updated.cardTextAssetId=text;}
            else{updated.customTitles=new ArrayList<>(titles);updated.customTextAssetId=text;}
            state.titlePools.put(product,updated);state.mediaChanged();
        });
    }
    public CreationState recheck(TenantId tenant,String requestedId,String material,Version v) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);
        return store.mutate(tenant.value(),id,v.revision,s->{editable(s);var m=find(s,material);m.status="PROCESSING";m.error=null;s.mediaChanged();});
    }
    /** Requeue only definite failed component uploads; never acknowledge an uncertain receipt or call generation. */
    public record MaterialSyncVerification(String materialId,int revision,String state,String message,MaterialProcessing processing) {}
    /** Read platform receipts only. In particular, do not call get(): it can import/generate on read. */
    public MaterialSyncVerification verifyMaterialSync(TenantId tenant,String requestedId,String material,Version version) {
        var initial=store.get(tenant.value(),sharedId(tenant,requestedId,false));
        if(initial.revision!=version.revision)throw new BizException(1404,"草稿已更新，请读取当前草稿后再次核查");
        var selected=find(initial,material);
        var refs=new LinkedHashSet<String>(selected.importedAssets.values());
        refs.add(selected.videoAssetId);refs.add(selected.coverAssetId);refs.add(selected.audioAssetId);refs.addAll(selected.imageAssetIds);
        if(selected.carouselId!=null&&carousels!=null)for(var part:carousels.detail(tenant,selected.carouselId).parts())if(!"TEXT".equals(part.role()))refs.add(part.asset().id());
        record Candidate(String asset,com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository.Sync sync) {}
        var candidates=new ArrayList<Candidate>();
        for(String ref:refs) {
            if(ref==null||ref.isBlank())continue;
            var detail=assets.detail(tenant,ref);if("TEXT".equals(detail.kind()))continue;
            detail.syncs().stream().filter(s->initial.accountId.equals(s.accountId())&&"UNCERTAIN".equals(s.status())).findFirst().ifPresent(s->candidates.add(new Candidate(ref,s)));
        }
        // One bounded metadata request per action; cycle through components rather than scanning an account.
        candidates.sort(Comparator.comparing(c->c.sync().verification()==null||c.sync().verification().checkedAt()==null?Instant.EPOCH:c.sync().verification().checkedAt()));
        String state="NOT_REQUIRED",message="当前没有待确认的文件上传，本次没有上传或生成请求。";
        if(!candidates.isEmpty()) {
            var next=candidates.getFirst();
            var result=assetReconciliation.reconcile(tenant,next.asset(),initial.accountId);
            state=result.state();message=result.message();
            if(candidates.size()>1)message+=" 本次核查一个文件组件，其他组件可继续核查。";
        }
        var progress=materialProcessing.inspect(initial,selected).progress();
        if(candidates.isEmpty()&&progress.components().stream().anyMatch(c->"CAROUSEL".equals(c.component())&&"UNCERTAIN".equals(c.syncStatus()))) {
            state="INCOMPLETE";message="文件组件已读取；图文组合创建缺少可核验的组合 ID，保留待确认状态，不会重复创建。";
        }else if(candidates.isEmpty()&&Set.of("UNKNOWN","UNCERTAIN").contains(progress.syncStatus())) {
            state="INCOMPLETE";message="现有上传记录缺少可核查的回执证据，已保留当前状态；本次不会上传、生成或创建图文。";
        }
        return new MaterialSyncVerification(material,initial.revision,state,message,progress);
    }
    public CreationState retryMaterialSync(TenantId tenant,String requestedId,String material,Version version) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.SAVE_PLAN);
        var initial=store.get(tenant.value(),id);
        if(initial.revision!=version.revision)throw new BizException(1404,"草稿已更新，请刷新后重试");
        if("CREATED".equals(initial.publishStatus)&&find(initial,material).pendingVersion()&&publishedMaterials!=null)publishedMaterials.requireEditor(tenant,requestedId,initial);else editable(initial);
        if(!store.claim(initial))throw new BizException(1403,"素材正在处理，请稍后核查状态");
        CreationState reserved=null;
        try {
            var inspected=materialProcessing.inspect(initial,find(initial,material));
            if("UNCERTAIN".equals(inspected.progress().syncStatus()))throw new BizException(1523,"千川上传结果待确认，请先核对平台上传记录，不会重复上传");
            if(!inspected.progress().canRetrySync())throw new BizException(1503,inspected.progress().message()==null?"当前素材没有可重试的失败同步项":inspected.progress().message());
            reserved=store.mutate(tenant.value(),id,version.revision,state->{
                var m=find(state,material);
                if("CREATED".equals(state.publishStatus)&&m.pendingVersion()&&publishedMaterials!=null)publishedMaterials.requireEditor(tenant,requestedId,state);else editable(state);
                m.status="PROCESSING";m.error=null;m.failureStage=null;
                if(m.generationRequestId!=null)state.generationAdditions.stream().filter(r->r.id.equals(m.generationRequestId)&&"FAILED".equals(r.status)).findFirst().ifPresent(r->{r.status="IMPORTING";r.error=null;state.pendingAdditionId=r.id;});
                if(m.engineJobId!=null&&m.engineJobId.equals(state.engineJobId)) {
                    state.generationStatus="IMPORTING";state.generationStage="syncing";state.generationMessage="产物已保留，正在重新同步失败组件";
                }
                state.mediaChanged();
            });
            for(String asset:inspected.retryAssets())assets.retry(tenant,asset,initial.accountId,false);
            return reserved;
        }catch(BizException failure) {
            if(reserved!=null) {
                int revision=reserved.revision;
                store.mutate(tenant.value(),id,null,state->{if(state.revision==revision){var m=find(state,material);m.status="FAILED";m.failureStage="SYNC";m.error="同步重试未完成，请核查当前处理状态。已排队的组件不会重复提交。";}});
            }
            throw failure;
        }finally{store.release(initial);}
    }
    public CreationState repairTypography(TenantId tenant,String requestedId,String material,Version v) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);
        var s=store.get(tenant.value(),id);editable(s);
        if(s.revision!=v.revision)throw new BizException(1404,"草稿已更新，请刷新后重试");
        if(authorizationCapabilities!=null)authorizationCapabilities.requireMaterials(tenant,s.accountId);
        var original=find(s,material);
        String materialPlan=original.enginePlanId==null?s.enginePlanId:original.enginePlanId;
        if(original.engineMaterialId==null||original.engineJobId==null||original.groupId==null||materialPlan==null||!"READY".equals(original.status)
                ||!Set.of("pending","core_only","complete").contains(Objects.toString(original.typographyStatus,""))
                ||!Set.of("IMAGE","VIDEO").contains(original.type))
            throw new BizException(1503,"仅支持重排已就绪的 AI 图片或视频封面文字");
        String request=UUID.nameUUIDFromBytes((id+":"+material+":typography:"+v.revision).getBytes(StandardCharsets.UTF_8)).toString();
        var receipt=engine.post("/api/v1/capabilities/generation/materials/"+CreationEngineClient.query(original.engineMaterialId)+"/typography",
                Map.of("store_id",s.tenantId,"job_id",original.engineJobId,"ai_plan_task_id",materialPlan,
                        "group_id",original.groupId,"request_id",request));
        String mid=receipt.path("material_id").asText();
        String artwork="VIDEO".equals(original.type)?receipt.path("urls").path("cover_url").asText():receipt.path("urls").path("image_urls").path(0).asText();
        if(mid.isBlank()||mid.equals(original.engineMaterialId)||artwork.isBlank()
                ||!original.engineMaterialId.equals(receipt.path("parent_material_id").asText())
                ||!original.engineJobId.equals(receipt.path("job_id").asText())||!"succeeded".equals(receipt.path("status").asText()))
            throw new BizException(8002,"文字完善回执不匹配，原素材已保留");
        var next=json.convertValue(original,CreationState.Material.class);
        next.id=mid;next.engineMaterialId=mid;next.replacesId=original.id;next.status="PROCESSING";next.error=null;
        next.typographyStatus=receipt.path("typography_status").asText("pending");next.deliveryMode=receipt.path("delivery_mode").asText(null);
        next.sourceUrls.clear();next.importedAssets.clear();next.coverAssetId=null;
        if("VIDEO".equals(next.type)) {
            next.sourceUrls.put("COVER",artwork);
            if(next.videoAssetId!=null)next.importedAssets.put("VIDEO",next.videoAssetId);
        }else {
            next.generatedAt=CreationEngineClient.materialGeneratedAt(receipt);
            next.imageAssetIds=new ArrayList<>();next.sourceUrls.put("IMAGE_0",artwork);
        }
        return store.mutate(tenant.value(),id,v.revision,state->{
            state.productRuns.clear();state.productBatchKey=null;
            editable(state);find(state,material);next.enginePlanId=materialPlan;state.materials.add(next);state.engineJobId=original.engineJobId;state.enginePlanId=materialPlan;state.generationGroupProducts.clear();state.generationGroupProducts.put(original.groupId,original.productId);
            state.regeneration=null;state.engineTerminalStatus="succeeded";state.pendingRegenerationId=original.id;state.resetGenerationReconciliation();
            state.generationProductIds=new ArrayList<>(List.of(original.productId));state.generationStatus="IMPORTING";
            state.generationMessage="文字已处理，正在同步图片；原素材暂时保留";state.generationStage="syncing";state.progress=80;state.mediaChanged();
        });
    }
    public CreationState regenerate(TenantId tenant,String requestedId,String material,Feedback feedback) {
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.GENERATE_CREATIVE);
        if(authorizationCapabilities!=null)authorizationCapabilities.requireMaterials(tenant,store.get(tenant.value(),id).accountId);
        String instruction=com.lynx.ad.modules.delivery.domain.service.RegenerationPolicy.instruction(feedback.reasons,feedback.description);
        var reserved=store.mutate(tenant.value(),id,feedback.revision,state->{
            boolean published="CREATED".equals(state.publishStatus)&&publishedMaterials!=null;
            if(published)publishedMaterials.requireEditor(tenant,requestedId,state);else editable(state);
            var m=find(state,material);
            if(m.pendingVersion()||state.materials.stream().anyMatch(v->m.id.equals(v.reviewSourceId)&&v.pendingVersion()))throw new BizException(1503,"该素材已有待处理的新版本，请先查看新版本");
            if(m.engineMaterialId==null||m.engineJobId==null)throw new BizException(1503,"该素材为本地上传，请重新上传替换；AI 素材可重新生成");
            String materialPlan=m.enginePlanId==null?state.enginePlanId:m.enginePlanId;
            if(materialPlan==null||m.groupId==null||!Set.of("VIDEO","IMAGE","CAROUSEL").contains(Objects.toString(m.type,"")))throw new BizException(1503,"素材生成归属信息不完整，请先核查原任务");
            com.lynx.ad.modules.delivery.domain.service.RegenerationPolicy.reserve(state,System.currentTimeMillis());
            holdGeneration(state,"regenerate:"+id+":"+state.revision,MaterialPointUsage.reserve(m.type,1),List.of(m.type));
            if(published)publishedMaterials.reserve(tenant,requestedId,state,m,"regenerate");
            recordFeedback(state,material,"regenerate",feedback);
            var r=new CreationState.Regeneration();r.requestId=UUID.randomUUID().toString();r.sourceId=m.id;r.parentId=m.engineMaterialId;r.jobId=m.engineJobId;r.planTaskId=materialPlan;r.groupId=m.groupId;r.target=additionTarget(m.type);r.instruction=instruction;
            r.chargeKey=state.generationChargeKey;
            state.enginePlanId=materialPlan;state.generationGroupProducts.clear();state.generationGroupProducts.put(m.groupId,m.productId);
            state.productRuns.clear();state.productBatchKey=null;
            state.regeneration=r;state.engineJobId=m.engineJobId;state.engineTerminalStatus=null;state.engineTerminalJobId=null;state.pendingRegenerationId=m.id;
            state.generationProductIds=new ArrayList<>(List.of(m.productId));state.generationStatus="REVISING";state.generationMessage="正在提交本次素材修订，原素材已保留";state.progress=0;state.generationStage="queued";
            state.generationCounts=new ArrayList<>(List.of(new CreationState.GenerationCount(m.type,0,1)));state.generationIssues.clear();state.resetGenerationReconciliation();state.changed();
        });
        return regeneration.submit(reserved);
    }
    public CreationState resolveMaterialVersion(TenantId tenant,String requestedId,String material,VersionDecision request) {
        if(!Set.of("REPLACE","KEEP_BOTH","DISCARD").contains(Objects.toString(request.decision,"")))throw new BizException(1503,"请选择有效的新版本处理方式");
        String id=sharedId(tenant,requestedId,true);writable(tenant,WriteAction.SAVE_PLAN);
        var snapshot=store.get(tenant.value(),id);var candidate=find(snapshot,material);
        if(authorizationCapabilities!=null)authorizationCapabilities.requireMaterials(tenant,snapshot.accountId);
        if(candidate.reviewSourceId==null)throw new BizException(1503,"该素材不是待确认的新版本");
        if(request.sourceId!=null&&!request.sourceId.equals(candidate.reviewSourceId))throw new BizException(1404,"新版本与所选原素材不匹配，请刷新后核对");
        if(request.decision.equals(candidate.versionDecision))return snapshot;
        if("DISCARD".equals(request.decision))return store.mutate(tenant.value(),id,request.revision,s->{
            var failed=find(s,material);
            if(!failed.pendingVersion()||!"FAILED".equals(failed.status)||!"PENDING".equals(failed.versionDecision))throw new BizException(1503,"仅可放弃处理失败的新版本");
            if("CREATED".equals(s.publishStatus)&&publishedMaterials!=null)publishedMaterials.requireEditor(tenant,requestedId,s);else editable(s);
            s.materials.remove(failed);s.removedMaterialIds.add(failed.id);s.changed();
        });
        if(PublishedMaterialService.pending(snapshot)&&material.equals(snapshot.materialEdit.versionId)){
            if(!("APPLYING_"+request.decision).equals(candidate.versionDecision))throw new BizException(1404,"新版本处理方式已提交，请先核查结果");
            return publishedMaterials.process(snapshot);
        }
        if(!candidate.pendingVersion()||!"READY".equals(candidate.status))throw new BizException(1503,"新版本尚未就绪或已处理，请刷新后核对");
        payloads.materialReady(snapshot,candidate);
        var result=store.mutate(tenant.value(),id,request.revision,s->{
            var next=find(s,material);var source=find(s,next.reviewSourceId);
            if(!candidate.reviewSourceId.equals(next.reviewSourceId)||!"PENDING".equals(next.versionDecision))
                throw new BizException(1404,"素材版本已变化，请刷新后核对");
            if("KEEP_BOTH".equals(request.decision)&&s.activeMaterials().size()>=100)throw new BizException(1503,"每个计划最多使用100个素材，可选择替换原素材");
            if("CREATED".equals(s.publishStatus)&&publishedMaterials!=null){
                CreationRegeneration.requirePair(s,source,next);
                publishedMaterials.reserve(tenant,requestedId,s,source,"KEEP_BOTH".equals(request.decision)?"keep":"replace");
                s.materialEdit.versionId=next.id;var single=payloads.optimizationMaterial(s,next);
                for(var member:s.materialEdit.members)member.added=PublishedMaterialService.with(member.before,single);
                next.versionDecision="APPLYING_"+request.decision;s.materialEdit.message="正在将已确认的新版本保存到投放计划";s.changed();
            }else{
                editable(s);
                CreationRegeneration.applyDecision(s,source.id,next.id,"KEEP_BOTH".equals(request.decision));
                s.mediaChanged();
            }
        });
        return PublishedMaterialService.pending(result)&&publishedMaterials!=null?publishedMaterials.process(result):result;
    }
    public CreationState confirm(TenantId tenant,String requestedId,Version v) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.SAVE_PLAN);var s=store.get(tenant.value(),id);editable(s);
        for(var p:s.products)if(s.activeMaterials().stream().noneMatch(m->p.qcProductId().equals(m.productId)))throw new BizException(1503,"请为所有商品补齐素材");
        for(var m:s.activeMaterials())payloads.materialReady(s,m);
        return store.mutate(tenant.value(),id,v.revision,state->{editable(state);state.confirmedVersion=state.packageVersion;});
    }
    private static boolean importOnly(CreationState s) {
        if(!s.productRunsActive)return "IMPORTING".equals(s.generationStatus);
        return "RUNNING".equals(s.generationStatus)&&s.productRuns.values().stream()
                .allMatch(run->!run.pending()||"IMPORTING".equals(run.status));
    }
    private static void checkPublishMedia(CreationState s) {
        for(var m:CreationPublishSelection.selected(s)){
            if(!CreationSyncRecovery.storedAndReviewed(m)||"REJECTED".equals(m.processing.syncStatus())
                    ||m.processing.components().stream().anyMatch(c->"REJECTED".equals(c.syncStatus())))
                throw new BizException(1503,"请检查所选素材是否可用于投放");
        }
    }
    public CreationState publish(TenantId tenant,String requestedId,Publish request) {
        String id=sharedId(tenant,requestedId,true);
        writable(tenant,WriteAction.PUBLISH);
        if(request.requestKey==null||!request.requestKey.matches("[A-Za-z0-9_-]{16,64}"))throw new BizException(1402,"发布请求标识不合法");
        var replay=store.attempt(tenant.value(),request.requestKey);
        if(replay.isPresent()) {if(!id.equals(replay.get().planId())||request.revision!=replay.get().revision())throw new BizException(1404,"发布标识已用于其他计划版本");return get(tenant,id);}
        var s=store.get(tenant.value(),id);
        if(s.publishedEdit!=null)throw new BizException(1403,"请使用保存修改更新原投放计划");
        if(s.publishKey!=null&&Set.of("QUEUED","SENDING","UNCERTAIN","CREATED").contains(s.publishStatus))return get(tenant,id);
        appendable(s);
        if(s.revision!=request.revision||s.packageVersion!=request.packageVersion)throw new BizException(1404,"素材版本已变化，请核对后发布");
        if(authorizationCapabilities!=null)authorizationCapabilities.requireMaterials(tenant,s.accountId);
        s.confirmedVersion=s.packageVersion;
        qc.selected(tenant,s.accountId,s.awemeId,ids(s));
        materialProcessing.hydrate(tenant,s);
        boolean importing=importOnly(s)&&CreationSyncRecovery.completedBatch(s);
        if(!importing)noActiveMaterialGeneration(s);
        boolean waiting=importing||CreationPublishSelection.selected(s).stream().anyMatch(m->
                m.excludedFromDelivery||"SYNC".equals(m.failureStage)||m.processing!=null&&"SYNC".equals(m.processing.stage()));
        String snapshot=CreationPublishSelection.snapshot(json,s);
        if(waiting){
            CreationPublishSelection.requireComplete(s);
            payloads.validateDraft(s);
            checkPublishMedia(s);
        }
        String body=waiting?snapshot:payloads.build(s).toString();
        return store.mutate(tenant.value(),id,request.revision,state->{
            if(state.publishKey!=null&&Set.of("QUEUED","SENDING","UNCERTAIN","CREATED").contains(state.publishStatus))return;
            appendable(state);
            if(!importing||!importOnly(state))noActiveMaterialGeneration(state);
            if(request.packageVersion!=state.packageVersion||!snapshot.equals(CreationPublishSelection.snapshot(json,state)))throw new BizException(1404,"素材版本已变化");
            state.confirmedVersion=state.packageVersion;
            store.attempt(new CreationStore.Attempt(UUID.randomUUID().toString(),state.tenantId,id,state.revision,request.requestKey,hash(body),body,waiting?"WAITING_MEDIA":"QUEUED",null,null));
            state.publishKey=request.requestKey;state.publishStatus="QUEUED";state.publishError=null;state.publishRecovery=null;state.step=4;
            var p=plan(state);p.apply(PlanStatus.SUBMITTING);plans.save(p);
        });
    }
    // The list and wizard share the same check. Only inspect an unresolved initial
    // submission, never dispatch normal generation from a delete request.
    void reconcileBeforeDiscard(CreationState s) {
        if(pendingSubmission(s)&&canCloseSubmission(s))reconcileSubmission(s);
    }

    public void discard(TenantId tenant,String requestedId) {
        String id=sharedId(tenant,requestedId,true);
        var s=store.get(tenant.value(),id);if(s.publishedEdit!=null){compositions.discard(tenant,id);return;}if(!Set.of("NONE","FAILED").contains(s.publishStatus))throw new BizException(1403,"已提交发布的计划不能丢弃");
        reconcileBeforeDiscard(s);
        store.mutate(tenant.value(),id,null,state->{if(!Set.of("NONE","FAILED").contains(state.publishStatus))throw new BizException(1403,"计划已提交");if(state.productRunsActive||TITLE_RECHECK.equals(state.generationStatus)||state.generationChargeKey!=null||(plannedBatch(state)||isSupportRedo(state))&&Set.of("QUEUED","SUBMITTING","RUNNING","IMPORTING","UNCERTAIN").contains(state.generationStatus))throw new BizException(1403,"素材任务仍在处理中，请完成后再删除草稿");releasePlanningAdmission(state);releaseRetiredAnalysis(state);state.analysisStatus="CANCELLED";state.generationStatus="CANCELLED";});
        if(s.engineJobId!=null)try{engine.post("/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(s.engineJobId)+"/control",Map.of("store_id",s.tenantId,"action","cancel"));}catch(BizException ignored){}
        tx.executeWithoutResult(status->{
            // Recheck under the creation lock: a new admission may have raced the earlier engine cancel.
            store.mutate(tenant.value(),id,null,state->{if(state.generationAdmissionKey!=null||TITLE_RECHECK.equals(state.generationStatus))
                throw new BizException(1403,"素材任务仍在处理中，请完成后再删除草稿");});
            if(!plans.discardDraft(tenant,new PlanId(id)))throw new BizException(1403,"仅可丢弃未发布草稿");bindings.upsert(new PlanId(id),List.of());store.delete(tenant.value(),id);
        });
    }
    private CreationState readRun(CreationState expected){
        var root=store.get(expected.tenantId,expected.planId);
        return expected.runProduct==null?root:productView(root,expected);
    }
    private static CreationState productView(CreationState root,CreationState expected){
        var run=root.productRuns.get(expected.runProduct);
        if(run==null||!Objects.equals(root.productBatchKey,expected.productBatchKey))
            throw new BizException(1404,"生成批次已变更");
        return run.view(root,expected.runProduct);
    }
    private CreationState changeRun(CreationState expected,java.util.function.Consumer<CreationState> change){
        if(expected.runProduct==null)return store.mutate(expected.tenantId,expected.planId,null,change);
        var saved=store.mutate(expected.tenantId,expected.planId,null,root->{
            var child=productView(root,expected);
            var run=root.productRuns.get(expected.runProduct);
            if(!root.productRunsActive||!run.pending())return;
            change.accept(child);
            run.save(root,child);
            ProductGeneration.summarize(root);
        });
        return productView(saved,expected);
    }

    void processProduct(CreationState batch,String product){
        var root=store.get(batch.tenantId,batch.planId);
        var run=root.productRuns.get(product);
        if(root.productRunsActive&&Objects.equals(root.productBatchKey,batch.productBatchKey)&&run!=null&&run.pending())
            process(run.view(root,product));
    }

    private boolean sameQueuedBatch(CreationState current,CreationState expected) {
        return "QUEUED".equals(current.generationStatus)&&current.engineJobId==null
                &&(expected.runProduct!=null||current.revision==expected.revision)
                &&Objects.equals(current.enginePlanId,expected.enginePlanId)
                &&Objects.equals(current.generationReportSubmittedAt,expected.generationReportSubmittedAt);
    }

    private boolean claimGenerationSubmission(CreationState dispatch) {
        var claimed=new AtomicBoolean();
        changeRun(dispatch,s->{
            if(!sameQueuedBatch(s,dispatch))return;
            if(workspaceLifecycle!=null&&!workspaceLifecycle.lockForDispatch(s.tenantId)){
                cancelUnsentGeneration(s);return;
            }
            s.groups=null;
            s.generationStatus="SUBMITTING";s.generationStage="submitting";
            s.generationMessage="正在提交引擎任务";
            claimed.set(true);
        });
        return claimed.get();
    }

    private static boolean pendingSubmission(CreationState s) {
        return plannedBatch(s) && s.enginePlanId!=null && s.engineJobId==null
                && s.generationAdmissionKey!=null && s.generationAdmissionKey.startsWith("postpaid:plan:"+s.planId+":")
                && s.generationChargeKey==null && s.generationBudgetId==null && s.pendingRegenerationId==null
                && s.publishedEdit==null && s.qcPlanId==null && Set.of("NONE","FAILED").contains(s.publishStatus)
                && Set.of("SUBMITTING","UNCERTAIN").contains(s.generationStatus);
    }

    private static boolean sameSubmission(CreationState current,CreationState expected) {
        return Objects.equals(current.enginePlanId,expected.enginePlanId)
                && Objects.equals(current.engineJobId,expected.engineJobId)
                && Objects.equals(current.generationSubmissionId,expected.generationSubmissionId)
                && Objects.equals(current.generationAdmissionKey,expected.generationAdmissionKey)
                && Objects.equals(current.generationReportSubmittedAt,expected.generationReportSubmittedAt)
                && Set.of("SUBMITTING","UNCERTAIN").contains(current.generationStatus);
    }

    private static boolean canCloseSubmission(CreationState s) {
        // A grace period only allows an authoritative check, never a local timeout decision.
        return "UNCERTAIN".equals(s.generationStatus) && s.generationReportSubmittedAt!=null
                && s.generationReportSubmittedAt.isBefore(Instant.now().minusSeconds(600));
    }

    private void reconcileSubmission(CreationState snapshot) {
        boolean close=canCloseSubmission(snapshot);
        String submission=Objects.requireNonNullElse(snapshot.generationSubmissionId,"legacy");
        var request=Map.<String,Object>of("store_id",snapshot.tenantId,"delivery_plan_id",snapshot.planId,
                "ai_plan_task_id",snapshot.enginePlanId,"submission_id",submission,"close_if_missing",close);
        JsonNode result;
        try { result=engine.reconcileSubmission(request); }
        catch(BizException unavailable) {
            // The original receipt remains authoritative. A failed check is not a refusal.
            return;
        }
        if(result==null||!snapshot.tenantId.equals(result.path("store_id").textValue())
                ||!snapshot.planId.equals(result.path("delivery_plan_id").textValue())
                ||!snapshot.enginePlanId.equals(result.path("ai_plan_task_id").textValue())
                ||!submission.equals(result.path("submission_id").textValue()))return;
        String status=result.path("status").asText("");
        String job=result.path("job_id").textValue();
        changeRun(snapshot,s->{
            if(!pendingSubmission(s)||!sameSubmission(s,snapshot))return;
            if("accepted".equals(status)&&job!=null&&!job.isBlank()&&!job.equals(s.previousEngineJobId)){
                s.engineJobId=job;s.generationStatus="RUNNING";s.generationStage="generation";
                s.generationMessage="已恢复引擎任务，继续查询结果";
            }else if(close&&canCloseSubmission(s)&&"not_submitted".equals(status)&&!result.has("job_id")
                    &&charges!=null&&charges.releaseUnsubmittedAdmission(s.tenantId,s.generationAdmissionKey)){
                s.generationAdmissionKey=null;
                s.generationStatus="FAILED";s.generationStage="finished";s.generationMessage="生成失败";s.progress=100;
                s.generationIssues=new ArrayList<>(GenerationIssueMapper.requested(s,s.generationMessage));
                s.changed();
            }else if("SUBMITTING".equals(s.generationStatus)){
                s.generationStatus="UNCERTAIN";s.generationMessage="引擎任务提交结果待确认，不会自动重复生成";
            }
        });
    }

    public void process(CreationState snapshot) {
        if(snapshot.productRunsActive){
            for(String product:ProductGeneration.runnable(snapshot))processProduct(snapshot,product);
            return;
        }
        if(isSupportRedo(snapshot)&&Set.of("SUPPORT_QUEUED","SENDING","ACCEPTED").contains(snapshot.generationRetry.status)) {
            if(TenantContext.current().isEmpty())processSupportRedo(snapshot);
            return;
        }
        if ("QUEUED".equals(snapshot.generationStatus)&&snapshot.pendingAdditionId==null&&teamStopping(snapshot.tenantId)) {
            changeRun(snapshot,s->{
                if("QUEUED".equals(s.generationStatus))cancelUnsentGeneration(s);
            });
            return;
        }
        if(snapshot.publishedEditPending()&&compositions!=null){compositions.process(snapshot);return;}
        if(TITLE_RECHECK.equals(snapshot.generationStatus)){finishLegacyBatchTitleRechecks(snapshot);return;}
        if(publishedMaterials!=null&&PublishedMaterialService.pending(snapshot)
                &&(!"GENERATING".equals(snapshot.materialEdit.status)||Set.of("SUCCEEDED","FAILED").contains(snapshot.generationStatus))) {
            publishedMaterials.process(snapshot);return;
        }
        if(snapshot.generationRetry!=null&&"QUEUED".equals(snapshot.generationRetry.status)){
            var claimed=new AtomicBoolean();
            var reserved=changeRun(snapshot,s->{
                if(s.generationRetry==null||!snapshot.generationRetry.requestId.equals(s.generationRetry.requestId)
                        ||!"QUEUED".equals(s.generationRetry.status))return;
                s.generationRetry.status="SENDING";s.generationStatus="SUBMITTING";claimed.set(true);
            });
            if(claimed.get())sendRetry(reserved);
            return;
        }
        if(snapshot.generationRetry!=null&&"SENDING".equals(snapshot.generationRetry.status)) {
            var receipt=engine.find("/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(snapshot.engineJobId)+"/retry-failed/"+CreationEngineClient.query(snapshot.generationRetry.requestId)+"?store_id="+CreationEngineClient.query(snapshot.tenantId));
            acceptGenerationRetry(snapshot,receipt);return;
        }
        if("REVISING".equals(snapshot.generationStatus)) {
            if(snapshot.regeneration==null) {
                changeRun(snapshot,s->{if("REVISING".equals(s.generationStatus)&&s.regeneration==null){s.generationStatus="UNCERTAIN";s.generationMessage="历史重新生成缺少修订回执，请核查原任务；原素材已保留，不会重复提交";}});return;
            }
            if(!regeneration.refresh(snapshot))return;
            process(readRun(snapshot));return;
        }
        if(snapshot.pendingAdditionId!=null) {
            var request=additionRecord(snapshot,snapshot.pendingAdditionId);
            if(Set.of("QUEUED","SUBMITTING","RUNNING","IMPORTING","UNCERTAIN").contains(request.status)){processAddition(snapshot,request);return;}
        }
        var tenant=new TenantId(snapshot.tenantId);String id=snapshot.planId;
        if(Set.of("SUBMITTING","UNCERTAIN").contains(snapshot.generationStatus)) {
            if(snapshot.pendingRegenerationId!=null){changeRun(snapshot,s->{if("UNCERTAIN".equals(s.generationStatus))s.generationMessage="本次重新生成尚无可核验回执，原素材已保留，不会以旧任务代替新结果";});return;}
            if(snapshot.engineJobId!=null){changeRun(snapshot,s->s.generationStatus="RUNNING");return;}
            if(snapshot.enginePlanId==null)return;
            if(pendingSubmission(snapshot)&&snapshot.generationSubmissionId!=null){
                reconcileSubmission(snapshot);
                return;
            }
            var remote=engine.get("/api/v1/plan-tasks/"+CreationEngineClient.query(snapshot.enginePlanId));
            if(!snapshot.tenantId.equals(remote.path("store_id").asText()))throw new BizException(8002,"引擎任务归属不匹配");
            String job=remote.path("context").path("current_generation_job_id").asText("");
            if(!job.isBlank()&&(snapshot.engineJobId!=null||!job.equals(snapshot.previousEngineJobId)))
                changeRun(snapshot,s->{if(sameSubmission(s,snapshot)){s.engineJobId=job;s.generationStatus="RUNNING";s.generationMessage="已恢复引擎任务，继续查询结果";}});
            else if(pendingSubmission(snapshot)&&canCloseSubmission(snapshot))reconcileSubmission(snapshot);
            else changeRun(snapshot,s->{if(sameSubmission(s,snapshot)){s.generationStatus="UNCERTAIN";s.generationMessage="引擎任务提交结果待确认，不会自动重复生成";}});
            return;
        }
        // Retire any outstanding request from the old UI and release its existing reservation.
        if(Set.of("QUEUED","RUNNING").contains(snapshot.analysisStatus)) {
            changeRun(snapshot,s->{
                if (!Set.of("QUEUED","RUNNING").contains(s.analysisStatus)) return;
                releaseRetiredAnalysis(s);
                s.analysisStatus="CANCELLED";s.skipProductAnalysis=true;s.analysisError=null;s.analysisRefreshRequested=false;
            });
            return;
        }
        if("QUEUED".equals(snapshot.generationStatus)) {
            if (charges!=null) try {
                if(plannedBatch(snapshot)) {
                    if(snapshot.generationAdmissionKey==null)charges.requirePlanningAccess(snapshot.tenantId,snapshot.accountId,snapshot.generationPlanningActor);
                    else charges.validatePlanningScope(snapshot.tenantId,snapshot.accountId,snapshot.generationPlanningActor);
                }
                else charges.validate(snapshot.tenantId,snapshot.generationChargeKey);
            }
            catch (BizException denied) {
                changeRun(snapshot,s->{
                    if(!sameQueuedBatch(s,snapshot))return;
                    finishGeneration(s,true);s.generationStatus="FAILED";s.generationMessage=denied.getMessage();
                });
                return;
            }
            if(snapshot.enginePlanId==null) {
                CreationState registered;
                try { registered=registerEnginePlan(snapshot); }
                catch(BizException unavailable) {
                    changeRun(snapshot,s->{if("QUEUED".equals(s.generationStatus)){finishGeneration(s,true);s.generationStatus="FAILED";s.generationMessage="引擎任务初始化失败，尚未提交素材生成，可稍后重试";s.generationIssues=new ArrayList<>(GenerationIssueMapper.requested(s,s.generationMessage));}});
                    return;
                }
                process(registered);
                return;
            }
            boolean submitted=false;
            try {
                var selected=new ArrayList<Map<String,Object>>();
                for(int i=0;i<snapshot.products.size();i++)if(snapshot.generationProductIds.contains(snapshot.products.get(i).qcProductId())) {
                    var product=snapshot.products.get(i);if(product.imageUrl()==null||product.imageUrl().isBlank())throw new BizException(1503,"商品主图缺失，无法生成素材："+product.name());
                    var p=engineProduct(product);p.put("image_urls",generationImages(product));selected.add(Map.of("group_id","group-"+(i+1),"products",List.of(p)));
                }
                // Send all draft products in order, plus only the slots selected for this batch.
                var body=new LinkedHashMap<String,Object>();
                body.put("ai_plan_task_id",snapshot.enginePlanId);body.put("store_id",snapshot.tenantId);
                if(plannedBatch(snapshot)&&snapshot.generationSubmissionId!=null)
                    body.put("submission_id",snapshot.generationSubmissionId);
                body.put("products",engineProducts(snapshot));body.put("product_groups",selected);
                body.put("platform","douyin");body.put("budget",snapshot.budget);
                if(snapshot.roi2Goal!=null)body.put("roi",snapshot.roi2Goal);
                String actor=snapshot.generationPlanningActor!=null?snapshot.generationPlanningActor:snapshot.userId;
                if(actor!=null&&!actor.isBlank())body.put("generation_actor",Map.of("user_id",actor,"delivery_plan_id",id));
                var constraints=new LinkedHashMap<String,Object>();constraints.put("source","lynxad-app");
                var counts=snapshot.generationRequestedCounts;
                if(counts!=null) {
                    constraints.put("generation_counts",Map.of("video_count",counts.videos(),"product_card_count",counts.productCards(),
                            "image_count",counts.carousels(),"title_count",counts.fixedTitles()));
                    if(counts.automaticTitles())constraints.put("automatic_product_titles",true);
                    if(plannedBatch(snapshot))constraints.put("planned_video_ceiling",snapshot.generationVideoCeilingSeconds);
                    else if(counts.videos()>0&&snapshot.generationVideoCeilingSeconds!=null&&snapshot.generationVideoCeilingSeconds>30)
                        constraints.put("reserved_video_seconds_per_item",snapshot.generationVideoCeilingSeconds);
                    if(counts.automaticTitles()||counts.fixedTitles()>0) {
                        var existing=new LinkedHashMap<String,List<String>>();
                        snapshot.generationGroupProducts.forEach((group,product)->{
                            if(snapshot.generationProductIds.contains(product)) {
                                var pool=ProductTitlePool.of(snapshot,product);
                                var titles=new LinkedHashSet<>(pool.customTitles);titles.addAll(pool.cardTitles);
                                existing.put(group,List.copyOf(titles));
                            }
                        });
                        constraints.put("existing_generation_titles",existing);
                    }
                }
                var style=snapshot.generationVideoStyle;
                boolean explicitStyle=style!=null&&style!=CreationState.VideoStyle.AUTO&&style!=CreationState.VideoStyle.PRODUCT_SHOWCASE;
                if(counts!=null||explicitStyle||style==CreationState.VideoStyle.PRODUCT_SHOWCASE)
                    constraints.put("video_strategy","product_showcase");
                if(explicitStyle)constraints.put("video_visual_style",style.name().toLowerCase(Locale.ROOT));
                body.put("constraints",constraints);
                if(!claimGenerationSubmission(snapshot))return;
                submitted=true;
                var job=engine.post("/api/v1/capabilities/generation/jobs"+(plannedBatch(snapshot)?"/plan-first":""),body);
                String jobId=job==null?"":job.path("job_id").asText(job.path("id").asText(""));
                if(jobId.isBlank())throw new BizException(8003,"引擎未返回生成任务 ID，提交结果待确认");
                changeRun(snapshot,s->{if("SUBMITTING".equals(s.generationStatus)){s.engineJobId=jobId;s.generationStatus="RUNNING";s.generationStage="generation";s.generationMessage="AI 引擎生成中";}});
            }catch(BizException e){
                boolean uncertain=submitted&&e.code()==8003;
                boolean sent=submitted;
                changeRun(snapshot,s->{
                    if(sent?!"SUBMITTING".equals(s.generationStatus):!sameQueuedBatch(s,snapshot))return;
                    s.generationStatus=uncertain?"UNCERTAIN":"FAILED";
                    s.generationMessage=e.getMessage();
                    if(!uncertain){
                        finishGeneration(s,true);s.generationStage="finished";
                        s.generationIssues=new ArrayList<>(GenerationIssueMapper.requested(s,s.generationMessage));
                    }
                });
            }
            return;
        }
        var current=readRun(snapshot);
        boolean recoveringSummary=!isClosedSupportWait(current)&&"FAILED".equals(current.generationStatus)
                &&(current.needsGenerationReconciliation()||current.materials.stream().anyMatch(m->"PROCESSING".equals(m.status)));
        if(current.engineJobId!=null && (Set.of("RUNNING","IMPORTING").contains(current.generationStatus)||recoveringSummary)) {
            String polledJobId=current.engineJobId;
            var polledClosedRedos=List.copyOf(current.closedSupportRedos);
            if(current.needsGenerationReconciliation())changeRun(current,s->{
                if(Objects.equals(s.engineJobId,polledJobId)&&s.needsGenerationReconciliation()) {
                    s.generationReconciliationAttempts++;s.generationReconciledAt=System.currentTimeMillis();
                }
            });
            var job=SupportRedoIsolation.draftJob(current,engine.get("/api/v1/capabilities/generation/jobs/"
                    +CreationEngineClient.query(polledJobId)+"?store_id="+CreationEngineClient.query(current.tenantId)));
            if(!polledJobId.equals(job.path("job_id").asText()))throw new BizException(8002,"生成任务响应不匹配");
            if((job.hasNonNull("store_id")&&!Objects.equals(current.tenantId,job.path("store_id").asText()))
                    || (job.hasNonNull("ai_plan_task_id")&&!Objects.equals(current.enginePlanId,job.path("ai_plan_task_id").asText())))
                throw new BizException(8002,"生成任务响应的店铺或投放计划不匹配");
            if(dispatchPlannedBudget(current,job))return;
            if(!CreationRegeneration.outputMatches(current,job)) {
                String request=current.regeneration.requestId;
                changeRun(current,s->{if(s.regeneration!=null&&request.equals(s.regeneration.requestId))s.generationMessage="正在等待本次修订的新素材记录，原素材已保留，不采用旧任务结果";});return;
            }
            String status=job.path("status").asText();
            boolean generationEnded=Set.of("succeeded","partial_failed","failed","cancelled").contains(status);
            Iterable<JsonNode> importableGroups=current.awaitingBatchDelivery()&&!generationEnded?List.of():job.path("groups");
            var ready=new ArrayList<CreationState.Material>();
            var recoveredSlots=new HashSet<String>();
            int recoveredUnits=0;
            for(var group:importableGroups) {
                String groupId=group.path("group_id").asText();int index;
                try{index=Integer.parseInt(groupId.substring("group-".length()))-1;}catch(Exception ignored){continue;}
                String productId=current.generationGroupProducts.isEmpty()?(index>=0&&index<current.products.size()?current.products.get(index).qcProductId():null):current.generationGroupProducts.get(groupId);
                if(productId==null||!ids(current).contains(productId))continue;
                for(var item:group.path("materials")) {
                    if(current.regeneration!=null&&"SUCCEEDED".equals(current.regeneration.status)
                            &&!CreationRegeneration.matchesRevision(current.regeneration,groupId,item))continue;
                    if(!"v1".equals(item.path("version").asText())||!"succeeded".equals(item.path("status").asText())
                            ||item.path("detail").path("preview_only").asBoolean(false))continue;
                    String mid=item.path("material_id").asText();if(mid.isBlank()||current.removedMaterialIds.contains(mid)||current.materials.stream().anyMatch(m->m.id.equals(mid)))continue;
                    var m=new CreationState.Material();m.id=mid;m.engineMaterialId=mid;m.engineJobId=current.engineJobId;m.enginePlanId=current.enginePlanId;m.groupId=groupId;m.productId=productId;
                    m.type=switch(item.path("material_type").asText()){case "video"->"VIDEO";case "image_text"->"CAROUSEL";case "product_card"->"IMAGE";default->"";};if(m.type.isEmpty())continue;
                    m.enginePreviewAvailable=GenerationIssueMapper.syncingPreview(item);
                    m.separateBatchTitles=current.generationRequestedCounts!=null&&current.regeneration==null;
                    m.generatedAt=CreationEngineClient.materialGeneratedAt(item);
                    MaterialPointUsage.readVideoDuration(m, item);
                    if(plannedBatch(current)) {
                        if(current.generationBudgetId==null||current.generationBudgetDeniedReason!=null)
                            throw new BizException(8002,"素材缺少已确认的生成计费记录");
                        if(current.generationChargeKey==null)
                            recoveredUnits+=PlannedGenerationBudget.recoveredImageUnits(current,job,m,item.path("detail"),recoveredSlots);
                        if("VIDEO".equals(m.type)) {
                            var seconds=current.generationBudgetVideoSeconds.get(PlannedGenerationBudget.slotKey(groupId,item.path("detail").path("set_id").asText()));
                            if(seconds==null)
                                throw new BizException(8002,"视频未匹配本次生成计划");
                        }
                    }
                    m.title=item.path("content").path("title").asText();m.text=item.path("content").path("text").asText();
                    m.deliverySource=item.path("detail").path("delivery_source").asText(null);
                    m.deliveryMode=item.path("detail").path("delivery_mode").asText(null);
                    m.typographyStatus=item.path("detail").path("typography_status").asText(null);
                    m.deliveryFamilyId=item.path("detail").path("delivery_family_id").asText(null);
                    m.titles=new ArrayList<>(List.of(m.title));var urls=item.path("urls");
                    if("VIDEO".equals(m.type)){m.sourceUrls.put("VIDEO",urls.path("video_url").asText());m.sourceUrls.put("COVER",urls.path("cover_url").asText());}
                    else {int n=0;for(var url:urls.path("image_urls"))m.sourceUrls.put("IMAGE_"+n++,url.asText());}
                    readGeneratedCarouselAudio(m,item);
                    String parent=item.path("detail").path("parent_material_id").asText(null);m.replacesId=parent;
                    if(current.regeneration!=null&&mid.equals(current.regeneration.resultMaterialId)&&Objects.equals(parent,current.regeneration.parentId)){m.replacesId=null;m.reviewSourceId=current.regeneration.sourceId;m.versionDecision="PENDING";}
                    ready.add(m);
                }
            }
            if(recoveredUnits>0 && (charges==null || !charges.settledImagePlan(current.tenantId,
                    "planned:"+current.planId+":"+polledJobId,current.accountId,current.generationPlanningActor,recoveredUnits)))
                throw new BizException(8002,"无法核对原任务的图片结算记录");
            var titleContext=current;
            if(current.generationRequestedCounts!=null&&current.generationRequestedCounts.automaticTitles()
                    &&!ready.isEmpty()&&generationEnded) {
                // Account for new card titles before placing automatic titles in the platform pool.
                titleContext=json.convertValue(current,CreationState.class);
                titleContext.materials.addAll(ready.stream().filter(m->"IMAGE".equals(m.type)).toList());
            }
            var titleImports=generationEnded
                    ? prepareBatchTitles(titleContext,job) : List.<BatchTitles>of();
            var polledDraft=current;
            changeRun(current,s->{
                if(!recoveredSlots.isEmpty() && (s.revision!=polledDraft.revision || !s.hasFailedGenerationSummary()
                        || s.generationChargeKey!=null || !Objects.equals(polledDraft.generationBudgetId,s.generationBudgetId)
                        || !Objects.equals(polledDraft.accountId,s.accountId)))return;
                if(!Objects.equals(s.engineJobId,polledJobId)||!Objects.equals(polledClosedRedos,s.closedSupportRedos)
                        ||activeSupportWait(s)||isClosedSupportWait(s)||!Set.of("RUNNING","IMPORTING","FAILED").contains(s.generationStatus))return;
                if(!Objects.equals(s.regeneration==null?null:s.regeneration.requestId,
                        polledDraft.regeneration==null?null:polledDraft.regeneration.requestId))return;
                for(var batch:titleImports)applyBatchTitles(s,batch);
                for(var m:ready)if(!s.removedMaterialIds.contains(m.id)&&s.materials.stream().noneMatch(x->x.id.equals(m.id))&&(m.pendingVersion()?s.materials.size()<200:s.activeMaterials().size()<100)){s.materials.add(m);if(m.pendingVersion())s.changed();else s.mediaChanged();}
                s.progress=engineProgress(s,job);
                updateGenerationSummary(s,job);
                s.generationStage=job.path("progress").path("stage").asText("generation");
                if(generationEnded){
                    if(s.generationChargeKey==null)releasePlanningAdmission(s);
                    s.engineTerminalStatus=status;s.engineTerminalJobId=polledJobId;s.generationStatus="IMPORTING";s.generationStage="syncing";s.generationMessage="正在准备本次生成结果";s.progress=Math.max(s.progress,80);if(generationNotices!=null)generationNotices.generated(s);
                }
                else {
                    s.engineTerminalStatus=null;s.engineTerminalJobId=null;s.generationStatus="RUNNING";
                    s.generationMessage="正在生成投放素材";
                    s.resetGenerationReconciliation();
                }
            });
        }
        current=readRun(snapshot);
        for(var material:current.materials)if((current.runProduct==null||Objects.equals(current.engineJobId,material.engineJobId))
                &&!(current.awaitingBatchDelivery()&&current.engineJobId.equals(material.engineJobId))
                &&!"READY".equals(material.status)&&CreationSyncRecovery.due(material,System.currentTimeMillis()))processMaterial(current,material);
        changeRun(snapshot,this::finishImport);
    }
    private void finishPendingImports(CreationState s){
        if(!importOnly(s))return;
        if(!s.productRunsActive){finishImport(s);return;}
        s.productRuns.forEach((product,run)->{
            if(!run.pending())return;
            var child=run.view(s,product);
            child.publishStatus=s.publishStatus;
            finishImport(child);
            run.save(s,child);
        });
        ProductGeneration.summarize(s);
    }
    private void finishImport(CreationState s){
        if(!isSupportRedo(s))s.retireReferenceAlternatives();
        if(activeSupportWait(s)||isClosedSupportWait(s))return;
        if(!Set.of("IMPORTING","FAILED").contains(s.generationStatus)||s.engineTerminalStatus==null)return;
        var media=s.runProduct==null?s.materials:s.materials.stream().filter(m->Objects.equals(m.engineJobId,s.engineJobId)).toList();
        long finished=media.stream().filter(m->Set.of("READY","FAILED").contains(m.status)).count();
        if(finished<media.size()){s.progress=Math.max(s.progress,80+(int)(19*finished/media.size()));return;}
        finishGeneration(s,false);
        boolean titlesOnly=s.generationRequestedCounts!=null&&s.generationRequestedCounts.media()==0
                &&s.regeneration==null&&s.generationRetry==null;
        boolean all=titlesOnly||s.generationProductIds.stream().allMatch(p->media.stream().anyMatch(m->m.productId.equals(p)&&"READY".equals(m.status)));
        boolean replacement=s.pendingRegenerationId==null||media.stream().anyMatch(m->(s.pendingRegenerationId.equals(m.replacesId)||s.pendingRegenerationId.equals(m.reviewSourceId))&&"READY".equals(m.status));
        boolean completeCounts=s.generationCounts.stream().allMatch(c->c.total()==null||c.completed()>=c.total());
        boolean succeeded=all&&replacement&&completeCounts&&(titlesOnly||!media.isEmpty()&&media.stream().allMatch(m->"READY".equals(m.status)))&&"succeeded".equals(s.engineTerminalStatus);
        s.generationStatus=succeeded?"SUCCEEDED":"FAILED";s.progress=succeeded?100:Math.max(s.progress,80);
        if(s.regeneration!=null&&generationNotices!=null)generationNotices.generated(s);
        boolean audioPending=!s.generationIssues.isEmpty()&&s.generationIssues.stream().allMatch(CreationState.GenerationIssue::previewOnly)
                &&media.stream().noneMatch(m->"FAILED".equals(m.status));
        s.generationMessage=succeeded?(titlesOnly?"标题已生成":"素材已就绪"):audioPending?
            "素材已生成，部分音轨待复核，可先预览":!titlesOnly&&media.stream().anyMatch(m->"FAILED".equals(m.status))?
            "部分素材暂不可用，可继续使用已就绪素材":"部分 AI 创意未完成，已有可用素材已保留，可从下方选用";
        if(plannedBatch(s)&&s.generationBudgetDeniedReason!=null) {
            s.generationMessage=s.generationBudgetDeniedReason;
            s.generationIssues=new ArrayList<>(GenerationIssueMapper.requested(s,s.generationMessage));
        }
        s.generationStage="finished";
    }

    private static boolean isSupportRedo(CreationState s){return s.generationRetry!=null&&s.generationRetry.supportCaseId!=null;}
    private static boolean activeSupportWait(CreationState s){return isSupportRedo(s)&&Set.of("SUPPORT_QUEUED","SENDING","ACCEPTED").contains(s.generationRetry.status);}
    private static boolean isClosedSupportWait(CreationState s){return isSupportRedo(s)&&"WAIT_CLOSED".equals(s.generationRetry.status);}

    private void processSupportRedo(CreationState s){
        var run=supportRedo.run(s);
        if(run==null||run.target()==null||!SupportRedoQueue.matches(s,run)||!SupportRedoQueue.sameJob(s,run.target()))return;
        var t=run.target();
        String jobUrl="/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(t.engineJobId());
        String tenantParam="?store_id="+CreationEngineClient.query(s.tenantId);
        if("QUEUED".equals(run.status())){
            boolean[] claimed={false};
            store.mutate(s.tenantId,s.planId,null,state->{
                if(!SupportRedoQueue.matches(state,run)||!"SUPPORT_QUEUED".equals(state.generationRetry.status))return;
                try{supportRedo.verifyUnsent(state,run);}catch(BizException denied){
                    supportRedo.rejectUnsent(run);finishSupportRedo(state,false,"原任务或账户授权已变化，未提交补做");return;
                }
                if(supportRedo.claim(run)){state.generationRetry.status="SENDING";claimed[0]=true;}
            });
            if(!claimed[0])return;
            // The POST is sent only on the QUEUED -> SENDING transition. A crash or timeout after it only permits GET.
            try{
                var body=Map.of("store_id",s.tenantId,"ai_plan_task_id",t.enginePlanId(),"type",t.type(),
                        "request_id",run.requestId(),"targets",t.targets());
                readSupportRedoReceipt(s,run,engine.post(jobUrl+"/retry-failed",body));
            }finally{supportRedo.unconfirmed(run);}
            return;
        }
        if(Set.of("SENDING","VERIFYING").contains(run.status())){
            supportRedo.unconfirmed(run);
            readSupportRedoReceipt(s,run,engine.find(jobUrl+"/retry-failed/"+CreationEngineClient.query(run.requestId())+tenantParam));
            return;
        }
        if(!Set.of("RUNNING","VERIFYING_RESULT").contains(run.status()))return;
        JsonNode job;
        try{job=engine.get(jobUrl+tenantParam);}catch(BizException unavailable){verifySupportRedoResult(run);return;}
        if(!SupportRedoQueue.jobMatches(job,t,s.tenantId)){verifySupportRedoResult(run);return;}
        var op=SupportRedoQueue.operation(job,run);
        if(op==null){verifySupportRedoResult(run);return;}
        String outcome=op.path("status").asText();
        if(Set.of("failed","cancelled").contains(outcome)){
            store.mutate(s.tenantId,s.planId,null,state->{if(activeSupportRedo(state,run)&&supportRedo.result(run,"FAILED",run.materialId()))
                finishSupportRedo(state,false,"指定素材未补做成功，原素材已保留");});
            return;
        }
        if(Set.of("queued","pending","processing","paused").contains(outcome)){
            if("VERIFYING_RESULT".equals(run.status()))supportRedo.result(run,"RUNNING",run.materialId());
            return;
        }
        if(!"succeeded".equals(outcome)){verifySupportRedoResult(run);return;}
        String materialId=op.path("material_id").asText("");
        var output=SupportRedoQueue.confirmedOutput(job,run,op);
        if(output==null){verifySupportRedoResult(run);return;}
        var saved=store.mutate(s.tenantId,s.planId,null,state->{
            if(!activeSupportRedo(state,run))return;
            try{supportRedo.verifyDelivery(state,run);}catch(BizException denied){
                if(supportRedo.result(run,"FAILED",run.materialId()))finishSupportRedo(state,false,"原计划权限已变化，未导入补做素材");return;
            }
            if(run.materialId()==null){
                if(state.materials.stream().anyMatch(m->materialId.equals(m.id))||state.removedMaterialIds.contains(materialId)
                        ||state.activeMaterials().size()>=100){
                    if(supportRedo.result(run,"FAILED",null))finishSupportRedo(state,false,"无法安全导入指定素材，原素材已保留");return;
                }
                var m=supportRedoMaterial(state,t,materialId,output);
                if(!supportRedo.result(run,"RUNNING",materialId))return;
                state.materials.add(m);state.mediaChanged();
            }else if("VERIFYING_RESULT".equals(run.status())&&!supportRedo.result(run,"RUNNING",materialId))return;
            state.generationStatus="IMPORTING";state.generationMessage="正在准备补做素材";
        });
        if(!activeSupportRedo(saved,run))return;
        var material=saved.materials.stream().filter(m->materialId.equals(m.id)).findFirst().orElse(null);
        if(material==null)return;
        if(!"READY".equals(material.status)&&CreationSyncRecovery.due(material,System.currentTimeMillis()))processMaterial(saved,material);
        store.mutate(s.tenantId,s.planId,null,state->{
            if(!activeSupportRedo(state,run))return;
            var result=find(state,materialId);
            boolean delivered="READY".equals(result.status)&&!result.excludedFromDelivery;
            if(!delivered&&!"FAILED".equals(result.status))return;
            var current=supportRedo.run(state);
            if(current==null||!supportRedo.result(current,delivered?"SUCCEEDED":"FAILED",materialId))return;
            if(delivered){
                boolean removed=state.generationIssues.removeIf(i->t.productId().equals(i.productId())&&t.type().equals(i.type())
                        &&t.slotId().equals(i.slotId())&&t.parentId().equals(i.materialId()));
                if(removed)state.generationCounts.replaceAll(c->t.type().equals(c.type())
                        ?new CreationState.GenerationCount(c.type(),c.completed()+1,c.total(),Math.max(0,c.failed()-1)):c);
            }
            finishSupportRedo(state,delivered,delivered?"指定素材已补做完成":"补做素材暂不可用，原素材已保留");
        });
    }

    private void verifySupportRedoResult(SupportRedoQueue.Run run){
        if("RUNNING".equals(run.status()))supportRedo.result(run,"VERIFYING_RESULT",run.materialId());
    }

    private void readSupportRedoReceipt(CreationState s,SupportRedoQueue.Run run,JsonNode receipt){
        var t=run.target();
        if(!supportRedo.receiptMatches(receipt,run,s.tenantId))return;
        String status=receipt.path("status").asText();var operations=receipt.path("operations");
        if(!operations.isArray()||receipt.path("errors").size()>0)return;
        String revision=null;
        if(Set.of("ACCEPTED","FAILED").contains(status)&&operations.size()==1){
            var op=operations.get(0);
            if(!SupportRedoQueue.receiptOperationMatches(op,t))return;
            var operationId=op.path("revision_id").asText();
            if("ACCEPTED".equals(status))revision=operationId;
            else if(!"failed".equals(op.path("status").asText()))return;
        }else if(!"FAILED".equals(status)||!operations.isEmpty())return;
        String verifiedRevision=revision;
        store.mutate(s.tenantId,s.planId,null,state->{
            if(!SupportRedoQueue.matches(state,run)||!"SENDING".equals(state.generationRetry.status))return;
            if(!supportRedo.receipt(run,verifiedRevision==null?"FAILED":"RUNNING",verifiedRevision))return;
            if(verifiedRevision==null)finishSupportRedo(state,false,"引擎没有提交补做，原素材已保留");
            else{state.generationRetry.status="ACCEPTED";state.generationStatus="RUNNING";state.generationMessage="正在补做指定素材";state.changed();}
        });
    }

    private static boolean activeSupportRedo(CreationState s,SupportRedoQueue.Run run){
        return SupportRedoQueue.matches(s,run)&&SupportRedoQueue.sameJob(s,run.target())&&"ACCEPTED".equals(s.generationRetry.status);
    }

    private static void finishSupportRedo(CreationState s,boolean delivered,String message){
        s.generationRetry.status=delivered?"SUCCEEDED":"FAILED";
        boolean complete=delivered&&s.generationIssues.isEmpty()&&s.generationCounts.stream().noneMatch(c->c.failed()>0);
        s.generationStatus=complete?"SUCCEEDED":"FAILED";
        // Do not fall back to polling/importing the entire original batch after a scoped operation.
        s.generationReconciliationAttempts=10;
        s.generationStage="finished";s.generationMessage=message;if(complete)s.progress=100;s.changed();
    }

    private static CreationState.Material supportRedoMaterial(CreationState s,SupportRedoQueue.Target t,String id,JsonNode item){
        var m=new CreationState.Material();
        m.id=id;m.engineMaterialId=id;m.engineJobId=t.engineJobId();m.enginePlanId=t.enginePlanId();m.groupId=t.groupId();
        m.productId=t.productId();m.type=t.type();m.separateBatchTitles=s.generationRequestedCounts!=null;
        m.enginePreviewAvailable=GenerationIssueMapper.syncingPreview(item);
        m.generatedAt=CreationEngineClient.materialGeneratedAt(item);
        MaterialPointUsage.readVideoDuration(m,item);
        m.title=item.path("content").path("title").asText();m.text=item.path("content").path("text").asText();
        m.deliverySource=item.path("detail").path("delivery_source").asText(null);
        m.deliveryMode=item.path("detail").path("delivery_mode").asText(null);
        m.typographyStatus=item.path("detail").path("typography_status").asText(null);
        m.deliveryFamilyId=item.path("detail").path("delivery_family_id").asText(null);
        m.titles=new ArrayList<>(List.of(m.title));var urls=item.path("urls");
        if("VIDEO".equals(m.type)){m.sourceUrls.put("VIDEO",urls.path("video_url").asText());m.sourceUrls.put("COVER",urls.path("cover_url").asText());}
        else {int n=0;for(var url:urls.path("image_urls"))m.sourceUrls.put("IMAGE_"+n++,url.asText());}
        readGeneratedCarouselAudio(m,item);
        return m;
    }
    private record TitleListUpdate(List<String> titles,List<String> added,String textAssetId,boolean replaceDerived) {}
    private record BatchTitles(String productId,TitleListUpdate custom,TitleListUpdate card) {}

    public record GenerationPreview(String title,String videoUrl,String coverUrl,String audioUrl,List<String> imageUrls,List<List<String>> frameTexts) {}

    /** Read source previews without waiting for or mutating the independent import/sync pipeline. */
    public GenerationPreview generationPreview(TenantId tenant,String id,String materialId){
        var root=store.get(tenant.value(),sharedId(tenant,id,false));
        var product=root.materials.stream().filter(m->materialId.equals(m.id)).map(m->m.productId).findFirst()
                .orElseGet(()->root.generationIssues.stream().filter(i->materialId.equals(i.materialId()))
                        .map(CreationState.GenerationIssue::productId).filter(Objects::nonNull).findFirst().orElse(null));
        var run=product==null?null:root.productRuns.get(product);
        var state=run==null?root:run.view(root,product);
        if(state.awaitingBatchDelivery())throw new BizException(1503,"请在本次素材生成结束后预览");
        if(state.engineJobId==null||state.enginePlanId==null||state.removedMaterialIds.contains(materialId))
            throw new BizException(1503,"此素材不在当前计划的预览范围内");
        boolean held=state.generationIssues.stream().anyMatch(i->i.previewOnly()
                && materialId.equals(i.materialId())&&!state.generationIssueDismissed(i));
        var syncing=state.materials.stream().filter(m->m.enginePreviewAvailable&&!m.excludedFromDelivery&&!m.pendingVersion()
                && materialId.equals(m.id)&&materialId.equals(m.engineMaterialId)&&state.engineJobId.equals(m.engineJobId)
                && state.enginePlanId.equals(m.enginePlanId)&&("VIDEO".equals(m.type)||"CAROUSEL".equals(m.type)))
                .findFirst().orElse(null);
        if(!held&&syncing==null)throw new BizException(1503,"此素材不在当前计划的预览范围内");
        var job=SupportRedoIsolation.draftJob(state,engine.get("/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(state.engineJobId)
                +"?store_id="+CreationEngineClient.query(tenant.value())));
        if(!state.engineJobId.equals(job.path("job_id").asText())||!state.enginePlanId.equals(job.path("ai_plan_task_id").asText())
                ||!tenant.value().equals(job.path("store_id").asText()))throw new BizException(1503,"预览任务归属不符");
        for(var group:job.path("groups")){
            if(!selectedGenerationGroup(state,group))continue;
            for(var item:group.path("materials")){
                if(!materialId.equals(item.path("material_id").asText())||!"v1".equals(item.path("version").asText())
                        ||!tenant.value().equals(item.path("store_id").asText()))continue;
                String groupId=group.path("group_id").asText();
                boolean regular=syncing!=null&&groupId.equals(syncing.groupId)
                        && (state.generationGroupProducts.isEmpty()||Objects.equals(syncing.productId,state.generationGroupProducts.get(groupId)))
                        && syncing.type.equals(GenerationIssueMapper.type(item.path("material_type").asText()))
                        && GenerationIssueMapper.syncingPreview(item);
                if(!regular&&!(held&&GenerationIssueMapper.previewOnly(item)))continue;
                var urls=item.path("urls"); var images=new ArrayList<String>();var texts=new ArrayList<List<String>>();
                var frames=item.path("detail").path("image_text_frames");
                int index=0;
                for(var url:urls.path("image_urls")){
                    if(index>=8)break;
                    var frame=frames.path(index++);String image=previewHttps(url);
                    if(image==null)continue;
                    images.add(image);var lines=new ArrayList<String>();
                    if(!frame.path("text_in_image").asBoolean(true))for(var line:frame.path("texts"))
                        if(line.isTextual()&&lines.size()<3&&line.asText().length()<=80)lines.add(line.asText());
                    texts.add(lines);
                }
                var video=previewHttps(urls.path("video_url"));
                if(video==null&&images.isEmpty())break;
                return new GenerationPreview(item.path("content").path("title").asText(),video,previewHttps(urls.path("cover_url")),
                        previewHttps(urls.path("voice_url")),images,texts);
            }
        }
        throw new BizException(1503,"素材预览已更新，请刷新素材状态");
    }

    private static String previewHttps(JsonNode node){
        if(!node.isTextual()||node.asText().length()>8192)return null;
        try{
            var uri=URI.create(node.asText());
            return "https".equals(uri.getScheme())&&uri.getHost()!=null&&uri.getUserInfo()==null&&uri.getFragment()==null
                    &&(uri.getPort()==-1||uri.getPort()==443)?node.asText():null;
        }catch(IllegalArgumentException exception){return null;}
    }
    private List<BatchTitles> prepareBatchTitles(CreationState state,JsonNode job) {
        var counts=state.generationRequestedCounts;
        if(counts==null||(!counts.automaticTitles()&&counts.fixedTitles()==0)||state.regeneration!=null||state.generationRetry!=null)return List.of();
        var imports=new ArrayList<BatchTitles>();
        for(var group:job.path("groups")) {
            String product=state.generationGroupProducts.get(group.path("group_id").asText());
            if(product==null||!state.generationProductIds.contains(product)||state.generationImportedTitles.containsKey(product))continue;
            var pool=ProductTitlePool.of(state,product);
            TitleListUpdate card=null;
            if(counts.automaticTitles()) {
                // A real card title replaces the name inferred from a card image, but never an edited title pool.
                boolean replaceDerived=pool.cardTextAssetId==null;
                var previous=replaceDerived?List.<String>of():pool.cardTitles;
                card=prepareTitleList(state,product,group.path("card_titles"),previous,pool.customTitles,
                        DeliveryInputPolicy.RULES.customTitleMaximum(),true,replaceDerived);
            }
            var custom=prepareTitleList(state,product,group.path("titles"),pool.customTitles,
                    card==null?pool.cardTitles:card.titles(),counts.automaticTitles()?DeliveryInputPolicy.RULES.customTitleMaximum():counts.fixedTitles(),false,false);
            if(card!=null||custom!=null)imports.add(new BatchTitles(product,custom,card));
        }
        return imports;
    }
    private TitleListUpdate prepareTitleList(CreationState state,String product,JsonNode candidates,List<String> previous,
                                              List<String> other,int requested,boolean card,boolean replaceDerived) {
        if(!candidates.isArray())return null;
        var existing=new HashSet<>(previous);existing.addAll(other);
        int remaining=Math.min(requested,Math.min(ProductTitlePool.MAX_BATCH_TITLES-existing.size(),DeliveryInputPolicy.RULES.customTitleMaximum()-previous.size()));
        var added=new ArrayList<String>();
        for(var title:candidates) {
            if(added.size()>=remaining)break;
            if(!title.isTextual())continue;
            String value=DeliveryInputPolicy.text(title.asText());
            if(card&&(value.codePointCount(0,value.length())<10||value.codePointCount(0,value.length())>30))continue;
            try { ProductTitlePool.validate(List.of(value),card); }
            catch(BizException invalid){continue;}
            if(existing.add(value))added.add(value);
        }
        if(added.isEmpty())return null;
        var combined=new ArrayList<>(previous);combined.addAll(added);
        String text=String.join("\n",combined);
        var tenant=new TenantId(state.tenantId);var user=new UserId(state.userId);
        String key=state.planId+(card?":batch-card-titles:":":batch-titles:")+state.engineJobId+":"+product+":"+hash(text);
        // Only pure engine-generated text qualifies for this ingest path.
        String asset=previous.isEmpty()?importer.ingestGeneratedBatchTitles(tenant,user,key,text)
                :importer.ingest(tenant,user,key,text,"TEXT",null,false);
        return new TitleListUpdate(combined,added,asset,replaceDerived);
    }
    private static void applyBatchTitles(CreationState state,BatchTitles batch) {
        int imported=(batch.custom()==null?0:batch.custom().added().size())+(batch.card()==null?0:batch.card().added().size());
        if(state.generationImportedTitles.putIfAbsent(batch.productId(),imported)!=null)return;
        var pool=ProductTitlePool.of(state,batch.productId());
        if(batch.custom()!=null) {
            pool.customTitles=new ArrayList<>(batch.custom().titles());
            pool.customGeneratedTitles.addAll(batch.custom().added());
            pool.customTextAssetId=batch.custom().textAssetId();
        }
        if(batch.card()!=null) {
            pool.cardTitles=new ArrayList<>(batch.card().titles());
            if(batch.card().replaceDerived())pool.cardGeneratedTitles.clear();
            pool.cardGeneratedTitles.addAll(batch.card().added());
            pool.cardTextAssetId=batch.card().textAssetId();
        }
        state.titlePools.put(batch.productId(),pool);
        state.mediaChanged();
    }
    // Only preparation is retried here. Once submitting, always reconcile the original receipt.
    private void retryAdditionPreparation(CreationState snapshot,CreationState.GenerationAddition request,BizException cause) {
        if(!"QUEUED".equals(request.status))return;
        if(request.preparationRetries>=2||(cause.code()!=8002&&cause.code()!=8003)){
            failAddition(snapshot.tenantId,snapshot.planId,request.id,"商品信息暂不可用，请核对后重试");
            return;
        }
        changeRun(snapshot,s->{
            if(!request.id.equals(s.pendingAdditionId))return;
            var current=additionRecord(s,request.id);
            if(!"QUEUED".equals(current.status)||current.preparationRetries!=request.preparationRetries)return;
            current.preparationRetries++;
            s.generationMessage="正在核对商品信息";
        });
    }
    private void processAddition(CreationState snapshot,CreationState.GenerationAddition request) {
        String tenant=snapshot.tenantId,id=snapshot.planId,rid=request.id;
        if(teamStopping(tenant)&&"QUEUED".equals(request.status)) {
            failAddition(tenant,id,rid,com.lynx.ad.modules.tenant.application.WorkspaceTerminationService.STOPPED);return;
        }
        if(snapshot.enginePlanId==null) {
            CreationState registered;
            try {registered=registerEnginePlan(snapshot);}
            catch(BizException unavailable){retryAdditionPreparation(snapshot,request,unavailable);return;}
            if(rid.equals(registered.pendingAdditionId))processAddition(registered,additionRecord(registered,rid));
            return;
        }
        if(request.engineJobId==null) {
            boolean posted=false;
            try {
                var receipt=engine.find("/api/v1/capabilities/generation/materials/additions/"+CreationEngineClient.query(rid)+"?store_id="+CreationEngineClient.query(tenant));
                if(receipt==null){
                    if(teamStopping(tenant))return; // A lost original receipt is not proof that nothing was sent.
                    if (charges!=null) try {charges.validate(tenant,snapshot.generationChargeKey);} catch (BizException denied) {failAddition(tenant,id,rid,denied.getMessage());return;}
                    if("QUEUED".equals(request.status)&&!request.engineRequest.hasNonNull("job_id")
                            &&!AdditionProductContext.ensure(engine,snapshot,request,engineProducts(snapshot))){
                        failAddition(tenant,id,rid,"商品信息已变化，请核对商品后重试");return;
                    }
                    var dispatch=new AtomicBoolean();
                    var claimed=store.mutate(tenant,id,null,s->{
                        var r=additionRecord(s,rid);
                        if(!rid.equals(s.pendingAdditionId)||!snapshot.enginePlanId.equals(s.enginePlanId)
                                ||!request.status.equals(r.status)||r.engineJobId!=null)return;
                        if(workspaceLifecycle!=null&&!workspaceLifecycle.lockForDispatch(tenant))return;
                        if(Set.of("QUEUED","SUBMITTING","UNCERTAIN").contains(r.status)){
                            if("QUEUED".equals(r.status)&&!r.engineRequest.hasNonNull("ai_plan_task_id"))
                                ((com.fasterxml.jackson.databind.node.ObjectNode)r.engineRequest).put("ai_plan_task_id",s.enginePlanId);
                            r.status="SUBMITTING";dispatch.set(true);
                        }
                    });
                    if(!dispatch.get()||teamStopping(tenant))return;
                    posted=true;receipt=engine.post("/api/v1/capabilities/generation/materials/additions",additionRecord(claimed,rid).engineRequest);
                }
                if(!rid.equals(receipt.path("request_id").asText())||!request.productId.equals(receipt.path("product_id").asText())||!additionTarget(request.type).equals(receipt.path("target").asText())
                        ||!snapshot.enginePlanId.equals(receipt.path("ai_plan_task_id").asText())||receipt.path("job_id").asText().isBlank()){
                    store.mutate(tenant,id,null,s->{var current=additionRecord(s,rid);current.status="UNKNOWN";current.error="引擎新增素材回执不匹配，请核查原任务";});return;
                }
                String jobId=receipt.path("job_id").asText();
                store.mutate(tenant,id,null,s->{var r=additionRecord(s,rid);r.engineJobId=jobId;r.status="RUNNING";r.error=null;s.engineJobId=jobId;s.generationStatus="RUNNING";s.generationMessage="正在生成新增素材";s.generationStage="generation";});
            }catch(BizException ex){
                if(!posted&&"QUEUED".equals(request.status)){retryAdditionPreparation(snapshot,request,ex);return;}
                if(posted&&ex.code()==8002){failAddition(tenant,id,rid,ex.getMessage());return;}
                store.mutate(tenant,id,null,s->{var r=additionRecord(s,rid);r.status="UNCERTAIN";r.error="提交状态待确认，正在查询原请求";s.generationStatus="UNCERTAIN";s.generationMessage=r.error;});
            }
            return;
        }
        // Receipt reads also recover an accepted inline task after an engine restart.
        try{engine.find("/api/v1/capabilities/generation/materials/additions/"+CreationEngineClient.query(rid)+"?store_id="+CreationEngineClient.query(tenant));}catch(BizException unavailable){/* Keep reading an already registered job when dispatch is paused. */}
        var job=engine.get("/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(request.engineJobId)+"?store_id="+CreationEngineClient.query(tenant));
        if(!request.engineJobId.equals(job.path("job_id").asText())){failAddition(tenant,id,rid,"新增素材生成任务不匹配");return;}
        var outputs=new ArrayList<CreationState.Material>();
        for(var group:job.path("groups"))for(var item:group.path("materials")) {
            if(!"v1".equals(item.path("version").asText())||!"succeeded".equals(item.path("status").asText()))continue;
            if(!additionTarget(request.type).equals(item.path("material_type").asText())){failAddition(tenant,id,rid,"引擎返回了未请求的素材类型");return;}
            String product=item.path("content").path("target_product_id").asText(request.productId);
            if(!request.productId.equals(product)){failAddition(tenant,id,rid,"新增素材关联了其他商品");return;}
            String mid=item.path("material_id").asText();if(mid.isBlank())continue;
            var m=new CreationState.Material();m.id=mid;m.engineMaterialId=mid;m.engineJobId=request.engineJobId;m.enginePlanId=snapshot.enginePlanId;m.groupId=group.path("group_id").asText();m.productId=request.productId;m.type=request.type;
            m.generatedAt=CreationEngineClient.materialGeneratedAt(item);
            MaterialPointUsage.readVideoDuration(m, item);
            m.deliverySource=item.path("detail").path("delivery_source").asText(null);
            m.deliveryMode=item.path("detail").path("delivery_mode").asText(null);
            m.deliveryFamilyId=item.path("detail").path("delivery_family_id").asText(null);
            m.typographyStatus=item.path("detail").path("typography_status").asText(null);
            m.generationRequestId=rid;m.generationDescription=request.description;m.title=item.path("content").path("title").asText();m.text=item.path("content").path("text").asText();m.titles=new ArrayList<>(List.of(m.title));
            var urls=item.path("urls");if("VIDEO".equals(m.type)){m.sourceUrls.put("VIDEO",urls.path("video_url").asText());m.sourceUrls.put("COVER",urls.path("cover_url").asText());}
            else{int n=0;for(var url:urls.path("image_urls"))m.sourceUrls.put("IMAGE_"+n++,url.asText());}
            readGeneratedCarouselAudio(m,item);
            outputs.add(m);
        }
        if(outputs.size()>1){failAddition(tenant,id,rid,"单条新增任务返回多条素材，已停止导入");return;}
        if(!outputs.isEmpty()&&snapshot.materials.stream().anyMatch(m->outputs.getFirst().id.equals(m.id)&&!rid.equals(m.generationRequestId))) {
            failAddition(tenant,id,rid,"返回的素材不属于本次新增任务");return;
        }
        boolean terminal=Set.of("succeeded","partial_failed","failed","cancelled").contains(job.path("status").asText());
        store.mutate(tenant,id,null,s->{
            var r=additionRecord(s,rid);
            if(!outputs.isEmpty()) {
                var m=outputs.getFirst();r.materialId=m.id;
                if(s.materials.stream().noneMatch(old->old.id.equals(m.id))&&!s.removedMaterialIds.contains(m.id)){
                    if(s.activeMaterials().size()>=100)throw new BizException(1503,"素材数量已达上限");s.materials.add(m);s.mediaChanged();
                }
                r.status="IMPORTING";s.generationStatus="IMPORTING";s.generationStage="syncing";
                s.generationCounts=new ArrayList<>(List.of(new CreationState.GenerationCount(r.type,1,1)));
            }
            s.progress=outputs.isEmpty()?engineProgress(s,job):Math.max(s.progress,80);
            s.generationMessage=outputs.isEmpty()?"新增素材生成中":"正在准备新增素材";
        });
        if(terminal)store.mutate(tenant,id,null,s->{if(Objects.equals(s.engineJobId,request.engineJobId)){s.engineTerminalStatus=job.path("status").asText();s.engineTerminalJobId=request.engineJobId;}});
        var current=store.get(tenant,id);String currentMaterialId=additionRecord(current,rid).materialId;
        var material=current.materials.stream().filter(m->Objects.equals(m.id,currentMaterialId)).findFirst().orElse(null);
        if(material!=null&&!"READY".equals(material.status)&&CreationSyncRecovery.due(material,System.currentTimeMillis()))processMaterial(current,material);
        current=store.get(tenant,id);String savedMaterialId=additionRecord(current,rid).materialId;
        final var saved=current.materials.stream().filter(m->Objects.equals(m.id,savedMaterialId)).findFirst().orElse(null);
        boolean ready=saved!=null&&"READY".equals(saved.status)&&!saved.excludedFromDelivery
                &&rid.equals(saved.generationRequestId)&&request.productId.equals(saved.productId)&&request.type.equals(saved.type);
        if(terminal&&(saved==null||Set.of("READY","FAILED").contains(saved.status))) {
            if(ready)store.mutate(tenant,id,null,s->{
                if(!Objects.equals(s.pendingAdditionId,rid))return;
                var done=additionRecord(s,rid);
                if(!"IMPORTING".equals(done.status))return;
                finishGeneration(s,false);
                done.status="SUCCEEDED";done.error=null;s.generationStatus="SUCCEEDED";s.generationMessage="新增素材已就绪";
                s.generationStage="finished";s.progress=100;s.generationCounts=new ArrayList<>(List.of(new CreationState.GenerationCount(done.type,1,1)));
                if(generationNotices!=null)generationNotices.additionFinished(s,done);
            });
            else failAddition(tenant,id,rid,saved!=null&&saved.error!=null?saved.error:GenerationIssueMapper.message(job.path("error"),"本次新增素材未完成，原有素材已保留"),
                    saved==null&&"succeeded".equals(job.path("status").asText())
                    ||saved!=null&&saved.processing!=null&&"UNCERTAIN".equals(saved.processing.syncStatus()));
        }
    }
    private void failAddition(String tenant,String id,String rid,String error) {
        failAddition(tenant,id,rid,error,false);
    }
    private void failAddition(String tenant,String id,String rid,String error,boolean deliveryUnknown) {
        store.mutate(tenant,id,null,s->{
            if(!Objects.equals(s.pendingAdditionId,rid))return;
            var r=additionRecord(s,rid);
            if("FAILED".equals(r.status)||"SUCCEEDED".equals(r.status))return;
            finishGeneration(s,true,deliveryUnknown);
            r.status="FAILED";r.error=error;s.generationStatus="FAILED";s.generationMessage=error;s.generationStage="finished";
            var product=s.products.stream().filter(p->p.qcProductId().equals(r.productId)).findFirst().orElse(null);
            s.generationIssues=new ArrayList<>(List.of(new CreationState.GenerationIssue(r.productId,product==null?r.productId:product.name(),error,r.type,r.materialId,"新增"+switch(r.type){case "VIDEO"->"视频";case "IMAGE"->"商品卡图片";default->"图文";},"addition:"+rid)));
            if(generationNotices!=null)generationNotices.additionFinished(s,r);
        });
    }
    private boolean teamStopping(String tenant) {return workspaceLifecycle!=null&&workspaceLifecycle.isStopping(tenant);}
    private void cancelUnsentGeneration(CreationState s) {
        finishGeneration(s,true);
        s.generationStatus="FAILED";s.generationStage="finished";
        s.generationMessage=com.lynx.ad.modules.tenant.application.WorkspaceTerminationService.STOPPED;
        s.generationIssues=new ArrayList<>(GenerationIssueMapper.requested(s,s.generationMessage));
    }
    private static int engineProgress(CreationState state,JsonNode job) {
        return Math.max(state.progress,Math.max(0,Math.min(80,job.path("progress").path("percent").asInt(state.progress))));
    }
    private static void updateGenerationSummary(CreationState s,JsonNode job) {
        s.generationCounts.clear();s.generationIssues.clear();
        var types=Map.of("VIDEO","video","IMAGE","product_card","CAROUSEL","image_text");
        var expectedKeys=Map.of("VIDEO","videos","IMAGE","product_cards","CAROUSEL","image_texts");
        boolean known=job.path("groups").isArray()&&!job.path("groups").isEmpty();
        for(var group:job.path("groups")) {
            if(!selectedGenerationGroup(s,group))continue;
            var expected=group.path("expected");
            // Planning failures can have no counts. Do not invent totals for those products.
            if(!expected.isObject()||expected.path("videos").asInt()+expected.path("product_cards").asInt()+expected.path("image_texts").asInt()+expected.path("titles").asInt()==0)known=false;
        }
        var issues=GenerationIssueMapper.from(s,job);
        s.generationIssues.addAll(issues.stream().filter(i->!s.generationIssueDismissed(i)).toList());
        for(String type:List.of("VIDEO","IMAGE","CAROUSEL")) {
            int completed=0,total=0;
            var families=new HashSet<String>();
            for(var group:job.path("groups")) {
            if(!selectedGenerationGroup(s,group))continue;
                total+=group.path("expected").path(expectedKeys.get(type)).asInt(0);
                for(var m:group.path("materials"))if("v1".equals(m.path("version").asText())&&"succeeded".equals(m.path("status").asText())&&types.get(type).equals(m.path("material_type").asText())) {
                    String family=m.path("detail").path("delivery_family_id").asText(m.path("material_id").asText());
                    if(families.add(family))completed++;
                }
            }
            boolean terminal=Set.of("failed","partial_failed").contains(job.path("status").asText());
            total=Math.max(completed,total-(int)issues.stream().filter(i->type.equals(i.type())&&s.generationIssueDismissed(i)).count());
            int previews=(int)s.generationIssues.stream().filter(i->type.equals(i.type())&&i.previewOnly()).count();
            int failed=known&&terminal?Math.max(0,total-completed-previews):terminal?(int)s.generationIssues.stream().filter(i->type.equals(i.type())&&!i.previewOnly()).count():0;
            s.generationCounts.add(new CreationState.GenerationCount(type,completed,known?Math.max(total,completed):null,failed));
        }
        if(s.generationRequestedCounts!=null&&s.regeneration==null&&s.generationRetry==null) {
            int perProduct=s.generationRequestedCounts.fixedTitles();
            int total=perProduct*s.generationProductIds.size();
            int completed=s.generationImportedTitles.values().stream().mapToInt(Integer::intValue).sum();
            if(s.generationRequestedCounts.automaticTitles()) {
                if(completed>0)s.generationCounts.add(new CreationState.GenerationCount("TITLE",completed,completed));
                return;
            }
            if(perProduct==0)return;
            boolean terminal=Set.of("succeeded","partial_failed","failed","cancelled").contains(job.path("status").asText());
            int failed=terminal?Math.max(0,total-completed):0;
            s.generationCounts.add(new CreationState.GenerationCount("TITLE",completed,total,failed));
            if(failed>0)for(var product:s.products) {
                if(!s.generationProductIds.contains(product.qcProductId()))continue;
                int generated=s.generationImportedTitles.getOrDefault(product.qcProductId(),0);
                if(generated<perProduct)s.generationIssues.add(new CreationState.GenerationIssue(
                        product.qcProductId(),product.name(),"本次标题已生成 "+generated+"/"+perProduct+" 条。",
                        "TITLE",null,"标题",null));
            }
        }
    }
    private static boolean selectedGenerationGroup(CreationState s,JsonNode group){
        if(s.generationGroupProducts.isEmpty())return true;
        String id=s.generationGroupProducts.get(group.path("group_id").asText());
        final String product=id;return product!=null&&s.products.stream().anyMatch(p->product.equals(p.qcProductId()));
    }
    static void readGeneratedCarouselAudio(CreationState.Material material,JsonNode item) {
        if(!"CAROUSEL".equals(material.type))return;
        material.museOptionalCarouselAudio="muse_optional_v1".equals(item.path("detail").path("carousel_audio_policy").asText());
        String audioUrl=item.path("urls").path("voice_url").asText("");
        if(!material.museOptionalCarouselAudio||!audioUrl.isBlank())material.sourceUrls.put("AUDIO",audioUrl);
    }

    private void processMaterial(CreationState s,CreationState.Material m) {
        processMaterial(s,m,false);
    }
    /** Same proven import/sync path, with an independently persisted automatic job context. */
    public CreationState.Material importOptimizationMaterial(CreationState s,CreationState.Material m){processMaterial(s,m,true);return m;}

    /** A review-only optimization result already delivered as a preview; register existing files without ad sync. */
    public void registerMeteringAssets(String tenantId, String actor, String planId, CreationState.Material m) {
        if("product_reference".equals(m.deliverySource))return;
        var tenant = new TenantId(tenantId);
        for (var component : m.sourceUrls.keySet()) {
            if(!component.startsWith("IMAGE_")&&!(component.equals("VIDEO")&&!m.actualVideoDuration))continue;
            if(m.importedAssets.containsKey(component))continue;
            try {
                var id=importer.reference(tenant,new UserId(actor),planId+":"+m.id+":"+component,
                        m.engineJobId,m.engineMaterialId,component,component.equals("VIDEO")?"VIDEO":"IMAGE",null,
                        "CAROUSEL".equals(m.type));
                m.importedAssets.put(component,id);
                if(component.equals("VIDEO"))m.videoAssetId=id;
            }catch(RuntimeException unavailable) {
                // Billing stays pending, but an existing preview is not discarded.
            }
        }
    }
    private void processMaterial(CreationState s,CreationState.Material m,boolean automatic) {
        var tenant=new TenantId(s.tenantId);
        if(m.excludedFromDelivery||m.syncRecoveryNextAt>System.currentTimeMillis())return;
        boolean recovering="SYNC".equals(m.failureStage);
        m.failureStage="REGISTRATION";m.failureCode=null;
        try {
            for(var entry:m.sourceUrls.entrySet())if(!m.importedAssets.containsKey(entry.getKey())) {
                if(entry.getValue().isBlank())throw new BizException(1503,"生成结果缺少必要素材组件");
                String kind=entry.getKey().equals("COVER")||entry.getKey().startsWith("IMAGE_")?"IMAGE":entry.getKey();
                String asset=importer.reference(tenant,new UserId(s.userId),s.planId+":"+m.id+":"+entry.getKey(),m.engineJobId,m.engineMaterialId,entry.getKey(),kind,
                        teamStopping(s.tenantId)||"CAROUSEL".equals(m.type)?null:s.accountId,"CAROUSEL".equals(m.type));
                m.importedAssets.put(entry.getKey(),asset);
                if(!automatic)store.mutate(s.tenantId,s.planId,null,state->find(state,m.id).importedAssets.put(entry.getKey(),asset));
            }
            if(m.textAssetId==null) {
                m.textAssetId=importer.reference(tenant,new UserId(s.userId),s.planId+":"+m.id+":TEXT",m.engineJobId,m.engineMaterialId,"TEXT","TEXT",null,"CAROUSEL".equals(m.type));
            }
            m.videoAssetId=m.importedAssets.getOrDefault("VIDEO",m.videoAssetId);m.coverAssetId=m.importedAssets.getOrDefault("COVER",m.coverAssetId);m.audioAssetId=m.importedAssets.getOrDefault("AUDIO",m.audioAssetId);
            if(m.videoAssetId!=null&&m.coverAssetId!=null)assets.attachPreview(tenant,m.videoAssetId,m.coverAssetId);
            if(!m.importedAssets.isEmpty())m.imageAssetIds=m.importedAssets.entrySet().stream().filter(e->e.getKey().startsWith("IMAGE_")).map(Map.Entry::getValue).toList();
            if("CAROUSEL".equals(m.type)&&m.carouselId==null&&!teamStopping(s.tenantId)) {
                var request=carouselRequest(s,m);
                var user=new UserId(s.userId);
                m.carouselId=(m.museOptionalCarouselAudio
                        ?carousels.createGenerated(tenant,user,request)
                        :carousels.create(tenant,user,request)).id();
            }
            var mediaId="VIDEO".equals(m.type)?m.videoAssetId:!m.imageAssetIds.isEmpty()?m.imageAssetIds.getFirst():null;
            if(mediaId!=null){
                var a=assets.detail(tenant,mediaId);
                m.imageMode="VIDEO".equals(m.type)?a.width()!=null&&a.height()!=null&&a.width()>a.height()?"VIDEO_LARGE":"VIDEO_VERTICAL":"SQUARE";
                if ("VIDEO".equals(m.type) && m.durationSec == null && a.storageMetadata() != null
                        && a.storageMetadata().durationMs() != null && a.storageMetadata().durationMs() > 0) {
                    m.durationSec = a.storageMetadata().durationMs() / 1000.0;
                }
            }
            m.failureStage="VALIDATION";
            try{
                if(teamStopping(s.tenantId)) {
                    // Keep the original files. Without a deliverable, locally verified bundle, do not charge it as delivered.
                    throw new BizException(1520,"团队已停止投放操作，产物已保留，未向千川新增素材");
                }
                payloads.materialReady(s,m);m.status="READY";m.error=null;m.failureStage=null;
            }
            catch(BizException e){m.status="PROCESSING";m.error=e.getMessage();m.failureCode=e.code();
                if(e.code()==1520)m.status="FAILED";
                var refs=new ArrayList<>(m.imageAssetIds);if(m.videoAssetId!=null)refs.add(m.videoAssetId);if(m.coverAssetId!=null)refs.add(m.coverAssetId);if(m.audioAssetId!=null)refs.add(m.audioAssetId);
                String effectiveTitle=CreationPayloadBuilder.effectiveTitleAssetId(s,m);
                if(effectiveTitle!=null)refs.add(effectiveTitle);
                for(String ref:refs){var a=assets.detail(tenant,ref);if(a.aiReview()!=null&&Set.of("REJECTED","MANUAL_REVIEW","FAILED").contains(a.aiReview().status())){m.status="FAILED";m.failureStage="REVIEW";m.error=a.aiReview().summary();}
                    var failedSync=a.syncs().stream().filter(x->s.accountId.equals(x.accountId())&&Set.of("FAILED","UNCERTAIN","PAUSED").contains(x.status())).findFirst();
                    if(failedSync.isPresent()&&!"REVIEW".equals(m.failureStage)){m.status="FAILED";m.failureStage="SYNC";m.error=failedSync.get().errorMessage()==null?"千川同步未完成，请在素材中心查看并重试":failedSync.get().errorMessage();}}
                if(Set.of(1523,1406).contains(e.code())&&!"REVIEW".equals(m.failureStage)){m.status="FAILED";m.failureStage="SYNC";m.error=e.getMessage();}
            }
        }catch(BizException e){m.status="FAILED";m.error=e.getMessage();m.failureCode=e.code();}
        if(recovering&&!"READY".equals(m.status)&&!"REVIEW".equals(m.failureStage))m.failureStage="SYNC";
        var inspection=materialProcessing.inspect(s,m).progress();
        boolean exhausted=false;
        if(CreationSyncRecovery.systemIssue(m)||"SYNC".equals(inspection.stage())) {
            var refs=new ArrayList<>(m.imageAssetIds);refs.addAll(Arrays.asList(m.videoAssetId,m.coverAssetId,m.audioAssetId));
            for(String ref:refs)if(ref!=null) {
                var a=assets.detail(tenant,ref);
                if(a!=null&&a.syncs().stream().anyMatch(x->Objects.equals(s.accountId,x.accountId())
                        &&("FAILED".equals(x.status())&&x.attempts()>=3
                        ||"QUEUED".equals(x.status())&&x.attempts()>=4&&m.engineMaterialId!=null)))exhausted=true;
            }
        }
        CreationSyncRecovery.settle(m,inspection,exhausted,System.currentTimeMillis());
        if("READY".equals(m.status)&&creativeContexts!=null)try{creativeContexts.record(s,m);}catch(RuntimeException ex){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Material creative context registration pending: {}",m.id);}
        if(!automatic)store.mutate(s.tenantId,s.planId,null,state->{
            // A title edit or another user change may occur while an asset is being inspected.
            if(s.runProduct==null){
                if(state.revision!=s.revision)return;
            }else{
                var run=state.productRuns.get(s.runProduct);
                if(!state.productRunsActive||!Objects.equals(state.productBatchKey,s.productBatchKey)||run==null
                        ||!run.pending()||!Objects.equals(run.job,m.engineJobId)||!s.runProduct.equals(m.productId))return;
            }
            int i=-1;for(int n=0;n<state.materials.size();n++)if(state.materials.get(n).id.equals(m.id))i=n;
            if(i<0)return;
            boolean excluded=state.materials.get(i).excludedFromDelivery;
            state.materials.set(i,m);
            if(!excluded&&m.excludedFromDelivery)state.mediaChanged();
            if("READY".equals(m.status)&&m.replacesId!=null&&!"CREATED".equals(state.publishStatus)){state.materials.removeIf(old->old.id.equals(m.replacesId));state.removedMaterialIds.add(m.replacesId);}
        });
    }
    private CarouselService.Create carouselRequest(CreationState s,CreationState.Material m) {
        String name=m.title.isBlank()?"AI 图文":m.title.substring(0,Math.min(100,m.title.length()));
        List<String> images=List.copyOf(m.imageAssetIds);
        // One engine material can receive newer OSS files under the same ID.
        // Retries of identical components reuse a bundle; changed content gets
        // a new request without weakening CarouselService's conflict check.
        try {
            byte[] identity=json.writeValueAsBytes(new Object[]{"creation-carousel-v2",s.planId,m.id,
                    name,m.textAssetId,images,m.audioAssetId,s.accountId});
            String key=UUID.nameUUIDFromBytes(identity).toString();
            return new CarouselService.Create(key,name,m.textAssetId,images,m.audioAssetId,List.of(s.accountId));
        }catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Cannot identify carousel content",e);}
    }
    private void requireSelection(CreationState s,CreationStore.Attempt a){
        if(!"QUEUED".equals(s.publishStatus)||!a.key().equals(s.publishKey)||s.qcPlanId!=null||s.publishedEdit!=null
                ||s.revision!=a.revision()||!Objects.equals(s.confirmedVersion,s.packageVersion)
                ||!a.hash().equals(hash(CreationPublishSelection.snapshot(json,s))))
            throw new BizException(1404,"投放内容已变化");
    }
    private static void markReceiptsReady(CreationState s){
        for(var m:CreationPublishSelection.selected(s)){
            m.excludedFromDelivery=false;m.status="READY";m.error=null;
            CreationSyncRecovery.settle(m,MaterialProcessing.legacy(m),false,System.currentTimeMillis());
        }
    }
    // No ad request has been sent in WAITING_MEDIA. A lease expiry can only
    // repeat preparation; only the existing QUEUED -> SENDING claim sends it.
    public void preparePublish(CreationState draft) {
        var a=store.attempt(draft.tenantId,draft.publishKey).orElse(null);
        if(a==null||!"WAITING_MEDIA".equals(a.status())||!a.planId().equals(draft.planId))return;
        try {
            requireSelection(draft,a);
            var tenant=new TenantId(a.tenant());
            store.validatePublishScope(a);
            writable(tenant,WriteAction.PUBLISH);
            if(authorizationCapabilities!=null)authorizationCapabilities.requireMaterials(tenant,draft.accountId);
            var files=materialProcessing.hydrate(tenant,draft);
            checkPublishMedia(draft);
            boolean waiting=false;
            for(var m:CreationPublishSelection.selected(draft)){
                if("SUCCEEDED".equals(m.processing.syncStatus()))continue;
                if("CAROUSEL".equals(m.type)&&m.processing.components().stream().allMatch(c->
                        "CAROUSEL".equals(c.component())||Set.of("SUCCEEDED","NOT_REQUIRED").contains(c.syncStatus()))) {
                    if("UNCERTAIN".equals(m.processing.syncStatus()))waiting=true;
                    continue; // build() assembles only after all underlying files have receipts.
                }
                waiting=true;
                var refs=new ArrayList<>(m.imageAssetIds);
                refs.addAll(Arrays.asList(m.videoAssetId,m.coverAssetId,m.audioAssetId));
                for(var ref:refs)if(ref!=null){
                    var file=files.get(ref);
                    if(file==null)continue;
                    if(file.syncs().stream().noneMatch(row->draft.accountId.equals(row.accountId())))
                        assets.ensureTarget(tenant,ref,draft.accountId);
                    else assets.resumeGeneratedSync(tenant,file,draft.accountId);
                }
            }
            if(waiting)return;
            qc.selected(tenant,draft.accountId,draft.awemeId,ids(draft));
            markReceiptsReady(draft);
            var body=payloads.build(draft).toString();
            store.mutate(a.tenant(),a.planId(),a.revision(),current->{
                requireSelection(current,a);
                store.validatePublishScope(a);
                if(!store.promoteWaiting(a,body,hash(body)))return;
                markReceiptsReady(current);
                finishPendingImports(current);
            });
        }catch(BizException e){
            if(Set.of(429,1521,1523,1526).contains(e.code()))return;
            String message=switch(e.code()){
                case 403,1201,1205,1211,1904 -> "发布未完成，请检查账户授权和服务状态。";
                case 1404 -> "本次投放内容已变化，请重新核对后发布。";
                default -> "发布未完成，请核对计划设置和所选素材。";
            };
            store.mutate(a.tenant(),a.planId(),null,current->{
                if(!a.key().equals(current.publishKey)||!"QUEUED".equals(current.publishStatus)
                        ||!store.failWaiting(a,message))return;
                current.publishStatus="FAILED";current.publishError=message;current.step=3;current.changed();
                current.publishRecovery=PublishFailureRecovery.classify(e.code(),message);
                var p=plan(current);p.apply(PlanStatus.DRAFT);plans.save(p);
            });
        }
    }
    public void send(CreationStore.Attempt a) {
        if(!store.claimPublish(a.tenant(),a.key()))return;
        var s=store.get(a.tenant(),a.planId());
        store.mutate(a.tenant(),a.planId(),null,state->state.publishStatus="SENDING");
        String qcId;
        try {
            store.validatePublishScope(a);
            var body=json.readTree(a.payload());qcId=qc.create(new TenantId(a.tenant()),s.accountId,s.awemeId,body);
        }catch(BizException e){
            failed(a,e.code()==1523?"UNCERTAIN":"FAILED",e.getMessage(),e.code());
            return;
        }
        catch(Exception e){failed(a,"UNCERTAIN","平台创建结果待确认，请核对平台计划，避免重复创建");return;}
        // Never downgrade a durable receipt when the following local transaction fails.
        store.finishPublish(a.tenant(),a.key(),"CREATED",qcId,null);
        accepted(a,qcId);
    }
    public void accepted(CreationStore.Attempt a,String qcId) {
        store.mutate(a.tenant(),a.planId(),null,s->{s.publishStatus="CREATED";s.qcPlanId=qcId;s.publishError=null;s.publishRecovery=null;
            var p=plan(s);if(p.qcPlanId().isEmpty()){p.apply(PlanStatus.SUBMITTING);p.acceptExternalId(new QcPlanId(qcId));plans.save(p);}
        });
        store.applied(a);
    }
    public void failed(CreationStore.Attempt a,String state,String message) {
        failed(a,state,message,null);
    }
    private void failed(CreationStore.Attempt a,String state,String message,Integer code) {
        var existing=store.attempt(a.tenant(),a.key());if(existing.isPresent()&&"CREATED".equals(existing.get().status())){accepted(existing.get(),existing.get().qcId());return;}
        store.finishPublish(a.tenant(),a.key(),state,null,message);
        store.mutate(a.tenant(),a.planId(),null,s->{s.publishStatus=state;s.publishError=message;
            s.publishRecovery="FAILED".equals(state)?PublishFailureRecovery.classify(code,message):null;
            if("REFRESH_ESTIMATE".equals(s.publishRecovery))s.publishError="平台效果预估已更新，请刷新预估并确认后重新发布。预算和素材已保留。";
            var p=plan(s);if("FAILED".equals(state)){p.apply(PlanStatus.DRAFT);s.step=3;s.changed();}plans.save(p);});
    }
    private void writable(TenantId tenant,WriteAction action){billing.assertWritable(tenant,Instant.now(),action);}
    private AdPlan plan(CreationState s){return plans.findById(new TenantId(s.tenantId),new PlanId(s.planId)).orElseThrow(()->new BizException(1403,"计划不存在"));}
    private void bindProducts(AdPlan p){bindings.upsert(p.id(),p.productIds().stream().map(id->new PlanCreativeBinding(null,id,null,null,List.of())).toList());}
    private static List<String> ids(CreationState s){return s.products.stream().map(CreationState.Product::qcProductId).toList();}
    private void requireKind(TenantId t,String id,String kind){if(id==null||!kind.equals(assets.detail(t,id).kind()))throw new BizException(1503,"素材类型不匹配");}
    private static CreationState.Material find(CreationState s,String id){return s.materials.stream().filter(m->m.id.equals(id)).findFirst().orElseThrow(()->new BizException(1503,"素材不属于该计划"));}
    private static void editable(CreationState s){
        appendable(s);
        noActiveMaterialGeneration(s);
    }
    private static void noActiveMaterialGeneration(CreationState s){
        if(Set.of("QUEUED","SUBMITTING","REVISING","RUNNING","IMPORTING","UNCERTAIN").contains(s.generationStatus))throw new BizException(1403,"任务正在执行，请等待完成后修改");
    }
    private static void appendable(CreationState s){
        if(s.titleGenerationPending())throw new BizException(1403,"标题正在生成，请等待本次结果后修改");
        writableDraft(s);
    }
    private static void writableDraft(CreationState s){
        if(TITLE_RECHECK.equals(s.generationStatus))throw new BizException(1403,"标题正在核验，请等待本次结果后修改");
        if(s.publishedEdit!=null&&!"DRAFT".equals(s.publishedEdit.status))throw new BizException(1403,"保存结果待核查或已完成，请先核查原计划");
        if(!Set.of("NONE","FAILED").contains(s.publishStatus))throw new BizException(1403,"计划正在发布或已发布，不可修改草稿");
    }
    private static void editableTitlePool(CreationState s,String product,String kind,List<String> titles){
        writableDraft(s);
        noActiveMaterialGeneration(s);
        var generation=s.titleGeneration;
        if(s.titleGenerationPending()&&(generation.addition||product.equals(generation.productId)&&kind.equals(generation.kind)&&!titles.contains(generation.original)))
            throw new BizException(1403,"这条标题正在生成，请等待结果后再修改");
    }
    private static void selectionEditable(CreationState s){
        com.lynx.ad.modules.delivery.domain.service.CreationProductSelection.assertEditable(s);
        editable(s);
    }
    private static void requireBasicAnalysis(CreationState s) {
        s.basicAnalysis=ProductBasicAnalysisService.analyze(s.products);
        if(!s.basicAnalysis.canContinue())throw new BizException(1403,s.basicAnalysis.issues().stream()
                .filter(i->"ERROR".equals(i.severity())).findFirst().orElseThrow().message());
    }

    /** Register only when an engine operation is needed; goal editing never contacts the engine. */
    private CreationState registerEnginePlan(CreationState snapshot) {
        if(snapshot.enginePlanId!=null)return snapshot;
        String fingerprint=ProductBasicAnalysisService.fingerprint(snapshot.products);
        var response=engine.post("/api/v1/plan-tasks",Map.of("platform","douyin","store_id",snapshot.tenantId,
                "initial_context",snapshot.pendingAdditionId==null?Map.of():Map.of("products",engineProducts(snapshot)),
                "account",Map.of("account_id",snapshot.accountId,"aweme_id",snapshot.awemeId),
                "operator",Map.of("user_id",snapshot.userId),"metadata",Map.of("lingtou_plan_id",snapshot.planId)));
        if(response==null||!response.isObject())throw new BizException(8002,"引擎未返回有效任务信息");
        String registered=response.path("ai_plan_task_id").asText(response.path("id").asText());
        if(registered.isBlank())throw new BizException(8002,"引擎未返回计划任务 ID");
        var current=changeRun(snapshot,s->{
            if(fingerprint.equals(ProductBasicAnalysisService.fingerprint(s.products))&&Set.of("NONE","FAILED").contains(s.publishStatus)
                    &&s.enginePlanId==null)s.enginePlanId=registered;
        });
        if(!fingerprint.equals(ProductBasicAnalysisService.fingerprint(current.products))||current.enginePlanId==null)
            throw new BizException(1404,"商品或草稿状态已变化，已忽略旧引擎任务");
        return current;
    }

    private void releaseRetiredAnalysis(CreationState state) {
        if (charges == null || state.analysisChargeKey == null) return;
        charges.finish(state.tenantId, state.analysisChargeKey, Map.of());
        state.analysisChargeKey = null;
    }
    /** Explicitly associate an uncertain write with a verified platform plan; this performs no create. */
    public CreationState reconcile(TenantId tenant,String requestedId,Reconcile req) {
        String id=sharedId(tenant,requestedId,true);
        var s=store.get(tenant.value(),id);if(!"UNCERTAIN".equals(s.publishStatus)||s.publishKey==null)throw new BizException(1403,"仅待确认的发布请求可以关联平台计划");
        var a=store.attempt(s.tenantId,s.publishKey).orElseThrow();var remote=qc.detail(tenant,s.accountId,s.awemeId,req.qcPlanId);
        if(!s.name.equals(remote.path("name").asText())||!s.awemeId.equals(remote.path("aweme_id").asText()))throw new BizException(1403,"平台计划名称或抖音号与当前草稿不匹配");
        var remoteProducts=new HashSet<String>();for(var p:remote.path("product_ids"))remoteProducts.add(p.asText());
        for(var c:remote.path("multi_product_creative_list"))remoteProducts.add(c.path("product_id").asText());
        if(!remoteProducts.equals(new HashSet<>(ids(s))))throw new BizException(1403,"平台计划的商品与当前草稿不匹配，不能关联");
        store.finishPublish(s.tenantId,s.publishKey,"CREATED",req.qcPlanId,null);accepted(a,req.qcPlanId);return get(tenant,id);
    }

    private static void recordFeedback(CreationState s,String material,String action,Feedback f) {
        if(f.description!=null&&f.description.length()>50||f.reasons!=null&&(f.reasons.size()>10||f.reasons.stream().anyMatch(x->x==null||x.length()>100)))throw new BizException(1503,"原因或说明过长");
        s.feedback.add(new CreationState.FeedbackEvent(material,action,f.reasons==null?List.of():List.copyOf(f.reasons),f.description,TenantContext.userId().value(),Instant.now().toString()));
    }
    private static Map<String,Object> engineProduct(CreationState.Product p){var m=new LinkedHashMap<String,Object>();m.put("id",p.qcProductId());m.put("name",p.name());m.put("category",p.category());if(p.brandName()!=null&&!p.brandName().isBlank())m.put("brand_name",p.brandName());if(p.userPrice()!=null||p.price()!=null)m.put("price",p.userPrice()!=null?p.userPrice():p.price());if(p.priceInfo()!=null){m.put("price_min",p.priceInfo().minPrice());m.put("price_max",p.priceInfo().maxPrice());}if(p.stock()!=null)m.put("inventory",p.stock());if(p.sales()!=null)m.put("sales",p.sales());if(p.imageUrl()!=null)m.put("image_url",p.imageUrl());m.put("availability",Map.of("status",p.unavailableReasons()!=null&&!p.unavailableReasons().isEmpty()?"unavailable":"available","reasons",p.unavailableReasons()==null?List.of():p.unavailableReasons()));return m;}
    private static List<Map<String,Object>> engineProducts(CreationState s){return s.products.stream().map(CreationWorkflowService::engineProduct).toList();}
    private static List<String> generationImages(CreationState.Product product) {
        var images=new LinkedHashSet<String>();images.add(product.imageUrl());
        if(product.imageUrls()!=null)product.imageUrls().stream().filter(Objects::nonNull).map(String::strip)
                .filter(url->url.startsWith("https://")||url.startsWith("http://")).forEach(images::add);
        return images.stream().limit(20).toList();
    }
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
