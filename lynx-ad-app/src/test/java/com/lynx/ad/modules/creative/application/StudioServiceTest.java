package com.lynx.ad.modules.creative.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.MediaCost;
import com.lynx.ad.modules.creative.application.StudioService.*;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.creative.infrastructure.persistence.StudioOrders;
import com.lynx.ad.modules.creative.infrastructure.persistence.StudioOrders.Order;
import com.lynx.ad.modules.delivery.domain.model.CreationState.Product;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class StudioServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final GenerationCharges charges = mock(GenerationCharges.class);
    private final StudioOrders orders = mock(StudioOrders.class);
    private final CreationEngineClient engine = mock(CreationEngineClient.class);
    private final CreationQianchuanGateway catalog = mock(CreationQianchuanGateway.class);
    private final StudioService service = new StudioService(engine, catalog, mock(AccountBindingRegistry.class),
            charges, orders, mock(CreationAssetImporter.class), mock(AssetUploadService.class),
            new TransactionTemplate(mock(PlatformTransactionManager.class)), json);
    private static final String ID = "std_" + "a".repeat(32);
    private static final Scope ME = new Scope("shop", "actor");
    private final Script script = new Script("这双尖头鞋搭配通勤装的效果", List.of(
            new Shot(8,"整体展示鞋子穿搭",""), new Shot(7,"侧面跟拍落地","看看鞋跟")));
    private final ObjectNode job = json.createObjectNode().put("id", ID).put("model", "happywan")
            .put("binding","account").put("seconds",15).put("productId","p").put("aweme","handle")
            .put("phase","ready").put("approval","approved");

    private void enable() {
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "tenants", "shop");
        job.putArray("ideas").addObject();
        when(engine.get(anyString())).thenAnswer(c -> job.deepCopy());
    }

    @Test void gatedAndCheckedBeforeQuoting() {
        assertFalse(service.available("shop"));
        assertThrows(BizException.class, () -> service.history(ME,"account"));
        verifyNoInteractions(engine);
        enable();
        assertFalse(service.available("other"));
        assertEquals(15,StudioService.validate(script));
        var longScript = new Script(script.title(), List.of(
                new Shot(30,"全身穿搭",""),new Shot(16,"侧面展示","")));
        assertThrows(BizException.class, () -> service.quote(ME,ID,new Selection(0,longScript)));
        assertThrows(BizException.class, () -> service.quote(ME, ID, new Selection(1,script)));
        assertThrows(BizException.class, () -> service.detail(ME, "../generation"));
        verifyNoInteractions(charges);
    }

    @Test void clipcatSearchChecksScopeAndUsesOnlyCatalogMetadata() {
        var query=new TemplateSearch("account","handle","p","通勤","","",1);
        assertThrows(BizException.class, () -> service.templates(ME,query));
        enable();
        assertThrows(BizException.class, () -> service.templates(ME,query));
        verifyNoInteractions(engine);
        var product = new Product("p","p","通勤鞋",null,null,"https://example.com/a.jpg","女鞋",null,List.of(),List.of());
        when(catalog.selected(any(),any(),any(),any())).thenReturn(List.of(product));
        service.templates(ME,query);
        verify(charges,times(2)).validatePlanningScope("shop","account","actor");
        verify(engine).post("/api/v1/studio/templates",json.createObjectNode()
                .put("name","通勤鞋").put("category","女鞋").put("query","通勤")
                .put("vertical","").put("style","").put("page",1));
        assertThrows(BizException.class, () -> service.start(ME,new Start(ID.substring(4),"account","handle",
                "p","clipcat","","story-only",true)));
    }

    @Test void fractionalShotsKeepTheirTimingAndDoNotUseDeliveryTitleLimits() throws Exception {
        enable();
        var revised = new Script("鞋",List.of(new Shot(1.5,"鞋","展示鞋跟落地的细节".repeat(20)),
                new Shot(12.25,"全身展示".repeat(80),""),new Shot(0.75,"近景","")));
        var estimate = service.quote(ME,ID,new Selection(0,revised));
        assertEquals(15,estimate.seconds());
        assertEquals(MediaCost.video("happywan",720,BigDecimal.ZERO,BigDecimal.valueOf(15)),estimate.points());
        var captor = ArgumentCaptor.forClass(Order.class);
        verify(orders).quote(captor.capture());
        var payload = json.readTree(captor.getValue().payload());
        assertEquals(15,payload.path("seconds").asInt());
        assertEquals(1.5,payload.at("/script/shots/0/seconds").asDouble());
        assertEquals(0.75,payload.at("/script/shots/2/seconds").asDouble());
        assertEquals(14,StudioService.validate(new Script("通勤".repeat(110),List.of(
                new Shot(0.1,"走",""),new Shot(0.2,"停",""),new Shot(13.7,"转","")))));
        assertEquals(2,StudioService.validate(new Script("鞋",List.of(new Shot(.3,"走",""),new Shot(.4,"停","")))));
        for(double invalid : new double[]{0,-1,Double.NaN,Double.POSITIVE_INFINITY,44.01})
            assertThrows(BizException.class,()->StudioService.validate(new Script("鞋",List.of(
                    new Shot(invalid,"走",""),new Shot(1,"停","")))));
    }

    @Test void quoteUsesEditedShotsInsteadOfLegacyPreset() throws Exception {
        enable();
        var revised = new Script(script.title(),List.of(script.shots().get(0),new Shot(11,"侧面跟拍落地","看看鞋跟")));
        var estimate = service.quote(ME,ID,new Selection(0,revised));
        assertEquals(MediaCost.video("happywan",720,BigDecimal.ZERO,BigDecimal.valueOf(19)),estimate.points());
        var captor = ArgumentCaptor.forClass(Order.class);
        verify(orders).quote(captor.capture());
        var payload = json.readTree(captor.getValue().payload());
        assertEquals(19,payload.path("seconds").asInt());
        verify(engine).post(endsWith("/validate"),argThat(body -> captor.getValue().payload().equals(body.toString())));
    }

    @Test void approvalIsBoundToProductAndReplaysDoNotDispatch() {
        enable();
        var product = new Product("p","p","通勤鞋",null,null,"https://example.com/a.jpg","鞋",null,List.of(),List.of());
        when(catalog.selected(any(),any(),any(),any())).thenReturn(List.of(product));
        when(engine.post(eq("/api/v1/studio/jobs"),any())).thenAnswer(c -> {
            ObjectNode request = c.getArgument(1);
            assertFalse(request.has("seconds"));
            job.putNull("seconds");
            job.put("evidence",request.path("evidence").asText());
            return job;
        });
        service.start(ME,new Start(ID.substring(4),"account","handle","p","original","","",true));
        Estimate estimate = service.quote(ME, ID, new Selection(0,script));
        var captor = ArgumentCaptor.forClass(Order.class);
        verify(orders).quote(captor.capture());
        var o = captor.getValue();
        var accept = new Accept(estimate.approval(),estimate.points(),true);
        var units = Map.of(MediaCost.HAPPY,o.points());
        when(orders.find(eq("shop"),eq("actor"),eq(ID),anyBoolean())).thenReturn(Optional.of(o));
        var restored=service.detail(ME,ID);
        assertEquals(estimate.approval(),restored.at("/estimate/approval").asText());
        assertEquals(15,restored.at("/estimate/seconds").asInt());
        assertEquals(script.title(),restored.at("/selection/script/title").asText());
        assertFalse(restored.has("evidence"));
        assertFalse(restored.has("operator"));
        when(charges.quote("shop",o.charge())).thenReturn(new GenerationCharges.Quote(null,units,Map.of(MediaCost.HAPPY,BigDecimal.ONE)));
        assertThrows(BizException.class, () -> service.confirm(ME,ID,new Accept("stale",o.points(),true)));
        var evidence = job.path("evidence").asText();
        job.put("evidence","changed");
        assertThrows(BizException.class, () -> service.confirm(ME,ID,accept));
        job.put("evidence",evidence);
        service.confirm(ME,ID,accept);
        verify(orders).change(o,"pending");
        when(orders.find("shop","actor",ID,false)).thenReturn(Optional.of(
                new Order(ID,"shop","actor","account","p",o.approval(),o.payload(),o.points(),"pending",o.title(),null,null)));
        service.confirm(ME,ID,accept);
        verify(charges,times(1)).beginDelivery("shop",o.charge(),"account","actor",units);
        verify(engine,never()).post(endsWith("/confirm"),any());
    }

    @Test void onlyTheVerifiedReceiptIsSettled() {
        enable();
        job.put("phase","succeeded").put("receipt","task").putObject("meter")
                .put("model","happywan").put("task_id","task").put("resolution",720)
                .put("input_seconds","0").put("output_seconds","15");
        int expected = MediaCost.video("happywan",720,BigDecimal.ZERO,BigDecimal.valueOf(15));
        var o = new Order(ID,"shop","actor","account","p","approved","{\"model\":\"happywan\",\"seconds\":15}",expected,"running","标题",null,null);
        when(charges.quote("shop",o.charge())).thenReturn(new GenerationCharges.Quote(null,
                Map.of(MediaCost.HAPPY,expected),Map.of(MediaCost.HAPPY,BigDecimal.ONE)));
        when(orders.change(o,"succeeded")).thenReturn(true,false);
        when(charges.receipt("shop",o.charge())).thenReturn(new GenerationCharges.Receipt(BigDecimal.valueOf(expected),null,null));
        service.advance(o);
        service.advance(o);
        verify(charges,times(1)).finishMeasured("shop",o.charge(),
                new GenerationCharges.MeasuredUsage(Map.of(MediaCost.HAPPY,expected),List.of()));
    }

    @Test void conflictingMeterOrMissingHoldNeverSettles() {
        enable();
        var meter=job.put("phase","succeeded").put("receipt","task").putObject("meter")
                .put("model","happywan").put("task_id","task").put("resolution",720)
                .put("input_seconds","0").put("output_seconds","15");
        int expected=MediaCost.video("happywan",720,BigDecimal.ZERO,BigDecimal.valueOf(15));
        var o=new Order(ID,"shop","actor","account","p","approved","{\"model\":\"happywan\",\"seconds\":15}",expected,"running","标题",null,null);
        service.advance(o);
        when(charges.quote("shop",o.charge())).thenReturn(new GenerationCharges.Quote(null,
                Map.of(MediaCost.HAPPY,expected),Map.of(MediaCost.HAPPY,BigDecimal.ONE)));
        meter.put("output_seconds","1");
        service.advance(o);
        meter.put("output_seconds","15").put("task_id","other");
        service.advance(o);
        verify(orders,times(3)).change(o,"unverified");
        verify(charges,never()).finishMeasured(any(),any(),any());
    }

    @Test void recheckUsesExistingHoldAndNeverConfirmsAgain() {
        enable();
        var o=new Order(ID,"shop","actor","account","p","approved","{}",90,"uncertain","标题",null,null);
        when(orders.find("shop","actor",ID,false)).thenReturn(Optional.of(o));
        job.put("phase","uncertain");
        assertThrows(BizException.class,()->service.recheck(ME,ID));
        job.put("canRecheck",true);
        service.recheck(ME,ID);
        verify(charges).validate("shop",o.charge());
        verify(orders).change(o,"rechecking");
        var retry=new Order(ID,"shop","actor","account","p","approved","{}",90,"rechecking","标题",null,null);
        service.advance(retry);
        job.put("phase","polling").put("canRecheck",false);
        service.advance(retry);
        verify(engine,times(1)).post(endsWith("/recheck"),eq(Map.of("store_id","shop","actor","actor",
                "account_id","account","approval","approved","operator",Map.of("user_id","actor"))));
        verify(engine,never()).post(endsWith("/confirm"),any());
        verify(charges,never()).beginDelivery(any(),any(),any(),any(),any());
    }

    @Test void historyNeverReportsSettlingOrUnverifiedAsAvailable() {
        enable();
        var list=json.createObjectNode();
        list.putArray("items").add(job.put("phase","succeeded"));
        when(engine.get(anyString())).thenReturn(list);
        when(orders.phases("shop","actor","account",List.of(ID))).thenReturn(Map.of(ID,"unverified"));
        assertEquals("unverified",service.history(ME,"account").at("/items/0/phase").asText());
    }

    @Test void onlyOwnedCompletedFilmsCanBeSelectedForDraft() {
        enable();
        assertThrows(BizException.class,()->service.savedFilm(ME,ID));
        var o=new Order(ID,"shop","actor","account","p","approved","{\"aweme\":\"handle\"}",90,"succeeded","标题","video","cover");
        when(orders.find("shop","actor",ID,false)).thenReturn(Optional.of(o));
        assertEquals(new SavedFilm("account","handle","p","video","cover","标题"),service.savedFilm(ME,ID));
        when(orders.byVideo("shop","video")).thenReturn(Optional.of(o));
        var studio=new StudioMaterials(orders,json);
        assertEquals("handle",studio.resolve("shop","account","p","video").aweme());
        assertThrows(BizException.class,()->studio.resolve("shop","account","other","video"));
        verifyNoInteractions(engine);
    }

    @Test void missingMeterDoesNotChargeOrReleaseTheAsset() {
        enable();
        job.put("phase","succeeded").put("receipt","task").putObject("delivery").put("video_url","private");
        var o = new Order(ID,"shop","actor","account","p","approved","{\"model\":\"happywan\"}",9000,"running","标题",null,null);
        when(charges.quote("shop",o.charge())).thenReturn(new GenerationCharges.Quote(null,Map.of(),Map.of()));
        service.advance(o);
        verify(orders).change(o,"unverified");
        verify(charges,never()).finishMeasured(any(),any(),any());
        when(orders.find("shop","actor",ID,false)).thenReturn(Optional.of(o));
        var detail = service.detail(ME,ID);
        assertEquals("settling",detail.path("phase").asText());
        assertFalse(detail.has("delivery"));
        assertFalse(detail.has("receipt"));
        assertThrows(BizException.class, () -> service.save(ME,ID,0));
    }
}
