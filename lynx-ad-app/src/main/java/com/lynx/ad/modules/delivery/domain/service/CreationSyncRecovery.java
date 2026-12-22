package com.lynx.ad.modules.delivery.domain.service;

import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.model.MaterialProcessing;
import java.util.Set;

/** Sync failures belong to background workers, not the customer's generation controls. */
public final class CreationSyncRecovery {
    private CreationSyncRecovery() {}
    // A terminal generation receipt is not a delivery receipt. Do not change
    // the worker/settlement state or hide a real failed slot, edit or retry.
    public static boolean syncPreview(CreationState s,CreationState.Material m){
        return held(s,m) || !m.excludedFromDelivery&&m.engineMaterialId!=null
                &&storedAndReviewed(m)&&("SYNC".equals(m.processing.stage())
                    ||"SYNC".equals(m.failureStage)&&"SUCCEEDED".equals(m.processing.syncStatus())
                        &&"VALIDATION".equals(m.processing.stage()));
    }
    public static boolean completedBatch(CreationState s){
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
    private static final long WINDOW=10*60_000L;
    /** Persisted selection; the transient processing details are loaded only when checking receipts. */
    public static boolean recoveryCandidate(CreationState s,CreationState.Material m) {
        return m.excludedFromDelivery && "SYNC".equals(m.failureStage) && m.engineMaterialId!=null
                && m.productId!=null && m.replacesId==null && !s.removedMaterialIds.contains(m.id)
                && (m.reviewSourceId==null || "PENDING".equals(m.versionDecision)
                    && s.activeMaterials().stream().anyMatch(src->m.reviewSourceId.equals(src.id)&&m.productId.equals(src.productId)))
                && s.qcPlanId==null && s.publishedEdit==null && Set.of("NONE","FAILED","QUEUED").contains(s.publishStatus)
                && s.products.stream().anyMatch(p->p.qcProductId().equals(m.productId));
    }
    public static boolean awaitingReceipt(CreationState s,CreationState.Material m) {
        return m.reviewSourceId==null&&recoveryCandidate(s,m);
    }
    public static boolean storedAndReviewed(CreationState.Material m) {
        return m.processing!=null && "SUCCEEDED".equals(m.processing.storageStatus())
                && "SUCCEEDED".equals(m.processing.reviewStatus());
    }
    public static boolean held(CreationState s,CreationState.Material m) {
        return awaitingReceipt(s,m)&&storedAndReviewed(m);
    }
    public static boolean systemIssue(CreationState.Material m) {
        var p=m.processing;
        if(p!=null&&Set.of("REJECTED","FAILED").contains(p.reviewStatus()))return false;
        return "SYNC".equals(m.failureStage)||p!=null&&("SYNC".equals(p.stage())
                ||Set.of("FAILED","UNCERTAIN","WAITING_AUTH","PAUSED","REJECTED").contains(p.syncStatus()));
    }
    public static boolean due(CreationState.Material m,long now) {
        return !m.excludedFromDelivery&&(!"FAILED".equals(m.status)||"SYNC".equals(m.failureStage))&&m.syncRecoveryNextAt<=now;
    }
    public static void settle(CreationState.Material m,MaterialProcessing progress,boolean attemptsExhausted,long now) {
        m.processing=progress;
        if("READY".equals(m.status)){m.failureStage=null;m.failureCode=null;m.syncRecoveryStartedAt=0;m.syncRecoveryNextAt=0;m.syncRecoveryFailures=0;return;}
        // Content-policy failures retain their review workflow; technical sync recovery cannot override it.
        if(Set.of("REJECTED","FAILED").contains(progress.reviewStatus())){if("SYNC".equals(m.failureStage))m.failureStage="REVIEW";return;}
        if(!systemIssue(m))return;
        m.failureStage="SYNC";
        if(m.syncRecoveryStartedAt==0)m.syncRecoveryStartedAt=now;
        if(progress.components().stream().anyMatch(c->"CAROUSEL".equals(c.component())&&"FAILED".equals(c.syncStatus())))m.syncRecoveryFailures++;
        if(attemptsExhausted||Set.of("PAUSED","REJECTED").contains(progress.syncStatus())||m.syncRecoveryFailures>=3||now-m.syncRecoveryStartedAt>=WINDOW) {
            m.status="FAILED";m.excludedFromDelivery=true;m.syncRecoveryNextAt=0;
        }else{m.status="PROCESSING";m.syncRecoveryNextAt=now+30_000;}
    }
    public static MaterialProcessing customerProgress(CreationState.Material m) {
        var p=m.processing==null?MaterialProcessing.legacy(m):m.processing;
        if(!systemIssue(m))return p;
        return new MaterialProcessing(p.generationStatus(),p.storageStatus(),p.reviewStatus(),m.excludedFromDelivery?"FAILED":"RUNNING","SYNC",m.excludedFromDelivery?"本次素材暂未完成":"素材处理中",false,java.util.List.of());
    }
}
