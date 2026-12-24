package com.lynx.ad.modules.delivery;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice;
import com.lynx.ad.modules.delivery.api.dto.CreationView;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.service.PublishedEditTitles;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CreationViewTest {
    @Test void additionReturnsOnlyTheSettledTotal() {
        var addition = new CreationState.GenerationAddition();
        addition.type = "VIDEO";
        addition.status = "SUCCEEDED";
        addition.chargedPoints = BigDecimal.valueOf(2700);
        var state = new CreationState();
        state.generationAdditions.add(addition);
        var payload = new ObjectMapper().valueToTree(CreationView.of(state).generationAdditions().getFirst());
        assertEquals(2700, payload.path("chargedPoints").asInt());
        assertFalse(payload.has("pointsPerSecond"));
        assertFalse(payload.has("billedSeconds"));
    }

    @Test void revisionFailureOnlyShowsTheMatchingSafeReasonAndActualSettlement() {
        var s=new CreationState();
        var r=s.regeneration=new CreationState.Regeneration();
        r.requestId="current";r.sourceId="source";r.status="FAILED";r.chargeKey="internal-charge";
        s.generationIssues.add(new CreationState.GenerationIssue("p","商品","余额不足","VIDEO",null,"旧版本","revision:old"));
        s.generationIssues.add(new CreationState.GenerationIssue("p","商品","生成服务暂时不可用 (ReadError)","VIDEO",null,"新版本","revision:current"));
        var view=CreationView.of(s).materialRevision();
        assertEquals("生成服务暂时不可用",view.error());
        assertNull(view.chargedPoints());
        r.chargedPoints=BigDecimal.ZERO;
        assertEquals(BigDecimal.ZERO,CreationView.of(s).materialRevision().chargedPoints());
        assertFalse(new ObjectMapper().valueToTree(view).has("chargeKey"));
    }
    @Test void retiredAnalysisDoesNotHideTheBasicEligibilityCheck() throws Exception {
        var json=new ObjectMapper();var state=new CreationState();state.analysisStatus="SUCCEEDED";
        state.products.add(ProductBasicAnalysisTest.valid("123"));
        state.analysis=json.readTree("{\"processing\":{\"inference_error\":\"JSONDecodeError\"}}");
        var view=CreationView.of(state);
        assertEquals("NONE",view.analysisStatus());
        assertNull(view.analysisError());
        assertNull(view.analysis());
        assertTrue(view.basicAnalysis().canContinue());assertEquals("123",view.products().getFirst().qcProductId());
        assertEquals("SUCCEEDED",state.analysisStatus);assertNull(state.analysisError);
    }
    @Test void legacyAnalysisDetailsAreHiddenWithoutRewritingTheStoredDraft() throws Exception {
        var json=new ObjectMapper();var state=new CreationState();state.analysisStatus="SUCCEEDED";
        state.analysis=json.readTree("{\"processing\":{\"inference_error\":\"ValueError\"},\"selection_analysis\":{}}");
        var view=CreationView.of(state);
        assertEquals("NONE",view.analysisStatus());assertNull(view.analysisError());assertNull(view.analysis());
        assertEquals("SUCCEEDED",state.analysisStatus);assertNull(state.analysisError);
        assertNotNull(state.analysis);
        state.analysisStatus="RUNNING";
        assertEquals("NONE",CreationView.of(state).analysisStatus());
    }
    @Test void generatedVideoImageAndCarouselNamesShowOnlyProductNameWithoutChangingIdsOrAdvertisingText() throws Exception {
        var state=new CreationState();state.products.add(new CreationState.Product("123","123","20寸折叠自行车",null,null,null,null,null,java.util.List.of(),java.util.List.of()));
        for(String type:java.util.List.of("VIDEO","VIDEO","IMAGE","CAROUSEL")) {
            var material=new CreationState.Material();material.id="material-"+state.materials.size();material.engineMaterialId=material.id;
            material.productId="123";material.type=type;material.title="同一个广告标题";material.titles=java.util.List.of(material.title);state.materials.add(material);
        }
        var view=CreationView.of(state);var names=view.materials().stream().map(CreationView.MaterialView::displayName).toList();
        assertEquals(java.util.List.of("20寸折叠自行车","20寸折叠自行车","20寸折叠自行车","20寸折叠自行车"),names);
        assertEquals(state.materials.stream().map(m->m.id).toList(),view.materials().stream().map(CreationView.MaterialView::id).toList());
        assertTrue(view.materials().stream().allMatch(m->m.title().equals("同一个广告标题")&&m.titles().equals(java.util.List.of("同一个广告标题"))));
        state.materials.removeFirst();state.materials.getFirst().title="修改后的广告标题";
        var restored=new ObjectMapper().readValue(new ObjectMapper().writeValueAsString(state),CreationState.class);
        assertEquals(names.get(1),CreationView.of(restored).materials().getFirst().displayName());
    }
    @Test void manualMaterialNamesRemainTheUsersOwnTextAndUnicodeNamesAreNotSplit() {
        var state=new CreationState();state.products.add(new CreationState.Product("123","123","🚲".repeat(24),null,null,null,null,null,java.util.List.of(),java.util.List.of()));
        var generated=new CreationState.Material();generated.id="ai";generated.type="IMAGE";generated.productId="123";generated.engineMaterialId="ai";state.materials.add(generated);
        var manual=new CreationState.Material();manual.id="manual";manual.title="用户上传的图片名称";state.materials.add(manual);
        var view=CreationView.of(state);assertTrue(view.materials().getFirst().displayName().contains("🚲".repeat(20)+"…"));
        assertEquals("用户上传的图片名称",view.materials().getLast().displayName());assertNull(manual.engineMaterialId);
    }
    @Test void deliverySourceSurvivesStorageAndIsVisibleWithoutInternalCertificates() throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();var s=new CreationState();
        var m=new CreationState.Material();m.id="base";m.type="IMAGE";
        m.deliverySource="product_reference";m.deliveryMode="image_only";m.deliveryFamilyId="family";
        m.typographyStatus="pending";
        s.materials.add(m);
        var restored=json.readValue(json.writeValueAsString(s),CreationState.class);
        var browser=json.valueToTree(CreationView.of(restored));
        assertEquals("product_reference",browser.path("materials").get(0).path("deliverySource").asText());
        assertEquals("image_only",browser.path("materials").get(0).path("deliveryMode").asText());
        assertEquals("pending",browser.path("materials").get(0).path("typographyStatus").asText());
    }
    @Test void pricesPersistWithExactIdsAndOlderSnapshotsRemainReadable() throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();
        var old=json.readValue("{\"productId\":\"3841023363610968621\",\"qcProductId\":\"3841023363610968621\",\"name\":\"手套\",\"tags\":[],\"unavailableReasons\":[]}",CreationState.Product.class);
        assertNull(old.priceInfo());
        var quote=new com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice(new java.math.BigDecimal("17.89"),new java.math.BigDecimal("19.89"),null,"QIANCHUAN_AVAILABLE",java.time.Instant.parse("2026-10-11T14:00:00Z"),false);
        var product=new CreationState.Product(old.productId(),old.qcProductId(),old.name(),quote.minPrice(),null,null,null,null,java.util.List.of(),java.util.List.of(),quote,null);
        var restored=json.readValue(json.writeValueAsString(product),CreationState.Product.class);
        assertEquals(product,restored);assertEquals("3841023363610968621",restored.qcProductId());
    }
    @Test void publishedEditWithSavedPriceTimestampRestoresItsRegeneratedTitleAndRetainedMedia() {
        var original = new CreationState();
        original.planId = "published";
        var price = new PlatformProductPrice(new BigDecimal("30.00"), new BigDecimal("30.00"), null,
                "QIANCHUAN_AVAILABLE", Instant.parse("2026-12-04T14:14:55.123Z"), false);
        original.products.add(new CreationState.Product("123", "123", "温感变色润唇膏", price.minPrice(),
                null, null, null, null, List.of(), List.of(), price, null));
        var pool = new CreationState.TitlePool();
        pool.customTitles.add("短标题"); // Unchanged historical title is not a save blocker.
        pool.customTitles.add("韩姬莲润唇膏，日常出门随身补涂");
        original.titlePools.put("123", pool);
        var video = new CreationState.Material();
        video.id = "existing-video"; video.type = "VIDEO"; video.productId = "123"; video.videoAssetId = "existing-file";
        original.materials.add(video);

        for (boolean numericTimestamp : List.of(false, true)) {
            var writer = new ObjectMapper().registerModule(new JavaTimeModule())
                    .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, numericTimestamp);
            var edit = writer.convertValue(original, CreationState.class);
            edit.planId = "working-copy";
            edit.publishedEdit = new CreationState.PublishedEdit();
            edit.publishedEdit.targetPlanId = original.planId;
            edit.publishedEdit.planStatus = "PAUSED";
            edit.publishedEdit.original = writer.valueToTree(original);
            var title = "温感变色润唇膏，素颜出门随身补涂";
            edit.titlePools.get("123").customTitles.set(1, title);

            var view = CreationView.of(edit);
            assertEquals("working-copy", view.planId());
            assertEquals("published", view.contentEdit().targetPlanId());
            assertEquals("DRAFT", view.contentEdit().status());
            assertEquals("PAUSED", view.contentEdit().planStatus());
            assertEquals(Set.of("existing-video"), view.contentEdit().retainedMaterialIds());
            assertTrue(view.contentEdit().titleIssues().isEmpty());
            assertEquals(List.of("短标题", title), view.titlePools().get("123").customTitles());
            assertEquals(price.fetchedAt(), PublishedEditTitles.original(edit).products.getFirst().priceInfo().fetchedAt());
        }
    }
    @Test void browserReceivesPreviewButNotWorkerStateOrSourceDownloadUrls() throws Exception {
        var s = new CreationState();
        s.planId = "plan"; s.tenantId = "tenant"; s.userId = "owner"; s.engineJobId = "internal-job";
        var m = new CreationState.Material(); m.id = "material"; m.previewUrl = "https://platform.test/preview";
        m.text = "图文正文";
        m.sourceUrls.put("VIDEO", "https://engine.test/private-download?signature=private");
        m.importedAssets.put("VIDEO", "internal-asset"); s.materials.add(m);
        var wire = new ObjectMapper().valueToTree(CreationView.of(s));
        assertEquals("https://platform.test/preview", wire.path("materials").get(0).path("previewUrl").asText());
        assertEquals("图文正文", wire.path("materials").get(0).path("text").asText());
        assertFalse(wire.has("tenantId")); assertFalse(wire.has("engineJobId")); assertFalse(wire.has("feedback"));
        assertFalse(wire.toString().contains("private-download")); assertFalse(wire.toString().contains("internal-asset"));
        // Projecting the API response must not destroy the persisted worker inputs.
        assertEquals(1, m.sourceUrls.size()); assertEquals(1, m.importedAssets.size());
    }
}
