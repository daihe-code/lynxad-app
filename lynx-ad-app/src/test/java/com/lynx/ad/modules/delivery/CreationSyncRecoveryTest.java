package com.lynx.ad.modules.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.application.*;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.api.dto.CreationView;
import com.lynx.ad.modules.delivery.application.*;
import com.lynx.ad.modules.delivery.domain.model.*;
import com.lynx.ad.modules.delivery.domain.service.CreationSyncRecovery;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreationSyncRecoveryTest {
    static MaterialProcessing progress(String sync){return new MaterialProcessing("SUCCEEDED","SUCCEEDED","SUCCEEDED",sync,"SYNC","错误码 1511",true,List.of(new MaterialProcessing.Component("VIDEO","SUCCEEDED","SUCCEEDED",sync,"内部详情")));}
    static CreationState.Material material(){var m=new CreationState.Material();m.id="video";m.type="VIDEO";m.productId="123";m.failureStage="SYNC";m.status="FAILED";m.error="千川拒绝上传（错误码 1511）";m.engineMaterialId="generated";return m;}
    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void oldAndNewDraftsGetTheirOwnReceiptQueueWithoutEnqueuingGeneration(String mode) throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:receipts_"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1","sa","");
        var db=new JdbcTemplate(ds);
        var store=new CreationStore(db,new ObjectMapper(),new DataSourceTransactionManager(ds));
        String root="db/migration"+("MySQL".equals(mode)?"-mysql":"")+"/";
        try(var c=ds.getConnection()){
            ScriptUtils.executeSqlScript(c,new ClassPathResource(root+"V18__creation_workflow.sql"));
            db.execute("CREATE TABLE ad_plan(tenant_id VARCHAR(64), id VARCHAR(64), status VARCHAR(32))");
            var draft=new CreationState();draft.tenantId="tenant";draft.planId="old";
            draft.products.add(new CreationState.Product("123","123","商品",null,null,null,null,null,List.of(),List.of()));
            var m=material();m.excludedFromDelivery=true;draft.materials.add(m);
            store.insert(draft);
            assertEquals(1,store.awaitingReceipts().size());
            db.update("UPDATE delivery_creation SET work_pending=0");
            db.update("INSERT INTO ad_plan VALUES('tenant','old','DRAFT')");
            ScriptUtils.executeSqlScript(c,new ClassPathResource(root+"V102__draft_receipt_recovery.sql"));
            var pending=store.awaitingReceipts().getFirst();
            assertTrue(store.due().isEmpty());assertTrue(store.claim(pending));assertFalse(store.claim(pending));
            assertTrue(store.awaitingReceipts().isEmpty());
            store.mutate("tenant","old",pending.revision,current->current.materials.clear());
            assertEquals(0,db.queryForObject("SELECT work_pending FROM delivery_creation",Integer.class));
        }
    }
    @Test void recoveryHasBackoffAndNeverMakesUnconfirmedMaterialsReady() {
        var m=material();CreationSyncRecovery.settle(m,progress("UNCERTAIN"),false,1000);
        assertEquals("PROCESSING",m.status);assertFalse(m.excludedFromDelivery);assertFalse(CreationSyncRecovery.due(m,30_999));assertTrue(CreationSyncRecovery.due(m,31_000));
        CreationSyncRecovery.settle(m,progress("UNCERTAIN"),false,601_000);
        assertEquals("FAILED",m.status);assertTrue(m.excludedFromDelivery);assertFalse(CreationSyncRecovery.due(m,999_000));
    }
    @Test void terminalFailureLeavesOriginalFileAndOnlyRemovesItFromDelivery() throws Exception {
        var s=new CreationState();var m=material();m.videoAssetId="owned-file";m.processing=progress("FAILED");s.materials.add(m);
        var good=material();good.id="ready";good.status="READY";good.failureStage=null;s.materials.add(good);
        CreationSyncRecovery.settle(m,m.processing,true,1000);
        assertEquals(List.of(good),s.activeMaterials());assertEquals(2,s.materials.size());assertEquals("owned-file",m.videoAssetId);
        var restored=new ObjectMapper().readValue(new ObjectMapper().writeValueAsString(s),CreationState.class);assertTrue(restored.materials.getFirst().excludedFromDelivery);
        var view=CreationView.of(s);assertEquals(1,view.materialOutcome().ready());assertEquals(1,view.materialOutcome().failed());assertTrue(view.materialOutcome().generatedFailure());
        assertEquals(1,view.materials().size());assertFalse(s.needsMaterialRecovery());
    }
    @Test void pendingContentReviewDoesNotExposeTechnicalErrorsButRejectsRemainInReviewWorkflow() {
        var s=new CreationState();var m=material();m.engineMaterialId=null;m.failureStage="REVIEW";
        m.processing=new MaterialProcessing("NOT_REQUIRED","SUCCEEDED","PENDING","FAILED","REVIEW","内部同步消息",true,List.of());s.materials.add(m);
        var view=CreationView.of(s).materials().getFirst();assertEquals("PROCESSING",view.status());assertNull(view.error());assertEquals("素材处理中",view.processing().message());assertTrue(view.processing().components().isEmpty());assertFalse(view.processing().canRetrySync());
        CreationSyncRecovery.settle(m,new MaterialProcessing("NOT_REQUIRED","SUCCEEDED","REJECTED","PENDING","REVIEW","内容检查未通过",false,List.of()),false,1000);
        assertEquals("REVIEW",m.failureStage);assertFalse(m.excludedFromDelivery);
    }
    @Test void browserProjectionOmitsAllInternalSyncReasonsWithoutDestroyingDiagnostics() throws Exception {
        var s=new CreationState();var m=material();m.processing=progress("FAILED");s.materials.add(m);s.generationMessage=m.error;
        s.generationIssues.add(new CreationState.GenerationIssue("123","商品",m.error,"VIDEO",m.id,m.title,"slot"));
        var addition=new CreationState.GenerationAddition();addition.materialId=m.id;addition.error=m.error;s.generationAdditions.add(addition);
        var wire=new ObjectMapper().writeValueAsString(CreationView.of(s));assertFalse(wire.contains("1511"));assertFalse(wire.contains("内部详情"));assertFalse(wire.contains("拒绝上传"));assertTrue(m.error.contains("1511"));
    }
    @Test void failedDraftResumesExistingFilesAndRechecksReceiptsWithoutNewGeneration() {
        var s=new CreationState();s.tenantId="tenant";s.userId="user";s.planId="plan";s.accountId="account";s.generationStatus="FAILED";
        var m=material();m.videoAssetId="video-file";m.coverAssetId="cover";m.textAssetId="text";m.titles=List.of("商品实拍展示");s.materials.add(m);
        var store=mock(CreationStore.class);var files=mock(AssetUploadService.class);var engine=mock(CreationEngineClient.class);var importer=mock(CreationAssetImporter.class);var payload=mock(CreationPayloadBuilder.class);
        when(store.get("tenant","plan")).thenReturn(s);when(store.mutate(any(),any(),any(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        var syncFailed=new java.util.concurrent.atomic.AtomicBoolean();
        when(files.detail(any(),anyString())).thenAnswer(call->{String id=call.getArgument(1);return CreationPayloadTest.asset(id,id.equals("video-file")?"VIDEO":id.equals("text")?"TEXT":"IMAGE","APPROVED",id.equals("text")?null:"account",id.equals("text")?null:syncFailed.get()?"FAILED":"UPLOADED","external-"+id);});
        var service=new CreationWorkflowService(store,null,null,null,engine,new ObjectMapper(),importer,files,null,payload,null,mock(PlatformTransactionManager.class));
        assertTrue(s.needsMaterialRecovery());service.process(s);assertEquals("READY",m.status);assertNull(m.error);assertNull(m.failureStage);assertFalse(s.needsMaterialRecovery());assertFalse(m.excludedFromDelivery);
        verifyNoInteractions(engine,importer);verify(payload).materialReady(s,m);
        // A later failed platform receipt must also reactivate a historically READY draft row.
        syncFailed.set(true);service.get(new TenantId("tenant"),"plan");assertEquals("PROCESSING",m.status);assertTrue(s.needsMaterialRecovery());
        syncFailed.set(false);service.process(s);assertEquals("READY",m.status);assertFalse(s.needsMaterialRecovery());verifyNoInteractions(engine,importer);
    }
    @Test void expiredSyncStaysVisibleAndOnlyMatchingConfirmedReceiptsRestoreItOnce() {
        var s=new CreationState();s.tenantId="tenant";s.userId="u";s.planId="plan";s.accountId="account";s.generationStatus="FAILED";
        s.products.add(new CreationState.Product("123","123","商品",null,null,null,null,null,List.of(),List.of()));
        var m=material();m.videoAssetId="video-file";m.coverAssetId="cover";m.textAssetId="text";m.titles=List.of("商品实拍展示");
        s.materials.add(m);CreationSyncRecovery.settle(m,progress("UNCERTAIN"),true,1000);
        var run=new ProductGeneration();run.job=run.terminalJob=m.engineJobId="job";run.terminal="succeeded";run.status="FAILED";
        s.productRuns.put("123",run);s.generationCounts.add(new CreationState.GenerationCount("VIDEO",1,1));
        s.engineTerminalStatus="partial_failed";
        var store=mock(CreationStore.class);var files=mock(AssetUploadService.class);var engine=mock(CreationEngineClient.class);
        when(store.get("tenant","plan")).thenReturn(s);
        when(store.mutate(any(),any(),any(),any())).thenAnswer(call->{Consumer<CreationState> change=call.getArgument(3);change.accept(s);return s;});
        var account=new java.util.concurrent.atomic.AtomicReference<>("other");
        when(files.detail(any(),anyString())).thenAnswer(call->{String id=call.getArgument(1);return CreationPayloadTest.asset(id,id.equals("video-file")?"VIDEO":id.equals("text")?"TEXT":"IMAGE","APPROVED",id.equals("video-file")?account.get():"account","UPLOADED","external-"+id);});
        var json=new ObjectMapper();
        var service=new CreationWorkflowService(store,null,null,null,engine,json,null,files,null,new CreationPayloadBuilder(json,files,null,null),null,mock(PlatformTransactionManager.class));
        var tenant=new TenantId("tenant");
        when(store.awaitingReceipts()).thenReturn(List.of(s));when(store.claim(s)).thenReturn(true);
        var worker=new CreationWorker(store,service);
        worker.recoverReceipts();
        var view=CreationView.of(service.get(tenant,"plan"));
        assertTrue(view.materials().isEmpty());assertEquals(1,view.heldMaterials().size());assertEquals(0,view.materialOutcome().failed());
        assertEquals("生成完成",view.generationMessage());
        s.productRunsActive=true;s.generationStatus="RUNNING";run.status="IMPORTING";
        assertTrue(CreationView.of(s).batchPreviewReady());
        assertEquals(List.of(m.id),CreationView.of(s).productProgress().getFirst().readyIds());
        run.terminal=null;assertFalse(CreationView.of(s).batchPreviewReady());
        run.terminal="succeeded";s.productRunsActive=false;run.status="FAILED";s.generationStatus="FAILED";
        assertEquals("SUCCEEDED",view.generationResultStatus());assertEquals("FAILED",s.generationStatus);
        run.terminal="partial_failed";assertEquals("PARTIAL_FAILED",CreationView.of(s).generationResultStatus());run.terminal="succeeded";
        account.set("account");s.removedMaterialIds.add(m.id);
        worker.recoverReceipts();
        assertTrue(CreationView.of(service.get(tenant,"plan")).heldMaterials().isEmpty());assertTrue(s.activeMaterials().isEmpty());
        s.removedMaterialIds.clear();int version=s.packageVersion;
        doThrow(new BizException(403,"只读")).doNothing().when(store).assertRecoveryAllowed(s);
        worker.recoverReceipts();
        assertEquals(1,CreationView.of(service.get(tenant,"plan")).heldMaterials().size());
        assertEquals(version,s.packageVersion);
        worker.recoverReceipts();
        assertEquals(version+1,s.packageVersion);
        view=CreationView.of(service.get(tenant,"plan"));
        assertTrue(view.heldMaterials().isEmpty());assertEquals("READY",view.materials().getFirst().status());
        assertEquals("素材已就绪",view.generationMessage());
        worker.recoverReceipts();verify(store,times(5)).release(s);
        service.get(tenant,"plan");assertEquals(version+1,s.packageVersion);
        var alternate=material();alternate.id="alternative";alternate.reviewSourceId=m.id;alternate.versionDecision="PENDING";
        alternate.videoAssetId=m.videoAssetId;alternate.coverAssetId=m.coverAssetId;alternate.textAssetId=m.textAssetId;alternate.titles=m.titles;
        s.materials.add(alternate);CreationSyncRecovery.settle(alternate,progress("UNCERTAIN"),true,1000);
        assertFalse(CreationSyncRecovery.awaitingReceipt(s,alternate));
        worker.recoverReceipts();worker.stop();
        assertEquals("READY",alternate.status);assertTrue(alternate.pendingVersion());
        assertEquals(List.of(m),s.activeMaterials());assertEquals(version+1,s.packageVersion);verifyNoInteractions(engine);
    }
    @Test void failedMaterialCannotBypassPublishingChecksWhenNoUsableMaterialRemains() {
        var s=new CreationState();s.tenantId="tenant";s.products.add(new CreationState.Product("123","123","商品",null,null,null,null,null,List.of(),List.of()));
        var m=material();CreationSyncRecovery.settle(m,progress("FAILED"),true,1000);s.materials.add(m);
        var payload=new CreationPayloadBuilder(new ObjectMapper(),mock(AssetUploadService.class),null,null);
        assertThrows(BizException.class,()->payload.creatives(s));assertEquals(0,CreationView.of(s).materialOutcome().ready());
    }
}
