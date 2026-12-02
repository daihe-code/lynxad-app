package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lynx.ad.modules.creative.application.AssetUploadService;
import com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeneratedBatchTitleRecoveryTest {
    private static final List<String> TITLES=List.of("训练篮球，和同伴在球场练传接球", "训练篮球先看看运球时的手感",
            "带上训练篮球和同伴练习投篮", "训练篮球在球场体验不同的接球动作",
            "训练篮球陪你把基础运球动作练熟", "训练篮球陪你在课后练一次传接配合");
    private final ObjectMapper json=new ObjectMapper();

    private static CreationState state() {
        var state=new CreationState();
        state.tenantId="tenant";state.planId="app-plan";state.enginePlanId="engine-plan";state.engineJobId="job";
        state.engineTerminalJobId="job";state.engineTerminalStatus="succeeded";state.generationStatus="FAILED";
        state.generationRequestedCounts=new CreationState.BatchGenerationCounts(1,4,2,6);
        state.generationGroupProducts.put("group-1","basketball");state.generationProductIds.add("basketball");
        state.products.add(new CreationState.Product("basketball","basketball","训练篮球",null,null,null,null,null,List.of(),List.of()));
        state.generationImportedTitles.put("basketball",TITLES.size());
        var pool=new CreationState.TitlePool();pool.provenanceRecorded=true;pool.customTextAssetId="old-title";
        pool.customTitles.addAll(TITLES);pool.customGeneratedTitles.addAll(TITLES);state.titlePools.put("basketball",pool);
        var video=new CreationState.Material();video.id="original-video";video.engineMaterialId=video.id;
        video.engineJobId=state.engineJobId;video.enginePlanId=state.enginePlanId;video.productId="basketball";
        video.groupId="group-1";video.type="VIDEO";video.separateBatchTitles=true;
        video.videoAssetId="stored-video";video.coverAssetId="stored-cover";
        video.status="FAILED";video.failureStage="REVIEW";video.failureCode=1503;state.materials.add(video);
        return state;
    }

    private ObjectNode job() {
        var job=json.createObjectNode().put("job_id","job").put("store_id","tenant").put("status","succeeded")
                .put("ai_plan_task_id","engine-plan");
        var group=job.putArray("groups").addObject().put("group_id","group-1");
        var titles=group.putArray("titles");
        TITLES.forEach(title->titles.add(" "+title+" "));
        return job;
    }

    private static AssetUploadService.Detail asset(String id,String kind,String source,String review,String decision,String text) {
        var result=new AssetUploadRepository.Review(id,"tenant",review,null,decision,null,List.of(),null,1,Instant.now());
        var metadata=new AssetUploadRepository.StorageMetadata(null,null,"DB",source,null,null,null);
        return new AssetUploadService.Detail(id,kind,"titles.txt",1,"STORED","oss",false,null,null,null,text,null,null,null,List.of(),result,metadata);
    }

    @Test void pureOriginalTitleBatchCanBeMatchedToItsExactReceiptAndLegacyManualReview() {
        var state=state();
        var candidate=GeneratedBatchTitleRecovery.candidates(state).getFirst();
        assertEquals(TITLES,candidate.titles());
        assertEquals(List.of("original-video"),candidate.materialIds());
        assertTrue(GeneratedBatchTitleRecovery.hasOriginalTitles(state,job(),candidate));
        assertTrue(GeneratedBatchTitleRecovery.isLegacyManual(candidate,
                asset("old-title","TEXT","LOCAL_UPLOAD","MANUAL_REVIEW","manual_review",candidate.text())));
    }

    @Test void mixedTitlesNewerJobsReviewedVersionsAndUnsettledPlansAreNotCandidates() {
        List<Consumer<CreationState>> edits=List.of(
                s->s.titlePools.get("basketball").customTitles.set(0,"手动替换的篮球投放标题"),
                s->s.titlePools.get("basketball").provenanceRecorded=false,
                s->s.generationImportedTitles.put("basketball",5),
                s->s.generationGroupProducts.put("group-2","basketball"),
                s->s.generationChargeKey="open-charge",
                s->s.engineTerminalJobId="older-job",
                s->s.pendingAdditionId="addition",
                s->s.titleGeneration=new CreationState.TitleGeneration(),
                s->s.qcPlanId="published-id",
                s->s.materials.getFirst().engineJobId="older-job",
                s->s.materials.getFirst().reviewSourceId="alternative",
                s->s.materials.getFirst().coverAssetId=null,
                s->s.materials.getFirst().failureStage="SYNC",
                s->s.materials.getFirst().failureCode=1520,
                s->s.removedMaterialIds.add("original-video"));
        for(var edit:edits) {
            var state=state(); edit.accept(state);
            assertTrue(GeneratedBatchTitleRecovery.candidates(state).isEmpty());
        }
    }

    @Test void forgedForeignExtraChangedAndUnorderedReceiptsAreRejected() {
        var state=state();var candidate=GeneratedBatchTitleRecovery.candidates(state).getFirst();
        List<Consumer<ObjectNode>> edits=List.of(
                j->j.put("store_id","other-tenant"), j->j.put("ai_plan_task_id","other-plan"),
                j->j.put("job_id","other-job"),j->j.put("status","partial_failed"),
                j->j.withArray("groups").add(((ObjectNode)j.withArray("groups").get(0)).deepCopy()),
                j->((ObjectNode)j.withArray("groups").get(0)).withArray("titles").add("额外添加的投放标题"),
                j->{var titles=((ObjectNode)j.withArray("groups").get(0)).withArray("titles");
                    var second=titles.get(1);titles.set(1,titles.get(0));titles.set(0,second);},
                j->((ObjectNode)j.withArray("groups").get(0)).withArray("titles").set(0,"换成不同的投放标题"));
        for(var edit:edits) {
            var job=job();edit.accept(job);
            assertFalse(GeneratedBatchTitleRecovery.hasOriginalTitles(state,job,candidate));
        }
        assertFalse(GeneratedBatchTitleRecovery.hasOriginalTitles(state,null,candidate));
    }

    @Test void actualRejectionOrNewProfileAndMismatchedStoredCopyCannotBeSuperseded() {
        var candidate=GeneratedBatchTitleRecovery.candidates(state()).getFirst();
        String text=candidate.text();
        for(var asset:List.of(
                asset("old-title","TEXT","LOCAL_UPLOAD","REJECTED","rejected",text),
                asset("old-title","TEXT","AI_BATCH_TITLES","MANUAL_REVIEW","manual_review",text),
                asset("different","TEXT","LOCAL_UPLOAD","MANUAL_REVIEW","manual_review",text),
                asset("old-title","IMAGE","LOCAL_UPLOAD","MANUAL_REVIEW","manual_review",text),
                asset("old-title","TEXT","LOCAL_UPLOAD","MANUAL_REVIEW","manual_review",text+"\n")))
            assertFalse(GeneratedBatchTitleRecovery.isLegacyManual(candidate,asset));
    }
}
