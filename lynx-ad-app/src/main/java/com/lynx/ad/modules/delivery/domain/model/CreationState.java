package com.lynx.ad.modules.delivery.domain.model;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;

/** Durable wizard state. Media bytes and account-specific platform IDs remain in creative assets. */
public class CreationState {
    public String planId, tenantId, userId, accountId, awemeId, name;
    public String publishedEditDraftId;
    /** A private working copy; no ad_plan is created and live content changes only on save. */
    public PublishedEdit publishedEdit;
    public static class PublishedEdit {
        public String sourcePlanId,targetPlanId,planStatus,status="DRAFT",message;
        public int sourceRevision;
        public long nextCheckAt;
        public JsonNode original;
        public List<ContentMember> members=new ArrayList<>();
        public List<ContentOperation> operations=new ArrayList<>();
    }
    public static class ContentMember {
        public String planId,qcPlanId;
        public JsonNode before,after;
    }
    public static class ContentOperation {
        public String planId,qcPlanId,action,productId,phase="READY";
        public List<String> materialIds=new ArrayList<>();
        public JsonNode before,after;
    }
    public boolean publishedEditPending(){return publishedEdit!=null&&Set.of("SAVING","UNCERTAIN").contains(publishedEdit.status);}
    public int revision = 1, step = 1, packageVersion = 1;
    /** Furthest visited page; input validity and navigation permissions are checked separately. */
    public Integer reachedStep;
    public int reachedStep() {
        if(qcPlanId!=null||"CREATED".equals(publishStatus))return 4;
        if(reachedStep!=null)return Math.max(1,Math.min(4,reachedStep));
        // Older drafts stored only the current page; retain progress evidenced by saved work.
        if(budget!=null||generationSelection!=null||!"NONE".equals(generationStatus)||!materials.isEmpty())return Math.max(step,3);
        return Math.max(step,analysisConfirmation!=null?2:1);
    }
    public Integer confirmedVersion;
    public String smartBidType = "CUSTOM", scheduleType = "FROM_NOW", startDate, endDate;
    public BigDecimal budget, roi2Goal;
    public boolean hideInAweme = true;
    public List<Product> products = new ArrayList<>();
    /** Drafts created before direct product selection keep the legacy analysis flow. */
    public boolean skipProductAnalysis;
    public String analysisStatus = "NONE", analysisError, enginePlanId, engineJobId, previousEngineJobId;
    public ProductBasicAnalysis basicAnalysis;
    public String analysisRequestId;
    public String analysisChargeKey;
    public long analysisStartedAt;
    public boolean analysisRefreshRequested;
    public JsonNode analysis, groups, recommendations;
    public JsonNode analysisConfirmation;
    public String groupingDecision;
    /** Latest verified shared bindings, separate from immutable publish-attempt audit payloads. */
    public JsonNode verifiedPlatformCreatives, verifiedPlatformChannels;
    /** Read-model flag; never persisted into the shared creation/audit snapshot. */
    @com.fasterxml.jackson.annotation.JsonIgnore public Boolean publishedMaterialsCurrent;
    public String generationStatus = "NONE", generationMessage, engineTerminalStatus, engineTerminalJobId, pendingRegenerationId;
    /** Empty for legacy and single-product jobs. Only receipts, not copies of the draft. */
    public Map<String,ProductGeneration> productRuns=new LinkedHashMap<>();
    public String productBatchKey;
    public boolean productRunsActive;
    @com.fasterxml.jackson.annotation.JsonIgnore public String runProduct;
    public String generationChargeKey;
    /** Write-on-completion link for direct batches whose charge key does not contain an engine job ID. */
    public String directGenerationOriginCharge, directGenerationOriginJob;
    public java.time.Instant generationReportSubmittedAt;
    public List<String> generationReportTypes = new ArrayList<>();
    public List<String> generationChargeBaseline = new ArrayList<>();
    public long regenerationRetryAt;
    /** Internal dispatch receipt. A source job ID alone never proves a revision was accepted. */
    public Regeneration regeneration;
    public GenerationRetry generationRetry;
    public static class GenerationRetry {
        public String requestId,type,status,supportCaseId;
        public List<GenerationRetryTarget> targets = new ArrayList<>();
    }
    public record GenerationRetryTarget(String product_id,String slot_id) {}
    /** A closed wait quarantines only the target on that engine job, not subsequent independent jobs. */
    public List<ClosedSupportRedo> closedSupportRedos=new ArrayList<>();
    public record ClosedSupportRedo(String jobId,String groupId,String productId,String type,String slotId,String parentId) {}
    public static class Regeneration {
        public String requestId,sourceId,parentId,jobId,planTaskId,groupId,target,instruction;
        public String status="RESERVED",revisionId,executionJobId,resultMaterialId;
        public String chargeKey;
        public transient BigDecimal chargedPoints;
        public long sentAt;
    }
    public int generationReconciliationAttempts;
    public long generationReconciledAt;
    /** Terminal engine summaries can precede the last resumed component. Reads only; never resubmit. */
    public boolean hasFailedGenerationSummary() {
        return !productRunsActive && "FAILED".equals(generationStatus) && engineJobId!=null && !engineJobId.isBlank()
                && Set.of("partial_failed","failed").contains(Objects.toString(engineTerminalStatus,""))
                && Set.of("NONE","FAILED").contains(publishStatus) && pendingAdditionId==null;
    }
    public boolean needsGenerationReconciliation() { return hasFailedGenerationSummary()&&generationReconciliationAttempts<10; }
    @com.fasterxml.jackson.annotation.JsonIgnore public boolean batchTitleRecheckPending() { return "TITLE_RECHECK".equals(generationStatus)&&!batchTitleRecheckTargets.isEmpty(); }
    public void resetGenerationReconciliation() { generationReconciliationAttempts=0;generationReconciledAt=0; }
    public int progress;
    public String generationStage;
    public List<GenerationCount> generationCounts = new ArrayList<>();
    public List<GenerationIssue> generationIssues = new ArrayList<>();
    public List<GenerationIssueDismissal> dismissedGenerationIssues = new ArrayList<>();
    public record GenerationIssueDismissal(String jobId,String productId,String type,String slotId) {}
    public boolean generationIssueDismissed(GenerationIssue issue) {
        return dismissedGenerationIssues.contains(new GenerationIssueDismissal(engineJobId,issue.productId(),issue.type(),issue.slotId()));
    }
    public record GenerationCount(String type,int completed,Integer total,int failed) {
        public GenerationCount(String type,int completed,Integer total){this(type,completed,total,0);}
    }
    public record GenerationIssue(String productId,String productName,String message,String type,String materialId,String title,String slotId,boolean previewOnly) {
        public GenerationIssue(String productId,String productName,String message,String type,String materialId,String title,String slotId){this(productId,productName,message,type,materialId,title,slotId,false);}
        public GenerationIssue(String productId,String productName,String message){this(productId,productName,message,null,null,null,null);}
    }
    public List<String> generationProductIds = new ArrayList<>();
    public enum VideoStyle { AUTO, PRODUCT_SHOWCASE, CREAM, MINIMAL, NATURAL, TECH, RETRO }
    public VideoStyle generationVideoStyle;
    public record BatchGenerationCounts(int videos,int productCards,int carousels,Integer titles) {
        public int media() { return videos + productCards + carousels; }
        public boolean automaticTitles() { return titles == null; }
        public int fixedTitles() { return titles == null ? 0 : titles; }
    }
    public BatchGenerationCounts generationRequestedCounts;

