package com.lynx.ad.modules.delivery;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.BillingTrialService;
import com.lynx.ad.modules.creative.application.*;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.api.dto.CreationView;
import com.lynx.ad.modules.delivery.application.*;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;

class CreationAdditionTest {
    final ObjectMapper json=new ObjectMapper();final CreationState s=new CreationState();
    final CreationStore store=mock(CreationStore.class);final CreationEngineClient engine=mock(CreationEngineClient.class);
    final CreationAssetImporter importer=mock(CreationAssetImporter.class);final AssetUploadService assets=mock(AssetUploadService.class);
    final CarouselService carousels=mock(CarouselService.class);
    final GenerationResultNotice notices=mock(GenerationResultNotice.class);
    CreationWorkflowService service;
    @BeforeEach void setup() {
        s.tenantId="tenant";s.userId="user";s.planId="plan";s.accountId="account";s.enginePlanId="task";s.name="新增素材测试";s.step=3;
        s.analysisStatus="SUCCEEDED";s.budget=new BigDecimal("300");s.roi2Goal=new BigDecimal("1.5");s.confirmedVersion=s.packageVersion;
        s.products.add(new CreationState.Product("123","123","商品",null,null,"https://assets.test/product.jpg","",null,List.of(),List.of()));
        var old=new CreationState.Material();old.id="old";old.type="VIDEO";old.productId="123";old.status="READY";s.materials.add(old);
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(eq("tenant"),eq("plan"),any(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        when(importer.reference(any(),any(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),anyBoolean())).thenAnswer(call->call.getArgument(2));
        when(assets.detail(any(),anyString())).thenAnswer(call->CreationPayloadTest.asset(call.getArgument(1),"VIDEO","APPROVED",null,null,null));
        when(carousels.create(any(),any(),any())).thenReturn(new CarouselService.Detail("carousel","新增图文","",List.of(),null,List.of()));
        service=new CreationWorkflowService(store,null,null,null,engine,json,importer,assets,carousels,mock(CreationPayloadBuilder.class),mock(BillingTrialService.class),mock(PlatformTransactionManager.class));
        service.generationNotices(notices);
    }
    CreationWorkflowService.Addition body(String type,String description){return new CreationWorkflowService.Addition(s.revision,"123",type,description,"request");}
    @Test void addingMaterialAfterTheDraftDateExpiresAutomaticallyRepairsSavedDates() {
        var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        s.scheduleType="DATE_RANGE";s.startDate=today.minusDays(1).toString();s.endDate=today.plusDays(5).toString();
        service.addition(new TenantId("tenant"),"plan",body("VIDEO",""));
        assertEquals(today.toString(),s.startDate);assertEquals(today.plusDays(5).toString(),s.endDate);
        assertEquals(1,s.materials.size());assertEquals(1,s.generationAdditions.size());assertEquals("QUEUED",s.generationStatus);
        verifyNoInteractions(engine);
    }
    @Test void initialGenerationAlsoMovesAFullyExpiredRangeAndKeepsItsDuration() {
        var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        s.scheduleType="DATE_RANGE";s.startDate=today.minusDays(5).toString();s.endDate=today.minusDays(2).toString();
        service.generate(new TenantId("tenant"),"plan",new CreationWorkflowService.Generate(s.revision,List.of("123")));
        assertEquals(today.toString(),s.startDate);assertEquals(today.plusDays(3).toString(),s.endDate);
        assertEquals("QUEUED",s.generationStatus);assertEquals(1,s.materials.size());verifyNoInteractions(engine);
    }
    @ParameterizedTest @ValueSource(strings={"VIDEO","IMAGE","CAROUSEL"})
    void publishedPlanWorkingCopyQueuesAdditionWithoutChangingLivePlan(String type) {
        s.publishedEdit=new CreationState.PublishedEdit();s.publishedEdit.sourcePlanId="live-plan";s.publishedEdit.targetPlanId="live-plan";
        s.publishedEdit.planStatus="PAUSED";
        var updated=service.addition(new TenantId("tenant"),"plan",body(type,"新增场景"));
        assertEquals("DRAFT",updated.publishedEdit.status);assertEquals("NONE",updated.publishStatus);
        assertEquals(1,updated.materials.size());assertEquals(1,updated.generationAdditions.size());
        verifyNoInteractions(engine);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void reusingApprovedCarouselOnlySyncsAudioIfPresent(boolean hasAudio) {
        var tenant=new TenantId("tenant");
        var image=CreationPayloadTest.asset("page","IMAGE","APPROVED",null,null,null);
        var parts=new ArrayList<CarouselService.Part>();
        parts.add(new CarouselService.Part("IMAGE",0,image));
        if(hasAudio)parts.add(new CarouselService.Part("AUDIO",0,CreationPayloadTest.asset("track","AUDIO","APPROVED",null,null,null)));
        when(carousels.detail(tenant,"bundle")).thenReturn(new CarouselService.Detail("bundle","图文","",parts,image.aiReview(),List.of("account")));
        var result=service.add(tenant,"plan",new CreationWorkflowService.MaterialSelection(
                s.revision,"123","CAROUSEL",null,null,null,"bundle",List.of("户外商品实拍展示标题"),"LIBRARY"));
        var added=result.materials.getLast();
        assertEquals(List.of("page"),added.imageAssetIds);
        assertEquals(hasAudio?"track":null,added.audioAssetId);
        verify(assets).ensureTarget(tenant,"page","account");
        verify(assets,times(hasAudio?2:1)).ensureTarget(eq(tenant),any(),eq("account"));
    }
    @ParameterizedTest @ValueSource(strings={"NONE","QUEUED","SUBMITTING","RUNNING","IMPORTING","REVISING","UNCERTAIN"})
    void manualVideoNeedsNoCoverOrTitleInputsAndCanAppendDuringGeneration(String status) {
        s.generationStatus=status;s.engineJobId="existing-job";s.progress=57;
        var pool=new CreationState.TitlePool();pool.customTitles.add("户外商品实拍展示标题");s.titlePools.put("123",pool);
        when(assets.videoCover(new TenantId("tenant"),new com.lynx.ad.common.domain.Ids.UserId("user"),"uploaded-video")).thenReturn("automatic-cover");
        when(assets.detail(new TenantId("tenant"),"automatic-cover")).thenReturn(CreationPayloadTest.asset("automatic-cover","IMAGE","APPROVED",null,null,null));
        var result=service.add(new TenantId("tenant"),"plan",new CreationWorkflowService.MaterialSelection(s.revision,"123","VIDEO","uploaded-video",null,null,null,null));
        var added=result.materials.getLast();assertEquals("automatic-cover",added.coverAssetId);assertEquals(pool.customTitles,added.titles);
        verify(assets).ensureTarget(new TenantId("tenant"),"uploaded-video","account");verify(assets).ensureTarget(new TenantId("tenant"),"automatic-cover","account");
        assertEquals(2,result.materials.size());assertEquals("old",result.materials.getFirst().id);
        assertEquals(status,result.generationStatus);assertEquals("existing-job",result.engineJobId);assertEquals(57,result.progress);
        verifyNoInteractions(engine);
    }
    @ParameterizedTest @ValueSource(strings={"QUEUED","SENDING","UNCERTAIN","CREATED"})
    void manualUploadCannotChangePublishingOrPublishedPlans(String status) {
        s.publishStatus=status;s.generationStatus="RUNNING";
        assertThrows(BizException.class,()->service.add(new TenantId("tenant"),"plan",new CreationWorkflowService.MaterialSelection(s.revision,"123","VIDEO","uploaded-video",null,null,null,null)));
        assertEquals(1,s.materials.size());verifyNoInteractions(assets,importer,engine);
    }
    @Test void singleAdditionStageCannotResetItsProgressBackwards() throws Exception {
        service.addition(new TenantId("tenant"),"plan",body("VIDEO",""));s.generationAdditions.getFirst().engineJobId="new-job";
        s.generationStatus="RUNNING";s.progress=57;
        when(engine.get(any())).thenReturn(json.readTree("{\"job_id\":\"new-job\",\"status\":\"processing\",\"progress\":{\"percent\":21},\"groups\":[]}"));
        service.process(s);assertEquals(57,s.progress);assertEquals("RUNNING",s.generationStatus);
    }
    @ParameterizedTest @ValueSource(strings={"VIDEO","IMAGE","CAROUSEL"})
    void acceptsSingleFormatWithoutAnEarlierGenerationJob(String type) throws Exception {
        var r=service.addition(new TenantId("tenant"),"plan",body(type,"突出通勤场景"));
        assertEquals(1,r.generationAdditions.size());assertEquals(type,r.generationAdditions.getFirst().type);
        assertEquals("突出通勤场景",r.generationAdditions.getFirst().engineRequest.path("instruction").asText());
        assertFalse(r.generationAdditions.getFirst().engineRequest.has("job_id"));assertEquals(1,r.materials.size());
        var reloaded=json.readValue(json.writeValueAsString(r),CreationState.class);
        assertEquals("突出通勤场景",CreationView.of(reloaded).generationAdditions().getFirst().description());
    }
    @Test void duplicateRequestKeepsSnapshotAndDoesNotQueueAgain() {
        var original=body("VIDEO","");service.addition(new TenantId("tenant"),"plan",original);
        int revision=s.revision;service.addition(new TenantId("tenant"),"plan",original);
        assertEquals(1,s.generationAdditions.size());assertEquals(revision,s.revision);
        assertThrows(BizException.class,()->service.addition(new TenantId("tenant"),"plan",body("VIDEO","不同描述")));
    }
    @Test void rejectsCrossProductAndLongDescriptionAndStaleRevision() {
        assertThrows(BizException.class,()->service.addition(new TenantId("tenant"),"plan",new CreationWorkflowService.Addition(s.revision,"other","VIDEO","","request")));
        assertThrows(BizException.class,()->service.addition(new TenantId("tenant"),"plan",body("VIDEO","字".repeat(51))));
        assertThrows(BizException.class,()->service.addition(new TenantId("tenant"),"plan",new CreationWorkflowService.Addition(0,"123","VIDEO","","request")));
        assertTrue(s.generationAdditions.isEmpty());
    }
    private com.fasterxml.jackson.databind.node.ObjectNode plan(boolean populated) {
        var plan=json.createObjectNode().put("ai_plan_task_id","task").put("store_id","tenant").put("platform","douyin")
                .put("status","registered").put("context_version",1);
        var context=plan.putObject("context");
        context.putObject("account").put("account_id","account").put("aweme_id","aweme");
        context.putObject("metadata").put("lingtou_plan_id","plan");
        if(populated)context.putArray("products").addObject().put("id","123");
        return plan;
    }
    private void legacyAddition(String type) {
        s.materials.clear();s.awemeId="aweme";s.analysisStatus="NONE";s.skipProductAnalysis=true;
        service.addition(new TenantId("tenant"),"plan",body(type,"通勤"));
        when(engine.post(eq("/api/v1/capabilities/generation/materials/additions"),any())).thenAnswer(call->{
            var req=json.valueToTree(call.getArgument(1));
            assertEquals("request",req.path("request_id").asText());
            assertEquals("task",req.path("ai_plan_task_id").asText());
            assertEquals("https://assets.test/product.jpg",req.at("/product/image_urls/0").asText());
            return json.valueToTree(Map.of("request_id","request","product_id","123","target",req.path("target").asText(),
                    "ai_plan_task_id","task","job_id","new-job"));
        });
    }
    @ParameterizedTest @ValueSource(strings={"VIDEO","IMAGE","CAROUSEL"})
    void repairEmptyRegistrationBeforeFirstAddition(String type) {
        legacyAddition(type);
        when(engine.findForCheck("/api/v1/plan-tasks/task")).thenReturn(plan(false));
        when(engine.confirmPlanProducts(eq("tenant"),eq("account"),eq("task"),eq(1),anyList())).thenReturn(plan(true));
        service.process(s);
        assertEquals("RUNNING",s.generationStatus);
        assertEquals("new-job",s.generationAdditions.getFirst().engineJobId);
        var flow=inOrder(engine);
        flow.verify(engine).find(contains("/additions/request?store_id=tenant"));
        flow.verify(engine).confirmPlanProducts(eq("tenant"),eq("account"),eq("task"),eq(1),
                argThat(products->products.size()==1&&"123".equals(products.getFirst().get("id"))));
        flow.verify(engine).post(endsWith("/additions"),any());
    }
    @Test void lostProductConfirmationRechecksBeforeGenerating() {
        legacyAddition("VIDEO");
        when(engine.findForCheck(any())).thenReturn(plan(false),plan(true));
        when(engine.confirmPlanProducts(any(),any(),any(),anyInt(),any())).thenThrow(new BizException(8003,"response lost"));
        service.process(s);
        assertEquals("QUEUED",s.generationStatus);verify(engine,never()).post(any(),any());
        service.process(s);
        assertEquals("RUNNING",s.generationStatus);
        verify(engine).confirmPlanProducts(any(),any(),any(),anyInt(),any());
        verify(engine).post(endsWith("/additions"),any());
    }
    @Test void unavailableProductCheckStopsAfterTwoRetries() {
        legacyAddition("IMAGE");
        when(engine.findForCheck(any())).thenThrow(new BizException(8002,"HTTP 503"));
        for(int n=0;n<4;n++)service.process(s);
        assertEquals("FAILED",s.generationStatus);
        assertFalse(s.generationMessage.contains("HTTP"));
        verify(engine,times(3)).findForCheck(any());verify(engine,never()).post(any(),any());
    }
    @ParameterizedTest @ValueSource(strings={"/store_id","/context/account/account_id","/context/account/aweme_id",
            "/context/metadata/lingtou_plan_id","/context/current_generation_job_id","/context_version","/context/products","/context/product_groups"})
    void neverOverwriteUnrelatedOrAlreadyUsedPlans(String path) {
        legacyAddition("VIDEO");
        var existing=plan(false);
        var parent=(com.fasterxml.jackson.databind.node.ObjectNode)existing.at(path.substring(0,path.lastIndexOf('/')));
        parent.putArray(path.substring(path.lastIndexOf('/')+1)).addObject().put("id","other");
        when(engine.findForCheck(any())).thenReturn(existing);
        service.process(s);assertEquals("FAILED",s.generationStatus);
        verify(engine,never()).confirmPlanProducts(any(),any(),any(),anyInt(),any());
        verify(engine,never()).post(any(),any());
    }
    @Test void submissionTimeoutQueriesReceiptWithoutPostingAgain() throws Exception {
        service.addition(new TenantId("tenant"),"plan",body("VIDEO","通勤"));
        when(engine.findForCheck("/api/v1/plan-tasks/task")).thenReturn(plan(true));
        when(engine.post(any(),any())).thenThrow(new BizException(8003,"reply lost"));service.process(s);
        assertEquals("UNCERTAIN",s.generationStatus);
        verifyNoInteractions(notices);
        when(engine.find(any())).thenReturn(json.readTree("{\"request_id\":\"request\",\"product_id\":\"123\",\"target\":\"video\",\"ai_plan_task_id\":\"task\",\"job_id\":\"new-job\"}"));
        service.process(s);assertEquals("new-job",s.generationAdditions.getFirst().engineJobId);verify(engine,times(1)).post(any(),any());
    }
    @Test void failedNewJobCannotSucceedBecauseOldMaterialIsReady() throws Exception {
        service.addition(new TenantId("tenant"),"plan",body("VIDEO","通勤"));s.generationAdditions.getFirst().engineJobId="new-job";
        when(engine.get(any())).thenReturn(json.readTree("{\"job_id\":\"new-job\",\"status\":\"failed\",\"groups\":[]}"));
        service.process(s);assertEquals("FAILED",s.generationStatus);assertEquals("old",s.materials.getFirst().id);assertEquals("READY",s.materials.getFirst().status);
        verify(notices).additionFinished(s,s.generationAdditions.getFirst());
        var failed=s.generationAdditions.getFirst();failed.error="服务不可用 ReadError trace=123";
        assertEquals("生成服务暂时不可用",CreationView.of(s).generationAdditions().getFirst().error());
        assertNull(CreationView.of(s).generationAdditions().getFirst().chargedPoints());
    }
    @ParameterizedTest @ValueSource(strings={"VIDEO","IMAGE","CAROUSEL"})
    void importsOnlyNewOutputPreservesOldMaterialAndExposesDescription(String type) throws Exception {
        service.addition(new TenantId("tenant"),"plan",body(type,"通勤"));s.generationAdditions.getFirst().engineJobId="new-job";
        String target=type.equals("VIDEO")?"video":type.equals("IMAGE")?"product_card":"image_text";
        var job=json.readTree("""
            {"job_id":"new-job","status":"succeeded","groups":[{"group_id":"group-1","materials":[{"material_id":"new","version":"v1","status":"succeeded","material_type":"TARGET","content":{"target_product_id":"123","title":"真实商品素材标题"},"urls":{"video_url":"https://assets.test/video.mp4","cover_url":"https://assets.test/cover.jpg","voice_url":"https://assets.test/voice.mp3","image_urls":["https://assets.test/image.jpg"]},"detail":{"parent_material_id":"old"}}]}]}
            """.replace("TARGET",target));
        when(engine.get(any())).thenReturn(job);service.process(s);
        assertEquals("SUCCEEDED",s.generationStatus);assertEquals(2,s.materials.size());assertEquals("old",s.materials.getFirst().id);
        assertNull(s.materials.getLast().replacesId);assertEquals("通勤",CreationView.of(s).materials().getLast().generationDescription());
        assertNull(s.confirmedVersion);assertEquals(100,s.progress);assertEquals(1,s.generationCounts.getFirst().completed());
        int count=s.materials.size();service.process(s);assertEquals(count,s.materials.size());
        verify(notices).additionFinished(s,s.generationAdditions.getFirst());
    }
    @Test void refusesWrongTypeOrProductWithoutImporting() throws Exception {
        service.addition(new TenantId("tenant"),"plan",body("VIDEO",""));s.generationAdditions.getFirst().engineJobId="new-job";
        when(engine.get(any())).thenReturn(json.readTree("{\"job_id\":\"new-job\",\"status\":\"succeeded\",\"groups\":[{\"materials\":[{\"material_id\":\"wrong\",\"version\":\"v1\",\"status\":\"succeeded\",\"material_type\":\"product_card\"}]}]}"));
        service.process(s);assertEquals("FAILED",s.generationStatus);assertEquals(1,s.materials.size());verifyNoInteractions(importer);
    }
    @Test void unrelatedExistingIdCannotBeAnnouncedAsNewDelivery() throws Exception {
        service.addition(new TenantId("tenant"),"plan",body("VIDEO",""));
        var addition=s.generationAdditions.getFirst();addition.engineJobId="new-job";
        when(engine.get(any())).thenReturn(json.readTree("""
                {"job_id":"new-job","status":"succeeded","groups":[{"materials":[
                  {"material_id":"old","version":"v1","status":"succeeded","material_type":"video"}
                ]}]}
                """));
        service.process(s);
        assertEquals("FAILED",addition.status);
        assertNull(addition.materialId);
        assertEquals(1,s.materials.size());assertEquals("READY",s.materials.getFirst().status);
        verifyNoInteractions(importer);
    }
}
