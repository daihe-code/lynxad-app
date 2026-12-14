package com.lynx.ad.modules.delivery;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.delivery.application.*;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.creative.application.*;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;

class CreationRecoveryTest {
    @ParameterizedTest @ValueSource(strings={"ok","wrongPlan","wrongJob","wrongSlot","missingTrace","unsettled","dismissed","duplicate"})
    void onlyOriginalReceiptsCanRepairAnAlreadySettledDraft(String scenario) {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);
        var charges=mock(GenerationCharges.class);var importer=mock(CreationAssetImporter.class);
        var assets=mock(AssetUploadService.class);var carousel=mock(CarouselService.class,RETURNS_DEEP_STUBS);
        var json=new ObjectMapper();
        var s=new CreationState();s.tenantId="tenant";s.userId="user";s.planId="plan";s.accountId="account";
        s.engineJobId="job";s.engineTerminalJobId="job";s.enginePlanId="apt";s.engineTerminalStatus="partial_failed";
        s.generationStatus="FAILED";s.generationPlanFirst=true;s.generationPlanningActor="user";s.generationBudgetId="a".repeat(64);
        s.generationProductIds=List.of("123");s.generationGroupProducts.put("group-1","123");
        s.generationRequestedCounts=new CreationState.BatchGenerationCounts(1,2,2,0);
        s.products.add(new CreationState.Product("123","123","商品",null,null,null,null,null,List.of(),List.of()));
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> edit=call.getArgument(3);edit.accept(s);return s;});
        var job=json.createObjectNode().put("job_id","job").put("store_id","tenant").put("ai_plan_task_id","apt").put("status","partial_failed");
        var group=job.putArray("groups").addObject().put("group_id","group-1").put("status","partial_failed");
        var results=group.putArray("materials");
        for(String slot:List.of("product_card-01","image_text-01","image_text-02")) {
            boolean card=slot.startsWith("product_card");
            s.generationIssues.add(new CreationState.GenerationIssue("123","商品","生成失败",card?"IMAGE":"CAROUSEL",null,null,slot));
            var item=results.addObject().put("material_id",slot).put("version","v1").put("status","succeeded")
                    .put("material_type",card?"product_card":"image_text");
            var frames=item.putObject("urls").putArray("image_urls");
            for(int i=0;i<(card?1:4);i++)frames.add("https://example.test/"+slot+"-"+i+".jpg");
            item.putObject("content").put("title","商品").put("text","商品配文");
            var detail=item.putObject("detail").put("set_id",slot).put("carousel_audio_policy","muse_optional_v1");
            var trace=detail.putObject("generation_trace").put("recovery","original_image_receipt_v1")
                    .put("job_id","job").put("group_id","group-1").put("material_id",slot)
                    .put("set_id",slot).put("render_plan_id",s.generationBudgetId);
            if(card)switch(scenario) {
                case "wrongPlan" -> trace.put("render_plan_id","b".repeat(64));
                case "wrongJob" -> trace.put("job_id","old");
                case "wrongSlot" -> trace.put("set_id","product_card-02");
                case "missingTrace" -> detail.remove("generation_trace");
                case "dismissed" -> s.dismissedGenerationIssues.add(new CreationState.GenerationIssueDismissal("job","123","IMAGE",slot));
                case "duplicate" -> results.add(item.deepCopy());
            }
        }
        when(engine.get(anyString())).thenReturn(job);
        when(charges.settledImagePlan("tenant","planned:plan:job","account","user",26)).thenReturn(!scenario.equals("unsettled"));
        when(assets.detail(any(),anyString())).thenAnswer(call->CreationPayloadTest.asset(call.getArgument(1),"IMAGE","APPROVED",null,null,null));
        when(importer.reference(any(),any(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),anyBoolean()))
                .thenAnswer(call->call.getArgument(2));
        when(carousel.createGenerated(any(),any(),any()).id()).thenReturn("album1","album2");
        var service=new CreationWorkflowService(store,null,null,null,engine,json,importer,assets,carousel,
                mock(CreationPayloadBuilder.class),null,mock(PlatformTransactionManager.class));
        service.generationCharges(charges);
        if(scenario.equals("ok")) {
            service.process(s);
            service.process(s);
            assertEquals(3,s.materials.size());
            assertEquals(9,s.materials.stream().mapToInt(m->m.imageAssetIds.size()).sum());
            assertTrue(s.materials.stream().allMatch(m->"READY".equals(m.status)));
            verify(charges).settledImagePlan("tenant","planned:plan:job","account","user",26);
            verifyNoMoreInteractions(charges);
        } else {
            assertThrows(BizException.class,()->service.process(s));
            assertTrue(s.materials.isEmpty());verifyNoInteractions(importer);
        }
        verify(engine,never()).post(any(),any());
        verify(charges,never()).finishMeasured(any(),any(),any());
    }

    @Test void originalAndAiVersionsDoNotInflateCompletionOrReplaceExistingFiles() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);
        var s=new CreationState();s.tenantId="tenant";s.planId="plan";s.engineJobId="job";s.generationStatus="RUNNING";
        s.products.add(new CreationState.Product("123","123","商品",null,null,null,null,null,List.of(),List.of()));
        for(String id:List.of("base","ai")) {
            var m=new CreationState.Material();m.id=id;m.type="IMAGE";m.status="READY";m.productId="123";
            m.previewUrl="https://existing.test/"+id;s.materials.add(m);
        }
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(new ObjectMapper().readTree("""
          {"job_id":"job","status":"processing","groups":[{"group_id":"group-1","expected":{"product_cards":2},"materials":[
          {"material_id":"base","version":"v1","status":"succeeded","material_type":"product_card","detail":{"delivery_family_id":"slot-1"}},
          {"material_id":"ai","version":"v1","status":"succeeded","material_type":"product_card","detail":{"delivery_family_id":"slot-1"}}]}]}
          """));
        new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),null,null,null,null,null,mock(PlatformTransactionManager.class)).process(s);
        assertEquals(2,s.materials.size());
        assertEquals("https://existing.test/base",s.materials.getFirst().previewUrl);
        var count=s.generationCounts.stream().filter(c->c.type().equals("IMAGE")).findFirst().orElseThrow();
        assertEquals(1,count.completed());assertEquals(2,count.total());
    }
    @Test void persistedLegacyAnalysisRefreshIsNotSentAgain() throws Exception {
        var mapper=new ObjectMapper();var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);
        var initial=new CreationState();initial.tenantId="tenant";initial.planId="plan";initial.enginePlanId="apt";initial.accountId="account";
        initial.analysisStatus="QUEUED";initial.analysisRefreshRequested=true;
        var s=mapper.readValue(mapper.writeValueAsString(initial),CreationState.class);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        new CreationWorkflowService(store,null,null,null,engine,mapper,null,null,null,null,null,mock(PlatformTransactionManager.class)).process(s);
        verifyNoInteractions(engine);
        assertEquals("CANCELLED",s.analysisStatus);assertFalse(s.analysisRefreshRequested);
        assertTrue(s.analysis==null || s.analysis.isNull());
        var legacy=mapper.readValue("{\"analysisStatus\":\"NONE\"}",CreationState.class);
        assertFalse(legacy.analysisRefreshRequested);
    }
    @Test void failedRegenerationDoesNotClaimSuccessBecauseOriginalMaterialIsReady() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);
        var s=new CreationState();s.tenantId="tenant";s.planId="plan";s.engineJobId="job";
        s.generationStatus="RUNNING";s.generationProductIds=List.of("123");s.pendingRegenerationId="original";
        var original=new CreationState.Material();original.id="original";original.productId="123";original.status="READY";s.materials.add(original);
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(new ObjectMapper().readTree("{\"job_id\":\"job\",\"status\":\"failed\",\"groups\":[],\"progress\":{\"percent\":100}}"));
        var service=new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),null,null,null,null,null,mock(PlatformTransactionManager.class));
        service.process(s);assertEquals("FAILED",s.generationStatus);assertEquals("READY",s.materials.getFirst().status);
        assertEquals("original",s.materials.getFirst().id);assertNotEquals(100,s.progress);
    }
    @Test void completedEngineJobImportsRealRolesBeforeMakingMaterialsReady() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);var importer=mock(CreationAssetImporter.class);var assets=mock(AssetUploadService.class);var payload=mock(CreationPayloadBuilder.class);
        var s=new CreationState();s.tenantId="tenant";s.userId="user";s.planId="plan";s.accountId="account";s.engineJobId="job";s.enginePlanId="apt";s.generationStatus="RUNNING";s.generationProductIds=List.of("123");
        s.products.add(new CreationState.Product("123","123","商品",null,null,"https://example.test/main.jpg","",null,List.of(),List.of()));
        when(store.get("tenant","plan")).thenReturn(s);when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(new ObjectMapper().readTree("""
          {"job_id":"job","ai_plan_task_id":"apt","store_id":"tenant","status":"succeeded","progress":{"percent":100},"groups":[{"group_id":"group-1","materials":[
          {"material_id":"video-result","store_id":"tenant","version":"v1","status":"succeeded","material_type":"video","detail":{"sync_preview_available":true},"urls":{"video_url":"https://example.test/real.mp4","cover_url":"https://example.test/real.jpg"},"content":{"title":"真实视频标题","text":"商品描述"}},
          {"material_id":"image-result","version":"v1","status":"succeeded","material_type":"product_card","urls":{"image_urls":["https://example.test/one.jpg","https://example.test/two.jpg"]},"content":{"title":"图片标题"}}]}]}
          """));
        when(assets.detail(any(),anyString())).thenAnswer(call->CreationPayloadTest.asset(call.getArgument(1),"VIDEO","APPROVED",null,null,null));
        var service=new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),importer,assets,null,payload,null,mock(PlatformTransactionManager.class));
        when(importer.reference(any(),any(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),anyBoolean())).thenAnswer(call->{
            if("VIDEO".equals(call.getArgument(5))) {
                assertEquals("PROCESSING",s.materials.getFirst().status);
                assertEquals("https://example.test/real.mp4",service.generationPreview(
                        new com.lynx.ad.common.domain.Ids.TenantId("tenant"),"plan","video-result").videoUrl());
            }
            return call.getArgument(2);
        });
        service.process(s);
        assertEquals("SUCCEEDED",s.generationStatus);assertEquals(100,s.progress);assertEquals(2,s.materials.size());
        var video=s.materials.getFirst();assertEquals("plan:video-result:VIDEO",video.videoAssetId);assertEquals("plan:video-result:COVER",video.coverAssetId);assertEquals("job",video.engineJobId);
        assertTrue(video.enginePreviewAvailable);assertFalse(s.materials.get(1).enginePreviewAvailable);
        verify(importer).reference(any(),any(),contains("video-result"),eq("job"),eq("video-result"),eq("VIDEO"),eq("VIDEO"),eq("account"),eq(false));
        assertEquals(2,s.materials.get(1).imageAssetIds.size());assertTrue(s.materials.stream().allMatch(m->m.status.equals("READY")));
        verify(importer,times(6)).reference(any(),any(),anyString(),eq("job"),anyString(),anyString(),anyString(),any(),anyBoolean()); verify(importer,never()).ingest(any(),any(),anyString(),anyString(),anyString(),any(),anyBoolean());verify(payload,times(2)).materialReady(eq(s),any());
    }
    @Test void localFailureAfterPlatformSuccessNeverReissuesCreateOrErasesReceipt(){
        var store=mock(CreationStore.class);var qc=mock(CreationQianchuanGateway.class);
        var service=new CreationWorkflowService(store,null,null,qc,null,new ObjectMapper(),null,null,null,null,null,mock(PlatformTransactionManager.class));
        var a=new CreationStore.Attempt("id","tenant","plan",1,"key","hash","{}","QUEUED",null,null);var s=new CreationState();s.tenantId="tenant";s.planId="plan";s.accountId="account";s.awemeId="123";
        when(store.claimPublish("tenant","key")).thenReturn(true,false);when(store.get("tenant","plan")).thenReturn(s);
        when(qc.create(any(),eq("account"),eq("123"),any())).thenReturn("9007199254740993");
        when(store.mutate(eq("tenant"),eq("plan"),isNull(),any())).thenReturn(s).thenThrow(new IllegalStateException("database unavailable"));
        assertThrows(IllegalStateException.class,()->service.send(a));service.send(a);
        verify(qc,times(1)).create(any(),any(),any(),any());verify(store).finishPublish("tenant","key","CREATED","9007199254740993",null);verify(store,never()).finishPublish(eq("tenant"),eq("key"),eq("UNCERTAIN"),any(),any());
    }

    @Test void effectiveTitleManualReviewFinishesWithReviewIssueAndPreservesExistingVideo() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);
        var importer=mock(CreationAssetImporter.class);var assets=mock(AssetUploadService.class);var json=new ObjectMapper();
        var s=new CreationState();s.tenantId="tenant";s.userId="user";s.planId="plan";s.accountId="account";
        s.engineJobId="job";s.enginePlanId="apt";s.generationStatus="RUNNING";s.generationProductIds=List.of("123");
        s.products.add(new CreationState.Product("123","123","训练篮球",null,null,null,null,null,List.of(),List.of()));
        var clip=new CreationState.Material();clip.id="video-result";clip.engineJobId="job";clip.engineMaterialId=clip.id;clip.productId="123";
        clip.type="VIDEO";clip.status="PROCESSING";clip.videoAssetId="video";clip.coverAssetId="cover";clip.textAssetId="video-text";
        clip.titles=List.of("训练篮球先从场上随手传接开始");s.materials.add(clip);
        var pool=new CreationState.TitlePool();pool.customTitles.addAll(clip.titles);pool.customTextAssetId="batch-titles";s.titlePools.put("123",pool);
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(json.readTree("{\"job_id\":\"job\",\"status\":\"succeeded\",\"groups\":[]}"));
        when(assets.detail(any(),eq("video"))).thenReturn(CreationPayloadTest.asset("video","VIDEO","APPROVED","account","UPLOADED","platform-video"));
        when(assets.detail(any(),eq("cover"))).thenReturn(CreationPayloadTest.asset("cover","IMAGE","APPROVED","account","UPLOADED","platform-cover"));
        when(assets.detail(any(),eq("batch-titles"))).thenReturn(CreationPayloadTest.asset("batch-titles","TEXT","MANUAL_REVIEW",null,null,null));
        var payload=new CreationPayloadBuilder(json,assets,null,null);
        new CreationWorkflowService(store,null,null,null,engine,json,importer,assets,null,payload,null,mock(PlatformTransactionManager.class)).process(s);
        assertEquals("FAILED",s.generationStatus);
        assertEquals("REVIEW",s.materials.getFirst().failureStage);
        assertEquals("video",s.materials.getFirst().videoAssetId);
        assertEquals("cover",s.materials.getFirst().coverAssetId);
        verify(assets,never()).detail(any(),eq("video-text"));
        verifyNoInteractions(importer);verify(engine,never()).post(any(),any());
    }

    @ParameterizedTest
    @ValueSource(strings={"APPROVED","REJECTED"})
    void reopeningTheLegacyGeneratedBatchRechecksOnlyTheOriginalTitlesAndKeepsVideoVisible(String result) throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);
        var importer=mock(CreationAssetImporter.class);var assets=mock(AssetUploadService.class);var json=new ObjectMapper();
        var tenant=new com.lynx.ad.common.domain.Ids.TenantId("tenant");
        var s=new CreationState();s.tenantId="tenant";s.userId="user";s.planId="plan";s.accountId="account";
        s.engineJobId="job";s.engineTerminalJobId="job";s.enginePlanId="apt";s.engineTerminalStatus="succeeded";
        s.generationStatus="FAILED";s.generationProductIds=List.of("123");s.generationGroupProducts.put("group-1","123");
        s.generationRequestedCounts=new CreationState.BatchGenerationCounts(1,0,0,1);s.generationImportedTitles.put("123",1);
        s.generationCounts.add(new CreationState.GenerationCount("VIDEO",1,1));s.generationCounts.add(new CreationState.GenerationCount("TITLE",1,1));
        s.products.add(new CreationState.Product("123","123","训练篮球",null,null,null,null,null,List.of(),List.of()));
        String title="训练篮球先从场上随手传接开始";
        var pool=new CreationState.TitlePool();pool.customTitles.add(title);pool.customGeneratedTitles.add(title);
        pool.customTextAssetId="legacy";pool.provenanceRecorded=true;s.titlePools.put("123",pool);
        var clip=new CreationState.Material();clip.id="video-result";clip.engineJobId="job";clip.engineMaterialId=clip.id;
        clip.enginePlanId="apt";clip.productId="123";clip.groupId="group-1";clip.separateBatchTitles=true;
        clip.type="VIDEO";clip.status="FAILED";clip.failureStage="REVIEW";clip.failureCode=1503;
        clip.videoAssetId="video";clip.coverAssetId="cover";clip.textAssetId="video-text";clip.titles=List.of(title);s.materials.add(clip);
        when(store.get("tenant","plan")).thenReturn(s);when(store.claim(s)).thenReturn(true);
        when(store.mutate(any(),any(),any(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get("/api/v1/capabilities/generation/jobs/job?store_id=tenant")).thenReturn(json.readTree("""
                {"job_id":"job","store_id":"tenant","ai_plan_task_id":"apt","status":"succeeded",
                 "groups":[{"group_id":"group-1","titles":["训练篮球先从场上随手传接开始"]}]}
                """));
        var oldReview=new com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository.Review(
                "legacy","tenant","MANUAL_REVIEW",null,"manual_review","缺少无关价格资料",List.of(),null,1,java.time.Instant.now());
        var metadata=new com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository.StorageMetadata(
                null,null,"DB","LOCAL_UPLOAD",null,null,null);
        when(assets.detail(tenant,"legacy")).thenReturn(new AssetUploadService.Detail("legacy","TEXT","titles.txt",80,
                "STORED","oss",false,null,null,null,title,"",null,"",List.of(),oldReview,metadata));
        when(importer.ingestGeneratedBatchTitles(eq(tenant),any(),contains(":batch-titles:job:123:"),eq(title))).thenReturn("recheck");
        when(assets.detail(eq(tenant),eq("video"))).thenReturn(CreationPayloadTest.asset("video","VIDEO","APPROVED","account","UPLOADED","platform-video"));
        when(assets.detail(eq(tenant),eq("cover"))).thenReturn(CreationPayloadTest.asset("cover","IMAGE","APPROVED","account","UPLOADED","platform-cover"));
        when(assets.detail(eq(tenant),eq("recheck"))).thenReturn(CreationPayloadTest.asset("recheck","TEXT","QUEUED",null,null,null));
        var charges=mock(com.lynx.ad.modules.billing.application.GenerationCharges.class);
        var payload=new CreationPayloadBuilder(json,assets,null,null);
        var service=new CreationWorkflowService(store,null,null,null,engine,json,importer,assets,null,payload,null,mock(PlatformTransactionManager.class));
        service.generationCharges(charges);
        service.get(tenant,"plan");
        assertEquals("TITLE_RECHECK",s.generationStatus);assertEquals("PROCESSING",clip.status);assertNull(clip.error);
        assertNotEquals("REJECTED",clip.processing.reviewStatus());assertEquals("recheck",pool.customTextAssetId);
        assertEquals("url",clip.previewUrl);assertEquals("url",clip.posterUrl);assertTrue(s.batchTitleRecheckPending());
        service.process(s);assertEquals("TITLE_RECHECK",s.generationStatus);
        when(assets.detail(eq(tenant),eq("recheck"))).thenReturn(CreationPayloadTest.asset("recheck","TEXT",result,null,null,null));
        if("APPROVED".equals(result)) {
            when(assets.detail(tenant,"cover")).thenReturn(CreationPayloadTest.asset("cover","IMAGE","APPROVED","account","QUEUED",null));
            service.process(s);assertEquals("PROCESSING",clip.status);assertNull(clip.error);
            when(assets.detail(tenant,"cover")).thenReturn(CreationPayloadTest.asset("cover","IMAGE","APPROVED","account","UPLOADED","platform-cover"));
        }
        service.process(s);
        boolean approved="APPROVED".equals(result);
        assertEquals(approved?"SUCCEEDED":"FAILED",s.generationStatus);assertTrue(s.batchTitleRecheckTargets.isEmpty());
        assertEquals(approved?"READY":"FAILED",clip.status);assertEquals(approved?null:"REVIEW",clip.failureStage);
        if(approved)assertEquals(100,s.progress);
        assertEquals("video",clip.videoAssetId);assertEquals("cover",clip.coverAssetId);
        assertEquals("video-text",clip.textAssetId);assertEquals("job",clip.engineJobId);
        verify(importer).ingestGeneratedBatchTitles(eq(tenant),any(),contains(":batch-titles:job:123:"),eq(title));
        verifyNoMoreInteractions(importer);verify(engine).get("/api/v1/capabilities/generation/jobs/job?store_id=tenant");
        verifyNoMoreInteractions(engine);verifyNoInteractions(charges);
    }
    @Test void partialFailureKeepsSuccessfulResultsAndDoesNotInventMissingProductCounts() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);
        var s=new CreationState();s.tenantId="tenant";s.planId="plan";s.engineJobId="job";s.generationStatus="RUNNING";s.generationProductIds=List.of("123","456");
        s.products.add(new CreationState.Product("123","123","成功商品",null,null,null,null,null,List.of(),List.of()));
        s.products.add(new CreationState.Product("456","456","失败商品",null,null,null,null,null,List.of(),List.of()));
        var ready=new CreationState.Material();ready.id="image-result";ready.type="IMAGE";ready.productId="123";ready.status="READY";s.materials.add(ready);
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(new ObjectMapper().readTree("""
          {"job_id":"job","status":"partial_failed","groups":[
          {"group_id":"group-1","status":"succeeded","expected":{"videos":0,"image_texts":0,"product_cards":1},"materials":[{"material_id":"image-result","version":"v1","status":"succeeded","material_type":"product_card"}]},
          {"group_id":"group-2","status":"pending","expected":{"videos":0,"image_texts":0,"product_cards":0},"materials":[]}]}
          """));
        var service=new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),null,null,null,null,null,mock(PlatformTransactionManager.class));service.process(s);
        assertEquals("FAILED",s.generationStatus);assertEquals("READY",s.materials.getFirst().status);
        var image=s.generationCounts.stream().filter(c->c.type().equals("IMAGE")).findFirst().orElseThrow();
        assertEquals(1,image.completed());assertNull(image.total());
        assertEquals("456",s.generationIssues.getFirst().productId());assertEquals("失败商品",s.generationIssues.getFirst().productName());
        verify(engine,never()).post(any(),any());
    }
    @Test void confirmedTypedFailureKeepsRetryCountEvenWhenPlanningTotalsAreUnknown() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);var s=new CreationState();
        s.tenantId="tenant";s.planId="plan";s.engineJobId="job";s.generationStatus="RUNNING";s.generationProductIds=List.of("123");
        s.products.add(new CreationState.Product("123","123","商品",null,null,null,null,null,List.of(),List.of()));
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(new ObjectMapper().readTree("""
          {"job_id":"job","status":"failed","groups":[{"group_id":"group-1","status":"failed","materials":[],
          "generation_failures":[{"slot_id":"video-1","material_type":"video","message":"视频服务超时"}]}]}
          """));
        new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),null,null,null,null,null,mock(PlatformTransactionManager.class)).process(s);
        var count=s.generationCounts.stream().filter(c->c.type().equals("VIDEO")).findFirst().orElseThrow();
        assertNull(count.total());assertEquals(1,count.failed());assertEquals("VIDEO",s.generationIssues.getFirst().type());
    }
    @Test void runningProgressUsesEngineExpectedCountsAndStage() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);var s=new CreationState();
        s.tenantId="tenant";s.planId="plan";s.engineJobId="job";s.generationStatus="RUNNING";
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(new ObjectMapper().readTree("""
          {"job_id":"job","status":"processing","progress":{"percent":62,"stage":"media_generation","message":"正在生成视频"},"groups":[{"group_id":"group-1","status":"processing","expected":{"videos":2,"image_texts":2,"product_cards":2},"materials":[]}]}
          """));
        new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),null,null,null,null,null,mock(PlatformTransactionManager.class)).process(s);
        assertEquals(62,s.progress);assertEquals("media_generation",s.generationStage);
        assertEquals(3,s.generationCounts.size());assertTrue(s.generationCounts.stream().allMatch(c->c.total()==2&&c.completed()==0));
    }
    @ParameterizedTest @ValueSource(strings={"succeeded","partial_failed"})
    void batchVideosStayHiddenUntilTheWholeJobEnds(String result) throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);var s=new CreationState();
        var importer=mock(CreationAssetImporter.class);var assets=mock(AssetUploadService.class);var mapper=new ObjectMapper();
        s.tenantId="tenant";s.userId="user";s.accountId="account";s.planId="plan";
        s.engineJobId="job";s.enginePlanId="apt";s.generationStatus="RUNNING";
        s.generationRequestedCounts=new CreationState.BatchGenerationCounts(5,0,0,0);
        s.generationProductIds=List.of("123");
        s.products.add(new CreationState.Product("123","123","商品",null,null,null,null,null,List.of(),List.of()));
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        var waiting=mapper.createObjectNode().put("job_id","job").put("status","processing");
        waiting.putObject("progress").put("percent",32).put("stage","waiting_muse_account");
        var group=waiting.putArray("groups").addObject().put("group_id","group-1").put("status","processing");
        group.putObject("expected").put("videos",5);
        var completed=group.putArray("materials");
        for(int index=1;index<=2;index++)completed.addObject().put("material_id","video-"+index)
                .put("version","v1").put("status","succeeded").put("material_type","video")
                .putObject("urls").put("video_url","https://example.test/video-"+index+".mp4")
                .put("cover_url","https://example.test/video-"+index+".jpg");
        var finished=waiting.deepCopy().put("status",result);
        var finishedGroup=(com.fasterxml.jackson.databind.node.ObjectNode)finished.path("groups").get(0);
        finishedGroup.put("status",result);
        var materials=(com.fasterxml.jackson.databind.node.ArrayNode)finishedGroup.path("materials");
        boolean success="succeeded".equals(result);
        if(success)for(int index=3;index<=5;index++)materials.add(completed.get(0).deepCopy());
        for(int index=2;index<materials.size();index++)((com.fasterxml.jackson.databind.node.ObjectNode)materials.get(index)).put("material_id","video-"+(index+1));
        when(engine.get(any())).thenReturn(waiting,finished);
        when(importer.reference(any(),any(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),anyBoolean()))
                .thenAnswer(call->call.getArgument(2));
        when(assets.detail(any(),anyString())).thenAnswer(call->CreationPayloadTest.asset(call.getArgument(1),"VIDEO","APPROVED",null,null,null));
        var service=new CreationWorkflowService(store,null,null,null,engine,mapper,importer,assets,null,
                mock(CreationPayloadBuilder.class),null,mock(PlatformTransactionManager.class));
        service.process(s);
        assertEquals("RUNNING",s.generationStatus);
        assertEquals("job",s.engineJobId);
        var wire=com.lynx.ad.modules.delivery.api.dto.CreationView.of(s);
        assertEquals("media_generation",wire.generationStage());
        assertEquals("正在生成投放素材",wire.generationMessage());
        var count=s.generationCounts.stream().filter(c->c.type().equals("VIDEO")).findFirst().orElseThrow();
        assertEquals(2,count.completed());assertEquals(5,count.total());assertEquals(0,count.failed());
        assertTrue(wire.materials().isEmpty());
        verifyNoInteractions(importer);
        var early=new CreationState.Material();early.id="video-1";early.status="READY";
        early.type="VIDEO";early.engineJobId="job";early.enginePlanId="apt";early.productId="123";
        s.materials.add(early);
        assertTrue(com.lynx.ad.modules.delivery.api.dto.CreationView.of(s).materials().isEmpty());
        assertThrows(com.lynx.ad.common.exception.BizException.class,()->service.generationPreview(
                new com.lynx.ad.common.domain.Ids.TenantId("tenant"),"plan","video-1"));
        s.materials.remove(early);
        service.process(s);
        assertEquals(success?"SUCCEEDED":"FAILED",s.generationStatus);
        assertEquals(success?5:2,com.lynx.ad.modules.delivery.api.dto.CreationView.of(s).materials().size());
        assertEquals(success?0:3,s.generationCounts.stream().filter(c->c.type().equals("VIDEO")).findFirst().orElseThrow().failed());
        verify(engine,never()).post(any(),any());
    }
    @Test void recheckingAFailedDraftImportsLaterEngineResultsWithoutGeneratingAgain() throws Exception {
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);var importer=mock(CreationAssetImporter.class);var assets=mock(AssetUploadService.class);var payload=mock(CreationPayloadBuilder.class);
        var s=new CreationState();s.tenantId="tenant";s.userId="user";s.planId="plan";s.accountId="account";s.engineJobId="job";s.generationStatus="FAILED";s.engineTerminalStatus="partial_failed";s.generationProductIds=List.of("123","456");
        for(String p:List.of("123","456"))s.products.add(new CreationState.Product(p,p,p,null,null,null,null,null,List.of(),List.of()));
        var original=new CreationState.Material();original.id="old";original.type="IMAGE";original.productId="123";original.status="PROCESSING";original.textAssetId="old-text";original.imageAssetIds.add("old-image");s.materials.add(original);
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(engine.get(any())).thenReturn(new ObjectMapper().readTree("""
          {"job_id":"job","status":"succeeded","groups":[{"group_id":"group-2","status":"succeeded","expected":{"product_cards":1},"materials":[
          {"material_id":"late-result","version":"v1","status":"succeeded","material_type":"product_card","urls":{"image_urls":["https://example.test/late.jpg"]},"content":{"title":"恢复后的图片"}}]}]}
          """));
        when(importer.reference(any(),any(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),anyBoolean())).thenAnswer(call->call.getArgument(2));
        when(assets.detail(any(),anyString())).thenAnswer(call->CreationPayloadTest.asset(call.getArgument(1),"IMAGE","APPROVED",null,null,null));
        new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),importer,assets,null,payload,null,mock(PlatformTransactionManager.class)).process(s);
        assertEquals(2,s.materials.size());assertEquals("SUCCEEDED",s.generationStatus);assertEquals("succeeded",s.engineTerminalStatus);
        assertEquals("456",s.materials.getLast().productId);assertEquals("READY",s.materials.getLast().status);
        verify(engine,never()).post(any(),any());
    }
    @Test void interruptedGenerationRecoversJobByReadingEngineContext(){
        var store=mock(CreationStore.class);var engine=mock(CreationEngineClient.class);var s=new CreationState();s.tenantId="tenant";s.planId="plan";s.enginePlanId="apt";s.generationStatus="SUBMITTING";s.previousEngineJobId="old";
        try{when(engine.get("/api/v1/plan-tasks/apt")).thenReturn(new ObjectMapper().readTree("{\"store_id\":\"tenant\",\"context\":{\"current_generation_job_id\":\"new-job\"}}"));}catch(Exception e){throw new AssertionError(e);}
        when(store.mutate(any(),any(),isNull(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        var service=new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),null,null,null,null,null,mock(PlatformTransactionManager.class));service.process(s);
        assertEquals("RUNNING",s.generationStatus);assertEquals("new-job",s.engineJobId);verify(engine,never()).post(any(),any());
    }
}