    public boolean awaitingBatchDelivery() {
        return !productRunsActive&&"RUNNING".equals(generationStatus)&&engineJobId!=null
                &&(generationPlanFirst||generationRequestedCounts!=null)
                &&generationRetry==null&&regeneration==null&&pendingRegenerationId==null&&pendingAdditionId==null;
    }

    public Integer generationVideoCeilingSeconds;
    public boolean generationPlanFirst;
    public String generationPlanningActor;
    public String generationAdmissionKey;
    /** Plan-first request identity; older submissions did not have one. */
    public String generationSubmissionId;
    public String generationBudgetId;
    public String generationBudgetDeniedReason;
    public Map<String,Integer> generationBudgetVideoSeconds = new LinkedHashMap<>();
    public Map<String,Integer> generationImportedTitles = new LinkedHashMap<>();
    public Map<String,String> batchTitleRecheckTargets = new LinkedHashMap<>();
    public Map<String,String> generationGroupProducts = new LinkedHashMap<>();
    /** Null means undecided; an empty list records the explicit choice to use existing/uploaded materials. */
    public List<String> generationSelection;
    public List<String> generationPendingProductIds = new ArrayList<>();
    public SelectionChange selectionChange;
    public record SelectionChange(List<String> addedNames,List<String> removedNames,int retainedMaterials,int removedMaterials) {}
    public String pendingAdditionId;
    public List<GenerationAddition> generationAdditions = new ArrayList<>();
    public static class GenerationAddition {
        public String id,productId,type,description,status,createdAt,engineJobId,materialId,error;
        public int preparationRetries;
        // Read-time projection: settlement can complete after the material is available.
        public transient BigDecimal chargedPoints;
        public JsonNode engineRequest;
    }
    public List<Material> materials = new ArrayList<>();
    public Map<String,TitlePool> titlePools = new LinkedHashMap<>();
    public static class TitlePool {
        public List<String> customTitles=new ArrayList<>(), cardTitles=new ArrayList<>();
        public List<String> customGeneratedTitles=new ArrayList<>(),cardGeneratedTitles=new ArrayList<>();
        public boolean provenanceRecorded;
        public String customTextAssetId,cardTextAssetId;
    }
    public TitleGeneration titleGeneration;
    public static class TitleGeneration {
        public String requestId,productId,kind,original,status="SENDING",message;
        public boolean addition;
        public int index;
        public long sentAt;
        public List<String> before=new ArrayList<>();
    }
    public boolean titleGenerationPending(){return titleGeneration!=null&&Set.of("SENDING","PROCESSING").contains(titleGeneration.status);}
    public List<String> removedMaterialIds = new ArrayList<>();
    public List<FeedbackEvent> feedback = new ArrayList<>();
    public record FeedbackEvent(String materialId,String action,List<String> reasons,String description,String userId,String at) {}
    public String publishStatus = "NONE", publishKey, qcPlanId, publishError,publishRecovery;
    public MaterialEdit materialEdit;
    /** Durable intent for one published-plan material operation, including readback after a timeout. */
    public static class MaterialEdit {
        public String key, action, sourceId, status, message, versionId;
        public long nextCheckAt;
        public List<MaterialEditMember> members = new ArrayList<>();
    }
    public static class MaterialEditMember {
        public String planId, qcPlanId, phase = "READY";
        public JsonNode before, added;
        public List<String> removeIds = new ArrayList<>();
    }
    public boolean materialEditPending() {return materialEdit!=null&&!Set.of("SUCCEEDED","FAILED").contains(materialEdit.status);}
    public record DraftReference(String planId,String planName) {}
    public record Product(String productId, String qcProductId, String name, BigDecimal price,
                          BigDecimal userPrice, String imageUrl, String category, Long stock,
                          List<String> tags, List<String> unavailableReasons,
                          com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice priceInfo, String channelId,
                          DraftReference draft, Long sales, List<String> imageUrls, String brandName) {
        public Product {
            imageUrls = imageUrls == null ? List.of() : List.copyOf(imageUrls);
        }
        public Product(String productId,String qcProductId,String name,BigDecimal price,BigDecimal userPrice,
                       String imageUrl,String category,Long stock,List<String> tags,List<String> unavailableReasons,
                       com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice priceInfo,String channelId,
                       DraftReference draft,Long sales,List<String> imageUrls) {
            this(productId,qcProductId,name,price,userPrice,imageUrl,category,stock,tags,unavailableReasons,priceInfo,channelId,draft,sales,imageUrls,null);
        }
        public Product(String productId,String qcProductId,String name,BigDecimal price,BigDecimal userPrice,
                       String imageUrl,String category,Long stock,List<String> tags,List<String> unavailableReasons,
                       com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice priceInfo,String channelId,DraftReference draft,Long sales) {
            this(productId,qcProductId,name,price,userPrice,imageUrl,category,stock,tags,unavailableReasons,priceInfo,channelId,draft,sales,List.of());
        }
        public Product(String productId,String qcProductId,String name,BigDecimal price,BigDecimal userPrice,
                       String imageUrl,String category,Long stock,List<String> tags,List<String> unavailableReasons,
                       com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice priceInfo,String channelId,DraftReference draft) {
            this(productId,qcProductId,name,price,userPrice,imageUrl,category,stock,tags,unavailableReasons,priceInfo,channelId,draft,null);
        }
        public Product(String productId,String qcProductId,String name,BigDecimal price,BigDecimal userPrice,
                       String imageUrl,String category,Long stock,List<String> tags,List<String> unavailableReasons,
                       com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice priceInfo,String channelId) {
            this(productId,qcProductId,name,price,userPrice,imageUrl,category,stock,tags,unavailableReasons,priceInfo,channelId,null);
        }
        public Product(String productId,String qcProductId,String name,BigDecimal price,BigDecimal userPrice,
                       String imageUrl,String category,Long stock,List<String> tags,List<String> unavailableReasons) {
            this(productId,qcProductId,name,price,userPrice,imageUrl,category,stock,tags,unavailableReasons,null,null);
        }
        public Product withDraft(DraftReference usage) {
            return new Product(productId,qcProductId,name,price,userPrice,imageUrl,category,stock,tags,unavailableReasons,priceInfo,channelId,usage,sales,imageUrls,brandName);
        }
    }
    public static class Material {
        public String id, productId, groupId, type, title, text, engineMaterialId, engineJobId, enginePlanId;
        public boolean separateBatchTitles;
        public String generationRequestId,generationDescription;
        /** Timestamp of this engine output, independent of draft edits and sync retries. */
        public String generatedAt;
        @com.fasterxml.jackson.annotation.JsonIgnore public String assetCreatedAt;
        public JsonNode creativeProfile;
        public String creativeProfileStatus;
        public String deliverySource, deliveryMode, deliveryFamilyId, typographyStatus;
        public boolean enginePreviewAvailable;
        public String videoAssetId, coverAssetId, textAssetId, audioAssetId, carouselId;
        public List<String> imageAssetIds = new ArrayList<>();
        public String status = "PROCESSING", error, previewUrl, posterUrl;
        public Integer width, height;
        public Double durationSec;
        public boolean actualVideoDuration;
        public com.fasterxml.jackson.databind.JsonNode speechUsage;
        public com.fasterxml.jackson.databind.JsonNode happyWanClips;
        public String generationImageTier;
        public boolean museOptionalCarouselAudio;
        public Integer billingImageUnits;
        public String failureStage;
        public Integer failureCode;
        /** Internal recovery budget. No paid generation is dispatched by sync recovery. */
        public long syncRecoveryStartedAt,syncRecoveryNextAt;
        public int syncRecoveryFailures;
        public boolean excludedFromDelivery;
        @com.fasterxml.jackson.annotation.JsonIgnore public MaterialProcessing processing;
        /** File provenance is hydrated from owned assets, separately from regeneration bindings. */
        @com.fasterxml.jackson.annotation.JsonIgnore public String source;
        /** How this plan selected the material; independent of the file's provenance. */
        public String addedVia;
        public List<String> imageUrls = new ArrayList<>();
        public String imageMode;
        public List<String> titles = new ArrayList<>();
        public String replacesId;
        /** A generated alternative stays outside the plan until an explicit version decision. */
        public String reviewSourceId, versionDecision;
        @com.fasterxml.jackson.annotation.JsonIgnore public boolean pendingVersion() { return reviewSourceId!=null&&!Set.of("REPLACE","KEEP_BOTH").contains(Objects.toString(versionDecision,"")); }
        public Map<String,String> sourceUrls = new LinkedHashMap<>();
        public Map<String,String> importedAssets = new LinkedHashMap<>();
    }
    public void changed() { revision++; confirmedVersion = null; }
    public void mediaChanged() { packageVersion++; changed(); }
    @com.fasterxml.jackson.annotation.JsonIgnore public List<Material> activeMaterials() { return materials.stream().filter(m->!m.pendingVersion()&&!m.excludedFromDelivery).toList(); }
    @com.fasterxml.jackson.annotation.JsonIgnore public boolean needsMaterialRecovery() {
        return Set.of("NONE","FAILED").contains(publishStatus)&&materials.stream().anyMatch(m->!m.excludedFromDelivery&&"SYNC".equals(m.failureStage));
    }

    /** Retire old photo alternatives only after their generated sibling is usable. */
    public boolean retireReferenceAlternatives() {
        if(!Set.of("NONE","FAILED").contains(publishStatus)||qcPlanId!=null)return false;
        var families=new HashSet<List<String>>();
        for(var m:activeMaterials())if("IMAGE".equals(m.type)&&"READY".equals(m.status)
                &&"ai_generated".equals(m.deliverySource)&&m.deliveryFamilyId!=null&&!m.deliveryFamilyId.isBlank()
                &&m.engineJobId!=null&&!m.imageAssetIds.isEmpty())
            families.add(Arrays.asList(m.engineJobId,m.productId,m.deliveryFamilyId));
        boolean changed=materials.removeIf(m->{
            boolean retire="IMAGE".equals(m.type)&&"product_reference".equals(m.deliverySource)
                    &&families.contains(Arrays.asList(m.engineJobId,m.productId,m.deliveryFamilyId));
            if(retire&&!removedMaterialIds.contains(m.id))removedMaterialIds.add(m.id);
            return retire;
        });
        if(changed)mediaChanged();
        return changed;
    }
}
