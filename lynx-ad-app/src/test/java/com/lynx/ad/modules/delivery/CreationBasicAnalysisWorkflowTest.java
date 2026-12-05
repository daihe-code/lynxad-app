package com.lynx.ad.modules.delivery;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.creative.application.CreationAssetImporter;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.domain.Money;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.common.security.TenantPrincipal;
import com.lynx.ad.modules.billing.application.BillingTrialService;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.api.dto.CreationView;
import com.lynx.ad.modules.delivery.application.CreationWorkflowService;
import com.lynx.ad.modules.delivery.domain.model.*;
import com.lynx.ad.modules.delivery.domain.port.AdPlanRepository;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.delivery.infrastructure.persistence.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;

class CreationBasicAnalysisWorkflowTest {
    final ObjectMapper json=new ObjectMapper();
    final CreationStore store=mock(CreationStore.class);
    final CreationEngineClient engine=mock(CreationEngineClient.class);
    final CreationAssetImporter importer=mock(CreationAssetImporter.class);
    final CreationQianchuanGateway qc=mock(CreationQianchuanGateway.class);
    final AdPlanRepository plans=mock(AdPlanRepository.class);
    final TenantId tenant=new TenantId("tenant");
    final AtomicReference<CreationState> saved=new AtomicReference<>();
    CreationWorkflowService service;
    String id;

    @BeforeEach void setup() {
        var plan=AdPlan.draft(tenant,new AccountId("account"),new AwemeId("aweme"),new PlanName("商品投放"),
                new DeliverySetting(SmartBidType.CUSTOM,Money.ofYuan(new BigDecimal("300")),Optional.of(new RoiGoal(new BigDecimal("1.5"))),Schedule.fromNow(),AudienceJson.empty()),
                List.of(new QcProductId("123")));
        id=plan.id().value();
        var s=new CreationState();s.planId=id;s.tenantId="tenant";s.userId="user";s.accountId="account";s.awemeId="aweme";s.name="商品投放";
        s.products.add(ProductBasicAnalysisTest.valid("123"));s.enginePlanId="task";
        s.budget=new BigDecimal("300");s.roi2Goal=new BigDecimal("1.5");
        saved.set(s);
        when(plans.findById(tenant,new PlanId(id))).thenReturn(Optional.of(plan));
        when(store.get("tenant",id)).thenAnswer(call->copy(saved.get()));
        when(store.mutate(eq("tenant"),eq(id),any(),any())).thenAnswer(call->{
            var current=copy(saved.get());Integer expected=call.getArgument(2);
            if(expected!=null&&expected!=current.revision)throw new BizException(1404,"草稿已更新");
            Consumer<CreationState> change=call.getArgument(3);change.accept(current);saved.set(current);return copy(current);
        });
        when(qc.refreshPrices(eq(tenant),eq("account"),eq("aweme"),anyList())).thenAnswer(call->call.getArgument(3));
        service=new CreationWorkflowService(store,plans,mock(AdPlanCreativeBindingStore.class),qc,engine,json,importer,null,null,null,
                mock(BillingTrialService.class),mock(PlatformTransactionManager.class));
    }
    CreationState copy(CreationState state) { return json.convertValue(state,CreationState.class); }
    CreationWorkflowService.Goal goal() { return new CreationWorkflowService.Goal(saved.get().revision,"已填写目标","CUSTOM",new BigDecimal("600"),new BigDecimal("2.25"),"FROM_NOW",null,null); }
    void queueAnalysis() { service.analyze(tenant,id,new CreationWorkflowService.Analysis(saved.get().revision,false)); }
    @Test void firstSelectionPersistsDirectModeWhileOlderDraftsDefaultToLegacy() throws Exception {
        var ids=List.of("123","456");
        when(qc.selected(tenant,"account","aweme",ids))
                .thenReturn(ids.stream().map(ProductBasicAnalysisTest::valid).toList());
        TenantContext.set(new TenantPrincipal(new UserId("user"),Optional.of(tenant),Optional.empty(),SysRole.USER));
        try {
            var draft=service.select(tenant,new CreationWorkflowService.Selection(null,null,"account","aweme",ids));
            var reloaded=json.readValue(json.writeValueAsString(draft),CreationState.class);
            verify(store).insert(draft);
            assertTrue(CreationView.of(reloaded).skipProductAnalysis());
            assertFalse(CreationView.of(json.readValue("{}",CreationState.class)).skipProductAnalysis());
            assertEquals(ids,reloaded.products.stream().map(CreationState.Product::qcProductId).toList());
            assertEquals("NONE",reloaded.analysisStatus);
            assertNull(reloaded.enginePlanId);
            verifyNoInteractions(engine);
        } finally {
            TenantContext.clear();
        }
    }

    @Test void directDraftCanEnterGoalButCannotQueueOrChargeForProductAnalysis() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        saved.get().skipProductAnalysis=true;
        saved.get().enginePlanId=null;
        saved.get().budget=null;
        saved.get().roi2Goal=null;

