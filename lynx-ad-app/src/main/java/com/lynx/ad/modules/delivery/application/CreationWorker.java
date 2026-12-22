package com.lynx.ad.modules.delivery.application;

import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.model.ProductGeneration;
import jakarta.annotation.PreDestroy;
import java.util.Set;
import java.util.concurrent.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class CreationWorker {
    private final CreationStore store;
    private final CreationWorkflowService service;
    private final ExecutorService executor=Executors.newFixedThreadPool(2);
    private final Semaphore slots=new Semaphore(2);
    private final Semaphore publishPreparation=new Semaphore(1);
    private final ConcurrentMap<String,CreationState> running=new ConcurrentHashMap<>();
    private final ExecutorService products=Executors.newFixedThreadPool(ProductGeneration.MAX_PARALLEL);
    private final ConcurrentMap<String,ProductPoll> batches=new ConcurrentHashMap<>();
    // Retain the existing cross-node draft lease. If a sibling's HTTP call is
    // slow the next tick can still advance every other product independently.
    private final class ProductPoll {
        final CreationState batch;
        final Set<String> busy=new java.util.HashSet<>();
        ProductPoll(CreationState s){batch=s;}
        synchronized void advance(CreationState current){
            if(batches.get(batch.planId)!=this||!current.productRunsActive
                    ||!batch.productBatchKey.equals(current.productBatchKey))return;
            for(String product:ProductGeneration.runnable(current)){
                if(!busy.add(product))continue;
                products.submit(()->{
                    try{service.processProduct(batch,product);}
                    catch(RuntimeException ignored){/* Poll only the persisted state on the next tick. */}
                    finally{done(product);}
                });
            }
            if(busy.isEmpty())release();
        }
        synchronized void done(String product){
            busy.remove(product);
            if(busy.isEmpty())release();
        }
        void release(){
            if(!batches.remove(batch.planId,this))return;
            running.remove(batch.planId);
            try{store.release(batch);}finally{slots.release();}
        }
    }
    public CreationWorker(CreationStore store,CreationWorkflowService service){this.store=store;this.service=service;}
    @Scheduled(fixedDelayString="${lynx.ad.creation.poll-ms:5000}")
    public void poll(){
        for(var poll:batches.values()){
            try{poll.advance(store.get(poll.batch.tenantId,poll.batch.planId));}
            catch(RuntimeException ignored){/* A failed refresh must not stall other drafts. */}
        }
        for(var a:store.receipts())service.accepted(a,a.qcId());
        for(var a:store.queued())if(slots.tryAcquire())executor.submit(()->{try{service.send(a);}finally{slots.release();}});
        for(var a:store.staleSending())service.failed(a,"UNCERTAIN","创建请求中断，平台结果待确认，请勿重复发布");
        preparePublish();
        for(var s:store.due()) {
            if(!Set.of("NONE","FAILED").contains(s.publishStatus)&&!("CREATED".equals(s.publishStatus)&&PublishedMaterialService.pending(s)))continue;
            boolean work=PublishedMaterialService.pending(s)||Set.of("QUEUED","RUNNING").contains(s.analysisStatus)||Set.of("QUEUED","SUBMITTING","REVISING","UNCERTAIN","RUNNING","IMPORTING").contains(s.generationStatus)||s.batchTitleRecheckPending()||s.needsGenerationReconciliation()||s.needsMaterialRecovery()||s.materials.stream().anyMatch(m->"PROCESSING".equals(m.status));
            if(!work||!slots.tryAcquire())continue;
            if(!store.claim(s)){slots.release();continue;}
            running.put(s.planId,s);
            if(s.productRunsActive){
                var poll=new ProductPoll(s);
                batches.put(s.planId,poll);
                poll.advance(s);
                continue;
            }
            executor.submit(()->{try{service.process(s);}catch(RuntimeException ignored){/* Persisted task IDs allow the next poll to resume a read, never a blind create. */}finally{running.remove(s.planId);store.release(s);slots.release();}});
        }
    }
    private void preparePublish() {
        if(!publishPreparation.tryAcquire())return;
        boolean scheduled=false;
        try {
            for(var draft:store.waitingForMedia()){
                if(!store.claim(draft))continue;
                running.put(draft.planId,draft);
                executor.submit(()->{
                    try{service.preparePublish(draft);}
                    catch(RuntimeException error){
                        org.slf4j.LoggerFactory.getLogger(getClass()).warn("Publish preparation deferred: {} ({})",draft.planId,error.getClass().getSimpleName());
                    }finally{
                        running.remove(draft.planId);
                        try{store.release(draft);}finally{publishPreparation.release();}
                    }
                });
                scheduled=true;
                break;
            }
        }finally{if(!scheduled)publishPreparation.release();}
    }
    @Scheduled(fixedDelayString="${lynx.ad.creation.receipt-poll-ms:30000}")
    public void recoverReceipts() {
        for(var draft:store.awaitingReceipts()) {
            try {
                if(!store.claim(draft))continue;
                try{service.recoverConfirmedMedia(draft);}
                finally{store.release(draft);}
            } catch(RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Draft receipt check deferred: {} ({})",draft.planId,ex.getClass().getSimpleName());
            }
        }
    }
    @Scheduled(fixedDelay=30000) public void heartbeat(){running.values().forEach(store::heartbeat);}
    @PreDestroy public void stop(){executor.shutdownNow();products.shutdownNow();}
}
