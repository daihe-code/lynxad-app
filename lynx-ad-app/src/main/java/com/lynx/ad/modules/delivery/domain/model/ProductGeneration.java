package com.lynx.ad.modules.delivery.domain.model;

import java.util.*;
import static com.lynx.ad.modules.delivery.domain.model.CreationState.*;

/** One durable engine and billing lifecycle. The draft owns shared products, titles and media. */
public final class ProductGeneration {
    public String groupId,plan,job,status="QUEUED",stage="queued",message,terminal,terminalJob;
    public String admission,submissionId,charge,budget,denied,originCharge,originJob;
    public int progress;
    public Map<String,Integer> seconds=new LinkedHashMap<>(),titles=new LinkedHashMap<>();
    public List<String> baseline=new ArrayList<>();
    public List<String> reportTypes=new ArrayList<>();
    public List<GenerationCount> counts=new ArrayList<>();
    public List<GenerationIssue> issues=new ArrayList<>();
    public GenerationRetry retry;

    public boolean pending(){return !Set.of("SUCCEEDED","FAILED","CANCELLED").contains(status);}

    public static final int MAX_PARALLEL=3;
    public static List<String> runnable(CreationState root){
        long free=MAX_PARALLEL-root.productRuns.values().stream().filter(r->
                Set.of("RUNNING","IMPORTING","SUBMITTING").contains(r.status)).count();
        var products=new ArrayList<String>();
        root.productRuns.forEach((id,run)->{
            if(run.pending()&&!"QUEUED".equals(run.status))products.add(id);
        });
        for(var entry:root.productRuns.entrySet()){
            if(free<=0)break;
            if("QUEUED".equals(entry.getValue().status)){products.add(entry.getKey());free--;}
        }
        return products;
    }

    // Called with a fresh row (locked when changing it). Never replace a sibling's
    // receipt or duplicate the draft's potentially large media in persisted JSON.
    public CreationState view(CreationState root,String product){
        var s=new CreationState();
        s.tenantId=root.tenantId;s.planId=root.planId;s.userId=root.userId;
        s.accountId=root.accountId;s.awemeId=root.awemeId;s.name=root.name;
        s.revision=root.revision;s.packageVersion=root.packageVersion;s.confirmedVersion=root.confirmedVersion;
        s.publishedEdit=root.publishedEdit;s.budget=root.budget;s.roi2Goal=root.roi2Goal;
        s.products=root.products;s.titlePools=root.titlePools;
        for(var material:root.materials)if(product.equals(material.productId))s.materials.add(material);
        s.removedMaterialIds=root.removedMaterialIds;s.closedSupportRedos=root.closedSupportRedos;
        s.dismissedGenerationIssues=root.dismissedGenerationIssues;
        s.productBatchKey=root.productBatchKey;s.runProduct=product;
        s.generationProductIds=new ArrayList<>(List.of(product));
        s.generationGroupProducts.put(groupId,product);
        s.generationRequestedCounts=root.generationRequestedCounts;s.generationVideoStyle=root.generationVideoStyle;
        s.generationPlanFirst=root.generationPlanFirst;s.generationVideoCeilingSeconds=root.generationVideoCeilingSeconds;
        s.generationPlanningActor=root.generationPlanningActor;s.generationReportSubmittedAt=root.generationReportSubmittedAt;
        s.generationReportTypes=reportTypes;
        s.enginePlanId=plan;s.engineJobId=job;s.engineTerminalStatus=terminal;s.engineTerminalJobId=terminalJob;
        s.progress=progress;s.generationStatus=status;s.generationMessage=message;s.generationStage=stage;
        s.generationAdmissionKey=admission;s.generationChargeKey=charge;s.generationChargeBaseline=baseline;
        s.generationSubmissionId=submissionId;
        s.generationBudgetId=budget;s.generationBudgetDeniedReason=denied;s.generationBudgetVideoSeconds=seconds;
        s.directGenerationOriginCharge=originCharge;s.directGenerationOriginJob=originJob;
        s.generationImportedTitles=titles;s.generationIssues=issues;s.generationCounts=counts;s.generationRetry=retry;
        return s;
    }

    public void save(CreationState root,CreationState s){
        // Existing material references already belong to the locked draft.
        root.materials.removeIf(m->s.runProduct.equals(m.productId)&&s.removedMaterialIds.contains(m.id)&&!s.materials.contains(m));
        for(var m:s.materials)if(!root.materials.contains(m)){
            if(!s.runProduct.equals(m.productId)||root.materials.stream().anyMatch(existing->existing.id.equals(m.id)))
                throw new IllegalStateException("生成素材归属冲突");
            root.materials.add(m);
        }
        root.revision=s.revision;root.packageVersion=s.packageVersion;root.confirmedVersion=s.confirmedVersion;
        plan=s.enginePlanId;job=s.engineJobId;terminal=s.engineTerminalStatus;terminalJob=s.engineTerminalJobId;
        status=s.generationStatus;message=s.generationMessage;progress=s.progress;stage=s.generationStage;
        admission=s.generationAdmissionKey;charge=s.generationChargeKey;baseline=s.generationChargeBaseline;
        submissionId=s.generationSubmissionId;
        reportTypes=s.generationReportTypes;
        budget=s.generationBudgetId;denied=s.generationBudgetDeniedReason;seconds=s.generationBudgetVideoSeconds;
        originCharge=s.directGenerationOriginCharge;originJob=s.directGenerationOriginJob;
        titles=s.generationImportedTitles;issues=s.generationIssues;counts=s.generationCounts;retry=s.generationRetry;
    }

    public static void summarize(CreationState root){
        var runs=root.productRuns.values();
        boolean active=runs.stream().anyMatch(ProductGeneration::pending);
        boolean ok=runs.stream().allMatch(r->"SUCCEEDED".equals(r.status));
        root.productRunsActive=active;
        root.generationStatus=active?"RUNNING":ok?"SUCCEEDED":"FAILED";
        root.generationStage=active?"product_generation":"finished";
        root.generationMessage=active?"正在分商品生成素材":ok?"素材已就绪":"部分素材生成失败，已完成的素材可继续使用";
        root.progress=(int)runs.stream().mapToInt(r->r.pending()?Math.min(99,r.progress):100).average().orElse(0);
        root.generationIssues=new ArrayList<>();
        root.generationCounts=new ArrayList<>();
        root.generationImportedTitles.clear();
        var totals=new LinkedHashMap<String,int[]>();
        var requested=root.generationRequestedCounts;
        for(var r:runs){
            root.generationIssues.addAll(r.issues);
            root.generationImportedTitles.putAll(r.titles);
            for(var count:r.counts){
                int expected=switch(count.type()){
                    case "VIDEO"->requested.videos();
                    case "IMAGE"->requested.productCards();
                    case "CAROUSEL"->requested.carousels();
                    default->requested.fixedTitles();
                };
                int total=count.total()==null?Math.max(expected,count.completed()):count.total();
                var sum=totals.computeIfAbsent(count.type(),k->new int[3]);
                sum[0]+=count.completed();sum[1]+=total;
                sum[2]+=r.pending()?count.failed():Math.max(count.failed(),total-count.completed());
            }
        }
        totals.forEach((type,n)->root.generationCounts.add(new GenerationCount(type,n[0],n[1],n[2])));
        boolean delivered=runs.stream().anyMatch(r->"SUCCEEDED".equals(r.status))
                ||root.generationCounts.stream().anyMatch(c->c.completed()>0);
        root.engineTerminalStatus=active?null:ok?"succeeded":delivered?"partial_failed":"failed";
    }
}
