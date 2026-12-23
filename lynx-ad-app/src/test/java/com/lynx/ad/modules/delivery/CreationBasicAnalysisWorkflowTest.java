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
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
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
        service=new CreationWorkflowService(store,plans,mock(AdPlanCreativeBindingStore.class),qc,engine,json,importer,
                mock(com.lynx.ad.modules.creative.application.AssetUploadService.class),null,null,
                mock(BillingTrialService.class),mock(PlatformTransactionManager.class));
    }
    CreationState copy(CreationState state) { return json.convertValue(state,CreationState.class); }
    CreationWorkflowService.Goal goal() { return new CreationWorkflowService.Goal(saved.get().revision,"已填写目标","CUSTOM",new BigDecimal("600"),new BigDecimal("2.25"),"FROM_NOW",null,null); }
    void queueAnalysis() { service.analyze(tenant,id,new CreationWorkflowService.Analysis(saved.get().revision,false)); }
    @Test void newAndLegacyDraftsBothExposeDirectSelection() throws Exception {
        var ids=List.of("123","456");
        when(qc.selected(tenant,"account","aweme",ids))
                .thenReturn(ids.stream().map(ProductBasicAnalysisTest::valid).toList());
        TenantContext.set(new TenantPrincipal(new UserId("user"),Optional.of(tenant),Optional.empty(),SysRole.USER));
        try {
            var draft=service.select(tenant,new CreationWorkflowService.Selection(null,null,"account","aweme",ids));
            var reloaded=json.readValue(json.writeValueAsString(draft),CreationState.class);
            verify(store).insert(draft);
            assertTrue(CreationView.of(reloaded).skipProductAnalysis());
            assertTrue(CreationView.of(json.readValue("{}",CreationState.class)).skipProductAnalysis());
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
    @Test void retiringLegacyAnalysisReleasesItsHoldAndAllowsNextStep() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        saved.get().analysisStatus="QUEUED";
        saved.get().analysisChargeKey="analysis:previous";
        service.process(copy(saved.get()));
        verify(charges).finish("tenant","analysis:previous",Map.of());
        verifyNoMoreInteractions(charges);
        verifyNoInteractions(engine);
        assertEquals("CANCELLED",saved.get().analysisStatus);
        assertNull(saved.get().analysisChargeKey);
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
        assertNull(CreationView.of(copy(saved.get())).groupingDecision());
        int revision=result.revision;
        assertEquals(revision,service.keepProductGroup(tenant,id,new CreationWorkflowService.Version(revision)).revision);
        assertThrows(BizException.class,()->service.keepProductGroup(tenant,id,new CreationWorkflowService.Version(revision-1)));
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
    @Test void legacyReportsAreNotExposedAndCannotBeRequestedAgain() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        saved.get().analysisStatus="SUCCEEDED";
        saved.get().analysis=json.createObjectNode().put("legacy_report","internal");
        assertThrows(BizException.class,this::queueAnalysis);
        var view=CreationView.of(saved.get());
        assertEquals("NONE",view.analysisStatus());
        assertTrue(view.skipProductAnalysis());
        assertNull(view.analysis());
        verifyNoInteractions(charges,engine);
    }
    @ParameterizedTest @ValueSource(strings={"FAILED","NONE"})
    void generationCanRegisterEngineTaskWithoutSuccessfulAnalysis(String analysisStatus) throws Exception {
        saved.get().analysisStatus=analysisStatus;saved.get().enginePlanId=null;
        saved.get().skipProductAnalysis="NONE".equals(analysisStatus);
        service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123")));
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenReturn(json.readTree("{\"ai_plan_task_id\":\"generation-task\"}"));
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
        var counts=new CreationState.BatchGenerationCounts(5,5,5,10);
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                CreationState.VideoStyle.CREAM,counts));
        assertEquals(counts,CreationView.of(copy(queued)).generationRequestedCounts());
        verify(charges).beginDelivery(eq("tenant"),anyString(),eq("account"),eq("user"),
                eq(Map.of("video_ceiling_second",150,"narration",300,WorkspacePricing.IMAGE_UNIT,70,"title",10)));
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenAnswer(call->{
            var payload=json.valueToTree(call.getArgument(1));
            assertEquals("user",payload.path("generation_actor").path("user_id").asText());
            assertEquals(id,payload.path("generation_actor").path("delivery_plan_id").asText());
            var constraints=payload.path("constraints");
            assertEquals("cream",constraints.path("video_visual_style").asText());
            assertEquals("product_showcase",constraints.path("video_strategy").asText());
            assertEquals(json.valueToTree(Map.of("video_count",5,"product_card_count",5,"image_count",5,"title_count",10)),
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
                new CreationState.BatchGenerationCounts(1,6,1,null),
                new CreationState.BatchGenerationCounts(1,1,6,null),
                new CreationState.BatchGenerationCounts(1,1,1,11))) {
            var error=assertThrows(BizException.class,()->service.generate(tenant,id,
                    new CreationWorkflowService.Generate(1,List.of("123"),CreationState.VideoStyle.CREAM,counts)));
            assertEquals(1503,error.code());
        }
        verify(plans,never()).save(any());
        verifyNoInteractions(engine);
    }

    private static final String JOB_ROUTE="/api/v1/capabilities/generation/jobs";
    private static final String GROUP_ROUTE="/api/v1/capabilities/perception/products/recommend-groups";
    private static final String PLAN_ROUTE="/api/v1/plan-tasks/task";

    @Test void directBatchDispatchesSevenAssetsOnceWithoutGrouping(){
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        var snapshot=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                null,new CreationState.BatchGenerationCounts(2,2,3,null)));
        when(engine.post(eq(JOB_ROUTE+"/plan-first"),any())).thenAnswer(call->{
            var constraints=json.valueToTree(call.getArgument(1)).path("constraints");
            assertFalse(constraints.has("video_visual_style"));
            var counts=constraints.path("generation_counts");
            assertEquals(2,counts.path("video_count").intValue());
            assertEquals(2,counts.path("product_card_count").intValue());
            assertEquals(3,counts.path("image_count").intValue());
            assertTrue(constraints.path("automatic_product_titles").asBoolean());
            assertEquals("SUBMITTING",saved.get().generationStatus);
            return json.createObjectNode().put("job_id","job");
        });
        service.process(snapshot);
        service.process(snapshot);
        assertEquals("RUNNING",saved.get().generationStatus);
        assertEquals("job",saved.get().engineJobId);
        verify(engine,never()).post(eq(GROUP_ROUTE),any());
        verify(engine,never()).findForCheck(PLAN_ROUTE);
        verify(engine).post(eq(JOB_ROUTE+"/plan-first"),any());
        verify(charges).admitPlanning("tenant",snapshot.generationAdmissionKey,"account","user");
        verify(charges,never()).releasePlanningAdmission(anyString(),anyString());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void directBatchPreservesDraftPositionsForSelectedProducts(boolean both){
        saved.get().products.add(ProductBasicAnalysisTest.valid("456"));
        var selected=both?List.of("456","123"):List.of("456");
        var snapshot=service.generate(tenant,id,new CreationWorkflowService.Generate(1,selected));
        var tasks=new ArrayList<>(List.of("task-1","task-2"));
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenAnswer(call->
                json.createObjectNode().put("ai_plan_task_id",tasks.removeFirst()));
        when(engine.post(eq(JOB_ROUTE),any())).thenAnswer(call->{
            var body=json.valueToTree(call.getArgument(1));
            assertEquals(both?"task-"+(2-tasks.size()):"task",body.path("ai_plan_task_id").asText());
            assertEquals("tenant",body.path("store_id").asText());
            assertEquals("123",body.at("/products/0/id").asText());
            assertEquals("456",body.at("/products/1/id").asText());
            var slots=body.path("product_groups");
            assertEquals(1,slots.size());
            for(var slot:slots){
                var product=slot.at("/products/0/id").asText();
                assertTrue(selected.contains(product));
                assertEquals("123".equals(product)?"group-1":"group-2",slot.path("group_id").asText());
            }
            return json.createObjectNode().put("job_id","job");
        });
        service.process(snapshot);
        assertEquals("RUNNING",saved.get().generationStatus);
        verify(engine,never()).post(eq(GROUP_ROUTE),any());
        verify(engine,times(selected.size())).post(eq(JOB_ROUTE),any());
    }

    private GenerationCharges startTwoProducts(boolean videos) {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(videos);
        when(charges.beginDelivery(anyString(),anyString(),anyString(),anyString(),anyMap())).thenReturn(true);
        saved.get().products.add(ProductBasicAnalysisTest.valid("456"));
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123","456"),CreationState.VideoStyle.AUTO,
                new CreationState.BatchGenerationCounts(videos?1:0,videos?0:1,0,0)));
        assertTrue(initial.productRunsActive);
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenReturn(
                json.createObjectNode().put("ai_plan_task_id","task"),json.createObjectNode().put("ai_plan_task_id","other"));
        when(engine.post(eq(JOB_ROUTE+(videos?"/plan-first":"")),any())).thenReturn(
                json.createObjectNode().put("job_id","job"),json.createObjectNode().put("job_id","otherjob"));
        service.process(initial);
        assertEquals("job",saved.get().productRuns.get("123").job);
        assertEquals("otherjob",saved.get().productRuns.get("456").job);
        return charges;
    }

    @Test void closingOneLostProductDoesNotReleaseOrDeleteItsRunningSibling() {
        var charges=startTwoProducts(true);
        var root=saved.get();
        root.generationReportSubmittedAt=java.time.Instant.now().minusSeconds(900);
        var first=root.productRuns.get("123");
        var second=root.productRuns.get("456");
        assertNotEquals(first.submissionId,second.submissionId);
        first.job=null;first.status="UNCERTAIN";
        when(engine.reconcileSubmission(anyMap())).thenReturn(receipt(first.view(root,"123"),"not_submitted"));
        when(charges.releaseUnsubmittedAdmission("tenant",first.admission)).thenReturn(true);
        service.process(first.view(root,"123"));
        assertEquals("FAILED",saved.get().productRuns.get("123").status);
        assertTrue(saved.get().productRunsActive);
        assertEquals("otherjob",saved.get().productRuns.get("456").job);
        assertThrows(BizException.class,()->service.discard(tenant,id));
        verify(charges,never()).releaseUnsubmittedAdmission("tenant",second.admission);
    }

    @Test void splitPlanningReleasesFirstRenderBeforeSecondStoryboard() throws Exception {
        var charges=startTwoProducts(true);
        var key="postpaid:plan:"+id+":1:";
        for(int n=1;n<=2;n++)verify(charges).admitPlanning("tenant",key+"group-"+n,"account","user");
        when(charges.holdAdmittedPlanned("tenant","planned:"+id+":job","account","user",
                Map.of(WorkspacePricing.VIDEO_SECOND,22,"narration",22),key+"group-1")).thenReturn(true);
        when(engine.get(JOB_POLL)).thenReturn(json.readTree("""
            {"job_id":"job","store_id":"tenant","ai_plan_task_id":"task","status":"awaiting_render_budget",
             "render_budget":{"plan_id":"%s","state":"pending","groups":[{"group_id":"group-1","titles":0,
             "slots":[{"slot_id":"video-01","type":"video","seconds":22,"duration_policy":"storyboard_timeline_v2"}]}]}}
            """.formatted(FILM_PLAN)));
        when(engine.get(JOB_ROUTE+"/otherjob?store_id=tenant")).thenReturn(json.readTree("""
            {"job_id":"otherjob","status":"running","groups":[]}
            """));
        when(engine.post(eq(BUDGET_ROUTE),any())).thenReturn(json.createObjectNode().put("decision","approved"));
        service.process(copy(saved.get()));
        verify(engine).post(BUDGET_ROUTE,Map.of("store_id","tenant","ai_plan_task_id","task","plan_id",FILM_PLAN,"decision","approve"));
        verify(engine,never()).post(eq(JOB_ROUTE+"/otherjob/render-budget"),any());
        assertEquals(Map.of("group-1/video-01",22),saved.get().productRuns.get("123").seconds);
        assertNull(saved.get().productRuns.get("456").charge);
        assertTrue(saved.get().productRunsActive);
    }

    @Test void firstProductSettlesAndPreviewsBeforeSecondFailsThenOnlySecondRetries() throws Exception {
        var charges=startTwoProducts(false);
        var ready=new CreationState.Material();ready.id="card";ready.productId="123";ready.type="IMAGE";
        ready.status="READY";ready.engineJobId="job";ready.imageAssetIds.add("asset");
        saved.get().materials.add(ready);
        when(engine.get(JOB_POLL)).thenReturn(json.readTree("""
                {"job_id":"job","status":"succeeded","groups":[{"group_id":"group-1",
                 "expected":{"product_cards":1},"materials":[
                 {"material_id":"card","version":"v1","status":"succeeded","material_type":"product_card"}]}]}
                """));
        when(engine.get(JOB_ROUTE+"/otherjob?store_id=tenant")).thenReturn(
                json.readTree("{\"job_id\":\"otherjob\",\"status\":\"running\",\"groups\":[]}"),json.readTree("""
                {"job_id":"otherjob","status":"failed","groups":[{"group_id":"group-2",
                 "expected":{"product_cards":1},"materials":[{"material_id":"card2","version":"v1","status":"failed",
                 "material_type":"product_card","detail":{"set_id":"product_card-01"}}]}]}
                """));
        service.process(copy(saved.get()));
        var early=CreationView.of(copy(saved.get())).productProgress();
        assertEquals(List.of("card"),early.getFirst().readyIds());
        assertTrue(early.getLast().readyIds().isEmpty());
        assertEquals("SUCCEEDED",early.getFirst().status());
        assertEquals("RUNNING",early.getLast().status());
        verify(charges).finishMeasured(eq("tenant"),eq("initial:"+id+":1:group-1"),any());
        verify(charges,never()).finishMeasured(eq("tenant"),eq("initial:"+id+":1:group-2"),any());
        service.process(copy(saved.get()));
        assertFalse(saved.get().productRunsActive);
        assertEquals("partial_failed",saved.get().engineTerminalStatus);
        assertEquals("PARTIAL_FAILED",CreationView.of(copy(saved.get())).generationResultStatus());
        var retry=service.retryGeneration(tenant,id,new CreationWorkflowService.RetryGeneration(
                saved.get().revision,"IMAGE","456","product_card-01"));
        assertTrue(retry.productRunsActive);
        when(engine.post(eq(JOB_ROUTE+"/otherjob/retry-failed"),any())).thenAnswer(call->{
            var body=json.valueToTree(call.getArgument(1));
            assertEquals("other",body.path("ai_plan_task_id").asText());
            assertEquals(1,body.path("targets").size());
            return json.createObjectNode().put("job_id","otherjob").put("status","ACCEPTED")
                    .put("store_id","tenant").put("type","IMAGE").put("request_id",body.path("request_id").asText())
                    .set("targets",body.path("targets"));
        });
        service.process(retry);
        verify(engine).post(eq(JOB_ROUTE+"/otherjob/retry-failed"),any());
        verify(engine,never()).post(eq(JOB_ROUTE+"/job/retry-failed"),any());
        verify(engine).get(JOB_POLL);
        verify(charges).finishMeasured(eq("tenant"),eq("initial:"+id+":1:group-1"),any());
        assertEquals("ACCEPTED",saved.get().productRuns.get("456").retry.status);
    }

    @Test void staleBatchCannotDispatchAfterSelectionChanged(){
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123")));
        saved.get().revision++;
        service.process(initial);
        verify(engine,never()).post(anyString(),any());
    }

    @Test void lostProductReceiptRecoversOnlyFromItsOwnEnginePlan() throws Exception {
        saved.get().products.add(ProductBasicAnalysisTest.valid("456"));
        var batch=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123","456")));
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenReturn(
                json.createObjectNode().put("ai_plan_task_id","first"),json.createObjectNode().put("ai_plan_task_id","second"));
        when(engine.post(eq(JOB_ROUTE),any())).thenThrow(new BizException(8003,"timeout"))
                .thenReturn(json.createObjectNode().put("job_id","otherjob"));
        service.process(batch);
        assertEquals("UNCERTAIN",saved.get().productRuns.get("123").status);
        assertEquals("otherjob",saved.get().productRuns.get("456").job);
        when(engine.get("/api/v1/plan-tasks/first")).thenReturn(json.readTree("""
                {"store_id":"tenant","context":{"current_generation_job_id":"recovered"}}
                """));
        when(engine.get(JOB_ROUTE+"/otherjob?store_id=tenant")).thenReturn(
                json.readTree("{\"job_id\":\"otherjob\",\"status\":\"running\",\"groups\":[]}"));
        service.process(copy(saved.get()));
        assertEquals("recovered",saved.get().productRuns.get("123").job);
        assertEquals("otherjob",saved.get().productRuns.get("456").job);
        verify(engine,times(2)).post(eq(JOB_ROUTE),any());
        verify(engine,never()).get("/api/v1/plan-tasks/second");
    }

    @Test void uncertainJobUsesOnlyOriginalReceiptWithoutResubmitting(){
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123")));
        when(engine.post(eq(JOB_ROUTE),any())).thenThrow(new BizException(8003,"timeout"));
        service.process(initial);
        assertEquals("UNCERTAIN",saved.get().generationStatus);
        var remote=json.createObjectNode().put("store_id","tenant");
        var context=remote.putObject("context").putNull("current_generation_job_id");
        when(engine.get(PLAN_ROUTE)).thenReturn(remote);
        service.process(copy(saved.get()));
        assertEquals("UNCERTAIN",saved.get().generationStatus);
        context.put("current_generation_job_id","original");
        service.process(copy(saved.get()));
        assertEquals("RUNNING",saved.get().generationStatus);
        assertEquals("original",saved.get().engineJobId);
        verify(engine,never()).post(eq(GROUP_ROUTE),any());
        verify(engine).post(eq(JOB_ROUTE),any());
    }

    private GenerationCharges missingReceipt() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123")));
        when(engine.post(eq(JOB_ROUTE+"/plan-first"),any())).thenAnswer(call->{
            assertEquals(initial.generationSubmissionId,json.valueToTree(call.getArgument(1)).path("submission_id").asText());
            throw new BizException(8003,"timeout");
        });
        service.process(initial);
        assertEquals("UNCERTAIN",saved.get().generationStatus);
        saved.get().generationReportSubmittedAt=java.time.Instant.now().minusSeconds(900);
        return charges;
    }

    private com.fasterxml.jackson.databind.node.ObjectNode receipt(CreationState s,String status) {
        return json.createObjectNode().put("status",status).put("store_id","tenant").put("delivery_plan_id",id)
                .put("ai_plan_task_id",s.enginePlanId).put("submission_id",Objects.requireNonNullElse(s.generationSubmissionId,"legacy"));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void releaseOnlyOnConfirmedNonSubmission(boolean legacy) {
        var charges=missingReceipt();
        if(legacy){
            saved.get().generationSubmissionId=null;
            saved.get().generationStage="queued";
            when(engine.get(PLAN_ROUTE)).thenReturn(json.createObjectNode().put("store_id","tenant"));
        }
        var prior=copy(saved.get());
        when(engine.reconcileSubmission(anyMap())).thenReturn(receipt(prior,"not_submitted"));
        when(charges.releaseUnsubmittedAdmission("tenant",prior.generationAdmissionKey)).thenReturn(true);
        service.process(prior);
        assertEquals("FAILED",saved.get().generationStatus);
        assertEquals("finished",saved.get().generationStage);
        assertNull(saved.get().generationAdmissionKey);
        assertFalse(saved.get().needsGenerationReconciliation());
        assertEquals("123",saved.get().generationIssues.getFirst().productId());
        service.process(prior); // stale poll must not resurrect or release a second time
        assertEquals("FAILED",saved.get().generationStatus);
        verify(charges).releaseUnsubmittedAdmission("tenant",prior.generationAdmissionKey);
        verify(engine).post(eq(JOB_ROUTE+"/plan-first"),any());
    }

    @Test void findOriginalReceiptWithoutPollingLatestJobOrSubmittingAgain(){
        var charges=missingReceipt();
        when(engine.reconcileSubmission(anyMap())).thenReturn(receipt(saved.get(),"accepted").put("job_id","original"));
        service.process(copy(saved.get()));
        assertEquals("original",saved.get().engineJobId);
        assertEquals("RUNNING",saved.get().generationStatus);
        verify(engine,never()).get(PLAN_ROUTE);
        verify(charges,never()).releaseUnsubmittedAdmission(anyString(),anyString());
        verify(engine).post(eq(JOB_ROUTE+"/plan-first"),any());
    }

    @ParameterizedTest @ValueSource(strings={"unknown","wrong_tenant","wrong_request","wrong_plan","inconsistent","fresh","busy","charge","race","timeout"})
    void ambiguousOrChangedSubmissionStaysProtected(String reason) {
        var charges=missingReceipt();
        var s=saved.get();
        var result=receipt(s,"not_submitted");
        switch(reason){
            case "unknown" -> result.put("status","unknown");
            case "wrong_tenant" -> result.put("store_id","different");
            case "wrong_request" -> result.put("submission_id","other");
            case "wrong_plan" -> result.put("delivery_plan_id","other");
            case "inconsistent" -> result.put("job_id","already-running");
            case "fresh" -> s.generationReportSubmittedAt=java.time.Instant.now();
            case "charge" -> s.generationChargeKey="billing";
        }
        when(charges.releaseUnsubmittedAdmission(anyString(),anyString())).thenReturn(!"busy".equals(reason));
        when(engine.reconcileSubmission(anyMap())).thenAnswer(call->{
            if("timeout".equals(reason))throw new BizException(8003,"timeout");
            if("race".equals(reason))saved.get().generationSubmissionId="changed";
            return result;
        });
        if(!"charge".equals(reason))service.process(copy(s));
        assertEquals("UNCERTAIN",saved.get().generationStatus);
        assertThrows(BizException.class,()->service.discard(tenant,id));
        assertNotNull(saved.get().generationAdmissionKey);
        verify(plans,never()).discardDraft(any(),any());
        if(!"busy".equals(reason))verify(charges,never()).releaseUnsubmittedAdmission(anyString(),anyString());
    }

    @Test void planListChecksOriginalSubmissionBeforeTakingDraftDeleteLock() {
        var charges=missingReceipt();
        saved.get().generationSubmissionId=null;
        var admission=saved.get().generationAdmissionKey;
        when(engine.reconcileSubmission(anyMap())).thenReturn(receipt(saved.get(),"not_submitted"));
        when(charges.releaseUnsubmittedAdmission("tenant",admission)).thenReturn(true);
        var expiry=mock(DraftExpiryStore.class);
        var list=new com.lynx.ad.modules.delivery.application.PlanCommandService(plans,null,null,null,null,
                null,null,null,null,null,json,mock(com.lynx.ad.modules.audit.application.AuditRecorder.class),
                mock(AdPlanCreativeBindingStore.class));
        list.workflow(service);
        list.creationStore(store);
        list.draftExpiry(expiry);
        when(plans.discardDraft(tenant,new PlanId(id))).thenReturn(true);
        list.discardDraft(tenant,new PlanId(id));
        var order=inOrder(charges,expiry,plans);
        order.verify(charges).releaseUnsubmittedAdmission("tenant",admission);
        order.verify(expiry).assertNoAdmittedGenerationForDiscard("tenant",id);
        order.verify(plans).discardDraft(tenant,new PlanId(id));
        assertEquals("FAILED",saved.get().generationStatus);
    }

    @Test void discardChecksLegacySubmissionBeforeRemovingDraft(){
        var charges=missingReceipt();
        saved.get().generationSubmissionId=null;
        when(engine.reconcileSubmission(anyMap())).thenReturn(receipt(saved.get(),"not_submitted"));
        when(charges.releaseUnsubmittedAdmission(anyString(),anyString())).thenReturn(true);
        when(plans.discardDraft(tenant,new PlanId(id))).thenReturn(true);
        service.discard(tenant,id);
        verify(store).delete("tenant",id);
        verify(engine).post(anyString(),any());
    }

    private static final String JOB_POLL=JOB_ROUTE+"/job?store_id=tenant";
    private static final String BUDGET_ROUTE=JOB_ROUTE+"/job/render-budget";
    private static final String FILM_PLAN="a".repeat(64);

    private GenerationCharges queuePlannedBatch() throws Exception {
        return queuePlannedBatch(new CreationState.BatchGenerationCounts(2,0,0,0));
    }

    private GenerationCharges queuePlannedBatch(CreationState.BatchGenerationCounts counts) throws Exception {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),CreationState.VideoStyle.AUTO,counts));
        assertTrue(initial.generationPlanFirst);
        assertEquals("postpaid:plan:"+id+":1",initial.generationAdmissionKey);
        assertNull(initial.generationChargeKey);
        verify(charges).admitPlanning("tenant",initial.generationAdmissionKey,"account","user");
        verify(charges,never()).hold(anyString(),anyString(),anyString(),anyString(),anyMap());
        verify(charges,never()).holdPlanned(anyString(),anyString(),anyString(),anyString(),anyMap());
        verify(charges,never()).holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),anyString());
        when(engine.post(eq(JOB_ROUTE+"/plan-first"),any())).thenAnswer(call->{
            var constraints=json.valueToTree(call.getArgument(1)).path("constraints");
            assertEquals(599,constraints.path("planned_video_ceiling").intValue());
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

    @Test void nonPositiveBalanceRejectsInitialBatchBeforeQueueingOrCallingEngine() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        doThrow(new BizException(1903,"积分不足，当前欠 7 积分，请充值后再发起生成任务"))
                .when(charges).admitPlanning("tenant","postpaid:plan:"+id+":1","account","user");
        var error=assertThrows(BizException.class,()->service.generate(tenant,id,new CreationWorkflowService.Generate(
                1,List.of("123"),CreationState.VideoStyle.AUTO,new CreationState.BatchGenerationCounts(2,2,1,3))));
        assertEquals(1903,error.code());
        assertTrue(error.getMessage().contains("欠 7 积分"));
        assertNull(saved.get().generationAdmissionKey);
        assertNull(saved.get().generationChargeKey);
        assertNotEquals("QUEUED",saved.get().generationStatus);
        verify(engine,never()).post(anyString(),any());
        verify(charges,never()).holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),anyString());
    }

    @Test void fourVideosAndFourCarouselsUseASingleAdmissionWithoutAnEstimate() {
        var charges=mock(GenerationCharges.class);
        service.generationCharges(charges);
        when(engine.plannedGenerationEnabled()).thenReturn(true);
        var initial=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),CreationState.VideoStyle.AUTO,
                new CreationState.BatchGenerationCounts(4,0,4,0)));
        assertTrue(initial.generationPlanFirst);
        assertEquals("QUEUED",initial.generationStatus);
        verify(charges).admitPlanning("tenant",initial.generationAdmissionKey,"account","user");
        verify(charges,never()).beginDelivery(anyString(),anyString(),anyString(),anyString(),anyMap());
    }

    @ParameterizedTest @ValueSource(ints={0,8,30})
    void automaticTitlesApproveRemainingSlotsWhenSecondCardFailsPlanning(int titles) throws Exception {
        var charges=queuePlannedBatch(new CreationState.BatchGenerationCounts(1,2,2,null));
        var quote=Map.of(WorkspacePricing.VIDEO_SECOND,20,"narration",80,WorkspacePricing.IMAGE_UNIT,26,"title",30);
        String key="planned:"+id+":job";
        when(charges.holdAdmittedPlanned("tenant",key,"account","user",quote,saved.get().generationAdmissionKey)).thenReturn(true);
        when(engine.get(JOB_POLL)).thenReturn(json.readTree("""
            {"job_id":"job","store_id":"tenant","ai_plan_task_id":"task","status":"awaiting_render_budget",
             "render_budget":{"plan_id":"%s","state":"pending","groups":[
               {"group_id":"group-1","titles":%d,"slots":[
                 {"slot_id":"video-01","type":"video","seconds":20,"duration_policy":"storyboard_timeline_v2"},
                 {"slot_id":"product_card-01","type":"product_card"},
                 {"slot_id":"image_text-01","type":"image_text"},
                 {"slot_id":"image_text-02","type":"image_text"}]}]}}
            """.formatted(FILM_PLAN,titles)));
        when(engine.post(eq(BUDGET_ROUTE),any())).thenReturn(json.createObjectNode().put("decision","approved"));
        service.process(copy(saved.get()));
        verify(engine).post(BUDGET_ROUTE,Map.of("store_id","tenant","ai_plan_task_id","task","plan_id",FILM_PLAN,"decision","approve"));
        assertEquals(Map.of("group-1/video-01",20),saved.get().generationBudgetVideoSeconds);
    }

    @ParameterizedTest @ValueSource(strings={"-1","1.5","31","null","\"8\""})
    void automaticTitlesRejectInvalidManifestCounts(String titles) throws Exception {
        var charges=queuePlannedBatch(new CreationState.BatchGenerationCounts(2,0,0,null));
        when(engine.get(JOB_POLL)).thenReturn(json.readTree(plannedReceipt().replace("\"titles\":0","\"titles\":"+titles)));
        assertThrows(BizException.class,()->service.process(copy(saved.get())));
        verify(charges,never()).holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),anyString());
        verify(engine,never()).post(eq(BUDGET_ROUTE),any());
    }

    @Test void fixedZeroTitlesStillDisallowsUnexpectedTitles() throws Exception {
        queuePlannedBatch();
        when(engine.get(JOB_POLL)).thenReturn(json.readTree(plannedReceipt().replace("\"titles\":0","\"titles\":1")));
        assertThrows(BizException.class,()->service.process(copy(saved.get())));
        verify(engine,never()).post(eq(BUDGET_ROUTE),any());
    }

    private String plannedReceipt() {
        return plannedReceipt(42,4);
    }

    private String plannedReceipt(int firstSeconds,int secondSeconds) {
        return """
          {"job_id":"job","store_id":"tenant","ai_plan_task_id":"task","status":"awaiting_render_budget",
           "render_budget":{"plan_id":"%s","state":"pending","groups":[
             {"group_id":"group-1","titles":0,"slots":[
               {"slot_id":"video-01","type":"video","seconds":%d},
               {"slot_id":"video-02","type":"video","seconds":%d}]}]}}
          """.formatted(FILM_PLAN,firstSeconds,secondSeconds);
    }

    @ParameterizedTest @ValueSource(ints={15,16,31,599,600})
    void storyboardHoldsOnlyApprovedWholeSeconds(int duration) throws Exception {
        var charges=queuePlannedBatch();
        var job=json.readTree(plannedReceipt(duration,16).replace("\"type\":\"video\"",
                "\"type\":\"video\",\"duration_policy\":\"storyboard_timeline_v2\""));
        when(engine.get(JOB_POLL)).thenReturn(job);
        if(duration==15||duration==600) {
            assertThrows(BizException.class,()->service.process(copy(saved.get())));
            verify(charges,never()).holdAdmittedPlanned(anyString(),anyString(),anyString(),anyString(),anyMap(),anyString());
            verify(engine,never()).post(eq(BUDGET_ROUTE),any());
            return;
        }
        var quote=Map.of(WorkspacePricing.VIDEO_SECOND,duration+16,"narration",duration+16);
        var admission=saved.get().generationAdmissionKey;
        when(charges.holdAdmittedPlanned("tenant","planned:"+id+":job","account","user",quote,admission)).thenReturn(true);
        when(engine.post(eq(BUDGET_ROUTE),any())).thenReturn(json.createObjectNode().put("decision","approved"));
        service.process(copy(saved.get()));
        verify(charges).holdAdmittedPlanned("tenant","planned:"+id+":job","account","user",quote,admission);
        assertEquals(Map.of("group-1/video-01",duration,"group-1/video-02",16),saved.get().generationBudgetVideoSeconds);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void templateDurationsReplaceTheFifteenSecondEstimateBeforeApproval(boolean prime) throws Exception {
        var charges=queuePlannedBatch(); // Two videos admitted at 15 seconds each, no hold yet.
        String chargeKey="planned:"+id+":job";
        String admission=saved.get().generationAdmissionKey;
        var quote=prime?Map.of("happywan_points",6660,"narration",37)
                :Map.of(WorkspacePricing.VIDEO_SECOND,37,"narration",37);
        String receipt=plannedReceipt(22,15);
        if(prime)receipt=receipt.replace("\"type\":\"video\"",
                "\"type\":\"video\",\"video_model\":\"happywan-prime\",\"resolution\":\"720p\"");
        when(engine.get(JOB_POLL)).thenReturn(json.readTree(receipt));
        when(charges.holdAdmittedPlanned("tenant",chargeKey,"account","user",quote,admission)).thenReturn(true);
        when(engine.post(eq(BUDGET_ROUTE),any())).thenReturn(json.createObjectNode().put("decision","approved"));

        service.process(copy(saved.get()));

        var order=org.mockito.Mockito.inOrder(charges,engine);
        order.verify(charges).holdAdmittedPlanned("tenant",chargeKey,"account","user",quote,admission);
        order.verify(engine).post(BUDGET_ROUTE,Map.of(
                "store_id","tenant","ai_plan_task_id","task","plan_id",FILM_PLAN,"decision","approve"));
        assertEquals(Map.of("group-1/video-01",22,"group-1/video-02",15),saved.get().generationBudgetVideoSeconds);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void plannedBatchHoldsExactSecondsOnceThenSettlesDeliveredDuration(boolean actualVideo) throws Exception {
        var charges=queuePlannedBatch();
        String chargeKey="planned:"+id+":job";
        String admission=saved.get().generationAdmissionKey;
        var quote=Map.of(WorkspacePricing.VIDEO_SECOND,46,"narration",46);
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
            material.videoAssetId="asset-"+i;
            material.status="READY";material.durationSec=i==0?(actualVideo?63.2:40.2):3.2;
            material.actualVideoDuration=actualVideo;
            saved.get().materials.add(material);
        }
        when(charges.quote("tenant",chargeKey)).thenReturn(new GenerationCharges.Quote(null,quote,Map.of(WorkspacePricing.VIDEO_SECOND,BigDecimal.ONE)));
        when(engine.get(JOB_POLL)).thenReturn(json.readTree("{\"job_id\":\"job\",\"status\":\"succeeded\",\"groups\":[]}"));
        service.process(copy(saved.get()));
        var usage=actualVideo
                ? new GenerationCharges.MeasuredUsage(Map.of(WorkspacePricing.VIDEO_SECOND,66),List.of())
                : new GenerationCharges.MeasuredUsage(Map.of(),List.of(
                        new GenerationCharges.UsageProbe(WorkspacePricing.VIDEO_SECOND,"asset-0"),
                        new GenerationCharges.UsageProbe(WorkspacePricing.VIDEO_SECOND,"asset-1")));
        verify(charges).finishMeasured("tenant",chargeKey,usage);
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
        when(charges.beginDelivery(eq("tenant"),anyString(),eq("account"),eq("user"),eq(Map.of("title",1)))).thenReturn(true);
        when(charges.quote(eq("tenant"),anyString())).thenReturn(new GenerationCharges.Quote(null,Map.of("title",1),Map.of("title",BigDecimal.ONE)));
        var pool=new CreationState.TitlePool();
        pool.customTitles.add("已有的有效投放标题");
        saved.get().titlePools.put("123",pool);
        var queued=service.generate(tenant,id,new CreationWorkflowService.Generate(1,List.of("123"),
                CreationState.VideoStyle.AUTO,counts));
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
        verify(charges).finishMeasured(eq("tenant"),anyString(),
                eq(new GenerationCharges.MeasuredUsage(Map.of("title",1),List.of())));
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
        when(charges.beginDelivery(eq("tenant"),anyString(),eq("account"),eq("user"),eq(reserve))).thenReturn(true);
        when(charges.quote(eq("tenant"),anyString())).thenReturn(new GenerationCharges.Quote(null,reserve,Map.of("title",BigDecimal.ONE)));
        var queued=service.generate(tenant,id,request);
        assertTrue(CreationView.of(copy(queued)).generationRequestedCounts().automaticTitles());
        assertTrue(queued.generationCounts.stream().noneMatch(c->"TITLE".equals(c.type())));
        verify(charges).beginDelivery(eq("tenant"),anyString(),eq("account"),eq("user"),eq(reserve));
        when(engine.post(eq(JOB_ROUTE),any())).thenAnswer(call->{
            var constraints=json.valueToTree(call.getArgument(1)).path("constraints");
            assertTrue(constraints.path("automatic_product_titles").asBoolean());
            assertEquals(0,constraints.path("generation_counts").path("title_count").asInt(-1));
            return json.createObjectNode().put("job_id","job");
        });
        service.process(copy(queued));
        var ready=new CreationState.Material();ready.id="new-card";ready.productId="123";ready.type="IMAGE";
        ready.status="READY";ready.engineJobId="job";ready.titles.add("商品卡专用投放标题测试");
        ready.imageAssetIds.add("card-asset");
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
        verify(charges).finishMeasured(eq("tenant"),anyString(),eq(new GenerationCharges.MeasuredUsage(
                Map.of("title",generated),List.of(new GenerationCharges.UsageProbe(WorkspacePricing.IMAGE_UNIT,"card-asset")))));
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
    @Test void explicitGenerationContinuesWithoutResubmittingRetiredAnalysis() throws Exception {
        saved.get().analysisStatus="QUEUED";
        service.generate(tenant,id,new CreationWorkflowService.Generate(saved.get().revision,List.of("123")));
        when(engine.post(eq("/api/v1/capabilities/generation/jobs"),any())).thenReturn(json.readTree("{\"job_id\":\"job\"}"));
        service.process(copy(saved.get()));
        service.process(copy(saved.get()));
        assertEquals("RUNNING",saved.get().generationStatus);
        assertEquals("CANCELLED",saved.get().analysisStatus);
        verify(engine,never()).post(eq("/api/v1/capabilities/perception/products/analyze"),any());
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"VIDEO,video","IMAGE,product_card","CAROUSEL,image_text"})
    void addingOneFormatAlsoRegistersTheEngineWithoutRequiringAiAnalysis(String type,String target) throws Exception {
        saved.get().enginePlanId=null;saved.get().analysisStatus="FAILED";
        saved.get().products.add(ProductBasicAnalysisTest.valid("3841014150906118466"));
        service.addition(tenant,id,new CreationWorkflowService.Addition(1,"123",type,"通勤场景","one-card"));
        var registered=json.createObjectNode().put("ai_plan_task_id","registered").put("store_id","tenant").put("platform","douyin");
        when(engine.post(eq("/api/v1/plan-tasks"),any())).thenAnswer(call->{
            var context=json.valueToTree(call.getArgument(1)).path("initial_context");
            assertEquals("123",context.at("/products/0/id").asText());
            assertEquals("3841014150906118466",context.at("/products/1/id").textValue());
            registered.set("context",context);
            return registered;
        });
        when(engine.findForCheck("/api/v1/plan-tasks/registered")).thenReturn(registered);
        when(engine.post(eq("/api/v1/capabilities/generation/materials/additions"),any())).thenReturn(json.valueToTree(
                Map.of("request_id","one-card","product_id","123","target",target,"ai_plan_task_id","registered","job_id","one-job")));
        service.process(copy(saved.get()));
        assertEquals("registered",saved.get().enginePlanId);assertEquals("RUNNING",saved.get().generationStatus);
        assertEquals("registered",saved.get().generationAdditions.getFirst().engineRequest.path("ai_plan_task_id").asText());
        assertEquals("one-job",saved.get().generationAdditions.getFirst().engineJobId);
        verify(engine,never()).confirmPlanProducts(any(),any(),any(),anyInt(),any());
        verify(engine,never()).post(eq("/api/v1/capabilities/perception/products/analyze"),any());
    }
}
