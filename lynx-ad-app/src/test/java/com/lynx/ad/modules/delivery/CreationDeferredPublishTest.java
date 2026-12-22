package com.lynx.ad.modules.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.BillingTrialService;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.application.*;
import com.lynx.ad.modules.delivery.domain.model.*;
import com.lynx.ad.modules.delivery.domain.port.AdPlanRepository;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreationDeferredPublishTest {
    final CreationPayloadTest fixture=new CreationPayloadTest();
    final CreationEngineClient engine=mock(CreationEngineClient.class);
    final BillingTrialService billing=mock(BillingTrialService.class);
    final TenantId tenant=new TenantId("tenant");
    final CreationWorkflowService.Publish request=new CreationWorkflowService.Publish(1,1,"publish-1234567890");
    final ObjectMapper json=new ObjectMapper();
    CreationStore store;
    CreationWorkflowService service;

    void setup(String mode,boolean active)throws Exception{
        var ds=new DriverManagerDataSource("jdbc:h2:mem:publish_"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1","sa","");
        var jdbc=new JdbcTemplate(ds);var manager=new DataSourceTransactionManager(ds);
        try(var c=ds.getConnection()){
            ScriptUtils.executeSqlScript(c,new ClassPathResource("db/migration"+("MySQL".equals(mode)?"-mysql":"")+"/V18__creation_workflow.sql"));
        }
        store=new CreationStore(jdbc,json,manager);
        var plans=mock(AdPlanRepository.class);
        when(plans.findById(any(),any())).thenReturn(Optional.of(mock(AdPlan.class)));
        fixture.prepare();
        var s=fixture.s;s.userId="owner";s.confirmedVersion=null;
        var source=s.materials.getFirst();source.status="READY";
        var late=json.convertValue(source,CreationState.Material.class);
        late.id=late.engineMaterialId="late";late.videoAssetId="v2";late.coverAssetId="c2";late.failureStage="SYNC";
        late.status=active?"PROCESSING":"FAILED";late.excludedFromDelivery=!active;s.materials.add(late);
        if(active){
            s.generationStatus="IMPORTING";s.engineTerminalStatus="succeeded";
            s.engineJobId=s.engineTerminalJobId=late.engineJobId="job";
            s.generationCounts.add(new CreationState.GenerationCount("VIDEO",1,1));
            s.generationProductIds.add(late.productId);
        }
        sync("v2","VIDEO","UNCERTAIN",null);
        sync("c2","IMAGE","QUEUED",null);
        when(fixture.gateway.create(any(),any(),any(),any())).thenReturn("909090");
        store.insert(s);
        service=new CreationWorkflowService(store,plans,null,fixture.gateway,engine,json,null,fixture.assets,null,fixture.builder,billing,manager);
    }
    void sync(String id,String kind,String status,String object){
        when(fixture.assets.detail(any(),eq(id))).thenReturn(CreationPayloadTest.asset(id,kind,"APPROVED","account",status,object));
    }
    CreationState state(){return store.get("tenant","plan");}
    @Test void lastReceiptBetweenPreviewAndPublishDoesNotRequireAnotherClick()throws Exception{
        setup("MySQL",true);
        sync("v2","VIDEO","UPLOADED","video-two");sync("c2","IMAGE","UPLOADED","cover-two");
        assertEquals("QUEUED",service.publish(tenant,"plan",request).publishStatus);
        service.preparePublish(state());
        assertEquals(1,store.queued().size());
        assertEquals("SUCCEEDED",state().generationStatus);
        verifyNoInteractions(engine);
    }
    @Test void twoProductsWithThreeAndFourReceiptsWaitUntilBothHaveAllFive()throws Exception{
        setup("MySQL",false);
        store.mutate("tenant","plan",1,s->{
            var template=s.materials.getFirst();
            s.materials.clear();s.products.clear();
            s.generationRequestedCounts=new CreationState.BatchGenerationCounts(5,0,0,0);
            for(int p=0;p<2;p++){
                String product=String.valueOf(123+p);
                s.products.add(new CreationState.Product(product,product,"商品"+p,null,null,null,"",null,List.of(),List.of()));
                s.generationProductIds.add(product);
                var run=new ProductGeneration();
                run.job=run.terminalJob="job-"+p;run.terminal="succeeded";run.status="IMPORTING";
                run.groupId="group-"+(p+1);run.counts.add(new CreationState.GenerationCount("VIDEO",5,5));
                s.productRuns.put(product,run);
                for(int i=0;i<5;i++){
                    String id=product+"-"+i;
                    var m=json.convertValue(template,CreationState.Material.class);
                    m.id=m.engineMaterialId=m.videoAssetId=id;m.engineJobId=run.job;m.productId=product;
                    boolean ready=i<3+p;
                    m.status=ready?"READY":"PROCESSING";if(!ready)m.failureStage="SYNC";
                    sync(id,"VIDEO",ready?"UPLOADED":"UNCERTAIN",ready?"video-"+id:null);
                    s.materials.add(m);
                }
            }
            ProductGeneration.summarize(s);
        });
        assertEquals("QUEUED",service.publish(tenant,"plan",request).publishStatus);
        for(String id:List.of("123-3","123-4","124-4")){
            service.preparePublish(state());
            assertTrue(store.queued().isEmpty());
            sync(id,"VIDEO","UPLOADED","video-"+id);
        }
        service.preparePublish(state());
        var send=store.queued().getFirst();
        var groups=json.readTree(send.payload()).path("multi_product_creative_list");
        assertEquals(2,groups.size());groups.forEach(g->assertEquals(5,g.path("video_material").size()));
        assertFalse(state().productRunsActive);
        service.send(send);service.send(send);
        verify(fixture.gateway,times(1)).create(any(),any(),any(),any());verifyNoInteractions(engine);
    }
    @Test void permissionLossStopsBeforeTheRequestAndReleasesTheDraft()throws Exception{
        setup("MySQL",false);
        service.publish(tenant,"plan",request);
        doThrow(new BizException(403,"denied")).when(billing).assertWritable(any(),any(),any());
        service.preparePublish(state());
        assertEquals("FAILED",state().publishStatus);
        assertTrue(store.waitingForMedia().isEmpty());assertTrue(store.queued().isEmpty());
        verify(fixture.gateway,never()).create(any(),any(),any(),any());
    }
    @Test void evenSameRevisionCannotSubstituteAnotherFile()throws Exception{
        setup("PostgreSQL",false);
        service.publish(tenant,"plan",request);
        store.mutate("tenant","plan",1,s->s.materials.getLast().videoAssetId="other-file");
        service.preparePublish(state());
        assertEquals("FAILED",state().publishStatus);assertTrue(store.queued().isEmpty());
        verify(fixture.gateway,never()).create(any(),any(),any(),any());
    }
    @Test void missingCreationReceiptNeverRequeuesAnAd()throws Exception{
        setup("MySQL",false);
        service.publish(tenant,"plan",request);
        sync("v2","VIDEO","UPLOADED","video-two");sync("c2","IMAGE","UPLOADED","cover-two");
        service.preparePublish(state());
        var send=store.queued().getFirst();
        when(fixture.gateway.create(any(),any(),any(),any())).thenThrow(new BizException(1523,"timeout"));
        service.send(send);service.send(send);
        assertEquals("UNCERTAIN",state().publishStatus);
        assertTrue(store.waitingForMedia().isEmpty());assertTrue(store.queued().isEmpty());
        verify(fixture.gateway,times(1)).create(any(),any(),any(),any());
    }
    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void waitsForBothVideoAndCoverThenSendsTheWholePackageOnce(String mode)throws Exception{
        setup(mode,"MySQL".equals(mode));
        assertEquals("QUEUED",service.publish(tenant,"plan",request).publishStatus);
        assertEquals("QUEUED",service.publish(tenant,"plan",request).publishStatus);
        var pending=store.waitingForMedia().getFirst();
        assertFalse(store.claimPublish("tenant",request.requestKey()));
        service.preparePublish(pending);
        assertTrue(store.queued().isEmpty());
        sync("v2","VIDEO","UPLOADED","video-two");
        service.preparePublish(state());assertTrue(store.queued().isEmpty());
        verify(fixture.gateway,never()).create(any(),any(),any(),any());
        sync("c2","IMAGE","UPLOADED","cover-two");
        service.preparePublish(state());service.preparePublish(pending);
        assertTrue(store.waitingForMedia().isEmpty());assertEquals(1,store.queued().size());
        var send=store.queued().getFirst();
        var videos=json.readTree(send.payload()).at("/multi_product_creative_list/0/video_material");
        assertEquals(2,videos.size());assertEquals("video-two",videos.get(1).get("video_id").asText());
        assertEquals("cover-two",videos.get(1).get("video_cover_id").asText());
        service.send(send);service.send(send);
        assertEquals("CREATED",state().publishStatus);assertEquals(2,state().activeMaterials().size());
        verify(fixture.gateway,times(1)).create(any(),any(),any(),any());verifyNoInteractions(engine);
    }
}