        assertThrows(BizException.class,this::queueAnalysis);
        var goalStep=service.step(tenant,id,new CreationWorkflowService.Step(saved.get().revision,2));
        assertEquals(2,goalStep.step);
        assertEquals("NONE",goalStep.analysisStatus);
        assertTrue(goalStep.analysisConfirmation==null||goalStep.analysisConfirmation.isNull());
        assertNull(goalStep.analysisChargeKey);
        verifyNoInteractions(engine,charges);
    }

    @ParameterizedTest @ValueSource(strings={"QUEUED","SUBMITTING","RUNNING","IMPORTING","REVISING","UNCERTAIN"})
    void generatingDraftsAndPublishedEditDraftsRejectSelectionAtTheSaveBoundary(String status) throws Exception {
        when(qc.selected(tenant,"account","aweme",List.of("456"))).thenReturn(List.of(ProductBasicAnalysisTest.valid("456")));
        for(boolean published:List.of(false,true)) {
            saved.get().generationStatus=status;saved.get().engineJobId="active-job";
            if(published){saved.get().publishedEdit=new CreationState.PublishedEdit();saved.get().publishedEdit.status="DRAFT";}
            String before=json.writeValueAsString(saved.get());
            var error=assertThrows(BizException.class,()->service.select(tenant,new CreationWorkflowService.Selection(id,saved.get().revision,"account","aweme",List.of("456"))));
            assertEquals(1403,error.code());assertTrue(CreationView.of(saved.get()).productSelectionLocked());
            assertEquals(before,json.writeValueAsString(saved.get()));
        }
        verify(plans,never()).save(any());verifyNoInteractions(engine);
    }

    @Test void noGenerationChoiceSurvivesReloadWithoutStartingEngineOrInvalidatingMaterials() throws Exception {
        saved.get().step=3;saved.get().confirmedVersion=saved.get().packageVersion;
        var result=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of()));
        var reloaded=json.readValue(json.writeValueAsString(result),CreationState.class);
        assertEquals(List.of(),CreationView.of(reloaded).generationSelection());
        assertEquals("NONE",reloaded.generationStatus);assertEquals(3,reloaded.step);
        assertEquals(2,reloaded.revision);assertEquals(1,reloaded.packageVersion);assertEquals(1,reloaded.confirmedVersion);
        verifyNoInteractions(engine);
    }

    @Test void generationChoiceRetainsSelectedProductsAndStillQueuesOnlyThoseProducts() {
        var result=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123")));
        assertEquals(List.of("123"),result.generationSelection);
        assertEquals(List.of("123"),result.generationProductIds);assertEquals("QUEUED",result.generationStatus);
        assertEquals(List.of("123"),CreationView.of(copy(result)).generationSelection());
        assertEquals(new CreationState.BatchGenerationCounts(1,1,1,1),CreationView.of(copy(result)).generationRequestedCounts());
    }

    @Test void invalidGenerationChoiceCannotBeSaved() {
        assertThrows(BizException.class,()->service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("unknown"))));
        assertNull(saved.get().generationSelection);assertEquals("NONE",saved.get().generationStatus);
        assertThrows(BizException.class,()->service.generate(tenant,id,new CreationWorkflowService.Generate(1,null)));
    }

    @Test void changedGoalRetainsVisitedMaterialsProgressAcrossReloadAndNavigation() throws Exception {
        saved.get().step=2;saved.get().reachedStep=3;
        var updated=service.goal(tenant,id,goal());
        assertEquals(3,CreationView.of(updated).reachedStep());
        saved.set(json.readValue(json.writeValueAsString(updated),CreationState.class));
        service.step(tenant,id,new CreationWorkflowService.Step(updated.revision,2));
        assertEquals(3,CreationView.of(saved.get()).reachedStep());
        service.step(tenant,id,new CreationWorkflowService.Step(saved.get().revision,3));
        assertEquals(3,CreationView.of(saved.get()).reachedStep());
    }

    @Test void switchingBidModesAndBackDoesNotResetProgressOrRegenerateMaterials() {
        saved.get().step=2;saved.get().reachedStep=3;
        for(int i=0;i<2;i++) {
            var volume=service.goal(tenant,id,new CreationWorkflowService.Goal(saved.get().revision,"商品投放","CONSERVATIVE",new BigDecimal("50"),null,"FROM_NOW",null,null));
            assertEquals(3,CreationView.of(volume).reachedStep());
            service.step(tenant,id,new CreationWorkflowService.Step(volume.revision,2));
            var cost=service.goal(tenant,id,new CreationWorkflowService.Goal(saved.get().revision,"商品投放","CUSTOM",new BigDecimal("5000"),new BigDecimal("4.91"),"FROM_NOW",null,null));
            assertEquals(3,CreationView.of(cost).reachedStep());
            assertEquals(new BigDecimal("5000"),cost.budget);assertEquals(new BigDecimal("4.91"),cost.roi2Goal);
            assertEquals(1,cost.packageVersion);
        }
        verifyNoInteractions(engine);
    }

    @Test void savingFirstGoalDoesNotPreMarkAnUnvisitedMaterialsStep() {
        saved.get().step=2;saved.get().reachedStep=2;
        var updated=service.goal(tenant,id,goal());
        assertEquals(2,CreationView.of(updated).reachedStep());
        service.step(tenant,id,new CreationWorkflowService.Step(updated.revision,3));
        assertEquals(3,CreationView.of(saved.get()).reachedStep());
    }

    @Test void renamingOrReformattingTheSameGoalDoesNotInvalidateLaterProgress() {
        saved.get().step=2;saved.get().reachedStep=3;
        var updated=service.goal(tenant,id,new CreationWorkflowService.Goal(1,"仅修改计划名称","CUSTOM",new BigDecimal("300.00"),new BigDecimal("1.500"),"FROM_NOW",null,null));
        assertEquals(3,CreationView.of(updated).reachedStep());
    }

    @ParameterizedTest @ValueSource(strings={"QUEUED","RUNNING","FAILED","NONE"})
    void goalEditingDoesNotRequireEngineAvailabilityOrAiSuccess(String aiStatus) {
        saved.get().analysisStatus=aiStatus;saved.get().enginePlanId=null;
        var result=service.goal(tenant,id,goal());
        assertEquals(new BigDecimal("600"),result.budget);assertEquals(new BigDecimal("2.25"),result.roi2Goal);
        assertEquals("已填写目标",result.name);assertEquals(3,result.step);assertTrue(result.basicAnalysis.canContinue());
        verifyNoInteractions(engine);
    }
    @Test void analysisFailureKeepsBasicChecksAndAllowsNextStep() {
        queueAnalysis();
        when(engine.post(anyString(),any())).thenThrow(new BizException(8003,"引擎连接失败"));
        service.process(copy(saved.get()));
        assertEquals("FAILED",saved.get().analysisStatus);
        assertTrue(CreationView.of(saved.get()).basicAnalysis().canContinue());
        service.step(tenant,id,new CreationWorkflowService.Step(saved.get().revision,2));
        assertEquals(2,saved.get().step);
    }
    @Test void basicErrorsStillBlockTargetsEvenAfterAiSuccess() {
        saved.get().analysisStatus="SUCCEEDED";
        saved.get().products=List.of(new CreationState.Product("123","123","不可投商品",null,null,null,null,10L,List.of(),List.of("审核中")));
        assertThrows(BizException.class,()->service.goal(tenant,id,goal()));
        assertThrows(BizException.class,()->service.step(tenant,id,new CreationWorkflowService.Step(1,2)));
        verifyNoInteractions(engine);assertEquals(1,saved.get().step);
    }
    @Test void keepCurrentCombinationPersistsAndRepeatedConfirmationDoesNotChangeRevision() {
        var result=service.keepProductGroup(tenant,id,new CreationWorkflowService.Version(saved.get().revision));
        assertEquals("KEEP_CURRENT",result.groupingDecision);
        assertEquals("KEEP_CURRENT",CreationView.of(copy(saved.get())).groupingDecision());
        int revision=result.revision;
        assertEquals(revision,service.keepProductGroup(tenant,id,new CreationWorkflowService.Version(revision)).revision);
        assertThrows(BizException.class,()->service.keepProductGroup(tenant,id,new CreationWorkflowService.Version(revision-1)));
        verifyNoInteractions(engine);
    }
    @Test void changedProductFactsInvalidateThePreviousCombinationConfirmation() {
        saved.get().groupingDecision="KEEP_CURRENT";saved.get().reachedStep=3;
        var product=saved.get().products.getFirst();
        var changed=new CreationState.Product(product.productId(),product.qcProductId(),product.name(),new BigDecimal("600"),
                product.userPrice(),product.imageUrl(),product.category(),product.stock(),product.tags(),product.unavailableReasons());
        when(qc.refreshPrices(eq(tenant),eq("account"),eq("aweme"),anyList())).thenReturn(List.of(changed));
        queueAnalysis();
        assertNull(saved.get().groupingDecision);assertEquals("QUEUED",saved.get().analysisStatus);
        assertEquals(3,saved.get().reachedStep());
        verifyNoInteractions(engine);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void selectionChangesKeepVisitedStepsButInvalidateGoalsAndAnalysis(boolean changed) {
        saved.get().reachedStep=3;
        var selected=changed?ProductBasicAnalysisTest.valid("456"):saved.get().products.getFirst();
        when(qc.selected(eq(tenant),eq("account"),eq("aweme"),anyList())).thenReturn(List.of(selected));
        var updated=service.select(tenant,new CreationWorkflowService.Selection(id,1,"account","aweme",List.of(selected.qcProductId())));
        assertEquals(3,updated.reachedStep());
        if(changed){
            assertNull(updated.budget);assertTrue(updated.analysisConfirmation==null||updated.analysisConfirmation.isNull());
            assertThrows(BizException.class,()->service.step(tenant,id,new CreationWorkflowService.Step(updated.revision,3)));
        }
    }
    @ParameterizedTest @ValueSource(strings={"ValueError","ValidationError","JSONDecodeError","TimeoutError","ModelRequestError"})
    void modelFallbackIsFailedEvenWhenTheEngineRequestReturnedSuccessfully(String error) {
        queueAnalysis();
        when(engine.post(eq("/api/v1/capabilities/perception/products/analyze"),any())).thenAnswer(call->{
            Map<String,Object> body=call.getArgument(1);
            var response=json.createObjectNode();response.set("product_set",json.createObjectNode());
            response.set("selection_analysis",json.createObjectNode().put("analysis_id",body.get("analysis_id").toString()).put("input_version",body.get("input_version").toString()));
            response.set("processing",json.createObjectNode().put("inference_error",error));return response;
        });
        service.process(copy(saved.get()));
        assertEquals("FAILED",saved.get().analysisStatus);assertNotNull(saved.get().analysis);
        assertTrue(saved.get().analysisError.contains("尚未生成有效结果"));
        assertTrue(CreationView.of(saved.get()).basicAnalysis().canContinue());
        service.step(tenant,id,new CreationWorkflowService.Step(saved.get().revision,2));
        assertTrue(saved.get().analysisConfirmation==null||saved.get().analysisConfirmation.isNull());
    }
    @ParameterizedTest
    @ValueSource(strings = {"new", "cached", "failed"})
    void chargesOnlyFreshSuccessfulAnalysis(String result) throws Exception {
        var charges = mock(GenerationCharges.class);
        service.generationCharges(charges);
        queueAnalysis();
        var key = saved.get().analysisChargeKey;
        var request = saved.get().analysisRequestId;
        var fingerprint = com.lynx.ad.modules.delivery.domain.service.ProductBasicAnalysisService.fingerprint(saved.get().products);
        var response = json.createObjectNode();
        response.putObject("product_set");
        response.putObject("selection_analysis").put("analysis_id", request).put("input_version", fingerprint);
        response.putObject("snapshot").put("cache_hit", "cached".equals(result));
        if ("failed".equals(result)) response.putObject("processing").put("inference_error", "TimeoutError");
        when(engine.post(eq("/api/v1/capabilities/perception/products/analyze"), any())).thenReturn(response);
        service.process(copy(saved.get()));
        verify(charges).hold("tenant", key, "account", "user", Map.of(WorkspacePricing.PRODUCT_ANALYSIS, 1));
        if ("new".equals(result)) {
            verify(charges).finishAll("tenant", key);
            queueAnalysis();
            verify(engine, times(1)).post(eq("/api/v1/capabilities/perception/products/analyze"), any());
            verify(charges, times(1)).hold(anyString(), anyString(), anyString(), anyString(), anyMap());
        } else {
            verify(charges).finish("tenant", key, Map.of());
        }
        assertNull(saved.get().analysisChargeKey);
    }

    @Test void retryDuringAnActiveAnalysisKeepsItsDurableRequestIdentity() {
        queueAnalysis();String request=saved.get().analysisRequestId;int revision=saved.get().revision;
        service.analyze(tenant,id,new CreationWorkflowService.Analysis(revision,true));
        assertEquals(request,saved.get().analysisRequestId);assertEquals(revision,saved.get().revision);
        verifyNoInteractions(engine);
    }
    @Test void completedAnalysisDoesNotOverwriteGoalsEditedDuringTheRequest() {
        queueAnalysis();
        when(engine.post(eq("/api/v1/capabilities/perception/products/analyze"),any())).thenAnswer(call->{
            service.goal(tenant,id,goal());
            return json.readTree("{\"product_set\":{\"product_count\":1},\"dimensions\":{}}");
        });
        service.process(copy(saved.get()));
        assertEquals("SUCCEEDED",saved.get().analysisStatus);assertEquals(3,saved.get().revision);
        assertEquals("已填写目标",saved.get().name);assertEquals(new BigDecimal("600"),saved.get().budget);
        assertEquals(new BigDecimal("2.25"),saved.get().roi2Goal);assertEquals(3,saved.get().step);
    }
    @Test void structuredAnalysisCarriesAccountIdentityCompleteFactsAndIsConfirmedWithItsInputVersion() {
        queueAnalysis();String request=saved.get().analysisRequestId;
        String fingerprint=com.lynx.ad.modules.delivery.domain.service.ProductBasicAnalysisService.fingerprint(saved.get().products);
        when(engine.post(eq("/api/v1/capabilities/perception/products/analyze"),any())).thenAnswer(call->{
            Map<String,Object> body=call.getArgument(1);
            assertEquals("account",body.get("account_id"));assertEquals(request,body.get("analysis_id"));assertEquals(fingerprint,body.get("input_version"));
            Map<?,?> product=((List<Map<?,?>>)body.get("products")).getFirst();
            assertEquals("123",product.get("id"));assertNotNull(product.get("image_url"));assertNotNull(product.get("inventory"));assertNotNull(product.get("availability"));
            var report=json.createObjectNode().put("analysis_id",request).put("input_version",fingerprint);
            report.set("handoff",json.createObjectNode().set("material",json.createArrayNode()));
            var response=json.createObjectNode();response.set("selection_analysis",report);response.set("product_set",json.createObjectNode());return response;
        });
        service.process(copy(saved.get()));
        assertEquals("SUCCEEDED",saved.get().analysisStatus);assertNull(saved.get().analysisConfirmation);
        service.step(tenant,id,new CreationWorkflowService.Step(saved.get().revision,2));
        assertEquals(request,saved.get().analysisConfirmation.path("analysis_id").asText());
        assertEquals(fingerprint,saved.get().analysisConfirmation.path("input_version").asText());
        assertTrue(saved.get().analysisConfirmation.path("selection_confirmed").asBoolean());
        assertEquals("user",saved.get().analysisConfirmation.path("user_id").asText());
    }
    @Test void wrongEngineAnalysisVersionIsRejectedWithoutLosingSelectedProducts() {
        queueAnalysis();
        var response=json.createObjectNode();response.set("selection_analysis",json.createObjectNode().put("input_version","old").put("analysis_id","other"));response.set("product_set",json.createObjectNode());
        when(engine.post(eq("/api/v1/capabilities/perception/products/analyze"),any())).thenReturn(response);
        service.process(copy(saved.get()));
        assertEquals("FAILED",saved.get().analysisStatus);assertEquals("123",saved.get().products.getFirst().qcProductId());
        assertTrue(saved.get().analysis==null||saved.get().analysis.isNull());assertTrue(saved.get().basicAnalysis.canContinue());assertTrue(saved.get().analysisError.contains("版本"));
    }
    void changeSelectionAndQueueNewAnalysis() {
        when(qc.selected(eq(tenant),eq("account"),eq("aweme"),eq(List.of("456")))).thenReturn(List.of(ProductBasicAnalysisTest.valid("456")));
        service.select(tenant,new CreationWorkflowService.Selection(id,saved.get().revision,"account","aweme",List.of("456")));
        queueAnalysis();
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void oldSuccessAndFailureCannotOverwriteNewSelectionOrNewAnalysis(boolean failed) {
        queueAnalysis();String oldRequest=saved.get().analysisRequestId;
        when(engine.post(eq("/api/v1/capabilities/perception/products/analyze"),any())).thenAnswer(call->{
            changeSelectionAndQueueNewAnalysis();
            if(failed)throw new BizException(8003,"旧请求失败");
            return json.readTree("{\"product_set\":{\"marker\":\"OLD\"}}");
        });
        service.process(copy(saved.get()));
        assertEquals("456",saved.get().products.getFirst().qcProductId());
        assertNotEquals(oldRequest,saved.get().analysisRequestId);assertEquals("QUEUED",saved.get().analysisStatus);
        assertTrue(saved.get().analysis==null||saved.get().analysis.isNull());assertNull(saved.get().analysisError);assertNull(saved.get().enginePlanId);
    }
    @Test void lateEngineRegistrationCannotAttachAnOldTaskToNewProducts() throws Exception {
        saved.get().enginePlanId=null;queueAnalysis();
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenAnswer(call->{
            changeSelectionAndQueueNewAnalysis();return json.readTree("{\"ai_plan_task_id\":\"old-task\"}");
        });
        service.process(copy(saved.get()));
        assertNull(saved.get().enginePlanId);assertEquals("QUEUED",saved.get().analysisStatus);
        verify(engine,never()).post(eq("/api/v1/capabilities/perception/products/analyze"),any());
    }
    @ParameterizedTest @ValueSource(strings={"FAILED","NONE"})
    void generationCanRegisterEngineTaskWithoutSuccessfulAnalysis(String analysisStatus) throws Exception {
        saved.get().analysisStatus=analysisStatus;saved.get().enginePlanId=null;
        saved.get().skipProductAnalysis="NONE".equals(analysisStatus);
        service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123")));
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenReturn(json.readTree("{\"ai_plan_task_id\":\"generation-task\"}"));
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.readTree("{}"));
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenReturn(json.readTree("{\"job_id\":\"job\"}"));
        service.process(copy(saved.get()));
        assertEquals("generation-task",saved.get().enginePlanId);assertEquals("RUNNING",saved.get().generationStatus);
        assertEquals("job",saved.get().engineJobId);assertEquals(analysisStatus,saved.get().analysisStatus);
        verify(engine,never()).post(eq("/api/v1/capabilities/perception/products/analyze"),any());
    }
    @Test void showcaseStyleAndProductImagesReachTheGenerationJob() throws Exception {
        var main="https://assets.test/main.jpg";
        var detail="https://assets.test/detail.jpg";
        saved.get().products=List.of(new CreationState.Product("123","123","测试商品",new BigDecimal("100"),
                null,main,"家居",10L,List.of(),List.of(),null,null,null,null,List.of(main,detail,detail),"山海道"));
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                CreationState.VideoStyle.PRODUCT_SHOWCASE));
        assertEquals(CreationState.VideoStyle.PRODUCT_SHOWCASE,CreationView.of(copy(queued)).generationVideoStyle());
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenAnswer(call->{
            var payload=json.valueToTree(call.getArgument(1));
            assertEquals("product_showcase",payload.path("constraints").path("video_strategy").asText());
            var item=payload.path("product_groups").get(0).path("products").get(0);
            assertEquals(json.valueToTree(List.of(main,detail)),item.path("image_urls"));
            assertEquals("山海道",item.path("brand_name").asText());
            return json.createObjectNode().put("job_id","job");
        });
        service.process(copy(queued));
        assertEquals("RUNNING",saved.get().generationStatus);
    }
    @Test void specifiedStyleAndQuantitiesAreReservedAndSubmitted() throws Exception {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        var counts=new CreationState.BatchGenerationCounts(5,10,10,10);
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                CreationState.VideoStyle.CREAM,counts));
        assertEquals(counts,CreationView.of(copy(queued)).generationRequestedCounts());
        verify(charges).hold(eq("tenant"),anyString(),eq("account"),eq("user"),
                eq(Map.of(WorkspacePricing.VIDEO_SECOND,150,WorkspacePricing.IMAGE_UNIT,140,"title",10)));
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenAnswer(call->{
            var payload=json.valueToTree(call.getArgument(1));
            assertEquals("user",payload.path("generation_actor").path("user_id").asText());
            assertEquals(id,payload.path("generation_actor").path("delivery_plan_id").asText());
            var constraints=payload.path("constraints");
            assertEquals("cream",constraints.path("video_visual_style").asText());
            assertEquals("product_showcase",constraints.path("video_strategy").asText());
            assertEquals(json.valueToTree(Map.of("video_count",5,"product_card_count",10,"image_count",10,"title_count",10)),
                    constraints.path("generation_counts"));
            return json.createObjectNode().put("job_id","job");
        });
        service.process(copy(queued));
        assertEquals("RUNNING",saved.get().generationStatus);
    }

    @Test void cardAndTitleBatchKeepsTheAuthenticatedEditorAndStyleAfterLeavingTheRequest() {
        TenantContext.set(new TenantPrincipal(new UserId("editor"),Optional.of(tenant),Optional.empty(),SysRole.USER));
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                CreationState.VideoStyle.RETRO,new CreationState.BatchGenerationCounts(0,1,0,1)));
        TenantContext.clear();
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenAnswer(call->{
            var payload=json.valueToTree(call.getArgument(1));
            assertEquals("editor",payload.path("generation_actor").path("user_id").asText());
            assertEquals(id,payload.path("generation_actor").path("delivery_plan_id").asText());
            assertEquals("retro",payload.path("constraints").path("video_visual_style").asText());
            return json.createObjectNode().put("job_id","job");
        });
        service.process(copy(queued));
        assertEquals("RUNNING",saved.get().generationStatus);
        when(engine.get("/api/v1/capabilities/generation/jobs/job?store_id=tenant")).thenReturn(
                json.createObjectNode().put("job_id","job").put("store_id","tenant").put("ai_plan_task_id","other-plan"));
        assertThrows(BizException.class,()->service.process(copy(saved.get())));
        assertTrue(saved.get().materials.isEmpty());
    }

    @Test void quantitiesAbovePerProductLimitsAreRejectedBeforeQueueing() {
        for(var counts:List.of(new CreationState.BatchGenerationCounts(6,1,1,1),
                new CreationState.BatchGenerationCounts(1,11,1,1),
                new CreationState.BatchGenerationCounts(1,1,11,1),
                new CreationState.BatchGenerationCounts(1,1,1,11))) {
            var error=assertThrows(BizException.class,()->service.generate(tenant,id,
                    new CreationWorkflowService.Generate(1,List.of("123"),CreationState.VideoStyle.CREAM,counts)));
            assertEquals(1503,error.code());
        }
        verify(plans,never()).save(any());
        verifyNoInteractions(engine);
    }

    private static final String JOB_ROUTE="/api/v1/capabilities/generation/jobs";
    private static final String JOB_POLL=JOB_ROUTE+"/job?store_id=tenant";
    private static final String BUDGET_ROUTE=JOB_ROUTE+"/job/render-budget";
    private static final String FILM_PLAN="a".repeat(64);

    private GenerationCharges queuePlannedBatch() throws Exception {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"plannedGenerationOverageEnabled",true);
        var counts=new CreationState.BatchGenerationCounts(2,0,0,0);
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),CreationState.VideoStyle.AUTO,counts));
        assertTrue(initial.generationPlanFirst);
        assertEquals("plan-first:"+id+":1",initial.generationAdmissionKey);
        assertNull(initial.generationChargeKey);
        verify(charges).admitPlanning("tenant",initial.generationAdmissionKey,"account","user",Map.of(WorkspacePricing.VIDEO_SECOND,30));
        verify(charges,never()).hold(anyString(),anyString(),anyString(),anyString(),anyMap());
        verify(charges,never()).holdPlanned(anyString(),anyString(),anyString(),anyString(),anyMap());
        verify(charges,never()).holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),anyString());
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq(JOB_ROUTE+"/plan-first"),any())).thenAnswer(call->{
            var constraints=json.valueToTree(call.getArgument(1)).path("constraints");
            assertEquals(60,constraints.path("planned_video_ceiling").intValue());
            assertFalse(constraints.has("reserved_video_seconds_per_item"));
            return json.createObjectNode().put("job_id","job");
        });
        service.process(copy(initial));
        assertEquals("RUNNING",saved.get().generationStatus);
        assertNull(saved.get().generationChargeKey);
        verify(charges,never()).requirePlanningAccess(anyString(),anyString(),anyString());
        verify(charges).validatePlanningScope("tenant","account","user");
        verify(engine,never()).post(eq(JOB_ROUTE),any());
        return charges;
    }

    @Test void insufficientEstimateRejectsInitialBatchBeforeQueueingOrCallingEngine() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"plannedGenerationOverageEnabled",true);
        var estimated=Map.of(WorkspacePricing.VIDEO_SECOND,30,WorkspacePricing.IMAGE_UNIT,16,"title",3);
        doThrow(new BizException(1903,"本次预计需要 2193 积分，当前可用 1800 积分，差 393 积分"))
                .when(charges).admitPlanning("tenant","plan-first:"+id+":1","account","user",estimated);
        var error=assertThrows(BizException.class,()->service.generate(tenant,id,new CreationWorkflowService.Generate(
                1,List.of("123"),CreationState.VideoStyle.AUTO,new CreationState.BatchGenerationCounts(2,2,1,3))));
        assertEquals(1903,error.code());
        assertTrue(error.getMessage().contains("差 393 积分"));
        assertNull(saved.get().generationAdmissionKey);
        assertNull(saved.get().generationChargeKey);
        assertNotEquals("QUEUED",saved.get().generationStatus);
        verify(engine,never()).post(anyString(),any());
        verify(charges,never()).holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),anyString());
    }

    @Test void rolloutSwitchOffUsesTheExistingPlanFirstFlowWithoutAdmission() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),CreationState.VideoStyle.AUTO));
        assertTrue(initial.generationPlanFirst);
        assertNull(initial.generationAdmissionKey);
        verify(charges).requirePlanningAccess("tenant","account","user");
        verify(charges,never()).admitPlanning(anyString(),anyString(),anyString(),anyString(),anyMap());
    }

    private String plannedReceipt() {
        return """
          {"job_id":"job","store_id":"tenant","ai_plan_task_id":"task","status":"awaiting_render_budget",
           "render_budget":{"plan_id":"%s","state":"pending","groups":[
             {"group_id":"group-1","titles":0,"slots":[
               {"slot_id":"video-01","type":"video","seconds":42},
               {"slot_id":"video-02","type":"video","seconds":4}]}]}}
          """.formatted(FILM_PLAN);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void plannedBatchHoldsExactSecondsOnceThenSettlesDeliveredDuration(boolean actualVideo) throws Exception {
        var charges=queuePlannedBatch();
        String chargeKey="planned:"+id+":job";
        String admission=saved.get().generationAdmissionKey;
        var quote=Map.of(WorkspacePricing.VIDEO_SECOND,46);
        when(charges.holdAdmittedPlanned("tenant",chargeKey,"account","user",quote,admission)).thenReturn(true);
        when(engine.get(JOB_POLL)).thenReturn(json.readTree(plannedReceipt()));
        when(engine.post(eq(BUDGET_ROUTE),any())).thenThrow(new BizException(8003,"回执超时"))
                .thenReturn(json.createObjectNode().put("decision","approved"));
        assertThrows(BizException.class,()->service.process(copy(saved.get())));
        assertEquals(chargeKey,saved.get().generationChargeKey);
        service.process(copy(saved.get()));
        verify(charges,times(1)).holdAdmittedPlanned("tenant",chargeKey,"account","user",quote,admission);
        verify(charges,never()).holdPlanned(anyString(),anyString(),anyString(),anyString(),anyMap());
        verify(engine,times(2)).post(BUDGET_ROUTE,Map.of(
                "store_id","tenant","ai_plan_task_id","task","plan_id",FILM_PLAN,"decision","approve"));
        assertEquals(Map.of("group-1/video-01",42,"group-1/video-02",4),saved.get().generationBudgetVideoSeconds);
        for(int i=0;i<2;i++) {
            var material=new CreationState.Material();
            material.id="video-"+i;material.type="VIDEO";material.productId="123";material.engineJobId="job";
            material.status="READY";material.durationSec=i==0?(actualVideo?63.2:40.2):3.2;
            material.actualVideoDuration=actualVideo;
            saved.get().materials.add(material);
        }
        when(charges.quote("tenant",chargeKey)).thenReturn(new GenerationCharges.Quote(null,quote,Map.of(WorkspacePricing.VIDEO_SECOND,BigDecimal.ONE)));
        when(engine.get(JOB_POLL)).thenReturn(json.readTree("{\"job_id\":\"job\",\"status\":\"succeeded\",\"groups\":[]}"));
        service.process(copy(saved.get()));
        if(actualVideo)verify(charges).finishActualVideo("tenant",chargeKey,Map.of(WorkspacePricing.VIDEO_SECOND,66));
        else verify(charges).finish("tenant",chargeKey,Map.of(WorkspacePricing.VIDEO_SECOND,43));
        verify(charges).releasePlanningAdmission("tenant",admission);
        assertNull(saved.get().generationAdmissionKey);
        assertNull(saved.get().generationChargeKey);
    }

    @Test void olderPlannedBatchesWithoutAnAdmissionKeepStrictReservation() throws Exception {
        var charges=queuePlannedBatch();
        saved.get().generationAdmissionKey=null; // Simulate an in-flight task persisted before estimate admission existed.
        when(charges.holdPlanned(anyString(),anyString(),anyString(),anyString(),anyMap())).thenThrow(new BizException(1903,"可用积分不足"));
        when(engine.get(JOB_POLL)).thenReturn(json.readTree(plannedReceipt()));
        when(engine.post(eq(BUDGET_ROUTE),any())).thenThrow(new BizException(8003,"回执超时"))
                .thenReturn(json.createObjectNode().put("decision","declined"));
        assertThrows(BizException.class,()->service.process(copy(saved.get())));
        assertNull(saved.get().generationChargeKey);
        service.process(copy(saved.get()));
        verify(charges,times(1)).holdPlanned(anyString(),anyString(),anyString(),anyString(),anyMap());
        verify(engine,times(2)).post(BUDGET_ROUTE,Map.of(
                "store_id","tenant","ai_plan_task_id","task","plan_id",FILM_PLAN,"decision","decline"));
        when(engine.get(JOB_POLL)).thenReturn(json.readTree("{\"job_id\":\"job\",\"status\":\"failed\",\"groups\":[]}"));
        service.process(copy(saved.get()));
        assertEquals("FAILED",saved.get().generationStatus);
        assertTrue(saved.get().generationMessage.contains("可用积分不足"));
        verify(charges,never()).finish(anyString(),anyString(),anyMap());
    }

    @Test void definitivePlanningDenialReleasesTheEstimateRatherThanKeepingTheBalanceBlocked() throws Exception {
        var charges=queuePlannedBatch();
        String admission=saved.get().generationAdmissionKey;
        when(charges.holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),eq(admission)))
                .thenThrow(new BizException(403,"账号授权已失效"));
        when(engine.get(JOB_POLL)).thenReturn(json.readTree(plannedReceipt()));
        when(engine.post(eq(BUDGET_ROUTE),any())).thenReturn(json.createObjectNode().put("decision","declined"));
        service.process(copy(saved.get()));
        verify(charges).releasePlanningAdmission("tenant",admission);
        assertNull(saved.get().generationAdmissionKey);
        verify(engine).post(BUDGET_ROUTE,Map.of("store_id","tenant","ai_plan_task_id","task","plan_id",FILM_PLAN,"decision","decline"));
    }

    @ParameterizedTest @ValueSource(strings={"other-tenant","other-task","duplicate-slot","seconds-over-cap","non-integral","non-selected-group"})
    void invalidOrForeignPlanCannotReserveOrApprove(String invalid) throws Exception {
        var charges=queuePlannedBatch();
        String value=plannedReceipt();
        value=switch(invalid) {
            case "other-tenant" -> value.replace("\"tenant\"","\"foreign\"");
            case "other-task" -> value.replace("\"task\"","\"other\"");
            case "duplicate-slot" -> value.replace("video-02","video-01");
            case "seconds-over-cap" -> value.replace("42","61");
            case "non-integral" -> value.replace("42","42.5");
            default -> value.replace("group-1","group-2");
        };
        when(engine.get(JOB_POLL)).thenReturn(json.readTree(value));
        assertThrows(BizException.class,()->service.process(copy(saved.get())));
        verify(charges,never()).holdPlanned(anyString(),anyString(),anyString(),anyString(),anyMap());
        verify(charges,never()).holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),anyString());
        verify(engine,never()).post(eq(BUDGET_ROUTE),any());
    }

    @Test void titleOnlyBatchAppendsAndSettlesOnlyNewTitles() throws Exception {
        var counts=new CreationState.BatchGenerationCounts(0,0,0,1);
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(charges.hold(eq("tenant"),anyString(),eq("account"),eq("user"),eq(Map.of("title",1)))).thenReturn(true);
        when(charges.quote(eq("tenant"),anyString())).thenReturn(new GenerationCharges.Quote(null,Map.of("title",1),Map.of("title",BigDecimal.ONE)));
        var pool=new CreationState.TitlePool();
        pool.customTitles.add("已有的有效投放标题");
        saved.get().titlePools.put("123",pool);
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                CreationState.VideoStyle.AUTO,counts));
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenReturn(json.createObjectNode().put("job_id","job"));
        service.process(copy(queued));
        when(engine.get("/api/v1/capabilities/generation/jobs/job?store_id=tenant")).thenReturn(json.readTree("""
                {"job_id":"job","status":"succeeded","groups":[{"group_id":"group-1",
                    "expected":{"videos":0,"product_cards":0,"image_texts":0,"titles":1},"materials":[],
                    "titles":["已有的有效投放标题","新生成的有效投放标题"]}]}
                """));
        when(importer.ingest(eq(tenant),eq(new UserId("user")),anyString(),
                eq("已有的有效投放标题\n新生成的有效投放标题"),eq("TEXT"),isNull(),eq(false))).thenReturn("text-asset");
        service.process(copy(saved.get()));
        service.process(copy(saved.get()));
        assertEquals("SUCCEEDED",saved.get().generationStatus);
        assertEquals(List.of("已有的有效投放标题","新生成的有效投放标题"),saved.get().titlePools.get("123").customTitles);
        assertEquals(List.of("新生成的有效投放标题"),saved.get().titlePools.get("123").customGeneratedTitles);
        assertTrue(saved.get().materials.isEmpty());
        verify(importer,never()).ingestGeneratedBatchTitles(any(),any(),anyString(),anyString());
        verify(charges).finish(eq("tenant"),anyString(),eq(Map.of("title",1)));
    }

    @ParameterizedTest @ValueSource(ints={0,2,12})
    void automaticBatchHasNoTitleQuotaAndSettlesTheImportedTitles(int generated) throws Exception {
        var request=json.readValue("""
                {"revision":1,"productIds":["123"],"counts":{"videos":0,"productCards":1,"carousels":0}}
                """,CreationWorkflowService.Generate.class);
        assertTrue(request.counts().automaticTitles());
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        var reserve=Map.of(WorkspacePricing.IMAGE_UNIT,2,"title",30);
        when(charges.hold(eq("tenant"),anyString(),eq("account"),eq("user"),eq(reserve))).thenReturn(true);
        when(charges.quote(eq("tenant"),anyString())).thenReturn(new GenerationCharges.Quote(null,reserve,Map.of("title",BigDecimal.ONE)));
        var queued=service.generate(tenant,id,request);
        assertTrue(CreationView.of(copy(queued)).generationRequestedCounts().automaticTitles());
        assertTrue(queued.generationCounts.stream().noneMatch(c->"TITLE".equals(c.type())));
        verify(charges).hold(eq("tenant"),anyString(),eq("account"),eq("user"),eq(reserve));
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq(JOB_ROUTE),any())).thenAnswer(call->{
            var constraints=json.valueToTree(call.getArgument(1)).path("constraints");
            assertTrue(constraints.path("automatic_product_titles").asBoolean());
            assertEquals(0,constraints.path("generation_counts").path("title_count").asInt(-1));
            return json.createObjectNode().put("job_id","job");
        });
        service.process(copy(queued));
        var ready=new CreationState.Material();ready.id="new-card";ready.productId="123";ready.type="IMAGE";
        ready.status="READY";ready.engineJobId="job";ready.titles.add("商品卡专用投放标题测试");
        saved.get().materials.add(ready);
        var job=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("""
                {"job_id":"job","status":"succeeded","groups":[{"group_id":"group-1",
                 "expected":{"videos":0,"product_cards":1,"image_texts":0,"titles":0},
                 "materials":[{"material_id":"new-card","version":"v1","status":"succeeded","material_type":"product_card"}]}]}
                """);
        var group=(com.fasterxml.jackson.databind.node.ObjectNode)job.path("groups").get(0);
        var titles=group.putArray("titles");
        for(int n=0;n<generated;n++)titles.add("训练篮球商品的亮点介绍及使用场景"+n);
        when(engine.get(JOB_POLL)).thenReturn(job);
        if(generated>0)when(importer.ingestGeneratedBatchTitles(eq(tenant),eq(new UserId("user")),anyString(),anyString())).thenReturn("auto-titles");
        service.process(copy(saved.get()));
        assertEquals("SUCCEEDED",saved.get().generationStatus);
        assertTrue(saved.get().generationIssues.isEmpty());
        assertEquals(generated,saved.get().generationImportedTitles.getOrDefault("123",0));
        verify(charges).finish(eq("tenant"),anyString(),argThat(usage->Integer.valueOf(generated).equals(usage.get("title"))));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void automaticBatchImportsMuseCardTitlesToTheirOwnPool(boolean manualCardTitle) throws Exception {
        var existing=new CreationState.TitlePool();
        if(manualCardTitle) {
            existing.cardTextAssetId="manual-card-asset";
            existing.cardTitles.add("训练篮球的已有手写商品卡标题");
            saved.get().titlePools.put("123",existing);
        }
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),CreationState.VideoStyle.AUTO,
                new CreationState.BatchGenerationCounts(0,1,0,null)));
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq(JOB_ROUTE),any())).thenReturn(json.createObjectNode().put("job_id","job"));
        service.process(queued);
        var card=new CreationState.Material();card.id="card";card.productId="123";card.engineJobId="job";card.type="IMAGE";
        card.status="READY";card.titles.add("图片附带的商品名称当作标题");saved.get().materials.add(card);
        when(engine.get(JOB_POLL)).thenReturn(json.readTree("""
                {"job_id":"job","status":"succeeded","groups":[{"group_id":"group-1",
                 "expected":{"videos":0,"product_cards":1,"image_texts":0,"titles":0},
                 "materials":[{"material_id":"card","version":"v1","status":"succeeded","material_type":"product_card"}],
                 "titles":["训练篮球先从场上传接球开始","挑训练篮球先看手掌能否握稳"],
                 "card_titles":["挑训练篮球先看手掌能否握稳","室内外球场训练用篮球","室内外球场训练用篮球","短",1]}]}
                """));
        when(importer.ingestGeneratedBatchTitles(eq(tenant),eq(new UserId("user")),contains(":batch-titles:"),anyString())).thenReturn("custom-asset");
        when(importer.ingestGeneratedBatchTitles(eq(tenant),eq(new UserId("user")),contains(":batch-card-titles:"),anyString())).thenReturn("pure-card-asset");
        when(importer.ingest(eq(tenant),eq(new UserId("user")),contains(":batch-card-titles:"),anyString(),eq("TEXT"),isNull(),eq(false))).thenReturn("mixed-card-asset");
        service.process(copy(saved.get()));
        service.process(copy(saved.get()));
        var pool=saved.get().titlePools.get("123");
        assertEquals(List.of("训练篮球先从场上传接球开始"),pool.customTitles);
        assertEquals(List.of("挑训练篮球先看手掌能否握稳","室内外球场训练用篮球"),pool.cardGeneratedTitles);
        assertEquals(manualCardTitle?List.of("训练篮球的已有手写商品卡标题","挑训练篮球先看手掌能否握稳","室内外球场训练用篮球")
                :pool.cardGeneratedTitles,pool.cardTitles);
        assertEquals("custom-asset",pool.customTextAssetId);
        assertEquals(manualCardTitle?"mixed-card-asset":"pure-card-asset",pool.cardTextAssetId);
        assertEquals(3,saved.get().generationImportedTitles.get("123"));
        assertEquals("SUCCEEDED",saved.get().generationStatus);
        verify(importer,times(1)).ingestGeneratedBatchTitles(eq(tenant),eq(new UserId("user")),contains(":batch-titles:"),anyString());
    }

    @Test void pureNewTitleBatchUsesScopedGeneratedTitleReviewAndNeverTheUploadedTextPath() throws Exception {
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                CreationState.VideoStyle.AUTO,new CreationState.BatchGenerationCounts(0,0,0,2)));
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.createObjectNode());
        when(engine.post(eq(JOB_ROUTE),any())).thenReturn(json.createObjectNode().put("job_id","title-job"));
        when(engine.get(JOB_ROUTE+"/title-job?store_id=tenant")).thenReturn(json.readTree("""
                {"job_id":"title-job","status":"succeeded","groups":[{"group_id":"group-1",
                  "expected":{"videos":0,"product_cards":0,"image_texts":0,"titles":2},"materials":[],
                  "titles":["训练篮球先从场上随手传接开始","训练篮球适合放学后和同伴练习运球"]}]}
                """));
        String copy="训练篮球先从场上随手传接开始\n训练篮球适合放学后和同伴练习运球";
        when(importer.ingestGeneratedBatchTitles(eq(tenant),eq(new UserId("user")),contains(":batch-titles:title-job:123:"),eq(copy)))
                .thenReturn("generated-titles");
        service.process(queued);
        service.process(copy(saved.get()));
        assertEquals("generated-titles",saved.get().titlePools.get("123").customTextAssetId);
        verify(importer).ingestGeneratedBatchTitles(eq(tenant),eq(new UserId("user")),contains(":batch-titles:title-job:123:"),eq(copy));
        verify(importer,never()).ingest(any(),any(),anyString(),anyString(),anyString(),any(),anyBoolean());
    }

    @Test void registrationFailureDoesNotPretendThatMediaSubmissionIsUncertain() {
        saved.get().enginePlanId=null;service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123")));
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenThrow(new BizException(8003,"初始化超时"));
        service.process(copy(saved.get()));
        assertEquals("FAILED",saved.get().generationStatus);assertTrue(saved.get().generationMessage.contains("尚未提交"));
        verify(engine,never()).post(eq("/api/v1/capabilities/generation/jobs"),any());
    }
    @Test void explicitGenerationTakesPriorityOverQueuedAdvisoryAnalysis() throws Exception {
        queueAnalysis();service.generate(tenant,id,new CreationWorkflowService.Generate(saved.get().revision,List.of("123")));
        when(engine.post(eq("/api/v1/capabilities/perception/products/recommend-groups"),any())).thenReturn(json.readTree("{}"));
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenReturn(json.readTree("{\"job_id\":\"job\"}"));
        service.process(copy(saved.get()));
        assertEquals("RUNNING",saved.get().generationStatus);assertEquals("QUEUED",saved.get().analysisStatus);
        verify(engine,never()).post(eq("/api/v1/capabilities/perception/products/analyze"),any());
    }
    @Test void aPriceRefreshStartsANewAnalysisInsteadOfKeepingAnObsoleteRunningRequest() {
        queueAnalysis();String request=saved.get().analysisRequestId;
        var p=ProductBasicAnalysisTest.valid("123");
        var changed=new CreationState.Product(p.productId(),p.qcProductId(),p.name(),new BigDecimal("599"),null,p.imageUrl(),p.category(),p.stock(),p.tags(),p.unavailableReasons());
        when(qc.refreshPrices(eq(tenant),eq("account"),eq("aweme"),anyList())).thenReturn(List.of(changed));
        service.analyze(tenant,id,new CreationWorkflowService.Analysis(saved.get().revision,false));
        assertNotEquals(request,saved.get().analysisRequestId);assertEquals("QUEUED",saved.get().analysisStatus);
        assertEquals(new BigDecimal("599"),saved.get().products.getFirst().price());
    }
    @Test void addingOneFormatAlsoRegistersTheEngineWithoutRequiringAiAnalysis() throws Exception {
        saved.get().enginePlanId=null;saved.get().analysisStatus="FAILED";
        service.addition(tenant,id,new CreationWorkflowService.Addition(1,"123","IMAGE","通勤场景","one-card"));
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenReturn(json.readTree("{\"ai_plan_task_id\":\"registered\"}"));
        when(engine.post(eq("/api/v1/capabilities/generation/materials/additions"),any())).thenReturn(json.readTree("{\"request_id\":\"one-card\",\"product_id\":\"123\",\"target\":\"product_card\",\"ai_plan_task_id\":\"registered\",\"job_id\":\"one-job\"}"));
        service.process(copy(saved.get()));
        assertEquals("registered",saved.get().enginePlanId);assertEquals("RUNNING",saved.get().generationStatus);
        assertEquals("registered",saved.get().generationAdditions.getFirst().engineRequest.path("ai_plan_task_id").asText());
        assertEquals("one-job",saved.get().generationAdditions.getFirst().engineJobId);
        verify(engine,never()).post(eq("/api/v1/capabilities/perception/products/analyze"),any());
    }
}
