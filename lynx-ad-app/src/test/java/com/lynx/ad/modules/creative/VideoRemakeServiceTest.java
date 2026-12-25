package com.lynx.ad.modules.creative;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.creative.application.LibraryQueryService;
import com.lynx.ad.modules.creative.application.AssetUploadService;
import com.lynx.ad.modules.creative.application.CreationAssetImporter;
import com.lynx.ad.modules.creative.application.VideoRemakeService;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.creative.infrastructure.adapter.VideoRemakeSchedulingConfiguration;
import com.lynx.ad.modules.creative.infrastructure.persistence.VideoRemakeStore;
import com.lynx.ad.modules.creative.infrastructure.persistence.VideoRemakeStore.Task;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.delivery.domain.model.CreationState.Product;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import com.lynx.ad.modules.tenant.infrastructure.persistence.InboxOutboxStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class VideoRemakeServiceTest {
    private static final String ID = "10000000-0000-0000-0000-000000000001";
    private static final String ENGINE = "rpt_11111111111111111111111111111111";
    private static final String TASK_PATH = "/tasks/" + ENGINE;
    private static final String AUTO_TEMPLATE_REQUEST = """
            {"follow_source":true,"template_driven":true,"_template_auto_confirm":true}
            """;
    private static final BigDecimal RATE = BigDecimal.valueOf(240);
    private final ObjectMapper json = new ObjectMapper();
    private final CreationEngineClient engine = mock(CreationEngineClient.class);
    private final VideoRemakeStore store = mock(VideoRemakeStore.class);
    private final GenerationCharges charges = mock(GenerationCharges.class);
    private final CreationQianchuanGateway catalog = mock(CreationQianchuanGateway.class);
    private final LibraryQueryService library = mock(LibraryQueryService.class);
    private final AssetUploadService assets = mock(AssetUploadService.class);
    private final InboxOutboxStore inbox = mock(InboxOutboxStore.class);
    private final VideoRemakeService service = serviceWith(store);

    private VideoRemakeService serviceWith(VideoRemakeStore store) {
        return new VideoRemakeService(engine, catalog,
            mock(AccountBindingRegistry.class), mock(WorkspaceAccess.class), charges, new WorkspacePricing(), store,
            mock(CreationAssetImporter.class), assets, library, new TransactionTemplate() {
                @Override public <T> T execute(TransactionCallback<T> action) {
                    return action.doInTransaction(new SimpleTransactionStatus());
                }
            }, json, inbox);
    }

    @ParameterizedTest
    @CsvSource({"PostgreSQL", "MySQL"})
    void overlayConsentOnlyAdmitsSameActorsMatchingVideoWhenWorkerReady(String mode) throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:overlay_" + java.util.UUID.randomUUID() + ";MODE=" + mode, "sa", "");
        try (var connection = ds.getConnection()) {
            var jdbc = new JdbcTemplate(ds);
            String folder = "db/migration" + ("MySQL".equals(mode) ? "-mysql/" : "/");
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(folder + "V59__creative_video_remake.sql"));
            for (var column : List.of("source_url", "source_platform", "download_method", "content_sha256"))
                jdbc.execute("ALTER TABLE creative_video_remake_upload ADD COLUMN " + column + " VARCHAR(1024)");
            jdbc.execute("CREATE TABLE sys_tenant(id VARCHAR(128) PRIMARY KEY)");
            jdbc.update("INSERT INTO sys_tenant(id) VALUES('tenant')");
            var db = new VideoRemakeStore(jdbc);
            String source = "rpa_" + "0".repeat(32), matched = "rpa_" + "5".repeat(32);
            for (int n = 0; n <= 5; n++) {
                String id = "rpa_" + String.valueOf(n).repeat(32);
                var tenant = n == 1 ? "other" : "tenant";
                db.recordUpload(tenant, n == 2 ? "other" : "actor", n == 3 ? "other" : "binding", id, "video");
                db.finishUpload(tenant, id, id);
                db.recordUploadSource(tenant, id, n == 4 ? "other" : "same-link", "douyin", "engine");
                db.recordDigest(tenant, id, id, String.valueOf(n).repeat(64));
            }
            var api = serviceWith(db);
            var product = new Product("p", "123", "水杯", null, null, "https://example.com/cover.png",
                    "家居", null, List.of(), List.of());
            when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
            var capabilities = json.createObjectNode().put("source_matching_available", true)
                    .put("product_people_supported", true).put("model_profile", "happywan_remake_v1");
            when(engine.remake("GET", "/capabilities", null)).thenReturn(capabilities);
            var body = """
                    {"requestId":"%s","bindingId":"binding","awemeId":"douyin","productId":"123","referenceId":"%s",
                     "productPeopleMode":"none","rightsConfirmed":true,"followSource":true,
                     "remake":{"mode":"auto","audio":"silent","orientation":"source","start":0,"processPlatformOverlay":true}}
                    """;
            var request = json.readValue(body.formatted(ID, source), VideoRemakeService.Start.class);
            assertThrows(BizException.class, () -> api.create("tenant", "actor", request));
            verify(charges, never()).admitPlanning(any(), any(), any(), any());
            capabilities.put("platform_overlay_supported", true);
            api.create("tenant", "actor", request);
            var intent = json.readTree(db.find("tenant", ID, false).orElseThrow().request()).path("remake");
            assertTrue(intent.path("process_platform_overlay").asBoolean());
            assertEquals(matched, intent.path("matching_source_id").asText());
            assertFalse(json.readTree(db.find("tenant", ID, false).orElseThrow().request()).has("catalog_portrait_confirmed"));
            jdbc.update("DELETE FROM creative_video_remake_upload WHERE asset_id=?", matched);
            assertTrue(db.matchingVideo("tenant", "actor", "binding", source).isEmpty());
            var retry = json.readValue(body.formatted(java.util.UUID.randomUUID(), source), VideoRemakeService.Start.class);
            assertEquals("duplicate_active", api.create("tenant", "actor", retry).stage());
            verify(charges, times(1)).admitPlanning(any(), any(), any(), any());
            capabilities.put("catalog_cast_supported", true);
            String job = java.util.UUID.randomUUID().toString();
            var auto = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(body.formatted(job, source));
            auto.put("productPeopleMode", "auto");
            assertThrows(BizException.class, () -> api.create("tenant", "actor", json.treeToValue(auto, VideoRemakeService.Start.class)));
            auto.put("portraitTermsConfirmed", true);
            api.create("tenant", "actor", json.treeToValue(auto, VideoRemakeService.Start.class));
            assertTrue(json.readTree(db.find("tenant", job, false).orElseThrow().request()).path("catalog_portrait_confirmed").asBoolean());
        }
    }

    @ParameterizedTest
    @CsvSource({"PostgreSQL", "MySQL"})
    void warnsWithinSameAccountBeforeAdmissionAndNeverRepostsAnUnknownReceipt(String mode) throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:remake_" + java.util.UUID.randomUUID() + ";MODE=" + mode, "sa", "");
        try (var connection = ds.getConnection()) {
            var jdbc = new JdbcTemplate(ds);
            String folder = "db/migration" + ("MySQL".equals(mode) ? "-mysql/" : "/");
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(folder + "V59__creative_video_remake.sql"));
            jdbc.execute("ALTER TABLE creative_video_remake_upload ADD COLUMN source_url VARCHAR(1024)");
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(folder + "V101__remake_upload_digest.sql"));
            jdbc.execute("CREATE TABLE sys_tenant(id VARCHAR(128) PRIMARY KEY)");
            jdbc.update("INSERT INTO sys_tenant(id) VALUES('tenant')");
            var db = new VideoRemakeStore(jdbc);
            var api = serviceWith(db);
            String original = "rpa_" + "1".repeat(32), reupload = "rpa_" + "2".repeat(32);
            for (String asset : List.of(original, reupload)) {
                db.recordUpload("tenant", "actor", "binding", asset, "video");
                db.finishUpload("tenant", asset, asset);
                db.recordDigest("tenant", asset, asset, "f".repeat(64));
            }
            var product = new Product("p", "123", "水杯", null, null, "https://example.com/cover.png",
                    "家居", null, List.of(), List.of());
            when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
            when(engine.remake("GET", "/capabilities", null)).thenReturn(json.createObjectNode()
                    .put("source_matching_available", true).put("product_people_supported", true)
                    .put("model_profile", "happywan_remake_v1"));
            String body = """
                    {"requestId":"%s","bindingId":"binding","awemeId":"douyin","productId":"123","referenceId":"%s",
                     "productPeopleMode":"none","rightsConfirmed":true,"followSource":true,
                     "remake":{"mode":"auto","audio":"%s","orientation":"source","start":0}}
                    """;
            var type = VideoRemakeService.Start.class;
            var first = json.readValue(body.formatted(ID, original, "auto"), type);
            String next = java.util.UUID.randomUUID().toString();
            var matching = json.readValue(body.formatted(next, reupload, "auto"), type);
            assertEquals(ID, api.create("tenant", "actor", first).id());
            assertNull(api.create("tenant", "actor", first).stage());
            assertTrue(db.inProgress("tenant", "other", "binding").isEmpty());
            assertTrue(db.inProgress("tenant", "actor", "other").isEmpty());
            assertTrue(db.inProgress("other", "actor", "binding").isEmpty());
            assertThrows(BizException.class, () -> api.create("tenant", "other", matching, ID));
            var warning = api.create("tenant", "actor", matching);
            assertEquals("duplicate_active", warning.stage());
            assertEquals(ID, warning.id());
            assertEquals(ID, api.create("tenant", "actor", matching, next).id());
            verify(charges, times(1)).admitPlanning(any(), any(), any(), any());
            assertEquals(next, api.create("tenant", "actor", matching, ID).id());
            jdbc.update("UPDATE creative_video_remake SET phase='GENERATING',error_message=? WHERE id=?",
                    "原提交结果待确认，未重复提交", ID);
            String third = java.util.UUID.randomUUID().toString();
            var retry = json.readValue(body.formatted(third, reupload, "auto"), type);
            assertEquals("duplicate_receipt_pending", api.create("tenant", "actor", retry, ID).stage());
            verify(charges, times(2)).admitPlanning(any(), any(), any(), any());
            var changed = json.readValue(body.formatted(third, reupload, "silent"), type);
            assertEquals(third, api.create("tenant", "actor", changed).id());
            jdbc.update("UPDATE creative_video_remake SET phase='SUCCEEDED'");
            String finalId = java.util.UUID.randomUUID().toString();
            assertEquals(finalId, api.create("tenant", "actor", json.readValue(body.formatted(finalId, reupload, "auto"), type)).id());
            verify(charges, times(4)).admitPlanning(any(), any(), any(), any());
        }
    }

    @Test
    void resumeUsesReviewedCheckpointAndOnlyReservesTheUnfinishedWork() {
        String hash = "a".repeat(64);
        var original = new Task("tenant", ID, "actor", "binding", "商品", ENGINE, "FAILED", "{}", "{}", null,
                "failed", null, Instant.now());
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(original));
        when(store.find("tenant", ID, true)).thenReturn(Optional.of(original));
        when(engine.remake("GET", TASK_PATH + "/resume-preview?store_id=tenant", null)).thenReturn(json.createObjectNode()
                .put("checkpoint", hash).put("retained_seconds", 10).put("remaining_seconds", 50)
                .put("total_seconds", 60).put("remaining_images", 5));
        var points = BigDecimal.valueOf(2075);
        when(charges.remakeContinuationQuote("tenant", "remake:" + ID, 60, 50, 5)).thenReturn(
                new GenerationCharges.Quote(null, Map.of("video", 1), Map.of("video", points)));
        assertEquals(10, service.continuationPreview("tenant", "actor", ID).retainedSeconds());
        assertThrows(BizException.class, () -> service.continueCheckpoint("tenant", "actor", ID,
                new VideoRemakeService.ContinueCheckpoint(hash, BigDecimal.valueOf(2775))));
        verify(charges, never()).beginRemakeContinuation(any(), any(), any(), any(), any(), anyInt(), anyInt(), anyInt(), any());
        service.continueCheckpoint("tenant", "actor", ID, new VideoRemakeService.ContinueCheckpoint(hash, points));
        verify(charges).beginRemakeContinuation("tenant", "remake:" + ID, "remake-continuation:" + ID, "binding", "actor", 60, 50, 5, points);
        var saved = ArgumentCaptor.forClass(String.class);
        verify(store).queueConfirmation(eq(original), saved.capture());
        assertTrue(saved.getValue().contains("_resume_checkpoint"));
        assertTrue(saved.getValue().contains(hash));
        verify(engine, never()).remake(eq("POST"), any(), any());
    }

    @Test
    void repairRequiresPreviousReleaseAndUsesSeparateIdempotentReservation() {
        String hash = "b".repeat(64), oldHash = "a".repeat(64);
        var prior = new Task("tenant", ID, "actor", "binding", "商品", ENGINE, "FAILED", "{}",
                "{\"_resume_checkpoint\":{\"checkpoint\":\"" + oldHash + "\"},\"_resume_points\":2075}",
                null, "failed image", null, Instant.now());
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(prior));
        when(store.find("tenant", ID, true)).thenReturn(Optional.of(prior));
        when(engine.remake("GET", TASK_PATH + "/resume-preview?store_id=tenant", null)).thenReturn(json.createObjectNode()
                .put("checkpoint", hash).put("reference_repair", true).put("retained_seconds", 10)
                .put("remaining_seconds", 50).put("total_seconds", 60).put("remaining_images", 5));
        var points = BigDecimal.valueOf(2075);
        when(charges.remakeContinuationQuote("tenant", "remake:" + ID, 60, 50, 5)).thenReturn(
                new GenerationCharges.Quote(null, Map.of("video", 1), Map.of("video", points)));
        doThrow(new BizException(1903, "not released")).doNothing().when(charges).requireRemakeReleased("tenant", "remake-continuation:" + ID);
        assertThrows(BizException.class, () -> service.continueCheckpoint("tenant", "actor", ID,
                new VideoRemakeService.ContinueCheckpoint(hash, points)));
        verify(store, never()).queueConfirmation(any(), any());
        service.continueCheckpoint("tenant", "actor", ID, new VideoRemakeService.ContinueCheckpoint(hash, points));
        verify(charges).beginRemakeContinuation("tenant", "remake:" + ID, "remake-reference-repair:" + ID, "binding", "actor", 60, 50, 5, points);
        var saved = ArgumentCaptor.forClass(String.class);
        verify(store).queueConfirmation(eq(prior), saved.capture());
        assertTrue(saved.getValue().contains("_previous_resume"));
        assertTrue(saved.getValue().contains(oldHash));
        assertTrue(saved.getValue().contains("repair-" + ID));
        verify(engine, never()).remake(eq("POST"), any(), any());
    }

    @Test
    void schedulerIsRegisteredWhenItsConfigurationIsComponentScanned() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var scanner = new ClassPathBeanDefinitionScanner(context, false);
            scanner.addIncludeFilter(new AssignableTypeFilter(VideoRemakeSchedulingConfiguration.class));
            scanner.scan(VideoRemakeSchedulingConfiguration.class.getPackageName());
            context.refresh();
            assertEquals("video-remake-",
                    context.getBean("videoRemakeScheduler", ThreadPoolTaskScheduler.class).getThreadNamePrefix());
        }
    }

    @Test
    void capabilityReturnsSpendablePointsAndSourceMatching() {
        var available = new BigDecimal("137.5");
        when(charges.access("tenant")).thenReturn(new GenerationCharges.Access(true, GenerationCharges.BalanceStatus.LOW, available));
        when(engine.remake("GET", "/capabilities", null)).thenReturn(json.createObjectNode()
                .put("ready", true).put("review_worker_ready", true).put("kling_4_available", true)
                .put("source_matching_available", true).put("source_matching_hd", true)
                .put("source_people_supported", true).put("product_people_supported", true));

        var capability = service.capability("tenant");
        assertEquals(available, capability.availablePoints());
        var payload = json.valueToTree(capability);
        assertTrue(payload.has("availablePoints"));
        assertFalse(payload.has("points"));
        assertFalse(payload.has("pointsPerSecond"));
        assertTrue(capability.ready());
        assertTrue(capability.sourceMatchingAvailable());
        assertTrue(capability.sourceMatchingHd());
        assertTrue(capability.sourcePeopleSupported());
        assertTrue(capability.productPeopleSupported());
        assertEquals(BigDecimal.valueOf(1200), service.estimate("tenant", 10, 720, "auto", "auto").points());
        assertEquals(BigDecimal.valueOf(600), service.estimate("tenant", 10, 1080, "auto", "auto").points());
    }

    @Test
    void previewReturnsOnlyTotalForCurrentConfigurationWithoutCreatingATask() {
        when(charges.access("tenant")).thenReturn(new GenerationCharges.Access(true,
                GenerationCharges.BalanceStatus.LOW, BigDecimal.TEN));
        when(engine.remake("GET", "/capabilities", null)).thenReturn(json.createObjectNode()
                .put("ready", true).put("review_worker_ready", true)
                .put("model_profile", "happywan_remake_v1").put("video_model", "happywan-prime"));
        var full = service.estimate("tenant", 10, 720, "auto", "narration");
        assertEquals(2170, full.points().intValueExact());
        assertEquals(1, json.valueToTree(full).size());
        assertEquals(1350, service.estimate("tenant", 10, 720, "idea", "silent").points().intValueExact());
        assertEquals(1210, service.estimate("tenant", 10, 720, "montage", "auto").points().intValueExact());
        assertNull(service.estimate("tenant", 10, 1080, "auto", "auto").points());
        assertThrows(BizException.class, () -> service.estimate("tenant", 1, 720, "edit", "auto"));
        verify(engine, times(4)).remake("GET", "/capabilities", null);
        verify(charges, times(4)).access("tenant");
        verifyNoMoreInteractions(engine, charges);
        verifyNoInteractions(store);
    }

    @Test
    void museCapabilityDoesNotPretendKlingOrArkPortraitSupport() {
        when(charges.access("tenant")).thenReturn(new GenerationCharges.Access(true,
                GenerationCharges.BalanceStatus.SUFFICIENT, BigDecimal.valueOf(1000)));
        when(engine.remake("GET", "/capabilities", null)).thenReturn(json.createObjectNode()
                .put("ready", true).put("review_worker_ready", true).put("kling_4_available", false)
                .put("muse_available", true).put("model_profile", "muse_all_v1")
                .put("source_matching_available", true).put("product_people_supported", true));
        var capability = service.capability("tenant");
        assertTrue(capability.ready());
        assertTrue(capability.museAvailable());
        assertFalse(capability.kling4Available());
        assertFalse(capability.sourcePeopleSupported());
        assertEquals("muse_all_v1", capability.modelProfile());
    }

    @Test
    void reviewingIsFreeAndApprovalReservesExactlyOnce() throws Exception {
        var review = row("REVIEW");
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(review), Optional.of(review),
                Optional.of(row("CONFIRMING")));
        when(store.find("tenant", ID, true)).thenReturn(Optional.of(review));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"awaiting_confirmation","ad_notices":["请按说明存放"],
                 "output_spec":{"width":1920,"height":1080,"duration_seconds":15},"plan":{
                   "target_product_id":"p1","title":"原分镜","shots":[{"scene_id":"source-1","duration":15}]}}
                """.formatted(ENGINE)));
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(
                new GenerationCharges.Quote(null, Map.of("video", 1), Map.of("video", RATE)));

        var view = service.get("tenant", "actor", ID);
        assertEquals("REVIEW", view.phase());
        assertEquals(List.of("请按说明存放"), view.adNotices());
        assertEquals(1920, view.outputSpec().path("width").asInt());
        assertEquals(RATE, view.quote().points());
        verifyNoInteractions(charges);
        var confirmation = new VideoRemakeService.Confirm("新标题",
                List.of(new VideoRemakeService.ShotEdit("镜头缓慢从杯口移到杯身的把手", "这是新台词", "新字幕")), true, RATE);
        assertEquals("CONFIRMING", service.confirm("tenant", "actor", ID, confirmation).phase());
        assertEquals("CONFIRMING", service.confirm("tenant", "actor", ID, confirmation).phase());

        verify(charges).beginDelivery("tenant", "remake:" + ID, "binding", "actor", Map.of("video", 1));
        verify(store).queueConfirmation(eq(review), contains("这是新台词"));
        verify(charges, never()).finish(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"PLANNING", "REVIEW"})
    void workerAutomaticallyConfirmsNewAndExistingReviewsOnce(String phase) throws Exception {
        var waiting = row(phase);
        var lease = new java.util.concurrent.atomic.AtomicReference<String>();
        when(store.due()).thenReturn(List.of(waiting), List.of(waiting));
        when(store.claim(eq(waiting), anyString())).thenAnswer(call -> {
            lease.set(call.getArgument(1));
            return true;
        });
        when(store.find("tenant", ID, true)).thenAnswer(call -> Optional.of(leased(waiting, lease.get())))
                .thenReturn(Optional.of(row("CONFIRMING")));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(awaitingConfirmation());
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(
                new GenerationCharges.Quote(null, Map.of("video", 1), Map.of("video", RATE)));

        service.advance();
        service.advance();

        verify(charges, times(1)).beginDelivery("tenant", "remake:" + ID, "binding", "actor", Map.of("video", 1));
        var payload = ArgumentCaptor.forClass(String.class);
        verify(store, times(1)).queueConfirmation(argThat(task -> phase.equals(task.phase())), payload.capture());
        assertEquals(awaitingConfirmation().path("plan"), json.readTree(payload.getValue()).path("plan"));
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    @Test
    void insufficientBalanceStopsAnExistingReviewBeforeItCanGenerate() throws Exception {
        var waiting = row("REVIEW");
        var lease = new java.util.concurrent.atomic.AtomicReference<String>();
        when(store.due()).thenReturn(List.of(waiting));
        when(store.claim(eq(waiting), anyString())).thenAnswer(call -> {
            lease.set(call.getArgument(1));
            return true;
        });
        when(store.find("tenant", ID, true)).thenAnswer(call -> Optional.of(leased(waiting, lease.get())));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(awaitingConfirmation());
        when(charges.beginDelivery("tenant", "remake:" + ID, "binding", "actor", Map.of("video", 1)))
                .thenThrow(new BizException(1903, "可用积分不足"));

        service.advance();

        verify(store).update(waiting, lease.get(), "FAILED", ENGINE, "可用积分不足", 0);
        verify(store, never()).queueConfirmation(any(), anyString());
        verify(engine, never()).remake(eq("POST"), anyString(), any());
        verify(charges, never()).finish(any(), any(), any());
    }

    private com.fasterxml.jackson.databind.JsonNode awaitingConfirmation() throws Exception {
        return json.readTree("""
                {"id":"%s","store_id":"tenant","status":"awaiting_confirmation",
                 "plan":{"title":"自动生成的分镜","shots":[{"scene_id":"scene-1","duration":15}]}}
                """.formatted(ENGINE));
    }

    private static Task leased(Task task, String lease) {
        return new Task(task.tenant(), task.id(), task.actor(), task.binding(), task.product(), task.engine(), task.phase(),
                task.request(), task.confirmation(), task.asset(), task.error(), lease, task.createdAt());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "FAILED | 可用积分不足",
            "FAILED | 积分不足",
            "FAILED | 生成任务尚未预占积分，请重新提交",
            "FAILED | 429 account@example.test receipt-private",
            "FAILED | Seedance 生成异常",
            "NEEDS_ATTENTION | Muse 成片时长超出已确认预算，或没有完整视频；未裁掉关键场次",
            "NEEDS_ATTENTION | Muse 服务积分不足"
    })
    void failedTaskHistoryAndDetailShowOnlyThePublicFailureLabel(String phase, String error) {
        var task = new Task("tenant", ID, "actor", "binding", "水杯", ENGINE, phase, "{}", "{}", null, error,
                null, Instant.EPOCH);
        var access = mock(WorkspaceAccess.class);
        when(access.canReadBinding("tenant", "binding")).thenReturn(true);
        var readableService = new VideoRemakeService(engine, catalog, mock(AccountBindingRegistry.class), access,
                charges, new WorkspacePricing(), store, mock(CreationAssetImporter.class), mock(AssetUploadService.class),
                library, mock(TransactionTemplate.class), json, inbox);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(task));
        when(store.history("tenant", "actor")).thenReturn(List.of(task));

        var detail = readableService.get("tenant", "actor", ID);
        String shownPhase = "NEEDS_ATTENTION".equals(phase) ? "FAILED" : phase;
        assertEquals(shownPhase, detail.phase());
        assertEquals("生成失败", detail.error());
        assertNull(detail.videoUrl());
        var entry = readableService.history("tenant", "actor").getFirst();
        assertEquals(shownPhase, entry.phase());
        assertEquals("生成失败", entry.error());
        verifyNoInteractions(charges);
    }

    @Test
    void verifiedRemakeProgressKeepsOnlyBoundedCountsAndNoProviderDiagnostics() {
        var task = new Task("tenant", ID, "actor", "binding", "水杯", ENGINE, "GENERATING",
                "{\"model_profile\":\"happywan_remake_v1\"}", null, null, "原提交结果待确认，未重复提交", null, Instant.EPOCH);
        var access = mock(WorkspaceAccess.class);
        when(access.canReadBinding("tenant", "binding")).thenReturn(true);
        var readable = new VideoRemakeService(engine, catalog, mock(AccountBindingRegistry.class), access,
                charges, new WorkspacePricing(), store, mock(CreationAssetImporter.class), mock(AssetUploadService.class),
                library, mock(TransactionTemplate.class), json, inbox);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(task));
        when(store.history("tenant", "actor")).thenReturn(List.of(task));
        var entry = readable.history("tenant", "actor").getFirst();
        assertEquals("receipt_pending", entry.stage());
        assertNull(entry.error());
        var data = json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "review_processing")
                .put("model_profile", "happywan_remake_v1").put("stage", "waiting_network");
        var progress = data.putObject("clip_progress").put("current", 2).put("total", 3)
                .put("recovering", true).put("request_id", "private");
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(data);
        assertEquals("recovering_2_of_3", readable.get("tenant", "actor", ID).stage());
        progress.put("recovering", false);
        assertEquals("rendering_2_of_3", readable.get("tenant", "actor", ID).stage());
        progress.put("current", 4);
        assertEquals("waiting_network", readable.get("tenant", "actor", ID).stage());
        verifyNoInteractions(charges);
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    @Test
    void pollingDiagnosticsStayOutOfHistoryAndDetail() {
        var task = new Task("tenant", ID, "actor", "binding", "高跟鞋", ENGINE, "GENERATING",
                "{}", null, null, "素材读取或模型查询网络异常（ReadError），第1次恢复", null, Instant.EPOCH);
        var access = mock(WorkspaceAccess.class);
        when(access.canReadBinding("tenant", "binding")).thenReturn(true);
        var readable = new VideoRemakeService(engine, catalog, mock(AccountBindingRegistry.class), access,
                charges, new WorkspacePricing(), store, mock(CreationAssetImporter.class), mock(AssetUploadService.class),
                library, mock(TransactionTemplate.class), json, inbox);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(task));
        when(store.history("tenant", "actor")).thenReturn(List.of(task));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.createObjectNode()
                .put("id", ENGINE).put("store_id", "tenant").put("status", "review_processing")
                .put("stage", "waiting_network").put("error", task.error()));
        var detail = readable.get("tenant", "actor", ID);
        assertNull(detail.error());
        assertEquals("GENERATING", detail.phase());
        assertEquals("waiting_network", detail.stage());
        assertNull(readable.history("tenant", "actor").getFirst().error());
    }

    @ParameterizedTest
    @CsvSource({"source_model_incompatible", "source_model_product_image", "source_model_ratio"})
    void sourceModelFailureOnlyExposesActionableStage(String stage) throws Exception {
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(row("FAILED", """
                {"model_profile":"happywan_remake_v1","preserve_source_people":true,"source_portrait_confirmed":true}
                """)));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.createObjectNode()
                .put("id", ENGINE).put("store_id", "tenant").put("status", "failed").put("stage", stage)
                .put("error", "private diagnostic"));
        var view = service.get("tenant", "actor", ID);
        assertEquals(stage, view.stage());
        assertEquals("生成失败", view.error());
        assertFalse(view.toString().contains("private diagnostic"));
    }

    @Test
    void failedTaskKeepsEngineAuditPrivateAndOffersNeutralRecoveryAction() throws Exception {
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(row("FAILED")));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","stage":"muse_review_refreshed","error":"Muse 429 account@example.test",
                 "product_fact_audit":{"confirmed_plan":{"blocking":["分镜2超出商品实际规格"],
                                                         "warnings":["无法确认材质"]}}}
                """.formatted(ENGINE)));

        var view = service.get("tenant", "actor", ID);
        assertEquals("review_refreshed", view.stage());
        assertTrue(view.auditIssues().isEmpty());
        assertTrue(view.auditWarnings().isEmpty());
        assertEquals("生成失败",view.error());
        assertFalse(view.toString().contains("Muse"));
        assertNull(view.videoUrl());
    }

    @ParameterizedTest
    @CsvSource({"720,1280,9,120,1080,remake_720p_second", "1920,1080,17,60,1020,remake_1080p_second"})
    void analysisQuotesMeasuredOutputAndConfirmationReservesThatAmount(int width, int height, int duration,
            long rate, long points, String kind) throws Exception {
        var review = row("REVIEW", "{\"follow_source\":true}");
        var expected = BigDecimal.valueOf(points);
        var units = Map.of(kind, duration);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(review), Optional.of(review), Optional.of(review),
                Optional.of(row("CONFIRMING")));
        when(store.find("tenant", ID, true)).thenReturn(Optional.of(review));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"awaiting_confirmation",
                 "output_spec":{"width":%s,"height":%s,"duration_seconds":%s},"plan":{
                   "title":"原分镜","shots":[{"duration":%s},{"duration":%s}]}}
                """.formatted(ENGINE, width, height, duration, duration / 2, duration - duration / 2)));
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(
                new GenerationCharges.Quote(null, units, Map.of(kind, BigDecimal.valueOf(rate))));

        var quote = service.get("tenant", "actor", ID).quote();
        assertEquals(expected, quote.points());
        assertFalse(json.valueToTree(quote).has("pointsPerSecond"));
        var shots = List.of(new VideoRemakeService.ShotEdit("镜头缓慢从杯口移到杯身的把手", "不锈钢杯身", "杯身细节"),
                new VideoRemakeService.ShotEdit("镜头转向桌面的水杯并拉近", "水杯细节", "水杯"));
        assertThrows(BizException.class, () -> service.confirm("tenant", "actor", ID,
                new VideoRemakeService.Confirm("成片", shots, true, RATE)));
        verifyNoInteractions(charges);
        var result = service.confirm("tenant", "actor", ID, new VideoRemakeService.Confirm("成片", shots, true, expected));
        assertEquals("CONFIRMING", result.phase());
        verify(charges).beginDelivery("tenant", "remake:" + ID, "binding", "actor", units);
    }

    @ParameterizedTest
    @CsvSource({"60,0,4080", "30,4,2780"})
    void remakeChargeCountsKeyframesAndGeneratedImages(int scenes, int shotImages, long points) throws Exception {
        var review = row("REVIEW", "{\"follow_source\":true}");
        var expected = BigDecimal.valueOf(points);
        var units = Map.of("remake_720p_second", 9, "image_unit", scenes + shotImages);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(review), Optional.of(review),
                Optional.of(row("CONFIRMING")));
        when(store.find("tenant", ID, true)).thenReturn(Optional.of(review));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"awaiting_confirmation",
                "output_spec":{"width":720,"height":1280,"duration_seconds":9},
                "points_breakdown":{"scenes":%s,"keyframes":%s,"sampled_keyframes":12,"shots":4,
                "shot_images":%s,"video_seconds":9,"short_edge":720,"width":720,"height":1280},"plan":{
                "title":"原分镜","shots":[{"duration":3},{"duration":3},{"duration":2},{"duration":1}]}}
                """.formatted(ENGINE, scenes, scenes, shotImages)));
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(
                new GenerationCharges.Quote(null, units,
                        Map.of("remake_720p_second", BigDecimal.valueOf(120), "image_unit", BigDecimal.valueOf(50))));

        var quote = service.get("tenant", "actor", ID).quote();
        assertEquals(expected, quote.points());
        assertFalse(json.valueToTree(quote).has("pointsPerSecond"));
        var shots = List.of(new VideoRemakeService.ShotEdit("镜头缓慢从杯口移到杯身的把手", "新台词一", "新字幕一"),
                new VideoRemakeService.ShotEdit("镜头转向桌面的水杯并拉近", "新台词二", "新字幕二"),
                new VideoRemakeService.ShotEdit("镜头拉近水杯的杯身细节", "新台词三", "新字幕三"),
                new VideoRemakeService.ShotEdit("镜头定格在桌面的水杯上", "新台词四", "新字幕四"));
        var result = service.confirm("tenant", "actor", ID, new VideoRemakeService.Confirm("成片", shots, true, expected));
        assertEquals("CONFIRMING", result.phase());
        verify(charges).beginDelivery("tenant", "remake:" + ID, "binding", "actor", units);
    }

    @Test
    void sourceMatchingRequiresMeasuredSpecificationBeforeCharging() {
        var review = row("REVIEW", "{\"follow_source\":true}");
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(review));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.createObjectNode()
                .put("id", ENGINE).put("store_id", "tenant"));
        assertNull(service.get("tenant", "actor", ID).quote());
        assertThrows(BizException.class, () -> service.confirm("tenant", "actor", ID,
                new VideoRemakeService.Confirm("成片", List.of(), true, RATE)));
        verifyNoInteractions(charges);
    }

    @ParameterizedTest
    @CsvSource({"GENERATING", "NEEDS_ATTENTION"})
    void verifiedDeliveryIsPreservedButUnknownUsageIsNotChargedAtItsQuote(String phase) throws Exception {
        var generating = row(phase, "{\"follow_source\":true}");
        when(store.due()).thenReturn(List.of(generating));
        when(store.claim(eq(generating), anyString())).thenReturn(true);
        when(store.update(eq(generating), anyString(), eq("SUCCEEDED"), eq(ENGINE), isNull(), eq(0L))).thenReturn(true);
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(
                new GenerationCharges.Quote(null, Map.of("video", 1), Map.of("video", RATE)));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"succeeded","delivery":{"typography_passed":true,
                 "video_url":"https://example.com/clip.mp4","cover_url":"https://example.com/cover.png"}}
                """.formatted(ENGINE)));
        service.advance();
        verify(charges).finishMeasured(eq("tenant"), eq("remake:" + ID), argThat(usage ->
                usage.verified().isEmpty() && usage.missing().size() == 1));
        verify(charges, never()).finish(any(), any(), any());
        verify(charges, never()).finishAll(any(), any());
    }

    @Test
    void templateModeWaitsForBudgetConsentAndNeverConfirmsAPlan() throws Exception {
        String request = "{\"follow_source\":true,\"template_driven\":true}";
        var planning = row("PLANNING", request);
        var review = row("REVIEW", request);
        var units = Map.of(WorkspacePricing.REMAKE_720P_SECOND, 45);
        var points = BigDecimal.valueOf(5400);
        when(store.due()).thenReturn(List.of(planning));
        when(store.claim(eq(planning), anyString())).thenReturn(true);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(review));
        when(store.find("tenant", ID, true)).thenReturn(Optional.of(review));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null))
                .thenReturn(awaitingTemplateQuote("a".repeat(64), 45, 720));
        service.advance();
        verify(store).update(eq(planning), anyString(), eq("REVIEW"), eq(ENGINE), isNull(), eq(30L));
        verifyNoInteractions(charges);
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(new GenerationCharges.Quote(null,
                units, Map.of(WorkspacePricing.REMAKE_720P_SECOND, BigDecimal.valueOf(120))));
        service.confirm("tenant", "actor", ID, new VideoRemakeService.Confirm(null, null, true, points));
        verify(charges).beginDelivery("tenant", "remake:" + ID, "binding", "actor", units);
        var confirmation = ArgumentCaptor.forClass(String.class);
        verify(store).queueConfirmation(eq(review), confirmation.capture());
        assertEquals("a".repeat(64), json.readTree(confirmation.getValue()).path("quote_token").asText());
        assertFalse(json.readTree(confirmation.getValue()).has("plan"));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"full", "partial", "idea"})
    void existingSceneReviewDoesNotStartRetroactively(String change) throws Exception {
        String request = """
                {"model_profile":"happywan_remake_v1","follow_source":true,"_delivery_admitted":true,
                 "rights_confirmed":true,"costs_confirmed":true,
                 "remake":{"mode":"auto","preview":false}}
                """;
        var review = row("REVIEW", request);
        var data = (com.fasterxml.jackson.databind.node.ObjectNode) awaitingTemplateQuote("a".repeat(64), 14, 720);
        data.put("model_profile", "happywan_remake_v1");
        data.putObject("plan").put("scene_change", change);
        data.set("remake_quote", data.remove("template_quote"));
        when(store.due()).thenReturn(List.of(review));
        when(store.claim(eq(review), anyString())).thenReturn(true);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(review));
        when(store.find("tenant", ID, true)).thenReturn(Optional.of(review), Optional.of(row("CONFIRMING", request)));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(data);
        service.advance();
        verify(store).update(eq(review), anyString(), eq("REVIEW"), eq(ENGINE), isNull(), eq(30L));
        var points = BigDecimal.valueOf(1680);
        assertThrows(BizException.class, () -> service.confirm("tenant", "actor", ID,
                new VideoRemakeService.Confirm(null, null, true, points)));
        verifyNoInteractions(charges);
        var unit = WorkspacePricing.REMAKE_720P_SECOND;
        var units = Map.of(unit, 14);
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(
                new GenerationCharges.Quote(null, units, Map.of(unit, BigDecimal.valueOf(120))));
        var consent = new VideoRemakeService.Confirm(null, null, true, points, true);
        service.confirm("tenant", "actor", ID, consent);
        service.confirm("tenant", "actor", ID, consent);
        var confirmation = ArgumentCaptor.forClass(String.class);
        verify(store).queueConfirmation(eq(review), confirmation.capture());
        verify(charges).holdAdmittedPlanned("tenant", "remake:" + ID, "binding", "actor", units, "postpaid:remake:" + ID);
        var payload = json.readTree(confirmation.getValue());
        assertTrue(payload.path("accept_scene_change").asBoolean());
        assertEquals("a".repeat(64), payload.path("quote_token").asText());
    }

    @ParameterizedTest
    @CsvSource({"false,/confirm-template,false,", "true,/confirm-remake,false,", "true,/confirm-remake,true,",
            "true,/confirm-remake,false,full", "true,/confirm-remake,true,partial", "true,/confirm-remake,false,idea"})
    void admittedQuoteQueuesOnceWithoutCheckingTheBalanceAgain(boolean happyWan, String endpoint, boolean metered,
                                                               String change) throws Exception {
        String request = happyWan ? """
                {"model_profile":"happywan_remake_v1","follow_source":true,"remake":{"preview":false},
                 "rights_confirmed":true,"costs_confirmed":true}
                """ : AUTO_TEMPLATE_REQUEST;
        var waiting = row("PLANNING", json.readValue(request, com.fasterxml.jackson.databind.node.ObjectNode.class)
                .put("_delivery_admitted", true).toString());
        var lease = new java.util.concurrent.atomic.AtomicReference<String>();
        when(store.due()).thenReturn(List.of(waiting));
        when(store.claim(eq(waiting), anyString())).thenAnswer(call -> {
            lease.set(call.getArgument(1));
            return true;
        });
        when(store.find("tenant", ID, true)).thenAnswer(call -> Optional.of(leased(waiting, lease.get())))
                .thenReturn(Optional.of(row("CONFIRMING", request)));
        var quoteToken = "a".repeat(64);
        var data = (com.fasterxml.jackson.databind.node.ObjectNode) awaitingTemplateQuote(quoteToken, 45, 720);
        if (happyWan) {
            data.put("model_profile", "happywan_remake_v1");
            data.set("remake_quote", data.remove("template_quote"));
        }
        if (change != null) data.putObject("plan").put("scene_change", change);
        if(metered) {
            data.put("video_model","happywan-prime");
            ((com.fasterxml.jackson.databind.node.ObjectNode)data.get("remake_quote")).put("clip_count",2)
                    .put("reference_seconds","14.2").put("narration_planned",true);
        }
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(data);
        var unit = WorkspacePricing.REMAKE_720P_SECOND;
        var units = metered?Map.of("happywan_points",7226,"narration",45):Map.of(unit,45);
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(
                new GenerationCharges.Quote(null, units, metered?Map.of("happywan_points",BigDecimal.ONE,"narration",BigDecimal.ONE)
                        :Map.of(unit, BigDecimal.valueOf(120))));

        service.advance();
        service.advance();

        var confirmation = ArgumentCaptor.forClass(String.class);
        var order = inOrder(charges, store, engine);
        order.verify(charges).holdAdmittedPlanned("tenant", "remake:" + ID, "binding", "actor", units, "postpaid:remake:" + ID);
        verify(charges, never()).beginDelivery(any(), any(), any(), any(), any());
        order.verify(charges).quote("tenant", "remake:" + ID);
        order.verify(store).queueConfirmation(argThat(task -> "PLANNING".equals(task.phase())), confirmation.capture());
        verify(store, times(1)).queueConfirmation(any(), anyString());
        verify(store, never()).update(any(), anyString(), eq("REVIEW"), any(), any(), anyLong());
        var payload = json.readTree(confirmation.getValue());
        assertEquals(quoteToken, payload.path("quote_token").asText());
        assertEquals(change != null, payload.has("accept_scene_change"));
        if (change != null) assertTrue(payload.path("accept_scene_change").booleanValue());
        assertEquals("tenant", payload.path("store_id").asText());
        assertEquals(ID, payload.path("request_id").asText());
        assertFalse(payload.has("plan"));
        verify(engine, never()).remake(eq("POST"), anyString(), any());

        var confirming = row("CONFIRMING", request, confirmation.getValue());
        var sending = row("SENDING", request, confirmation.getValue());
        when(store.due()).thenReturn(List.of(confirming), List.of(sending));
        when(store.claim(eq(confirming), anyString())).thenReturn(true);
        when(store.claim(eq(sending), anyString())).thenReturn(true);
        when(engine.remake("POST", TASK_PATH + endpoint, payload)).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id", "tenant"));

        service.advance();
        service.advance();

        order.verify(charges).validate("tenant", "remake:" + ID);
        order.verify(store).update(eq(confirming), anyString(), eq("SENDING"), eq(ENGINE), isNull(), eq(0L));
        order.verify(charges).validate("tenant", "remake:" + ID);
        order.verify(engine).remake("POST", TASK_PATH + endpoint, payload);
        order.verify(store).update(eq(sending), anyString(), eq("GENERATING"), eq(ENGINE), isNull(), eq(8L));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"rights", "preserve", "unknown", "access"})
    void automaticReshootStopsBeforeHoldingPointsWhenNotAllowed(String veto) throws Exception {
        var request = json.createObjectNode().put("model_profile", "happywan_remake_v1")
                .put("_delivery_admitted", true).put("rights_confirmed", !"rights".equals(veto))
                .put("costs_confirmed", true).put("preserve_source_people", "preserve".equals(veto));
        request.putObject("remake").put("mode", "edit").put("preview", false);
        var waiting = row("PLANNING", request.toString());
        var data = (com.fasterxml.jackson.databind.node.ObjectNode) awaitingTemplateQuote("a".repeat(64), 14, 720);
        data.put("model_profile", "happywan_remake_v1");
        data.set("remake_quote", data.remove("template_quote"));
        data.putObject("plan").put("scene_change", "unknown".equals(veto) ? "unspecified" : "full");
        when(store.due()).thenReturn(List.of(waiting));
        when(store.claim(eq(waiting), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(data);
        when(store.update(eq(waiting), anyString(), eq("FAILED"), eq(ENGINE), anyString(), eq(0L))).thenReturn(true);
        if ("access".equals(veto)) doThrow(new BizException(1903, "授权失效")).when(charges).requireAccess("tenant");

        service.advance();

        verify(charges).releasePlanningAdmission("tenant", "postpaid:remake:" + ID);
        verify(charges, never()).holdAdmittedPlanned(any(), any(), any(), any(), any(), any());
        verify(store, never()).queueConfirmation(any(), anyString());
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    @Test
    void newTemplateWithInsufficientPointsDoesNotQueueGeneration() throws Exception {
        var waiting = row("PLANNING", AUTO_TEMPLATE_REQUEST);
        when(store.due()).thenReturn(List.of(waiting));
        var lease = new java.util.concurrent.atomic.AtomicReference<String>();
        when(store.claim(eq(waiting), anyString())).thenAnswer(call -> {
            lease.set(call.getArgument(1));
            return true;
        });
        when(store.find("tenant", ID, true)).thenAnswer(call -> Optional.of(leased(waiting, lease.get())));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null))
                .thenReturn(awaitingTemplateQuote("a".repeat(64), 45, 720));
        when(charges.beginDelivery("tenant", "remake:" + ID, "binding", "actor", Map.of(WorkspacePricing.REMAKE_720P_SECOND, 45)))
                .thenThrow(new BizException(1901, "积分不足"));

        service.advance();

        verify(store).update(waiting, lease.get(), "FAILED", ENGINE, "积分不足", 0);
        verify(store, never()).queueConfirmation(any(), anyString());
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    @ParameterizedTest
    @CsvSource({"false,45,720", "true,121,720", "true,45,1080"})
    void newTemplateDoesNotHoldUntilEngineQuoteIsValid(boolean validToken, int seconds, int width) throws Exception {
        var waiting = row("PLANNING", AUTO_TEMPLATE_REQUEST);
        when(store.due()).thenReturn(List.of(waiting));
        when(store.claim(eq(waiting), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null))
                .thenReturn(awaitingTemplateQuote(validToken ? "a".repeat(64) : "invalid", seconds, width));

        service.advance();

        verifyNoInteractions(charges);
        verify(store).update(eq(waiting), anyString(), eq("PLANNING"), eq(ENGINE), isNull(), eq(8L));
        verify(store, never()).queueConfirmation(any(), anyString());
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    private com.fasterxml.jackson.databind.JsonNode awaitingTemplateQuote(String quoteToken, int seconds, int width) {
        var response = json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "awaiting_confirmation");
        response.putObject("template_quote").put("width", width).put("height", 1280)
                .put("ceiling_seconds", seconds).put("quote_token", quoteToken);
        return response;
    }

    @ParameterizedTest
    @CsvSource({"30,true", "46,true", "30,false"})
    void templateModeSettlesActualSecondsOnlyForVerifiedDelivery(int seconds, boolean approved) throws Exception {
        var generating = row("GENERATING", "{\"follow_source\":true,\"template_driven\":true}");
        var unit = WorkspacePricing.REMAKE_720P_SECOND;
        when(store.due()).thenReturn(List.of(generating));
        when(store.claim(eq(generating), anyString())).thenReturn(true);
        when(store.update(eq(generating), anyString(), anyString(), eq(ENGINE), nullable(String.class), eq(0L))).thenReturn(true);
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(new GenerationCharges.Quote(null,
                Map.of(unit, 45), Map.of(unit, BigDecimal.valueOf(40))));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"succeeded","template_quote":{"width":720,"height":1280,"ceiling_seconds":45},
                 "delivery":{"acceptance_passed":%b,"renderer_version":"muse_template_v1","width":720,"height":1280,
                 "duration_seconds":%d,"billable_seconds":%d,"video_url":"https://example.com/clip.mp4",
                 "cover_url":"https://example.com/poster.png"}}
                """.formatted(ENGINE, approved, seconds, seconds)));
        service.advance();
        verify(charges, never()).finishAll(any(), any());
        if (approved) {
            verify(store).update(eq(generating), anyString(), eq("SUCCEEDED"), eq(ENGINE), isNull(), eq(0L));
            verify(charges).finishMeasured("tenant", "remake:" + ID,
                    new GenerationCharges.MeasuredUsage(Map.of(unit, seconds), List.of()));
            verify(charges, never()).finish(any(), any(), any());
        } else {
            verify(store).update(eq(generating), anyString(), eq("FAILED"), eq(ENGINE),
                    eq("本次未生成可交付的视频。"), eq(0L));
            verify(charges).finish("tenant", "remake:" + ID, Map.of());
            verify(charges, never()).finishMeasured(any(), any(), any());
        }
    }

    @Test
    void finishedRemakeDistinguishesSourcePermissionsFromDeliveredAudio() throws Exception {
        var automatic = row("SUCCEEDED", """
                {"model_profile":"happywan_remake_v1","remake":{"audio":"auto"}}
                """, null);
        var original = row("SUCCEEDED", """
                {"model_profile":"happywan_remake_v1","remake":{"audio":"narration","reuse_music":true,"reuse_singing":true}}
                """, null);
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(automatic), Optional.of(original),
                Optional.of(row("SUCCEEDED", "{}", null)));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"succeeded","plan":{"sound_summary":"新音色配音 · 曲库配乐"}}
                """.formatted(ENGINE)));

        assertEquals(new VideoRemakeService.RequestedSound("auto", false, false, false),
                service.get("tenant", "actor", ID).requestedSound());
        var fallback = service.get("tenant", "actor", ID);
        assertEquals(new VideoRemakeService.RequestedSound("narration", true, true, false), fallback.requestedSound());
        assertEquals("新音色配音 · 曲库配乐", fallback.plan().path("sound_summary").asText());
        assertNull(service.get("tenant", "actor", ID).requestedSound());
        verifyNoInteractions(charges);
    }

    @Test
    void templateFailureKeepsTheActualTemplateTimelineInTheBackend() throws Exception {
        var failed = row("FAILED", "{\"follow_source\":true,\"template_driven\":true}");
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(failed));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"failed","template_review":{"approved":false,
                 "alignment":[{"beat":"商品特写","template_seconds":12.5,"output_seconds":null},
                 {"beat":"收尾","template_seconds":22,"output_seconds":15}],"issues":["开场到主体节奏突变"]}}
                """.formatted(ENGINE)));
        var view = service.get("tenant", "actor", ID);
        assertTrue(view.consistencyIssues().isEmpty());
        assertEquals("生成失败",view.error());
        assertNull(view.videoUrl());
        verifyNoInteractions(charges);
    }

    @Test
    void customGalleryRejectsForeignSourcesAndForwardsOnlyChosenImages() throws Exception {
        var reference = "rpa_" + "1".repeat(32);
        var extra = "rpa_" + "2".repeat(32);
        var gallery = List.of("https://example.com/model.jpg", "https://example.com/product.jpg");
        var product = new Product("p", "123", "商品", null, null, gallery.getFirst(),
                "类目", null, List.of(), List.of(), null, null, null, null, gallery);
        when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
        when(store.ownsAsset("tenant", "actor", "binding", reference, "video")).thenReturn(true);
        when(engine.remake("GET", "/capabilities", null)).thenReturn(json.createObjectNode()
                .put("source_matching_available", true).put("product_people_supported", true));
        var data = """
                {"requestId":"%s","bindingId":"binding","awemeId":"douyin","productId":"123","referenceId":"%s",
                 "productPeopleMode":"auto","rightsConfirmed":true,"portraitTermsConfirmed":true,"followSource":true,
                 "gallery":{"catalogUrls":["%s"],"uploadIds":["%s"]}}
                """;
        var request = json.readValue(data.formatted(ID, reference, gallery.getLast(), extra), VideoRemakeService.Start.class);
        assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        when(store.ownsAsset("tenant", "actor", "binding", extra, "image")).thenReturn(true);
        var foreign = json.readValue(data.formatted(ID, reference, "https://external.example/x", extra), VideoRemakeService.Start.class);
        assertThrows(BizException.class, () -> service.create("tenant", "actor", foreign));
        verify(charges, never()).admitPlanning(any(), any(), any(), any());
        when(store.find("tenant", ID, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));
        service.create("tenant", "actor", request);
        var captured = ArgumentCaptor.forClass(String.class);
        verify(store).create(eq("tenant"), eq(ID), eq("actor"), eq("binding"), eq("商品"), captured.capture());
        var payload = json.readTree(captured.getValue());
        assertEquals(json.valueToTree(List.of(gallery.getLast())), payload.at("/product/image_urls"));
        assertEquals(json.valueToTree(List.of(extra)), payload.at("/product/image_asset_ids"));
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void cardModelBindsOneAuthorizedCatalogPhotoAndRetriesReuseTheTask(boolean allowGenerated) throws Exception {
        var reference = "rpa_" + "1".repeat(32);
        var gallery = List.of("https://example.com/product.jpg", "https://example.com/model.jpg");
        var product = new Product("p", "123", "商品", null, null, gallery.getFirst(),
                "类目", null, List.of(), List.of(), null, null, null, null, gallery);
        when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
        when(store.ownsAsset("tenant", "actor", "binding", reference, "video")).thenReturn(true);
        var status = json.createObjectNode().put("source_matching_available", true)
                .put("product_people_supported", true).put("model_profile", "happywan_remake_v1");
        when(engine.remake("GET", "/capabilities", null)).thenReturn(status);
        String data = """
                {"requestId":"%s","bindingId":"binding","awemeId":"douyin","productId":"123","referenceId":"%s",
                 "productPeopleMode":"card","rightsConfirmed":true,"portraitTermsConfirmed":true,"followSource":true,
                 "remake":{"mode":"auto","audio":"auto","orientation":"source","start":0,"reuseMusic":true},
                 "gallery":{"catalogUrls":["%s","%s"],"uploadIds":[],"cardModelUrl":"%s"}}
                """.formatted(ID, reference, gallery.getFirst(), gallery.getLast(), gallery.getLast());
        if (allowGenerated) data = data.replace("\"catalogUrls\":", "\"allowGeneratedActor\":true,\"catalogUrls\":");
        var request = json.readValue(data, VideoRemakeService.Start.class);
        assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        status.put("card_model_supported", true);
        if (allowGenerated) {
            assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
            status.put("card_fallback_supported", true);
        }
        if (allowGenerated) {
            var alternate = json.readValue(data.replace("\"catalogUrls\":",
                    "\"allowAlternateCard\":true,\"catalogUrls\":").replace("model.jpg", "model.jpg?signature=old"), VideoRemakeService.Start.class);
            assertThrows(BizException.class, () -> service.create("tenant", "actor", alternate));
            status.put("alternate_card_supported", true);
        }
        for (String invalid : List.of(data.replace("portraitTermsConfirmed\":true", "portraitTermsConfirmed\":false"),
                data.replace("cardModelUrl\":\"https://example.com", "cardModelUrl\":\"https://external.example"),
                data.replace("product.jpg\",\"https://example.com/model.jpg", "product.jpg"),
                data.replace("\"auto\"", "\"edit\""), data.replace("\"card\"", "\"none\""),
                data.replace("\"followSource\"", "\"preserveSourcePeople\":true,\"followSource\""))) {
            var bad = json.readValue(invalid, VideoRemakeService.Start.class);
            assertThrows(BizException.class, () -> service.create("tenant", "actor", bad));
        }
        verify(charges, never()).admitPlanning(any(), any(), any(), any());
        when(store.find("tenant", ID, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));
        service.create("tenant", "actor", request);
        service.create("tenant", "actor", request);
        var captured = ArgumentCaptor.forClass(String.class);
        verify(store).create(eq("tenant"), eq(ID), eq("actor"), eq("binding"), eq("商品"), captured.capture());
        verify(charges).admitPlanning("tenant", "postpaid:remake:" + ID, "binding", "actor");
        var payload = json.readTree(captured.getValue());
        assertEquals("card", payload.path("product_people_mode").asText());
        assertEquals(2, payload.at("/card_portrait/catalog_index").intValue());
        assertTrue(payload.at("/card_portrait/rights_confirmed").booleanValue());
        assertTrue(payload.at("/card_portrait/adult_confirmed").booleanValue());
        assertEquals(allowGenerated, payload.at("/card_portrait/allow_generated_actor").asBoolean());
        assertEquals(allowGenerated, payload.path("card_portrait").has("allow_generated_actor"));
        assertFalse(payload.path("card_portrait").has("allow_alternate_card"));
        if (allowGenerated) {
            for (int i = 0; i < 12; i++) {
                String next = java.util.UUID.randomUUID().toString();
                when(store.find("tenant", next, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));
                var alternate = json.readValue(data.replace(ID, next).replace("\"catalogUrls\":",
                        "\"allowAlternateCard\":true,\"catalogUrls\":").replace("model.jpg", "model.jpg?signature=old"),
                        VideoRemakeService.Start.class);
                service.create("tenant", "actor", alternate);
                verify(store).create(eq("tenant"), eq(next), eq("actor"), eq("binding"), eq("商品"), captured.capture());
                var sent = json.readTree(captured.getValue());
                assertTrue(sent.at("/card_portrait/allow_alternate_card").asBoolean());
                assertEquals(gallery.getLast(), sent.at("/product/image_urls/1").asText());
            }
        }
        assertTrue(payload.at("/remake/reuse_music").booleanValue());
        assertFalse(payload.has("source_portrait_confirmed") || payload.has("remake_portrait"));
    }

    @Test
    void libraryVideoIsCopiedInTheSelectedBindingWithoutCreatingARender() throws Exception {
        var tenant = new TenantId("tenant");
        var video = mock(com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository.Asset.class);
        when(video.sizeBytes()).thenReturn(4L);
        when(video.filename()).thenReturn("example.mp4");
        when(video.width()).thenReturn(720);
        when(video.height()).thenReturn(1280);
        when(library.remakeVideo(tenant, "UPLOAD:1")).thenReturn(video);
        var file = java.nio.file.Files.createTempFile("test-remake", ".mp4");
        java.nio.file.Files.write(file, new byte[]{1,2,3,4});
        when(assets.download(tenant, video)).thenReturn(file);
        String id = "rpu_" + "1".repeat(32);
        String asset = "rpa_" + "1".repeat(32);
        when(engine.remake(eq("POST"), eq("/uploads"), any())).thenReturn(json.createObjectNode().put("id", id));
        when(store.ownsUpload("tenant", "actor", "binding", id)).thenReturn(true);
        var response = json.createObjectNode().put("id", asset);
        response.putObject("metadata").put("duration_seconds", 20.5);
        when(engine.remake("POST", "/uploads/" + id + "/finish?store_id=tenant", null)).thenReturn(response);
        var result = service.importLibrary("tenant", "actor", "binding",
                new VideoRemakeService.LibraryImport(ID, "UPLOAD:1", true));
        assertEquals(asset, result.get("assetId"));
        assertEquals(20.5, result.get("durationSeconds"));
        verify(store).recordUpload("tenant", "actor", "binding", id, "video");
        verify(store).finishUpload("tenant", id, asset);
        verify(charges, never()).admitPlanning(any(), any(), any(), any());
        assertFalse(java.nio.file.Files.exists(file));
    }

    @Test
    void libraryImportRequiresAuthorizationAndVisibleVideoBeforeReadingStorage() {
        var unapproved = new VideoRemakeService.LibraryImport(ID, "UPLOAD:1", false);
        assertThrows(BizException.class, () -> service.importLibrary("tenant", "actor", "binding", unapproved));
        verifyNoInteractions(library);
        when(library.remakeVideo(new TenantId("tenant"), "UPLOAD:1")).thenThrow(new BizException(1402, "不可用"));
        var approved = new VideoRemakeService.LibraryImport(ID, "UPLOAD:1", true);
        assertThrows(BizException.class, () -> service.importLibrary("tenant", "actor", "binding", approved));
        verifyNoInteractions(assets, engine);
    }

    @Test
    void remakeUsesCatalogImagesAndTheCurrentActorsUploadedPortrait() throws Exception {
        String reference = "rpa_" + "1".repeat(32);
        String portrait = "rpa_" + "2".repeat(32);
        var request = json.readValue("""
                {"requestId":"%s","bindingId":"binding","awemeId":"douyin","productId":"123","referenceId":"%s",
                 "portraitImageId":"%s","rightsConfirmed":true,"portraitTermsConfirmed":true,"followSource":true,
                 "productImageId":"legacy-upload","facts":["旧商品事实"],"adNotices":["旧补充提示语"]}
                """.formatted(ID, reference, portrait), VideoRemakeService.Start.class);
        var photos = java.util.stream.IntStream.rangeClosed(1, 7).mapToObj(i -> "https://example.com/cup"+i+".png").toList();
        var gallery = new java.util.ArrayList<>(List.of(photos.getFirst(), "http://example.com/invalid.png"));
        gallery.addAll(photos);
        var product = new Product("p", "123", "水杯", null, null, photos.getFirst(),
                "家居>水杯", null, List.of(), List.of(),
                new com.lynx.ad.modules.catalog.domain.model.PlatformProductPrice(new BigDecimal("39.90"),
                        new BigDecimal("49.90"), null, "QIANCHUAN_AVAILABLE", Instant.EPOCH, false),
                null, null, null, gallery);
        when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123")))
                .thenReturn(List.of(product));
        when(store.ownsAsset("tenant", "actor", "binding", reference, "video")).thenReturn(true);
        when(engine.remake("GET", "/capabilities", null)).thenReturn(json.createObjectNode()
                .put("model_profile", "muse_all_v1").put("source_matching_available", true)
                .put("template_single_chat_available", true));
        assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        verify(store, never()).create(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        when(store.ownsAsset("tenant", "actor", "binding", portrait, "image")).thenReturn(true);
        doThrow(new BizException(1903, "积分不足")).doNothing().when(charges)
                .admitPlanning("tenant", "postpaid:remake:" + ID, "binding", "actor");
        assertEquals(1903, assertThrows(BizException.class, () -> service.create("tenant", "actor", request)).code());
        verify(store, never()).create(any(), any(), any(), any(), any(), any());
        when(store.find("tenant", ID, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));
        service.create("tenant", "actor", request);
        service.create("tenant", "actor", request);
        verify(charges, times(2)).admitPlanning("tenant", "postpaid:remake:" + ID, "binding", "actor");
        var payload = ArgumentCaptor.forClass(String.class);
        verify(store).create(eq("tenant"), eq(ID), eq("actor"), eq("binding"), eq("水杯"), payload.capture());
        var engineInput = json.readTree(payload.getValue());
        assertTrue(engineInput.path("_delivery_admitted").asBoolean());
        assertEquals(portrait, engineInput.at("/kling_portrait/image_asset_id").asText());
        assertTrue(engineInput.at("/kling_portrait/rights_confirmed").asBoolean());
        assertTrue(engineInput.at("/kling_portrait/adult_confirmed").asBoolean());
        assertTrue(engineInput.path("require_plan_confirmation").asBoolean());
        assertTrue(engineInput.path("template_single_chat").booleanValue());
        assertTrue(engineInput.path("template_driven").booleanValue());
        assertTrue(engineInput.path("_template_auto_confirm").booleanValue());
        assertFalse(engineInput.has("max_shots"));
        assertTrue(engineInput.path("follow_source").asBoolean());
        assertEquals("source", engineInput.path("orientation").asText());
        assertFalse(engineInput.has("duration_seconds"));
        assertFalse(engineInput.has("portrait"));
        assertEquals("家居>水杯", engineInput.at("/product/category").asText());
        assertEquals("39.9–49.9", engineInput.at("/product/price_yuan").asText());
        assertEquals(json.valueToTree(photos.subList(0, 6)), engineInput.at("/product/image_urls"));
        assertEquals(json.valueToTree(List.of("水杯")), engineInput.at("/product/facts"));
        assertFalse(engineInput.path("product").has("image_asset_ids"));
        assertFalse(engineInput.has("ad_notices"));
    }

    @Test
    void productWithoutAGalleryUsesItsCatalogCover() throws Exception {
        String reference = "rpa_" + "1".repeat(32);
        var request = new VideoRemakeService.Start(ID, "binding", "douyin", "123",
                reference, "asset-portrait", "方舟人像", true, true, 15, null, false, false, null);
        var product = new Product("p", "123", "水杯", null, null, "https://example.com/cover.png",
                "家居>水杯", null, List.of(), List.of());
        when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
        when(store.ownsAsset("tenant", "actor", "binding", reference, "video")).thenReturn(true);
        when(store.find("tenant", ID, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));

        service.create("tenant", "actor", request);

        var payload = ArgumentCaptor.forClass(String.class);
        verify(store).create(eq("tenant"), eq(ID), eq("actor"), eq("binding"), eq("水杯"), payload.capture());
        assertEquals(json.valueToTree(List.of("https://example.com/cover.png")),
                json.readTree(payload.getValue()).at("/product/image_urls"));
    }

    @ParameterizedTest
    @CsvSource({"false,edit,source,", "true,auto,source,", "true,reference,source,", "true,edit,portrait,", "true,edit,source,20"})
    void sourceModelRequiresSeparateAuthorizationAndUnchangedSpec(boolean confirmed, String mode, String orientation, Integer seconds) {
        var request = new VideoRemakeService.Start(ID, "binding", "douyin", "123", "rpa_" + "1".repeat(32),
                null, null, true, confirmed, 0, null, true, true, null,
                new VideoRemakeService.RemakeOptions(mode, "auto", "", 0d, null, orientation, seconds, false));
        assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        verifyNoInteractions(engine, catalog);
        verify(store, never()).create(any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void retainingSourcePeopleRequiresAuthorizedReferenceAndCapableWorker(boolean modern) throws Exception {
        String reference = "rpa_" + "1".repeat(32);
        var product = new Product("p", "123", "水杯", null, null, "https://example.com/cover.png",
                "家居>水杯", null, List.of(), List.of());
        when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
        when(store.ownsAsset("tenant", "actor", "binding", reference, "video")).thenReturn(true);
        var engineCapabilities = json.createObjectNode().put("source_matching_available", true);
        if (modern) engineCapabilities.put("model_profile", "happywan_remake_v1");
        when(engine.remake("GET", "/capabilities", null)).thenReturn(engineCapabilities);
        var request = new VideoRemakeService.Start(ID, "binding", "douyin", "123",
                reference, null, null, true, modern, 0, null, true, true, null,
                modern ? new VideoRemakeService.RemakeOptions("edit", "auto", "", 0d, null, "source", null, false) : null);
        assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        verify(store, never()).create(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        engineCapabilities.put("source_people_supported", true);
        when(store.find("tenant", ID, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));
        service.create("tenant", "actor", request);
        var payload = ArgumentCaptor.forClass(String.class);
        verify(store).create(eq("tenant"), eq(ID), eq("actor"), eq("binding"), eq("水杯"), payload.capture());
        var engineInput = json.readTree(payload.getValue());
        assertTrue(engineInput.path("preserve_source_people").asBoolean());
        assertEquals(modern, engineInput.path("source_portrait_confirmed").asBoolean());
        assertFalse(engineInput.has("remake_portrait") || engineInput.has("product_people_mode"));
        assertFalse(engineInput.at("/remake/reuse_voice").asBoolean() || engineInput.at("/remake/reuse_music").asBoolean());
        assertTrue(engineInput.path("require_plan_confirmation").asBoolean());
        assertEquals(reference, engineInput.path("source_material_id").asText());
        assertFalse(engineInput.has("portrait"));
        assertFalse(engineInput.has("kling_portrait"));
        verify(store, never()).ownsAsset(anyString(), anyString(), anyString(), anyString(), eq("image"));
    }

    @ParameterizedTest
    @CsvSource({
        "true, 请确认商品图模特的肖像使用授权",
        "false, 请确认替换人像的使用授权"
    })
    void portraitModesRequireSeparateConsent(boolean useProductModel, String message) {
        var request = new VideoRemakeService.Start(ID, "binding", "douyin", "123", "rpa_" + "1".repeat(32),
                null, null, true, false, 0, null, true, false, useProductModel ? "auto" : null);

        var error = assertThrows(BizException.class, () -> service.create("tenant", "actor", request));

        assertEquals(message, error.getMessage());
        verify(store, never()).create(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(engine, catalog);
    }

    @ParameterizedTest
    @CsvSource({"auto", "none"})
    void productPeopleModesUseSingleChatAndNeedNoPortrait(String mode) throws Exception {
        var reference = "rpa_" + "1".repeat(32);
        var gallery = List.of("https://example.com/model.jpg", "https://example.com/product.jpg");
        var product = new Product("p", "123", "商品", null, null, gallery.getFirst(),
                "类目", null, List.of(), List.of(), null, null, null, null, gallery);
        when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
        when(store.ownsAsset("tenant", "actor", "binding", reference, "video")).thenReturn(true);
        var capability = json.createObjectNode().put("source_matching_available", true)
                .put("model_profile", "muse_all_v1");
        when(engine.remake("GET", "/capabilities", null)).thenReturn(capability);
        var request = new VideoRemakeService.Start(ID, "binding", "douyin", "123", reference,
                null, null, true, "auto".equals(mode), 0, null, true, false, mode);

        assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        capability.put("product_people_supported", true);
        assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        verify(store, never()).create(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        capability.put("template_single_chat_available", true);
        when(store.find("tenant", ID, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));
        service.create("tenant", "actor", request);

        var captured = ArgumentCaptor.forClass(String.class);
        verify(store).create(eq("tenant"), eq(ID), eq("actor"), eq("binding"), eq("商品"), captured.capture());
        var payload = json.readTree(captured.getValue());
        assertEquals(mode, payload.path("product_people_mode").asText());
        assertEquals(json.valueToTree(gallery), payload.at("/product/image_urls"));
        assertTrue(payload.path("require_plan_confirmation").asBoolean());
        assertTrue(payload.path("template_driven").asBoolean());
        assertTrue(payload.path("template_single_chat").booleanValue());
        assertTrue(payload.path("_template_auto_confirm").booleanValue());
        assertFalse(payload.has("max_shots"));
        assertFalse(payload.path("product").has("price_yuan"));
        assertFalse(payload.has("portrait") || payload.has("kling_portrait") || payload.has("preserve_source_people"));
        verify(store, never()).ownsAsset(anyString(), anyString(), anyString(), anyString(), eq("image"));
    }

    @ParameterizedTest
    @CsvSource({"45,44,true,remake_quote", "45,46,false,remake_quote", "45,44,true,template_quote"})
    void happyWanChargesOnlyTheMeasuredAndAuthorizedSeconds(int cap, int seconds, boolean valid, String field) throws Exception {
        String token = "b".repeat(64);
        var task = row("GENERATING", "{\"model_profile\":\"happywan_remake_v1\",\"product\":{\"id\":\"sku\"}}",
                "{\"quote_token\":\"" + token + "\"}");
        var unit = WorkspacePricing.REMAKE_720P_SECOND;
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(store.update(eq(task), anyString(), anyString(), eq(ENGINE), nullable(String.class), eq(0L))).thenReturn(true);
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(new GenerationCharges.Quote(null,
                Map.of(unit, cap), Map.of(unit, BigDecimal.valueOf(40))));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.readTree("""
                {"id":"%s","store_id":"tenant","status":"succeeded","model_profile":"happywan_remake_v1",
                 "%s":{"width":720,"height":1280,"ceiling_seconds":%d,"quote_token":"%s"},
                 "delivery":{"acceptance_passed":true,"renderer_version":"happywan_remake_v1","target_product_id":"sku",
                 "width":720,"height":1280,"duration_seconds":%d,"billable_seconds":%d,
                 "video_url":"https://example.com/v.mp4","cover_url":"https://example.com/c.png"}}
                """.formatted(ENGINE, field, cap, token, seconds, seconds)));
        service.advance();
        if (valid) verify(charges).finishMeasured("tenant", "remake:" + ID,
                new GenerationCharges.MeasuredUsage(Map.of(unit, seconds), List.of()));
        else verify(charges, never()).finishMeasured(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"false,cny-004-v4.1,0,0", "true,cny-004-media-v5,12960,12673", "true,cny-004-media-v6,9720,9505"})
    void happyWanRepeatedPollAndDuplicateDeliveryOnlySettleTheOriginalChargeOnce(
            boolean metered, String tariff, int ceiling, int actual) throws Exception {
        String token = "c".repeat(64);
        var task = row("GENERATING", """
                {"model_profile":"happywan_remake_v1","product":{"id":"sku"}}
                """, json.createObjectNode().put("quote_token", token).toString());
        var unit = WorkspacePricing.REMAKE_720P_SECOND;
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(store.update(eq(task), anyString(), eq("SUCCEEDED"), eq(ENGINE), isNull(), eq(0L))).thenReturn(true, false);
        when(charges.quote("tenant", "remake:" + ID)).thenReturn(metered?
                new GenerationCharges.Quote(null,Map.of("happywan_points",ceiling,"narration",45),
                        Map.of("happywan_points",BigDecimal.ONE,"narration",BigDecimal.ONE),tariff):
                new GenerationCharges.Quote(null,Map.of(unit, 45), Map.of(unit, BigDecimal.valueOf(40)),tariff));
        var waiting = json.createObjectNode().put("id", ENGINE).put("store_id", "tenant")
                .put("status", "review_processing").put("stage", "waiting_network");
        var done = json.readTree("""
                {"id":"%s","store_id":"tenant","status":"succeeded","model_profile":"happywan_remake_v1",
                 "remake_quote":{"width":720,"height":1280,"ceiling_seconds":45,"quote_token":"%s"},
                 "delivery":{"acceptance_passed":true,"renderer_version":"happywan_remake_v1","target_product_id":"sku",
                 "width":720,"height":1280,"duration_seconds":44,"billable_seconds":44,
                 "video_url":"https://example.com/v.mp4","cover_url":"https://example.com/c.png"}}
                """.formatted(ENGINE, token));
        if(metered) {
            ((com.fasterxml.jackson.databind.node.ObjectNode)done).put("video_model","happywan-prime");
            ((com.fasterxml.jackson.databind.node.ObjectNode)done.get("remake_quote"))
                    .put("clip_count",2).put("reference_seconds","45").put("narration_planned",true);
            var video=(com.fasterxml.jackson.databind.node.ObjectNode)done.get("delivery");
            video.putArray("speech_usage").addObject().put("model","qwen-audio-3.0-tts-flash").put("request_id","tts").put("characters",201);
            var clips=video.putArray("happywan_clips");
            for(String id:List.of("a","b"))clips.addObject().put("task_id",id).put("resolution",720)
                    .put("input_seconds","22.001").put("output_seconds","22.001").put("model","happywan-prime");
        }
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(waiting, waiting, done, done);
        service.advance();
        service.advance();
        verifyNoInteractions(charges);
        verify(store, times(2)).update(eq(task), anyString(), eq("GENERATING"), eq(ENGINE), isNull(), eq(8L));
        verifyNoInteractions(inbox);
        service.advance();
        service.advance();
        verify(engine, times(4)).remake("GET", TASK_PATH + "?store_id=tenant", null);
        verifyNoMoreInteractions(engine);
        verify(charges).finishMeasured("tenant", "remake:" + ID,
                new GenerationCharges.MeasuredUsage(metered?Map.of("happywan_points",actual,"narration",6):Map.of(unit,44),List.of()));
        verify(inbox).enqueue(eq(new TenantId("tenant")), eq("remake:done:" + ID), eq("你的爆款复刻视频已生成"),
                eq("新视频已生成，可查看复刻效果。"), argThat(ref -> ref.bizType().equals("VIDEO_REMAKE_COMPLETED")
                        && ref.bizId().equals(ID)), any());
        verifyNoMoreInteractions(inbox);
        verify(charges, never()).finish(any(), any(), any());
    }

    @Test
    void happyWanLinkIsRegisteredOnlyAfterEngineObtainsAFile() {
        var upload = "rpu_" + "1".repeat(32);
        var asset = "rpa_" + "1".repeat(32);
        var url = "https://v.douyin.com/Example/";
        var request = new VideoRemakeService.LinkImport(ID, url, true, true);
        var pending = json.createObjectNode().put("store_id", "tenant").put("status", "downloading");
        var ready = pending.deepCopy().put("status", "ready").put("id", upload).put("asset_id", asset)
                .put("width", 720).put("height", 1280).put("duration_seconds", 20).put("url", url);
        when(engine.remake(eq("POST"), eq("/uploads/link"), any())).thenReturn(pending, ready);
        assertEquals("downloading", service.importLink("tenant", "actor", "binding", request).get("status"));
        verify(store, never()).finishUpload(anyString(), anyString(), anyString());
        assertEquals(asset, service.importLink("tenant", "actor", "binding", request).get("assetId"));
        verify(store).recordUpload("tenant", "actor", "binding", upload, "video");
        verify(store).finishUpload("tenant", upload, asset);
        verify(engine, never()).remake(eq("POST"), eq("/tasks"), any());
    }

    @ParameterizedTest
    @CsvSource({"none,,false", "auto,false,false", "auto,false,true", "replace,false,false"})
    void happyWanStartsWithoutMuseOrFixedDuration(String cast, Boolean preview, boolean singing) throws Exception {
        var ref = "rpa_" + "1".repeat(32);
        var gallery = java.util.stream.IntStream.range(0, 8).mapToObj(i -> "https://example.com/" + i + ".jpg").toList();
        String portrait = "replace".equals(cast) ? "rpa_" + "2".repeat(32) : null;
        if (portrait != null) when(store.ownsAsset("tenant", "actor", "binding", portrait, "image")).thenReturn(true);
        var product = new Product("p", "123", "商品", null, null, gallery.getFirst(),
                "类目", null, List.of(), List.of(), null, null, null, null, gallery);
        when(catalog.restorable(new TenantId("tenant"), "binding", "douyin", List.of("123"))).thenReturn(List.of(product));
        when(store.ownsAsset("tenant", "actor", "binding", ref, "video")).thenReturn(true);
        when(engine.remake("GET", "/capabilities", null)).thenReturn(json.createObjectNode()
                .put("source_matching_available", true).put("product_people_supported", true)
                .put("model_profile", "happywan_remake_v1"));
        boolean music = "auto".equals(cast), voice = "replace".equals(cast);
        var request = new VideoRemakeService.Start(ID, "binding", "douyin", "123", ref,
                null, null, true, !"none".equals(cast), 0, portrait, true, false, portrait == null ? cast : null,
                music || voice
                    ? new VideoRemakeService.RemakeOptions("auto", "auto", "保留揭晓", 181d, 198d, "portrait", 47, preview, music, voice, singing)
                    : new VideoRemakeService.RemakeOptions("idea", "silent", "保留揭晓", 181d, 198d, "portrait", 47, preview));
        when(store.find("tenant", ID, false)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(row("CREATING")));
        service.create("tenant", "actor", request);
        var captured = ArgumentCaptor.forClass(String.class);
        verify(store).create(eq("tenant"), eq(ID), eq("actor"), eq("binding"), eq("商品"), captured.capture());
        var payload = json.readTree(captured.getValue());
        assertEquals("happywan_remake_v1", payload.path("model_profile").asText());
        assertEquals(47, payload.path("duration_seconds").intValue());
        assertEquals(music || voice ? "auto" : "idea", payload.at("/remake/mode").asText());
        assertEquals(music, payload.at("/remake/reuse_music").asBoolean());
        assertEquals(singing, payload.at("/remake/reuse_singing").asBoolean());
        assertEquals(voice, payload.at("/remake/reuse_voice").asBoolean());
        assertTrue(payload.at("/remake/preview").isBoolean());
        assertFalse(payload.at("/remake/preview").booleanValue());
        assertTrue(payload.path("require_plan_confirmation").asBoolean());
        assertTrue(payload.path("_delivery_admitted").asBoolean());
        assertFalse(payload.has("max_shots") || payload.has("template_single_chat"));
        assertFalse(payload.has("_template_auto_confirm") || payload.has("kling_portrait"));
        assertEquals(8, payload.at("/product/image_urls").size());
        assertEquals(181, payload.at("/remake/start").intValue());
        if (portrait == null) {
            assertEquals(cast, payload.path("product_people_mode").asText());
            assertFalse(payload.has("remake_portrait"));
        } else {
            assertEquals(portrait, payload.at("/remake_portrait/image_asset_id").asText());
            assertTrue(payload.at("/remake_portrait/rights_confirmed").asBoolean());
            assertTrue(payload.at("/remake_portrait/adult_confirmed").asBoolean());
        }
    }

    @Test
    void stalePreviewFormCannotSilentlyStartAPaidRender() {
        var request = new VideoRemakeService.Start(ID, "binding", "douyin", "123", "rpa_" + "1".repeat(32),
                null, null, true, true, 0, null, true, false, "auto",
                new VideoRemakeService.RemakeOptions("auto", "auto", "", 0d, null, "source", null, true));
        var error = assertThrows(BizException.class, () -> service.create("tenant", "actor", request));
        assertTrue(error.getMessage().contains("刷新"));
        verifyNoInteractions(charges, engine);
        verify(store, never()).create(any(), any(), any(), any(), any(), any());
    }

    @Test
    void alreadySavedHappyWanPreviewDoesNotStartOrChargeOnUpgrade() throws Exception {
        var waiting = row("PLANNING", """
                {"model_profile":"happywan_remake_v1","remake":{"preview":true}}
                """);
        when(store.due()).thenReturn(List.of(waiting));
        when(store.claim(eq(waiting), anyString())).thenReturn(true);
        var data = (com.fasterxml.jackson.databind.node.ObjectNode) awaitingTemplateQuote("b".repeat(64), 25, 720);
        data.put("model_profile", "happywan_remake_v1");
        data.set("remake_quote", data.remove("template_quote"));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(data);
        service.advance();
        verify(store).update(eq(waiting), anyString(), eq("REVIEW"), eq(ENGINE), isNull(), eq(30L));
        verifyNoInteractions(charges);
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    @Test
    void happyWanNetworkRecoveryValidatesAuthorizationAndUsesOneRecoveryKey() {
        var task = row("GENERATING", "{\"model_profile\":\"happywan_remake_v1\"}");
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "needs_attention")
                        .put("model_profile", "happywan_remake_v1").put("stage","waiting_network").put("receipt_recoverable", true));
        var body = json.createObjectNode().put("store_id","tenant").put("request_id","receipt-" + ID);
        when(engine.remake("POST", TASK_PATH + "/resume", body)).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id","tenant").put("status","review_queued"));
        service.advance();
        verify(charges).validate(eq("tenant"), anyString());
        verify(engine).remake("POST", TASK_PATH + "/resume", body);
        verify(store).update(eq(task), anyString(), eq("GENERATING"), eq(ENGINE), isNull(), eq(8L));
        verify(charges, never()).finish(anyString(), anyString(), any());
    }

    @Test
    void happyWanUnknownReceiptIsNotChargedOrResent() {
        var task = row("GENERATING", "{\"model_profile\":\"happywan_remake_v1\"}");
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "needs_attention"));
        service.advance();
        verify(store).update(eq(task), anyString(), eq("GENERATING"), eq(ENGINE), anyString(), eq(120L));
        verifyNoInteractions(inbox);
        verify(charges, never()).finish(anyString(), anyString(), any());
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    @ParameterizedTest
    @CsvSource({"output_brand_unconfirmed", "output_safety_unconfirmed", "output_lip_timing", "output_cast_mismatch",
            "output_pitch_unconfirmed", "output_dialogue_unconfirmed", "output_sound_form",
            "output_caption_residual", "output_caption_unconfirmed"})
    void outputCheckFailureAfterRenderNeverResubmitsOrChargesTwice(String stage) {
        String request = "{\"model_profile\":\"happywan_remake_v1\"}";
        var task = row("GENERATING", request);
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "failed")
                        .put("stage", stage).put("issue_second", 2.5).put("error", "sensitive details"));
        when(store.update(eq(task), anyString(), eq("FAILED"), eq(ENGINE), eq("remake_adjust:" + stage), eq(0L)))
                .thenReturn(true, false);
        service.advance();
        service.advance();
        verify(charges).finish("tenant", "remake:" + ID, Map.of());
        verifyNoMoreInteractions(charges);
        verify(inbox).enqueue(eq(new TenantId("tenant")), eq("remake:failed:" + ID),
                eq("爆款复刻视频生成失败"), eq("请查看失败原因，再决定是否重试。"),
                argThat(ref -> ref.bizType().equals("VIDEO_REMAKE_FAILED") && ref.bizId().equals(ID)), any());
        verifyNoMoreInteractions(inbox);
        verify(engine, never()).remake(eq("POST"), anyString(), any());
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(row("FAILED", request)));
        var view = service.get("tenant", "actor", ID);
        assertEquals(stage, view.stage());
        assertNull(view.issueSecond());
        assertFalse(view.toString().contains("sensitive details"));
    }

    private String admittedTemplate() throws Exception {
        return json.readValue(AUTO_TEMPLATE_REQUEST, com.fasterxml.jackson.databind.node.ObjectNode.class)
                .put("_delivery_admitted", true).toString();
    }

    @ParameterizedTest
    @CsvSource({"source_logo", "source_watermark", "source_interference", "source_motion", "source_visual_uncertain",
            "source_brand_position", "source_card_image", "source_card_model", "source_face", "source_face_uncertain",
            "source_safety", "source_safety_uncertain", "source_sound_uncertain", "source_sound_conflict",
            "pitch_timing", "pitch_evidence", "pitch_benefit", "pitch_legacy"})
    void blockedPreflightHasOnlySafeAdjustmentDataAndReleasesAdmissionOnce(String stage) {
        String req = """
                {"model_profile":"happywan_remake_v1","_delivery_admitted":true}
                """;
        var task = row("PLANNING", req, null);
        var reply = json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "failed")
                .put("stage", stage).put("issue_second", 3.25).put("error", "private diagnostic");
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(reply);
        when(store.update(eq(task), anyString(), eq("FAILED"), eq(ENGINE), eq("remake_adjust:" + stage), eq(0L)))
                .thenReturn(true, false);
        service.advance();
        service.advance();
        verify(charges).releasePlanningAdmission("tenant", "postpaid:remake:" + ID);
        verifyNoMoreInteractions(charges);
        verify(engine, never()).remake(eq("POST"), anyString(), any());
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(row("FAILED", req, null)));
        var view = service.get("tenant", "actor", ID);
        assertEquals(stage, view.stage());
        if (stage.startsWith("pitch_")) assertNull(view.issueSecond());
        else assertEquals(3.25, view.issueSecond());
        assertFalse(view.toString().contains("private diagnostic"));
        reply.put("issue_second", -1);
        assertNull(service.get("tenant", "actor", ID).issueSecond());
    }

    @Test
    void onlyVideoIssuesExposeTimingAndReasonsNotImageDetails() {
        var req = """
                {"model_profile":"happywan_remake_v1","product":{"image_urls":["https://example.com/model.jpg"]}}
                """;
        when(store.find("tenant", ID, false)).thenReturn(Optional.of(row("FAILED", req, null)));
        var data = json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "failed")
                .put("stage", "source_safety").put("issue_second", 0);
        var issue = data.putObject("source_issue").put("subject", "gallery").put("reason", "rights")
                .put("image", 1).put("request_id", "private-provider-id");
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(data);
        var result = service.get("tenant", "actor", ID);
        assertNull(result.issueSecond());
        assertEquals(new VideoRemakeService.SourceIssue("gallery", null, null), result.sourceIssue());
        assertFalse(result.toString().contains("private-provider-id"));
        issue.put("subject", "upload").put("reason", "watermark");
        assertEquals(new VideoRemakeService.SourceIssue("upload", null, null),
                service.get("tenant", "actor", ID).sourceIssue());
        issue.put("subject", "source").put("reason", "rights");
        assertEquals(new VideoRemakeService.SourceIssue("source", "rights", null),
                service.get("tenant", "actor", ID).sourceIssue());
        issue.put("subject", "gallery");
        issue.put("image", 2).put("reason", "private model description");
        assertEquals(new VideoRemakeService.SourceIssue("gallery", null, null),
                service.get("tenant", "actor", ID).sourceIssue());
        issue.put("subject", "portrait");
        assertNull(service.get("tenant", "actor", ID).sourceIssue());
        verifyNoInteractions(charges);
    }

    @Test
    void failedPlanningClosesAdmissionWithoutDebitingPoints() throws Exception {
        var task = row("PLANNING", admittedTemplate());
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null))
                .thenReturn(json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status","failed"));
        when(store.update(eq(task), anyString(), eq("FAILED"), eq(ENGINE), anyString(), eq(0L))).thenReturn(true);
        service.advance();
        verify(charges).releasePlanningAdmission("tenant","postpaid:remake:" + ID);
        verifyNoMoreInteractions(charges);
    }

    @Test
    void engineCreateReceivesTemplateModeButNotAppOnlyAutoConfirmMarker() throws Exception {
        var task = row("CREATING", admittedTemplate());
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(engine.remake(eq("POST"), eq("/tasks"), any())).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id", "tenant"));

        service.advance();

        var payload = ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(engine).remake(eq("POST"), eq("/tasks"), payload.capture());
        assertTrue(payload.getValue().path("template_driven").booleanValue());
        assertFalse(payload.getValue().has("_template_auto_confirm"));
        assertFalse(payload.getValue().has("_delivery_admitted"));
        verify(store).update(eq(task), anyString(), eq("PLANNING"), eq(ENGINE), isNull(), eq(3L));
    }

    @Test
    void taskDetailsUseTheSavedProductImages() {
        String request = """
                {"product":{"image_urls":["https://example.com/front.jpg","https://example.com/front.jpg",
                    "http://example.com/legacy.jpg",42,"https://example.com/back.jpg"]}}
                """;
        var expected = List.of("https://example.com/front.jpg", "https://example.com/back.jpg");
        var legacy = row("FAILED", "{\"product\":{\"image_asset_ids\":[\"legacy-image\"]}}");
        when(store.find("tenant", ID, false)).thenReturn(
                Optional.of(row("CREATING", request)), Optional.of(row("PLANNING", request)), Optional.of(legacy));
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(json.createObjectNode()
                .put("store_id", "tenant").put("id", ENGINE).put("stage", "analyzing_product_people"));

        assertEquals(expected, service.get("tenant", "actor", ID).productImageUrls());
        var planning = service.get("tenant", "actor", ID);
        assertEquals(expected, planning.productImageUrls());
        assertEquals("analyzing_product_people", planning.stage());
        assertTrue(service.get("tenant", "actor", ID).productImageUrls().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"GENERATING,failed", "GENERATING,needs_attention", "PLANNING,needs_attention"})
    void terminalEngineFailureIsNotQueuedForReview(String phase, String status) throws Exception {
        var generating = row(phase);
        when(store.due()).thenReturn(List.of(generating));
        when(store.claim(eq(generating), anyString())).thenReturn(true);
        when(store.update(eq(generating), anyString(), anyString(), eq(ENGINE), any(), anyLong())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", status));

        service.advance();
        verify(store).update(eq(generating), anyString(), eq("FAILED"), eq(ENGINE), anyString(), eq(0L));
        verify(charges, times("PLANNING".equals(phase) ? 0 : 1)).finish("tenant", "remake:" + ID, Map.of());
        verify(engine, never()).remake(eq("POST"), anyString(), any());
    }

    @Test
    void threeStaleReceiptsAreClosedAndANewTaskStillReachesTheEngine() {
        var stale = java.util.stream.IntStream.range(1, 4).mapToObj(i ->
                new Task("tenant", "10000000-0000-0000-0000-00000000000" + i, "actor", "binding", "水杯",
                        "rpt_" + String.valueOf(i).repeat(32), "NEEDS_ATTENTION", "{}", "{}", null,
                        "旧回执", null, Instant.EPOCH)).toList();
        var next = new Task("tenant", "10000000-0000-0000-0000-000000000004", "actor", "binding", "水杯",
                null, "CREATING", "{}", null, null, null, null, Instant.EPOCH);
        var due = new java.util.ArrayList<>(stale);
        due.add(next);
        when(store.due()).thenReturn(due);
        when(store.claim(any(), anyString())).thenReturn(true);
        when(store.update(any(), anyString(), eq("FAILED"), anyString(), anyString(), eq(0L))).thenReturn(true);
        for (var old : stale)
            when(engine.remake("GET", "/tasks/" + old.engine() + "?store_id=tenant", null)).thenThrow(
                    new CreationEngineClient.RemakeEngineError(404));
        when(engine.remake(eq("POST"), eq("/tasks"), any())).thenReturn(
                json.createObjectNode().put("id", "rpt_" + "4".repeat(32)).put("store_id", "tenant"));

        service.advance();

        for (var old : stale) {
            verify(store).update(eq(old), anyString(), eq("FAILED"), eq(old.engine()), eq("本次未生成可交付的视频。"), eq(0L));
            verify(charges).finish("tenant", "remake:" + old.id(), Map.of());
        }
        verify(engine, times(1)).remake(eq("POST"), eq("/tasks"), any());
        verify(store).update(eq(next), anyString(), eq("PLANNING"), eq("rpt_" + "4".repeat(32)), isNull(), eq(3L));
    }

    @Test
    void aTaskActuallyStillInTheEngineQueueKeepsItsReservation() {
        var task = row("GENERATING");
        when(store.due()).thenReturn(List.of(task));
        when(store.claim(eq(task), anyString())).thenReturn(true);
        when(engine.remake("GET", TASK_PATH + "?store_id=tenant", null)).thenReturn(
                json.createObjectNode().put("id", ENGINE).put("store_id", "tenant").put("status", "review_queued"));

        service.advance();

        verify(store).update(eq(task), anyString(), eq("GENERATING"), eq(ENGINE), isNull(), eq(8L));
        verifyNoInteractions(charges);
    }

    private Task row(String phase) {
        return row(phase, "{}");
    }

    private Task row(String phase, String request) {
        return row(phase, request, "{}");
    }

    private Task row(String phase, String request, String confirmation) {
        return new Task("tenant", ID, "actor", "binding", "水杯", ENGINE, phase, request, confirmation,
                null, null, null, Instant.EPOCH);
    }
}
