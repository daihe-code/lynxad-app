package com.lynx.ad.modules.creative.application;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.billing.application.MediaCost;
import com.lynx.ad.modules.delivery.application.MaterialPointUsage;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient.RemakeEngineError;
import com.lynx.ad.modules.creative.infrastructure.adapter.DouyinLinkVideoDownloader;
import com.lynx.ad.modules.creative.infrastructure.adapter.LinkImportFailure;
import com.lynx.ad.modules.creative.infrastructure.persistence.VideoRemakeStore;
import com.lynx.ad.modules.creative.infrastructure.persistence.VideoRemakeStore.Task;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import com.lynx.ad.modules.tenant.domain.model.BizRef;
import com.lynx.ad.modules.tenant.infrastructure.persistence.InboxOutboxStore;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class VideoRemakeService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.lynx.ad.modules.tenant.application.WorkspaceFoundation teamLifecycle;
    private static final Logger LOG = LoggerFactory.getLogger(VideoRemakeService.class);
    private static final String TEMPLATE_AUTO_CONFIRM = "_template_auto_confirm";
    private static final String DELIVERY_ADMITTED = "_delivery_admitted";
    private static final String GENERATION_FAILED = "生成失败";
    private static final String ADJUSTMENT_PREFIX = "remake_adjust:";
    private static final String RECEIPT_PENDING = "原提交结果待确认，未重复提交";
    private static final Set<String> OUTPUT_ISSUES = Set.of("output_brand_unconfirmed", "output_safety_unconfirmed",
            "output_lip_timing", "output_cast_mismatch", "output_pitch_unconfirmed", "output_dialogue_unconfirmed",
            "output_sound_form", "output_caption_residual", "output_caption_unconfirmed");
    private static final Set<String> SOURCE_ISSUES = Set.of("source_incompatible", "source_face", "source_logo",
            "source_safety", "source_safety_uncertain", "source_edit_mismatch", "source_gallery", "source_model_ratio",
            "source_watermark", "source_overlay_uncertain", "source_overlay_short",
            "source_interference", "source_motion", "source_visual_uncertain",
            "source_model_product_image", "source_model_incompatible", "source_brand_position",
            "source_card_model", "source_card_image", "source_face_uncertain",
            "source_sound_uncertain", "source_sound_conflict", "pitch_legacy", "pitch_timing", "pitch_benefit", "pitch_evidence");
    private static final String NO_DELIVERABLE_VIDEO = "本次未生成可交付的视频。";
    public static final int CHUNK_BYTES = 1024 * 1024;

    private final CreationEngineClient engine;
    private final CreationQianchuanGateway catalog;
    private final AccountBindingRegistry bindings;
    private final WorkspaceAccess access;
    private final GenerationCharges charges;
    private final WorkspacePricing pricing;
    private final VideoRemakeStore store;
    private final InboxOutboxStore inbox;
    private final CreationAssetImporter importer;
    private final AssetUploadService assets;
    private final LibraryQueryService library;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    @Value("${lynx.ad.remake-link.download-api-base-url:}")
    private String downloadApiBaseUrl = "";
    @Value("${lynx.ad.remake-link.download-api-path:}")
    private String downloadApiPath = "";
    @Value("${lynx.ad.remake-link.download-api-key:}")
    private String downloadApiKey = "";
    @Value("${lynx.ad.remake-link.ffprobe-path:ffprobe}")
    private String ffprobePath = "ffprobe";

    public VideoRemakeService(CreationEngineClient engine, CreationQianchuanGateway catalog,
            AccountBindingRegistry bindings, WorkspaceAccess access, GenerationCharges charges,
            WorkspacePricing pricing, VideoRemakeStore store, CreationAssetImporter importer,
            AssetUploadService assets, LibraryQueryService library, TransactionTemplate tx, ObjectMapper json,
            InboxOutboxStore inbox) {
        this.inbox = inbox;
        this.library = library;
        this.engine = engine;
        this.catalog = catalog;
        this.bindings = bindings;
        this.access = access;
        this.charges = charges;
        this.pricing = pricing;
        this.store = store;
        this.importer = importer;
        this.assets = assets;
        this.tx = tx;
        this.json = json;
    }

    public record Capability(boolean ready, boolean subscribed, String balanceStatus,
                             boolean kling4Available, BigDecimal availablePoints, boolean sourceMatchingHd,
                             boolean sourceMatchingAvailable, boolean sourcePeopleSupported, boolean productPeopleSupported,
                             boolean museAvailable, String modelProfile,
                             boolean cardModelSupported, boolean cardFallbackSupported, boolean alternateCardSupported,
                             boolean platformOverlaySupported) {}
    public record Upload(String requestId, String mediaType, String filename, long size, String sha256) {}
    private static final String HAPPYWAN = "happywan_remake_v1";

    public record LinkImport(String requestId, String url, boolean engineDownload, boolean rightsConfirmed) {
        public LinkImport(String requestId, String url) { this(requestId, url, false, false); }
    }
    public record RemakeOptions(String mode, String audio, String instruction, Double start, Double end,
                                String orientation, Integer seconds, Boolean preview, Boolean reuseMusic, Boolean reuseVoice,
                                Boolean reuseSinging, Boolean processPlatformOverlay) {
        public RemakeOptions(String mode, String audio, String instruction, Double start, Double end,
                             String orientation, Integer seconds, Boolean preview, Boolean reuseMusic, Boolean reuseVoice,
                             Boolean reuseSinging) {
            this(mode, audio, instruction, start, end, orientation, seconds, preview, reuseMusic, reuseVoice, reuseSinging, false);
        }
        public RemakeOptions(String mode, String audio, String instruction, Double start, Double end,
                             String orientation, Integer seconds, Boolean preview) {
            this(mode, audio, instruction, start, end, orientation, seconds, preview, false, false, false);
        }
    }

    private Map<String, Object> importEngineLink(String tenant, String actor, String binding, LinkImport request) {
        if (!request.rightsConfirmed()) throw input("请确认参考视频的使用授权");
        String key = UUID.nameUUIDFromBytes((actor + ":" + binding + ":link:" + uuid(request.requestId()))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        var result = engine.remake("POST", "/uploads/link", Map.of("store_id", tenant, "request_id", key,
                "url", text(request.url(), 2048), "rights_confirmed", true));
        if (!tenant.equals(result.path("store_id").asText())) throw input("视频导入归属不匹配");
        String state = result.path("status").asText();
        if ("downloading".equals(state)) return Map.of("status", state);
        if (!"ready".equals(state)) return Map.of("status", "failed");
        String id = identifier(result.path("id").asText(), "rpu_");
        String asset = identifier(result.path("asset_id").asText(), "rpa_");
        String url = result.path("url").asText();
        store.recordUpload(tenant, actor, binding, id, "video");
        store.recordUploadSource(tenant, id, url, "douyin", "engine");
        finishVerifiedUpload(tenant, id, asset, result.path("sha256").asText(""));
        return Map.of("assetId", asset, "durationSeconds", result.path("duration_seconds").asDouble(),
                "width", result.path("width").asInt(), "height", result.path("height").asInt(),
                "sourceUrl", url, "sourcePlatform", "douyin", "downloadMethod", "engine",
                "status", state, "preview", result.path("preview").asText());
    }
    public record Gallery(List<String> catalogUrls, List<String> uploadIds, String cardModelUrl,
                          boolean allowGeneratedActor, boolean allowAlternateCard) {}
    @JsonIgnoreProperties({"facts", "productImageId", "productImageIds", "productImages", "adNotices"})
    public record Start(String requestId, String bindingId, String awemeId, String productId,
                        String referenceId, String portraitId, String portraitName,
                        boolean rightsConfirmed, boolean portraitTermsConfirmed, int durationSeconds,
                        String portraitImageId, boolean followSource, boolean preserveSourcePeople, String productPeopleMode, RemakeOptions remake, Gallery gallery) {
        public Start(String requestId, String bindingId, String awemeId, String productId,
                     String referenceId, String portraitId, String portraitName,
                     boolean rightsConfirmed, boolean portraitTermsConfirmed, int durationSeconds,
                     String portraitImageId, boolean followSource, boolean preserveSourcePeople, String productPeopleMode, RemakeOptions remake) {
            this(requestId, bindingId, awemeId, productId, referenceId, portraitId, portraitName, rightsConfirmed,
                    portraitTermsConfirmed, durationSeconds, portraitImageId, followSource, preserveSourcePeople, productPeopleMode, remake, null);
        }
        public Start(String requestId, String bindingId, String awemeId, String productId,
                     String referenceId, String portraitId, String portraitName,
                     boolean rightsConfirmed, boolean portraitTermsConfirmed, int durationSeconds,
                     String portraitImageId, boolean followSource, boolean preserveSourcePeople, String productPeopleMode) {
            this(requestId, bindingId, awemeId, productId, referenceId, portraitId, portraitName, rightsConfirmed,
                    portraitTermsConfirmed, durationSeconds, portraitImageId, followSource, preserveSourcePeople, productPeopleMode, null);
        }
    }
    public record ShotEdit(String visualPrompt, String narration, String caption) {}
    public record Confirm(String title, List<ShotEdit> shots, boolean accepted, BigDecimal points, boolean acceptSceneChange) {
        public Confirm(String title, List<ShotEdit> shots, boolean accepted, BigDecimal points) {
            this(title, shots, accepted, points, false);
        }
    }
    public record ContinueCheckpoint(String checkpoint, BigDecimal points) {}
    public record CheckpointQuote(String checkpoint, int retainedSeconds, int remainingSeconds, int totalSeconds,
                                  int remainingImages, BigDecimal points, boolean referenceRepair) {}
    public record RemakeQuote(BigDecimal points) {}
    public record RequestedSound(String audio, boolean reuseMusic, boolean reuseSinging, boolean reuseVoice) {}
    public record SourceIssue(String subject, String reason, Integer image) {}
    public record View(String id, String product, String phase, String stage, String error, Instant createdAt,
                       String assetId, JsonNode plan, String videoUrl, String coverUrl, List<String> adNotices,
                       JsonNode outputSpec, RemakeQuote quote, List<String> auditIssues, List<String> auditWarnings,
                       List<String> productImageUrls, List<String> consistencyIssues, List<String> generationWarnings,
                       List<VideoRemakeGeneration.ShotRetry> shotRetries, List<String> progressSteps,
                       RequestedSound requestedSound, Double issueSecond, SourceIssue sourceIssue) {}

    private record RemakeCharge(Map<String,Integer> units, RemakeQuote quote) {
        RemakeCharge(String kind, int quantity, BigDecimal rate, int images, BigDecimal imageRate) {
            this(images>0 ? Map.of(kind,quantity,WorkspacePricing.IMAGE_UNIT,images) : Map.of(kind,quantity),
                    new RemakeQuote(rate.multiply(BigDecimal.valueOf(quantity)).add(imageRate.multiply(BigDecimal.valueOf(images)))));
        }
    }

    public record Estimate(BigDecimal points) {}

    // Preview only: no reservation or generation. The accepted task quote remains authoritative.
    public Estimate estimate(String tenant, int seconds, int resolution, String mode, String audio) {
        if (seconds < 4 || seconds > 120 || (resolution != 720 && resolution != 1080)
                || !Set.of("auto", "edit", "reference", "idea", "montage").contains(mode)
                || !Set.of("auto", "native", "silent", "narration").contains(audio))
            throw new BizException(400, "请检查成片设置");
        if (!charges.access(tenant).enabled()) return new Estimate(null);
        JsonNode status;
        try {
            status = engine.remake("GET", "/capabilities", null);
        } catch (RemakeEngineError ex) {
            return new Estimate(null);
        }
        if (!status.path("ready").asBoolean() || !status.path("review_worker_ready").asBoolean()) return new Estimate(null);
        var duration = BigDecimal.valueOf(seconds);
        if (!HAPPYWAN.equals(status.path("model_profile").asText())) {
            String kind = resolution == 1080 ? WorkspacePricing.REMAKE_1080P_SECOND : WorkspacePricing.REMAKE_720P_SECOND;
            return new Estimate(pricing.rate(kind).multiply(duration));
        }
        String model = status.path("video_model").asText();
        if (resolution != 720 || !Set.of("happywan", "happywan-prime").contains(model)) return new Estimate(null);
        var input = "idea".equals(mode) ? BigDecimal.ZERO : duration;
        var output = "montage".equals(mode) ? pricing.rate(WorkspacePricing.REMAKE_720P_SECOND).multiply(duration)
                : pricing.rate(MediaCost.HAPPY).multiply(BigDecimal.valueOf(MediaCost.video(model, resolution, input, duration)));
        var voice = Set.of("auto", "narration").contains(audio) ? MediaCost.voiceLimit(seconds) : 0;
        return new Estimate(output.add(BigDecimal.valueOf(voice)));
    }

    public Capability capability(String tenant) {
        var membership = charges.access(tenant);
        if (!membership.enabled()) return new Capability(false, false, null, false, null, false, false, false, false, false, null, false, false, false, false);
        try {
            var status = engine.remake("GET", "/capabilities", null);
            return new Capability(status.path("ready").asBoolean() && status.path("review_worker_ready").asBoolean(),
                    true, membership.balanceStatus().name(), status.path("kling_4_available").asBoolean(),
                    membership.availablePoints(), status.path("source_matching_hd").asBoolean(),
                    status.path("source_matching_available").asBoolean(), status.path("source_people_supported").asBoolean(),
                    status.path("product_people_supported").asBoolean(),
                    status.path("muse_available").asBoolean(), status.path("model_profile").asText(null),
                    status.path("card_model_supported").asBoolean(), status.path("card_fallback_supported").asBoolean(),
                    status.path("alternate_card_supported").asBoolean(), status.path("platform_overlay_supported").asBoolean());
        } catch (RemakeEngineError ex) {
            return new Capability(false, true, membership.balanceStatus().name(), false,
                    membership.availablePoints(), false, false, false, false, false, null, false, false, false, false);
        }
    }

    public Map<String, Object> upload(String tenant, String actor, String binding, Upload request) {
        requireGeneration(tenant, actor, binding);
        boolean video = "video".equals(request.mediaType());
        if (!video && !"image".equals(request.mediaType())) throw input("请选择参考视频或商品图片");
        String filename = text(request.filename(), 150);
        if (!filename.toLowerCase(java.util.Locale.ROOT).matches(video ? ".*\\.(mp4|mov|webm)" : ".*\\.(jpg|jpeg|png|webp)")
                || request.size() <= 0 || request.size() > (video ? 200L : 10L) * CHUNK_BYTES
                || request.sha256() == null || !request.sha256().matches("[a-f0-9]{64}")) {
            throw input("素材格式、大小或文件校验值不符合要求");
        }
        String key = UUID.nameUUIDFromBytes((actor + ":" + binding + ":" + uuid(request.requestId()))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        var result = engine.remake("POST", "/uploads", Map.of("store_id", tenant, "request_id", key,
                "filename", filename, "size", request.size(), "sha256", request.sha256(), "media_type", request.mediaType()));
        String id = identifier(result.path("id").asText(), "rpu_");
        store.recordUpload(tenant, actor, binding, id, request.mediaType());
        return Map.of("id", id, "chunkBytes", CHUNK_BYTES);
    }

    public void chunk(String tenant, String actor, String binding, String id, int index, byte[] data) {
        requireGeneration(tenant, actor, binding);
        if (data.length == 0 || data.length > CHUNK_BYTES || index < 0 || index >= 200) throw input("素材分片无效");
        requireUpload(tenant, actor, binding, id);
        engine.remake("PUT", "/uploads/" + id + "/chunks/" + index + scope(tenant), data);
    }

    public String finishUpload(String tenant, String actor, String binding, String id) {
        return finishAsset(tenant, actor, binding, id).path("id").asText();
    }

    private JsonNode finishAsset(String tenant, String actor, String binding, String id) {
        requireGeneration(tenant, actor, binding);
        requireUpload(tenant, actor, binding, id);
        var result = engine.remake("POST", "/uploads/" + id + "/finish" + scope(tenant), null);
        String asset = identifier(result.path("id").asText(), "rpa_");
        finishVerifiedUpload(tenant, id, asset, result.at("/metadata/sha256").asText(""));
        return result;
    }

    private void finishVerifiedUpload(String tenant, String id, String asset, String digest) {
        store.finishUpload(tenant, id, asset);
        if (digest.matches("[0-9a-f]{64}")) store.recordDigest(tenant, id, asset, digest);
    }

    private void sendChunks(String tenant, String actor, String binding, String id, Path file) {
        try (var in = Files.newInputStream(file)) {
            byte[] buffer = new byte[CHUNK_BYTES];
            int index = 0;
            int read;
            while ((read = in.readNBytes(buffer, 0, buffer.length)) > 0) {
                chunk(tenant, actor, binding, id, index++, read == buffer.length ? buffer : Arrays.copyOf(buffer, read));
            }
        } catch (IOException ex) {
            throw new BizException(1402, "参考视频上传到引擎失败，请稍后重试。");
        }
    }

    public record LibraryImport(String requestId, String itemId, boolean rightsConfirmed) {}

    public Map<String, Object> importLibrary(String tenant, String actor, String binding, LibraryImport request) {
        requireGeneration(tenant, actor, binding);
        if (!request.rightsConfirmed()) throw input("请确认参考视频的使用授权");
        String requestId = uuid(request.requestId());
        var workspace = new TenantId(tenant);
        var video = library.remakeVideo(workspace, request.itemId());
        if (video.sizeBytes() <= 0 || video.sizeBytes() > 200L * CHUNK_BYTES) throw input("视频大小不符合要求");
        Path file = null;
        try {
            file = assets.download(workspace, video);
            var initiated = upload(tenant, actor, binding, new Upload(requestId, "video", video.filename(),
                    video.sizeBytes(), DouyinLinkVideoDownloader.sha256Hex(file)));
            String id = String.valueOf(initiated.get("id"));
            sendChunks(tenant, actor, binding, id, file);
            var asset = finishAsset(tenant, actor, binding, id);
            return Map.of("assetId", asset.path("id").asText(),
                    "durationSeconds", asset.at("/metadata/duration_seconds").asDouble(),
                    "width", video.width() == null ? 0 : video.width(), "height", video.height() == null ? 0 : video.height());
        } catch (IOException ex) {
            throw input("无法读取素材库视频，请重试或更换视频。");
        } finally {
            AssetUploadService.remove(file);
        }
    }

    /**
     * 从抖音链接导入参考视频：服务端下载并用 ffprobe 校验后，走与本地上传相同的引擎上传
     * （开始上传、分片、完成）与素材登记；下载失败时直接返回明确错误，不生成复刻任务。
     */
    public Map<String, Object> importLink(String tenant, String actor, String binding, LinkImport request) {
        requireGeneration(tenant, actor, binding);
        if (request.engineDownload()) return importEngineLink(tenant, actor, binding, request);
        String requestId = uuid(request.requestId());
        DouyinLinkVideoDownloader.DownloadedVideo downloaded;
        try {
            downloaded = DouyinLinkVideoDownloader.download(json, request.url(), downloadApiBaseUrl,
                    downloadApiPath, downloadApiKey, ffprobePath);
        } catch (LinkImportFailure ex) {
            LOG.warn("link import failed tenant={} binding={} reason={} detail={} awemeId={}",
                    tenant, binding, ex.reason(), ex.detail(), ex.awemeId());
            throw ex;
        }
        Path file = downloaded.file();
        try {
            var initiated = upload(tenant, actor, binding,
                    new Upload(requestId, "video", downloaded.filename(), downloaded.size(),
                            downloaded.sha256Hex()));
            String id = String.valueOf(initiated.get("id"));
            store.recordUploadSource(tenant, id, downloaded.sourceUrl(), downloaded.platform(),
                    downloaded.downloadMethod());
            sendChunks(tenant, actor, binding, id, file);
            String asset = finishUpload(tenant, actor, binding, id);
            return Map.of("assetId", asset, "durationSeconds", downloaded.probe().durationSeconds(),
                    "width", downloaded.probe().width(), "height", downloaded.probe().height(),
                    "sourceUrl", downloaded.sourceUrl(), "sourcePlatform", downloaded.platform(),
                    "downloadMethod", downloaded.downloadMethod());
        } finally {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // 临时文件删除失败不影响已完成的入库结果。
            }
        }
    }

    private void applyHappyWan(ObjectNode payload, RemakeOptions options) {
        if (options == null) throw input("复刻方式已更新，请刷新");
        if (!Set.of("auto","edit","reference","idea","montage").contains(String.valueOf(options.mode()))
                || !Set.of("auto","native","silent","narration").contains(String.valueOf(options.audio()))
                || !Set.of("portrait","landscape","source").contains(String.valueOf(options.orientation())))
            throw input("请核对复刻方式、声音或画幅");
        payload.remove("max_shots");
        double start = options.start() == null ? 0 : options.start();
        if (!Double.isFinite(start) || start < 0 || (options.end() != null && (!Double.isFinite(options.end())
                || options.end() - start < 3.98 || options.end() - start > 120.02))) {
            throw input("请在原片中选取 4–120 秒");
        }
        if ("montage".equals(options.mode()) && "native".equals(options.audio()))
            throw input("商品图卡点不支持现场声（音画同步）");
        payload.put("model_profile", HAPPYWAN);
        var intent = payload.putObject("remake").put("mode", options.mode()).put("audio", options.audio())
                .put("preview", false);
        if (Boolean.TRUE.equals(options.reuseMusic())) intent.put("reuse_music", true);
        if (Boolean.TRUE.equals(options.reuseSinging())) {
            if (!intent.has("reuse_music")) throw input("保留歌曲演唱需先授权原配乐");
            intent.put("reuse_singing", true);
        }
        if (Boolean.TRUE.equals(options.reuseVoice())) intent.put("reuse_voice", true);
        if ((intent.has("reuse_music") || intent.has("reuse_voice"))
                && ("silent".equals(options.audio()) || Set.of("idea", "montage").contains(options.mode())))
            throw input("当前复刻方式不支持使用原片声音");
        if (options.start() != null) intent.put("start", options.start());
        if (options.end() != null) intent.put("end", options.end());
        if (options.instruction() != null && !options.instruction().isBlank())
            payload.put("instruction", text(options.instruction(), 1000));
        if (options.seconds() != null) {
            if (options.seconds() < 4 || options.seconds() > 120) throw input("视频时长须在 4–120 秒之间");
            payload.put("duration_seconds", options.seconds());
        }
    }

    public View create(String tenant, String actor, Start request) {
        return create(tenant, actor, request, null);
    }

    public View create(String tenant, String actor, Start request, String acknowledgedTaskId) {
        String id = uuid(request.requestId());
        var existing = store.find(tenant, id, false);
        if (existing.isPresent()) return summary(owned(tenant, actor, id));
        // A cached form may still promise a preview without starting a paid render.
        if (request.remake() != null && Boolean.TRUE.equals(request.remake().preview()))
            throw input("复刻已改为直接生成，请刷新页面后重试");
        requireGeneration(tenant, actor, request.bindingId());
        if (!request.rightsConfirmed()) throw input("请确认参考视频的使用授权");
        String productPeopleMode = request.productPeopleMode();
        if (productPeopleMode != null && !Set.of("auto", "none", "card").contains(productPeopleMode)) {
            throw input("请选择有效的人物设置");
        }
        boolean skipPortrait = productPeopleMode != null || request.preserveSourcePeople();
        boolean card = "card".equals(productPeopleMode);
        boolean useProductModel = card || "auto".equals(productPeopleMode);
        var selection = request.gallery();
        String cardUrl = selection == null ? null : selection.cardModelUrl();
        boolean allowGeneratedActor = selection != null && selection.allowGeneratedActor();
        boolean alternateCard = selection != null && selection.allowAlternateCard();
        if (alternateCard && (!card || selection.catalogUrls() == null || selection.catalogUrls().size() < 2))
            throw input("请选择至少两张已授权的同款商品卡图");
        if ((!card && allowGeneratedActor) || card != (cardUrl != null) || (card && (request.remake() == null || !request.followSource()
                || !Set.of("auto", "reference", "idea").contains(String.valueOf(request.remake().mode()))))) {
            throw input("请选择商品卡模特图片及兼容的重拍方式");
        }
        if (request.preserveSourcePeople() && request.remake() != null) {
            if (!request.portraitTermsConfirmed()) throw input("请确认原片成年模特的肖像授权");
            if (!"edit".equals(request.remake().mode()) || !"source".equals(request.remake().orientation())
                    || request.remake().seconds() != null || !request.followSource())
                throw input("保留原片模特须使用原片换品，并跟随选段画幅和时长");
        }
        if ((useProductModel || !skipPortrait) && !request.portraitTermsConfirmed()) {
            throw input(useProductModel ? "请确认商品图模特的肖像使用授权" : "请确认替换人像的使用授权");
        }
        if ((productPeopleMode != null && request.preserveSourcePeople()) || (skipPortrait
                && Stream.of(request.portraitId(), request.portraitName(), request.portraitImageId())
                .anyMatch(value -> value != null && !value.isBlank()))) throw input("请只选择一种人物设置");
        if (!request.followSource() && !Set.of(15, 30).contains(request.durationSeconds())) throw input("请选择 15 秒或 30 秒");
        String productId = text(request.productId(), 19);
        var product = catalog.restorable(new TenantId(tenant), request.bindingId(), text(request.awemeId(), 128), List.of(productId))
                .stream().filter(row -> productId.equals(row.qcProductId())).findFirst()
                .orElseThrow(() -> input("所选商品已不可用，请重新选择"));
        String productName = text(product.name(), 200);
        var target = json.createObjectNode().put("id", productId).put("name", productName);
        if (request.remake() == null) target.putArray("facts").add(productName);
        if (product.category() != null && !product.category().isBlank()) target.put("category", product.category().strip());
        int imageLimit = request.remake() == null ? 6 : 48;
        var productImages = Stream.concat(Stream.ofNullable(product.imageUrl()), product.imageUrls().stream())
                .filter(java.util.Objects::nonNull)
                .map(String::strip).filter(VideoRemakeService::isProductImageUrl).distinct().limit(imageLimit).toList();
        if (selection != null) {
            var urls = selection.catalogUrls();
            var ids = selection.uploadIds();
            if (urls == null || ids == null || urls.size() + ids.size() > imageLimit
                    || urls.size() + ids.size() == 0 || urls.stream().distinct().count() != urls.size()
                    || ids.stream().distinct().count() != ids.size()) throw input("请检查商品参考图数量");
            // No client URL may reach the engine unless present in the current product catalog.
            if (card && !urls.contains(cardUrl)) throw input("请选择当前商品卡中的模特图片");
            int selectedIndex = card ? urls.indexOf(cardUrl) : -1;
            var catalog = productImages;
            productImages = urls.stream().map(url -> currentCatalogUrl(url, catalog)).toList();
            if (productImages.stream().distinct().count() != urls.size())
                throw input("商品图片已更新，请重新选择商品");
            if (card) cardUrl = productImages.get(selectedIndex);
            if (!ids.isEmpty()) {
                var uploads = target.putArray("image_asset_ids");
                for (String upload : ids) {
                    if (upload == null || upload.equals(request.portraitImageId())) throw input("请使用独立的商品参考图");
                    uploads.add(requireAsset(tenant, actor, request.bindingId(), upload, "image"));
                }
            }
        } else if (productImages.isEmpty()) throw input("所选商品没有可用的商品图，请重新选择");
        var imageUrls = target.putArray("image_urls");
        productImages.forEach(imageUrls::add);
        var payload = json.createObjectNode().put("store_id", tenant).put("request_id", id)
                .put("source_material_id", requireAsset(tenant, actor, request.bindingId(), request.referenceId(), "video"))
                .put("max_shots", 4).put("rights_confirmed", true).put("costs_confirmed", true)
                .put("require_plan_confirmation", true);
        if (request.remake() != null && !request.followSource()) throw input("请选择参考视频");
        if (request.followSource() || skipPortrait) {
            var capability = engine.remake("GET", "/capabilities", null);
            if (request.followSource() && !capability.path("source_matching_available").asBoolean()) {
                throw input("复刻服务暂不可用，请稍后重试");
            }
            if (request.preserveSourcePeople() && !capability.path("source_people_supported").asBoolean()) {
                throw input("当前复刻服务暂不支持保留原片模特，请刷新后重试");
            }
            if (productPeopleMode != null && !capability.path("product_people_supported").asBoolean()) {
                throw input("当前复刻服务暂时需要替换人物");
            }
            boolean muse = capability.path("muse_available").asBoolean()
                    || "muse_all_v1".equals(capability.path("model_profile").asText())
                    || capability.path("template_single_chat_available").asBoolean();
            if (card && (!HAPPYWAN.equals(capability.path("model_profile").asText())
                    || !capability.path("card_model_supported").asBoolean()
                    || (alternateCard && !capability.path("alternate_card_supported").asBoolean())
                    || (allowGeneratedActor && !capability.path("card_fallback_supported").asBoolean()))) {
                throw input("当前复刻服务暂不支持商品卡模特，请刷新后重试");
            }
            if (HAPPYWAN.equals(capability.path("model_profile").asText())) {
                applyHappyWan(payload, request.remake());
                if ("auto".equals(productPeopleMode) && "auto".equals(request.remake().mode())
                        && request.portraitTermsConfirmed() && !productImages.isEmpty()
                        && capability.path("catalog_cast_supported").asBoolean(false)) {
                    payload.put("catalog_portrait_confirmed", true);
                }
                if (Boolean.TRUE.equals(request.remake().processPlatformOverlay())) {
                    if (!capability.path("platform_overlay_supported").asBoolean())
                        throw input("平台角标处理服务尚未就绪，请刷新后重试");
                    var intent = (ObjectNode) payload.get("remake");
                    intent.put("process_platform_overlay", true);
                    store.matchingVideo(tenant, actor, request.bindingId(), request.referenceId())
                            .ifPresent(match -> intent.put("matching_source_id", match));
                }
                if (card) {
                    var cast = payload.putObject("card_portrait").put("catalog_index", productImages.indexOf(cardUrl) + 1)
                            .put("rights_confirmed", true).put("adult_confirmed", true);
                    if (allowGeneratedActor) cast.put("allow_generated_actor", true);
                    if (alternateCard) cast.put("allow_alternate_card", true);
                }
                if (request.preserveSourcePeople()) payload.put("source_portrait_confirmed", true);
                if (!skipPortrait && (request.portraitImageId() == null || request.portraitImageId().isBlank()))
                    throw input("请选择出镜方式或上传已授权的成年人像");
                if (!skipPortrait && "montage".equals(request.remake().mode())) throw input("纯商品图卡点不支持自选人像");
            } else if (request.remake() != null) {
                throw input("复刻方式已更新，请刷新");
            } else if (request.followSource() && muse) {
                if (!capability.path("template_single_chat_available").asBoolean()) {
                    throw input("视频复刻暂不可用，请稍后重试");
                }
                payload.remove("max_shots");
                payload.put("template_driven", true).put("model_profile", "muse_all_v1")
                        .put("template_single_chat", true)
                        .put(TEMPLATE_AUTO_CONFIRM, true);
                var price = product.priceInfo();
                if (price != null && !price.stale() && price.minPrice() != null && price.maxPrice() != null
                        && price.minPrice().signum() > 0 && price.minPrice().compareTo(price.maxPrice()) <= 0) {
                    String low = price.minPrice().stripTrailingZeros().toPlainString();
                    String high = price.maxPrice().stripTrailingZeros().toPlainString();
                    target.put("price_yuan", low.equals(high) ? low : low + "–" + high);
                }
            }
        }
        if (request.followSource()) {
            payload.put("orientation", request.remake() == null ? "source" : request.remake().orientation()).put("follow_source", true);
        } else {
            payload.put("orientation", "portrait").put("duration_seconds", request.durationSeconds())
                    .put("_charge_by_second", true);
        }
        payload.set("product", target);
        if (productPeopleMode != null) {
            payload.put("product_people_mode", productPeopleMode);
        } else if (request.preserveSourcePeople()) {
            payload.put("preserve_source_people", true);
        } else if (request.portraitImageId() != null && !request.portraitImageId().isBlank()) {
            if (request.portraitId() != null && !request.portraitId().isBlank()) {
                throw input("人物参考图和方舟预置人像只能选一种");
            }
            String actorImage = requireAsset(tenant, actor, request.bindingId(), request.portraitImageId(), "image");
            payload.putObject(request.remake() == null ? "kling_portrait" : "remake_portrait").put("image_asset_id", actorImage)
                    .put("rights_confirmed", true).put("adult_confirmed", true);
        } else {
            String portrait = text(request.portraitId(), 136).replaceFirst("^asset://", "");
            if (!portrait.matches("asset-[A-Za-z0-9_-]{4,120}")) throw input("请填写有效的方舟预置人像 ID");
            payload.putObject("portrait").put("source", "ark_preset").put("asset_id", portrait)
                    .put("label", text(request.portraitName(), 80))
                    .put("platform_terms_confirmed", true).put("adult_confirmed", true);
        }
        return tx.execute(status -> {
            store.lockWorkspace(tenant);
            var previous = store.find(tenant, id, false);
            if (previous.isPresent()) return summary(owned(tenant, actor, id));
            var duplicate = matchingTask(tenant, actor, request.bindingId(), payload);
            if (duplicate != null) {
                access.requireReadableBinding(tenant, duplicate.binding());
                if (RECEIPT_PENDING.equals(duplicate.error())) return summary(duplicate, "duplicate_receipt_pending");
                if (!duplicate.id().equals(acknowledgedTaskId)) return summary(duplicate, "duplicate_active");
            }
            // The user starts one job here. Its final specification is not known until analysis returns.
            charges.admitPlanning(tenant, admissionKey(id), request.bindingId(), actor);
            payload.put(DELIVERY_ADMITTED, true);
            store.create(tenant, id, actor, request.bindingId(), productName, payload.toString());
            return summary(owned(tenant, actor, id));
        });
    }

    // Called under the workspace lock. Compare rendered intent, not short-lived
    // upload IDs, catalog signatures or admission markers. Never mutate the payload.
    private Task matchingTask(String tenant, String actor, String binding, ObjectNode payload) {
        var active = store.inProgress(tenant, actor, binding);
        if (active.isEmpty()) return null;
        var requested = payload.deepCopy();
        var candidates = active.stream().map(task -> (ObjectNode) parse(task.request())).toList();
        var assets = new HashSet<String>();
        Stream.concat(Stream.of(requested), candidates.stream()).forEach(body -> {
            assets.add(body.path("source_material_id").asText());
            body.at("/product/image_asset_ids").forEach(id -> assets.add(id.asText()));
            assets.addAll(body.findValuesAsText("image_asset_id"));
        });
        var keys = store.assetKeys(tenant, actor, binding, assets);
        normalizeIntent(requested, keys);
        Task newest = null;
        for (int i = 0; i < active.size(); i++) {
            var candidate = candidates.get(i);
            normalizeIntent(candidate, keys);
            if (!requested.equals(candidate)) continue;
            Task match = active.get(i);
            if (RECEIPT_PENDING.equals(match.error())) return match;
            if (newest == null) newest = match;
        }
        return newest;
    }

    private static void normalizeIntent(ObjectNode body, Map<String, String> keys) {
        body.remove(List.of("request_id", DELIVERY_ADMITTED));
        // A newly available local candidate must not hide an existing in-flight submission.
        if (body.get("remake") instanceof ObjectNode intent) intent.remove("matching_source_id");
        if (body.hasNonNull("source_material_id")) {
            String id = body.get("source_material_id").asText();
            body.put("source_material_id", keys.getOrDefault(id, id));
        }
        for (var field : List.of("remake_portrait", "kling_portrait")) {
            if (body.get(field) instanceof ObjectNode portrait && portrait.hasNonNull("image_asset_id")) {
                String id = portrait.get("image_asset_id").asText();
                portrait.put("image_asset_id", keys.getOrDefault(id, id));
            }
        }
        if (body.at("/product/image_asset_ids") instanceof ArrayNode images) {
            for (int i = 0; i < images.size(); i++) {
                String id = images.get(i).asText();
                images.set(i, images.textNode(keys.getOrDefault(id, id)));
            }
        }
        if (body.at("/product/image_urls") instanceof ArrayNode urls) {
            for (int i = 0; i < urls.size(); i++) urls.set(i, urls.textNode(catalogKey(urls.get(i).asText())));
        }
    }

    public List<View> history(String tenant, String actor) {
        return store.history(tenant, actor).stream().filter(task -> access.canReadBinding(tenant, task.binding()))
                .map(this::summary).toList();
    }

    public View get(String tenant, String actor, String id) {
        var task = owned(tenant, actor, id);
        if (task.engine() == null) return summary(task);
        if ("FAILED".equals(task.phase())) return failedView(task);
        if (!Set.of("REVIEW", "SUCCEEDED", "GENERATING", "PLANNING").contains(task.phase())) return summary(task);
        var data = detail(task);
        if ("needs_attention".equals(data.path("status").asText()) && HAPPYWAN.equals(parse(task.request()).path("model_profile").asText()))
            return summary(task, "receipt_pending");
        if (Set.of("failed", "needs_attention").contains(data.path("status").asText())) return summary(task);
        var result = data.path("delivery");
        boolean finished = "SUCCEEDED".equals(task.phase());
        var adNotices = data.path("ad_notices").valueStream().filter(JsonNode::isTextual).map(JsonNode::asText).toList();
        RemakeQuote quote = null;
        if ("REVIEW".equals(task.phase())) {
            var charge = remakeCharge(task, data);
            if (charge != null) {
                quote = charge.quote();
            }
        } else if (task.confirmation() != null && (finished || "GENERATING".equals(task.phase()))) {
            var reserved = charges.quote(tenant, chargeKey(task));
            if (reserved != null) quote = new RemakeQuote(reserved.total());
        }
        return new View(task.id(), task.product(), task.phase(), progressStage(task, data), publicTaskError(task),
                task.createdAt(), task.asset(), data.get("plan"), finished ? result.path("video_url").asText(null) : null,
                finished ? result.path("cover_url").asText(null) : null, adNotices, data.get("output_spec"),
                quote, auditIssues(data), auditWarnings(data), productImageUrls(task), consistencyIssues(data),
                VideoRemakeGeneration.generationWarnings(data), VideoRemakeGeneration.shotRetries(data),
                VideoRemakeGeneration.progressSteps(data), finished ? requestedSound(task) : null, null, null);
    }

    private String progressStage(Task task, JsonNode data) {
        String stage = data.path("stage").asText(null);
        if (!"GENERATING".equals(task.phase()) || !HAPPYWAN.equals(data.path("model_profile").asText())
                || !HAPPYWAN.equals(parse(task.request()).path("model_profile").asText())
                || stage == null || !Set.of("waiting_network", "received_video", "segment_ready", "submitting_video").contains(stage))
            return stage;
        var progress = data.path("clip_progress");
        var current = progress.path("current");
        var total = progress.path("total");
        if (!current.isIntegralNumber() || !total.isIntegralNumber() || !current.canConvertToInt() || !total.canConvertToInt()
                || current.asInt() < 1 || total.asInt() < current.asInt() || total.asInt() > 60) return stage;
        boolean recovering = progress.path("recovering").isBoolean() && progress.path("recovering").asBoolean();
        if (!recovering && total.asInt() == 1) return stage;
        return (recovering ? "recovering_" : "rendering_") + current.asInt() + "_of_" + total.asInt();
    }

    // Authorization is captured per source, independently of the delivered soundtrack.
    private RequestedSound requestedSound(Task task) {
        var request = parse(task.request());
        var intent = request.path("remake");
        if (!HAPPYWAN.equals(request.path("model_profile").asText()) || !intent.path("audio").isTextual()) return null;
        return new RequestedSound(intent.path("audio").asText(), intent.path("reuse_music").asBoolean(),
                intent.path("reuse_singing").asBoolean(), intent.path("reuse_voice").asBoolean());
    }

    public View confirm(String tenant, String actor, String id, Confirm request) {
        var task = owned(tenant, actor, id);
        if (!"REVIEW".equals(task.phase())) return summary(task);
        var data = detail(task);
        boolean change = hasSceneChange(task, data);
        if (!change && autoConfirmQuote(task)) return summary(task);
        if (change && !request.acceptSceneChange()) throw input("请先确认是否接受重拍方案");
        if (change) requireGeneration(tenant, actor, task.binding());
        boolean template = requiresQuote(task);
        if (!request.accepted() || request.points() == null)
            throw input(template ? "请确认本次复刻的积分预算" : "请重新核对分镜及本次生成所需积分");
        var charge = remakeCharge(task, data);
        if (charge == null) throw input("成片规格尚未确认，请刷新后再试");
        if (charge.quote().points().compareTo(request.points()) != 0)
            throw input("生成积分已变化，请刷新后再确认");
        var payload = json.createObjectNode().put("store_id", tenant).put("request_id", id);
        if (template) {
            String quote = quoteOf(task, data).path("quote_token").asText("");
            if (!quote.matches("[a-f0-9]{64}")) throw input("复刻报价已变化，请刷新");
            payload.put("quote_token", quote);
            if (change) payload.put("accept_scene_change", true);
            return queueConfirmation(task, payload, charge, request.points());
        }
        var plan = data.path("plan");
        if (!plan.isObject() || !plan.path("shots").isArray() || request.shots() == null
                || plan.path("shots").size() != request.shots().size()) throw input("分镜已变化，请刷新后再确认");
        var edited = (ObjectNode) plan.deepCopy();
        edited.put("title", text(request.title(), 100));
        for (int i = 0; i < request.shots().size(); i++) {
            var shot = request.shots().get(i);
            if (shot == null) throw input("请填写完整分镜");
            var old = (ObjectNode) edited.path("shots").get(i);
            old.put("visual_prompt", text(shot.visualPrompt(), 10, 1800));
            old.put("narration", text(shot.narration(), Math.min(120, old.path("duration").asInt() * 5)));
            old.put("caption", text(shot.caption(), 24));
        }
        payload.set("plan", edited);
        return queueConfirmation(task, payload, charge, request.points());
    }

    private View queueConfirmation(Task task, ObjectNode payload, RemakeCharge charge, BigDecimal accepted) {
        return tx.execute(status -> {
            store.lockWorkspace(task.tenant());
            var locked = store.find(task.tenant(), task.id(), true).orElseThrow();
            if (!"REVIEW".equals(locked.phase())) return summary(locked);
            registerCharge(locked, charge);
            var quote = charges.quote(task.tenant(), chargeKey(locked));
            if (quote == null || !quote.requested().equals(charge.units()) || quote.total().compareTo(accepted) != 0)
                throw input("生成积分已变化，请刷新后再确认");
            store.queueConfirmation(locked, payload.toString());
            return summary(store.find(task.tenant(), task.id(), false).orElseThrow());
        });
    }

    private static String admissionKey(String id) { return "postpaid:remake:" + id; }

    private void registerCharge(Task task, RemakeCharge charge) {
        if (parse(task.request()).path(DELIVERY_ADMITTED).asBoolean()) {
            charges.holdAdmittedPlanned(task.tenant(), chargeKey(task), task.binding(), task.actor(),
                    charge.units(), admissionKey(task.id()));
        } else {
            // Unquoted jobs created before admission tracking have no proof of a positive opening balance.
            charges.beginDelivery(task.tenant(), chargeKey(task), task.binding(), task.actor(), charge.units());
        }
    }

    private RemakeCharge remakeCharge(Task task, JsonNode data) {
        var request = parse(task.request());
        if (requiresQuote(task)) {
            if (HAPPYWAN.equals(request.path("model_profile").asText())
                    && !HAPPYWAN.equals(data.path("model_profile").asText())) return null;
            var quote = quoteOf(task, data);
            var cap = quote.path("ceiling_seconds");
            if (!media720p(quote) || !cap.isIntegralNumber() || !cap.canConvertToInt()
                    || cap.intValue() < 4 || cap.intValue() > 120
                    || !quote.path("quote_token").asText("").matches("[a-f0-9]{64}")) return null;
            String kind = WorkspacePricing.REMAKE_720P_SECOND;
            if(HAPPYWAN.equals(data.path("model_profile").asText()) && quote.has("clip_count")) {
                var input=MediaCost.seconds(quote.path("reference_seconds"));
                int count=quote.path("clip_count").asInt(-1);
                if(count<0 || count>cap.intValue() || input.compareTo(cap.decimalValue())>0
                        || !quote.path("narration_planned").isBoolean())return null;
                // Local montage is not a paid HappyWan submission; retain its original service tariff.
                boolean local=count==0;
                int quantity=local?cap.intValue():MediaCost.video(data.path("video_model").asText(),720,input,cap.decimalValue());
                String key=local?kind:MediaCost.HAPPY;
                boolean voice=quote.path("narration_planned").booleanValue();
                BigDecimal total=pricing.rate(key).multiply(BigDecimal.valueOf(quantity));
                int voiceLimit=MediaCost.voiceLimit(cap.intValue());
                if(voice)total=total.add(BigDecimal.valueOf(voiceLimit));
                return new RemakeCharge(voice?Map.of(key,quantity,MediaCost.NARRATION,voiceLimit):Map.of(key,quantity),
                        new RemakeQuote(total));
            }
            return new RemakeCharge(kind, cap.intValue(), pricing.rate(kind), 0, BigDecimal.ZERO);
        }
        if (!request.path("follow_source").asBoolean()) {
            if (request.path("_charge_by_second").asBoolean()) {
                var kind = WorkspacePricing.REMAKE_720P_SECOND;
                return new RemakeCharge(kind, request.path("duration_seconds").asInt(), pricing.rate(kind), 0, BigDecimal.ZERO);
            }
            return new RemakeCharge("video", 1, pricing.rate("video"), 0, BigDecimal.ZERO);
        }
        var spec = data.path("output_spec");
        var width = spec.path("width");
        var height = spec.path("height");
        var duration = spec.path("duration_seconds");
        if (!width.canConvertToExactIntegral() || !height.canConvertToExactIntegral()
                || !width.canConvertToInt() || !height.canConvertToInt()
                || !duration.isIntegralNumber() || !duration.canConvertToInt()
                || duration.intValue() < 4 || duration.intValue() > 120) return null;
        int shortEdge = Math.min(width.intValue(), height.intValue()), longEdge = Math.max(width.intValue(), height.intValue());
        String kind = switch (shortEdge) {
            case 720 -> longEdge == 1280 ? WorkspacePricing.REMAKE_720P_SECOND : null;
            case 1080 -> longEdge == 1920 ? WorkspacePricing.REMAKE_1080P_SECOND : null;
            default -> null;
        };
        if (kind == null) return null;
        // Older engine tasks have no image breakdown and retain their existing video quote.
        var breakdown = data.path("points_breakdown");
        int keyframes = Math.max(0, breakdown.path("keyframes").asInt(0));
        int shotImages = Math.max(0, breakdown.path("shot_images").asInt(0));
        var charge = new RemakeCharge(kind, duration.intValue(), pricing.rate(kind), keyframes + shotImages,
                pricing.rate(WorkspacePricing.IMAGE_UNIT));
        LOG.info("remake charge task={} scenes={} keyframes={} shot_images={} shots={} video_seconds={} units={} points={}",
                task.id(), breakdown.path("scenes").asInt(0), keyframes, shotImages, breakdown.path("shots").asInt(0),
                duration.intValue(), charge.units(), charge.quote().points());
        return charge;
    }

    private boolean requiresQuote(Task task) {
        var request = parse(task.request());
        return request.path("template_driven").asBoolean(false) || HAPPYWAN.equals(request.path("model_profile").asText());
    }

    private JsonNode quoteOf(Task task, JsonNode data) {
        return quoteFor(data, HAPPYWAN.equals(parse(task.request()).path("model_profile").asText()));
    }

    private static JsonNode quoteFor(JsonNode data, boolean happyWan) {
        // Tasks quoted before the rollout retain their old token and ceiling.
        return happyWan && data.has("remake_quote") ? data.path("remake_quote") : data.path("template_quote");
    }

    private String confirmationPath(Task task) {
        if (HAPPYWAN.equals(parse(task.request()).path("model_profile").asText())) return "/confirm-remake";
        return requiresQuote(task) ? "/confirm-template" : "/confirm-plan";
    }

    private boolean hasSceneChange(Task task, JsonNode data) {
        return HAPPYWAN.equals(parse(task.request()).path("model_profile").asText())
                && data.path("plan").hasNonNull("scene_change");
    }

    private boolean autoConfirmQuote(Task task) {
        var request = parse(task.request());
        if (HAPPYWAN.equals(request.path("model_profile").asText()) && request.path("remake").has("preview"))
            return !request.path("remake").path("preview").asBoolean(true);
        return requiresQuote(task) && request.path(TEMPLATE_AUTO_CONFIRM).booleanValue();
    }

    private static boolean media720p(JsonNode media) {
        var w = media.path("width");
        var h = media.path("height");
        return w.isIntegralNumber() && h.isIntegralNumber() && w.canConvertToInt() && h.canConvertToInt()
                && Math.min(w.intValue(), h.intValue()) == 720 && Math.max(w.intValue(), h.intValue()) == 1280;
    }

    static int templateDeliveredSeconds(JsonNode remote, int reservedSeconds) {
        return deliveredSeconds(remote, reservedSeconds, "muse_template_v1");
    }

    private static int deliveredSeconds(JsonNode remote, int reservedSeconds, String renderer) {
        var video = remote.path("delivery");
        var quote = quoteFor(remote, HAPPYWAN.equals(renderer));
        var duration = video.path("duration_seconds");
        var units = video.path("billable_seconds");
        if (!video.path("acceptance_passed").isBoolean() || !video.path("acceptance_passed").booleanValue()
                || !renderer.equals(video.path("renderer_version").asText())
                || !media720p(video) || !media720p(quote) || !quote.path("width").equals(video.path("width"))
                || !quote.path("height").equals(video.path("height")) || !quote.path("ceiling_seconds").isIntegralNumber()
                || quote.path("ceiling_seconds").asInt(-1) != reservedSeconds
                || video.path("video_url").asText("").isBlank() || video.path("cover_url").asText("").isBlank()
                || !duration.isNumber() || !units.isIntegralNumber() || !units.canConvertToInt()
                || !Double.isFinite(duration.asDouble()) || duration.asDouble() < (HAPPYWAN.equals(renderer) ? 3.35 : 3.98)
                || BigDecimal.valueOf(units.intValue()).compareTo(
                    duration.decimalValue().subtract(new BigDecimal("0.02")).setScale(0, RoundingMode.CEILING)) != 0
                || units.intValue() <= 0 || reservedSeconds > 120
                || (HAPPYWAN.equals(renderer) && units.intValue() > reservedSeconds)) return 0;
        return units.intValue();
    }

    private static boolean templateDeliveryAccepted(JsonNode video) {
        return video.path("acceptance_passed").asBoolean(false)
                && "muse_template_v1".equals(video.path("renderer_version").asText())
                && media720p(video) && !video.path("video_url").asText("").isBlank()
                && !video.path("cover_url").asText("").isBlank();
    }

    private GenerationCharges.MeasuredUsage remakeUsage(Task task,JsonNode remote,GenerationCharges.Quote held) {
        var video=remote.path("delivery");
        var usage=new java.util.HashMap<String,Integer>();
        if(held.requested().containsKey(MediaCost.NARRATION)) {
            var amount=MediaCost.speech(video.get("speech_usage"));
            if(amount!=null)usage.put(MediaCost.NARRATION,amount);
        }
        if(held.requested().containsKey(MediaCost.HAPPY)) {
            var plan=quoteFor(remote,true);
            Integer amount=MediaCost.measured(video.path("happywan_clips"),remote.path("video_model").asText(),720,
                    plan.path("clip_count").asInt(),MediaCost.seconds(plan.path("reference_seconds")).signum()>0,
                    held.rateVersion());
            if(amount==null)return new GenerationCharges.MeasuredUsage(usage,
                    List.of(new GenerationCharges.UsageProbe(MediaCost.HAPPY,null)));
            usage.put(MediaCost.HAPPY,amount);
            return new GenerationCharges.MeasuredUsage(usage,List.of());
        }
        String unit=List.of(WorkspacePricing.REMAKE_720P_SECOND,WorkspacePricing.REMAKE_1080P_SECOND,"video").stream()
                .filter(held.requested()::containsKey).findFirst().orElse(null);
        Integer seconds=null;
        if(unit!=null&&requiresQuote(task)) {
            seconds=deliveredSeconds(remote,held.requested().get(unit),
                    HAPPYWAN.equals(parse(task.request()).path("model_profile").asText()) ? HAPPYWAN : "muse_template_v1");
        } else if(unit!=null&&"muse-native-local-v1".equals(video.path("renderer_version").asText())
                &&"__final__".equals(video.path("slot_id").asText())&&video.path("duration_seconds").isNumber()) {
            double actual=video.path("duration_seconds").doubleValue();
            var resume=continuationPayload(task);
            if(resume==null) seconds=MaterialPointUsage.verifiedSeconds(actual);
            else {
                // Only a renderer receipt bound to this exact checkpoint can exclude the reused prefix.
                var retained=video.path("metered_resume");
                var reused=retained.path("retained_seconds");
                if(resume.path("checkpoint").asText().equals(retained.path("checkpoint").asText())
                        &&resume.path("request_id").asText().equals(retained.path("request_id").asText())
                        &&reused.isNumber()&&reused.doubleValue()>0&&reused.doubleValue()<actual) {
                    seconds=MaterialPointUsage.verifiedSeconds(actual-reused.doubleValue());
                }
            }
        }
        if(seconds==null||seconds<=0)
            return new GenerationCharges.MeasuredUsage(Map.of(),List.of(new GenerationCharges.UsageProbe(
                    unit==null?WorkspacePricing.REMAKE_720P_SECOND:unit,null)));
        // Planned boards/keyframes are not independently delivered, verified billable images.
        usage.put(unit,"video".equals(unit)?1:seconds);
        return new GenerationCharges.MeasuredUsage(usage,List.of());
    }

    public CheckpointQuote continuationPreview(String tenant, String actor, String id) {
        return continuationPreview(owned(tenant, actor, id));
    }

    private CheckpointQuote continuationPreview(Task task) {
        if (!"FAILED".equals(task.phase()) || task.confirmation() == null || task.engine() == null || task.asset() != null
                || isReferenceRepair(task))
            throw input("当前任务不能按已审核断点续跑");
        var quote = engine.remake("GET", path(task) + "/resume-preview" + scope(task.tenant()), null);
        String checkpoint = quote.path("checkpoint").asText("");
        int kept = quote.path("retained_seconds").asInt(-1), remaining = quote.path("remaining_seconds").asInt(-1);
        int total = quote.path("total_seconds").asInt(-1), images = quote.path("remaining_images").asInt(-1);
        boolean repair = quote.path("reference_repair").asBoolean(false);
        if (!checkpoint.matches("[a-f0-9]{64}") || kept <= 0 || remaining <= 0 || total != kept + remaining || images < 1)
            throw input("引擎未能核对剩余生成时长和分镜");
        if (repair != (continuationPayload(task) != null)) throw input("上一笔续跑与分镜回执不匹配");
        if (repair) charges.requireRemakeReleased(task.tenant(), continuationChargeKey(task));
        var cost = charges.remakeContinuationQuote(task.tenant(), originalChargeKey(task), total, remaining, images);
        return new CheckpointQuote(checkpoint, kept, remaining, total, images, cost.total(), repair);
    }

    public View continueCheckpoint(String tenant, String actor, String id, ContinueCheckpoint request) {
        var task = owned(tenant, actor, id);
        if (request == null || request.checkpoint() == null || request.points() == null)
            throw input("请先核对断点和续跑积分");
        var existing = continuationPayload(task);
        if (existing != null && request.checkpoint().equals(existing.path("checkpoint").asText())) {
            if (request.points().compareTo(parse(task.confirmation()).path("_resume_points").decimalValue()) != 0)
                throw input("该断点续跑积分不一致");
            return summary(task);
        }
        var quote = continuationPreview(task);
        if (!quote.checkpoint().equals(request.checkpoint()) || quote.points().compareTo(request.points()) != 0)
            throw input("续跑断点或积分已变化，请重新核对");
        return tx.execute(status -> {
            store.lockWorkspace(tenant);
            var locked = store.find(tenant, id, true).orElseThrow();
            var raced = continuationPayload(locked);
            if (raced != null && quote.checkpoint().equals(raced.path("checkpoint").asText())) {
                if (quote.points().compareTo(parse(locked.confirmation()).path("_resume_points").decimalValue()) != 0)
                    throw input("续跑确认积分已变化，请刷新任务");
                return summary(locked);
            }
            if (!"FAILED".equals(locked.phase()) || locked.asset() != null || !task.engine().equals(locked.engine())
                    || !actor.equals(locked.actor())
                    || !java.util.Objects.equals(raced, existing) || isReferenceRepair(locked))
                throw input("任务状态已变化，请刷新后再试");
            if (quote.referenceRepair()) charges.requireRemakeReleased(tenant, continuationChargeKey(locked));
            var charge = quote.referenceRepair() ? referenceRepairChargeKey(locked) : continuationChargeKey(locked);
            charges.beginRemakeContinuation(tenant, originalChargeKey(locked), charge, locked.binding(), actor,
                    quote.totalSeconds(), quote.remainingSeconds(), quote.remainingImages(), quote.points());
            var confirmation = (ObjectNode) parse(locked.confirmation());
            if (quote.referenceRepair()) {
                var prior = confirmation.putObject("_previous_resume");
                prior.set("request", raced.deepCopy());
                prior.set("points", confirmation.get("_resume_points"));
                confirmation.put("_resume_reference_repair", true);
            }
            confirmation.putObject("_resume_checkpoint").put("store_id", tenant)
                    .put("request_id", (quote.referenceRepair() ? "repair-" : "resume-") + id).put("checkpoint", quote.checkpoint());
            confirmation.put("_resume_points", quote.points());
            store.queueConfirmation(locked, confirmation.toString());
            return summary(store.find(tenant, id, false).orElseThrow());
        });
    }

    public String save(String tenant, String actor, String id) {
        var task = owned(tenant, actor, id);
        if (task.asset() != null) return task.asset();
        if (!"SUCCEEDED".equals(task.phase())) throw input("成片尚未就绪");
        var scope = bindings.executionScope(tenant, task.binding(), actor);
        var owner = new TenantId(tenant);
        var user = new UserId(actor);
        var cover = importer.reference(owner, user, "remake:" + task.engine() + ":cover",
                task.engine(), task.engine(), "COVER", "IMAGE", null, true);
        var video = importer.reference(owner, user, "remake:" + task.engine() + ":video",
                task.engine(), task.engine(), "VIDEO", "VIDEO", null, false);
        bindings.validate(scope);
        assets.attachPreview(owner, video, cover);
        assets.ensureTarget(owner, video, task.binding());
        store.saved(task, video);
        return video;
    }

    @Scheduled(fixedDelay = 3000, scheduler = "videoRemakeScheduler")
    public void advance() {
        for (var task : store.due()) {
            String token = UUID.randomUUID().toString();
            if (!store.claim(task, token)) continue;
            try {
                advance(task, token);
            } catch (RemakeEngineError ex) {
                if ("CREATING".equals(task.phase()) && ex.inputRejected() && ex.status() != 404) {
                    fail(task, token, ex.getMessage(), false);
                } else {
                    store.update(task, token, task.phase(), task.engine(), ex.getMessage(), 30);
                }
            } catch (RuntimeException ex) {
                LOG.warn("Video remake checkpoint unavailable for task {} ({})", task.id(), ex.getClass().getSimpleName());
                store.update(task, token, task.phase(), task.engine(), "暂未取得最新进度，系统会重试", 30);
            }
        }
    }

    private void advance(Task task, String token) {
        if ("NEEDS_ATTENTION".equals(task.phase())) {
            // The old phase recorded a terminal engine response. Keep any verified delivery
            // that was since recovered, otherwise retire the row even if the receipt is offline.
            JsonNode current = null;
            if (task.engine() != null) {
                try { current = detail(task); }
                catch (BizException ex) { LOG.info("Legacy remake receipt unavailable for task {}", task.id()); }
            }
            if (current != null && "succeeded".equals(current.path("status").asText()))
                finishDelivery(task, token, current, true);
            else fail(task, token, NO_DELIVERABLE_VIDEO, true);
            return;
        }
        boolean stopping=teamLifecycle!=null&&teamLifecycle.isStopping(task.tenant());
        if(stopping&&Set.of("CREATING","PLANNING","REVIEW","CONFIRMING").contains(task.phase())) {
            fail(task,token,com.lynx.ad.modules.tenant.application.WorkspaceTerminationService.STOPPED,
                    "CONFIRMING".equals(task.phase()));
            return;
        }
        if ("CREATING".equals(task.phase())) {
            var payload = (ObjectNode) parse(task.request());
            payload.remove("_charge_by_second");
            payload.remove(TEMPLATE_AUTO_CONFIRM);
            payload.remove(DELIVERY_ADMITTED);
            var reply = engine.remake("POST", "/tasks", payload);
            if (!task.tenant().equals(reply.path("store_id").asText())) throw input("复刻任务归属不匹配");
            store.update(task, token, "PLANNING", identifier(reply.path("id").asText(), "rpt_"), null, 3);
            return;
        }
        if ("CONFIRMING".equals(task.phase())) {
            try {
                charges.validate(task.tenant(), chargeKey(task));
            } catch (BizException ex) {
                fail(task, token, ex.getMessage(), true);
                return;
            }
            store.update(task, token, "SENDING", task.engine(), null, 0);
            return;
        }
        if (!stopping&&"SENDING".equals(task.phase()) && continuationPayload(task) != null) {
            dispatch(task, token);
            return;
        }
        var current = detail(task);
        String remote = current.path("status").asText();
        if ("awaiting_confirmation".equals(remote) && "SENDING".equals(task.phase())) {
            if(stopping) {
                store.update(task,token,task.phase(),task.engine(),"原请求待核对，团队终止后不再提交",60);
                return;
            }
            dispatch(task, token);
            return;
        }
        boolean paid = !Set.of("PLANNING", "REVIEW").contains(task.phase());
        switch (remote) {
            case "awaiting_confirmation" -> {
                if (!"PLANNING".equals(task.phase()) && !"REVIEW".equals(task.phase())) throw input("引擎确认记录待核对");
                // A job already parked for review was promised no generation without a click.
                if (requiresQuote(task) && (!autoConfirmQuote(task)
                        || "REVIEW".equals(task.phase()) && hasSceneChange(task, current))) {
                    if (remakeCharge(task, current) == null) throw input("复刻预算尚未核对");
                    store.update(task, token, "REVIEW", task.engine(), null, 30);
                } else autoConfirm(task, token, current);
            }
            case "succeeded" -> finishDelivery(task, token, current, paid);
            case "failed" -> {
                String stage = current.path("stage").asText("");
                // Keep source and output checks distinct; the latter already has a generation receipt.
                boolean adjustment = HAPPYWAN.equals(parse(task.request()).path("model_profile").asText())
                        && (paid ? OUTPUT_ISSUES.contains(stage)
                                 : task.confirmation() == null && SOURCE_ISSUES.contains(stage));
                fail(task, token, adjustment ? ADJUSTMENT_PREFIX + stage : error(current, "复刻任务执行失败"), paid);
            }
            // The engine no longer schedules this task; a receipt without a verified video is not a delivery.
            case "needs_attention" -> {
                if (HAPPYWAN.equals(parse(task.request()).path("model_profile").asText())) {
                    // Resume the same job once, only on a verified receipt after exhausted GETs.
                    // A lost /resume response can safely reuse this request key.
                    if (!stopping && paid && task.confirmation() != null
                            && HAPPYWAN.equals(current.path("model_profile").asText())
                            && "waiting_network".equals(current.path("stage").asText())
                            && current.path("receipt_recoverable").isBoolean() && current.path("receipt_recoverable").asBoolean()) {
                        charges.validate(task.tenant(), chargeKey(task));
                        var body = json.createObjectNode().put("store_id", task.tenant()).put("request_id", "receipt-" + task.id());
                        var resumed = engine.remake("POST", path(task) + "/resume", body);
                        if (!task.engine().equals(resumed.path("id").asText()) || !task.tenant().equals(resumed.path("store_id").asText()))
                            throw input("复刻恢复回执待核对");
                        store.update(task, token, "GENERATING", task.engine(), null, 8);
                        return;
                    }
                    store.update(task, token, paid ? "GENERATING" : "PLANNING", task.engine(),
                            RECEIPT_PENDING, 120);
                } else fail(task, token, NO_DELIVERABLE_VIDEO, paid);
            }
            case "queued", "processing", "review_queued", "review_processing" -> store.update(task, token,
                    paid ? "GENERATING" : "PLANNING", task.engine(), error(current, null), 8);
            default -> throw input("未取得复刻任务状态");
        }
    }

    private boolean happyWanDeliveryAccepted(Task task, JsonNode current, JsonNode request) {
        var held = charges.quote(task.tenant(), chargeKey(task));
        var quote = quoteFor(current, true);
        return held != null && task.confirmation() != null
                && HAPPYWAN.equals(current.path("model_profile").asText())
                && request.path("product").path("id").asText().equals(current.path("delivery").path("target_product_id").asText())
                && parse(task.confirmation()).path("quote_token").asText().equals(quote.path("quote_token").asText())
                && deliveredSeconds(current, held.requested().containsKey(MediaCost.HAPPY)
                    ? quote.path("ceiling_seconds").asInt() : held.requested().getOrDefault(WorkspacePricing.REMAKE_720P_SECOND, 0), HAPPYWAN) > 0;
    }

    private void finishDelivery(Task task, String token, JsonNode current, boolean paid) {
        var video=current.path("delivery");
        var request = parse(task.request());
        boolean happyWan = HAPPYWAN.equals(request.path("model_profile").asText());
        boolean accepted = happyWan
                ? happyWanDeliveryAccepted(task, current, request)
                : requiresQuote(task)?templateDeliveryAccepted(video)
                :video.path("typography_passed").asBoolean()&&!video.path("video_url").asText().isBlank()
                 &&!video.path("cover_url").asText().isBlank();
        if(!paid||!accepted) {
            fail(task, token, NO_DELIVERABLE_VIDEO, paid);
            return;
        }
        tx.executeWithoutResult(status->{
            if(!store.update(task,token,"SUCCEEDED",task.engine(),null,0))return;
            var held=charges.quote(task.tenant(),chargeKey(task));
            if(held!=null)charges.finishMeasured(task.tenant(),chargeKey(task),remakeUsage(task,current,held));
            // Delivery is verified here. Importing the video into the library is a separate user action.
            inbox.enqueue(new TenantId(task.tenant()), "remake:done:" + task.id(),
                    "你的爆款复刻视频已生成", "新视频已生成，可查看复刻效果。",
                    new BizRef("VIDEO_REMAKE_COMPLETED", task.id()), Instant.now());
        });
    }

    private void autoConfirm(Task task, String token, JsonNode data) {
        var charge = remakeCharge(task, data);
        boolean template = autoConfirmQuote(task);
        var plan = data.path("plan");
        if (charge == null || (!template && (!plan.isObject() || !plan.path("shots").isArray() || plan.path("shots").isEmpty()))) {
            store.update(task, token, task.phase(), task.engine(), null, 8);
            return;
        }
        var payload = json.createObjectNode().put("store_id", task.tenant()).put("request_id", task.id());
        if (template) payload.put("quote_token", quoteOf(task, data).path("quote_token").asText());
        else payload.set("plan", plan);
        try {
            if (hasSceneChange(task, data)) {
                var request = parse(task.request());
                if (!template || !"PLANNING".equals(task.phase()) || !request.path(DELIVERY_ADMITTED).booleanValue()
                        || !request.path("rights_confirmed").booleanValue() || !request.path("costs_confirmed").booleanValue()
                        || request.path("preserve_source_people").asBoolean()
                        || !Set.of("full", "partial", "idea").contains(plan.path("scene_change").asText("")))
                    throw input("当前任务的授权或出镜设置不支持自动重拍，请核对设置后重新提交");
                requireGeneration(task.tenant(), task.actor(), task.binding());
                // Authorize only this engine proposal, using the same request, quote and hold.
                payload.put("accept_scene_change", true);
            }
            var queued = tx.execute(status -> {
                store.lockWorkspace(task.tenant());
                var locked = store.find(task.tenant(), task.id(), true).orElseThrow();
                if (!token.equals(locked.lease()) || !Set.of("PLANNING", "REVIEW").contains(locked.phase())) return null;
                registerCharge(locked, charge);
                var quote = charges.quote(locked.tenant(), chargeKey(locked));
                if (quote == null || !quote.requested().equals(charge.units())
                        || quote.total().compareTo(charge.quote().points()) != 0)
                    throw input("生成积分已变化，请重新发起复刻");
                store.queueConfirmation(locked, payload.toString());
                return quote.total();
            });
            if (queued != null) LOG.info("Video remake auto-confirmed task {} points {} template {} shots {}",
                    task.id(), queued, template, plan.path("shots").size());
        } catch (BizException ex) {
            fail(task, token, ex.getMessage(), false);
        }
    }

    private void dispatch(Task task, String token) {
        try {
            charges.validate(task.tenant(), chargeKey(task));
        } catch (BizException ex) {
            store.update(task, token, "SENDING", task.engine(), "授权或套餐已变化，确认状态待核对", 60);
            return;
        }
        try {
            var resume = continuationPayload(task);
            var reply = resume == null
                    ? engine.remake("POST", path(task) + confirmationPath(task), parse(task.confirmation()))
                    : engine.remake("POST", path(task) + "/resume-checkpoint", resume);
            if (!task.engine().equals(reply.path("id").asText()) || !task.tenant().equals(reply.path("store_id").asText()))
                throw input("复刻确认回执待核对");
            store.update(task, token, "GENERATING", task.engine(), null, 8);
        } catch (RemakeEngineError ex) {
            if (ex.status() == 422 || ex.status() == 400 || continuationPayload(task) != null && ex.status() == 409)
                fail(task, token, ex.getMessage(), true);
            else throw ex;
        }
    }

    private void fail(Task task, String token, String error, boolean paid) {
        tx.executeWithoutResult(status -> {
            if (!store.update(task, token, "FAILED", task.engine(), error, 0)) return;
            if (paid) charges.finish(task.tenant(), chargeKey(task), Map.of());
            else if (parse(task.request()).path(DELIVERY_ADMITTED).asBoolean())
                charges.releasePlanningAdmission(task.tenant(), admissionKey(task.id()));
            if (paid && !com.lynx.ad.modules.tenant.application.WorkspaceTerminationService.STOPPED.equals(error)) {
                inbox.enqueue(new TenantId(task.tenant()), "remake:failed:" + task.id(),
                        "爆款复刻视频生成失败", "请查看失败原因，再决定是否重试。",
                        new BizRef("VIDEO_REMAKE_FAILED", task.id()), Instant.now());
            }
        });
    }

    private String error(JsonNode result, String fallback) {
        var message = result.path("error").asText("");
        if (message.isBlank()) return fallback;
        if ("SCENE_BUDGET_EXCEEDED".equals(message))
            return "参考视频在此前分析时镜头切换过多，请新建复刻任务重试（SCENE_BUDGET_EXCEEDED）";
        if (message.startsWith("商品事实审核未通过")) {
            var blocking = auditItems(result, "blocking");
            if (!blocking.isEmpty()) message = "商品事实审核未通过：" + String.join("；", blocking);
        }
        return message.substring(0, Math.min(message.length(), 200));
    }

    private void requireGeneration(String tenant, String actor, String binding) {
        if (binding == null || binding.isBlank()) throw input("请选择千川账户");
        charges.requireAccess(tenant);
        bindings.validatePaid(bindings.executionScope(tenant, binding, actor));
    }

    private void requireUpload(String tenant, String actor, String binding, String id) {
        if (!store.ownsUpload(tenant, actor, binding, identifier(id, "rpu_")))
            throw new BizException(404, "未找到当前账户的上传会话");
    }

    private String requireAsset(String tenant, String actor, String binding, String id, String kind) {
        if (!store.ownsAsset(tenant, actor, binding, identifier(id, "rpa_"), kind))
            throw new BizException(404, "未找到当前账户的参考素材");
        return id;
    }

    private Task owned(String tenant, String actor, String id) {
        var task = store.find(tenant, uuid(id), false).filter(row -> actor.equals(row.actor()))
                .orElseThrow(() -> new BizException(404, "未找到复刻任务"));
        access.requireReadableBinding(tenant, task.binding());
        return task;
    }

    private View summary(Task task) {
        if (RECEIPT_PENDING.equals(task.error()) && Set.of("GENERATING", "PLANNING").contains(task.phase())
                && HAPPYWAN.equals(parse(task.request()).path("model_profile").asText()))
            return summary(task, "receipt_pending");
        if ("FAILED".equals(task.phase()) && task.error() != null
                && task.error().startsWith(ADJUSTMENT_PREFIX)) {
            String stage = task.error().substring(ADJUSTMENT_PREFIX.length());
            if (OUTPUT_ISSUES.contains(stage) || (task.confirmation() == null && SOURCE_ISSUES.contains(stage)))
                return summary(task, stage);
        }
        return summary(task, null);
    }

    private View summary(Task task, String stage) {
        return summary(task, stage, null, null);
    }

    private View summary(Task task, String stage, Double issueSecond, SourceIssue issue) {
        boolean legacyFailure = "NEEDS_ATTENTION".equals(task.phase());
        return new View(task.id(), task.product(), legacyFailure ? "FAILED" : task.phase(), stage,
                publicTaskError(task),
                task.createdAt(), task.asset(), null, null, null, List.of(), null, null, List.of(), List.of(),
                productImageUrls(task), List.of(), List.of(), List.of(), List.of(), null, issueSecond, issue);
    }

    private static boolean insufficientPoints(String message) {
        return "可用积分不足".equals(message) || "积分不足".equals(message);
    }

    // Keep engine diagnostics in the task record, not in the user-facing error.
    private static String publicTaskError(Task task) {
        return "FAILED".equals(task.phase()) || "NEEDS_ATTENTION".equals(task.phase()) ? GENERATION_FAILED : null;
    }

    private SourceIssue sourceIssue(Task task, JsonNode node) {
        var subject = node.path("subject").asText("");
        if (!Set.of("source", "gallery", "upload", "portrait").contains(subject)) return null;
        var request = parse(task.request());
        if (!HAPPYWAN.equals(request.path("model_profile").asText()) || task.confirmation() != null) return null;
        if ("portrait".equals(subject) && !request.hasNonNull("remake_portrait") && !request.hasNonNull("kling_portrait"))
            return null;
        var reason = node.path("reason").asText("");
        if (!Set.of("restricted_face", "content", "rights", "watermark", "fixed_logo", "uncertain").contains(reason))
            reason = null;
        int count = switch (subject) {
            case "gallery" -> productImageUrls(task).size();
            case "upload" -> request.path("product").path("image_asset_ids").size();
            default -> 0;
        };
        var image = node.path("image");
        Integer index = image.isIntegralNumber() && image.canConvertToInt() && image.asInt() >= 1
                && image.asInt() <= Math.min(count, 48) ? image.asInt() : null;
        return new SourceIssue(subject, reason, index);
    }

    // Recovery actions remain available without exposing the underlying failure details.
    private View failedView(Task task) {
        if (insufficientPoints(task.error())) return summary(task);
        try {
            var data = detail(task);
            String stage = data.path("stage").asText();
            if (stage.startsWith("pitch_") && SOURCE_ISSUES.contains(stage)
                    && task.confirmation() == null && HAPPYWAN.equals(parse(task.request()).path("model_profile").asText()))
                return summary(task, stage);
            if (OUTPUT_ISSUES.contains(stage) && HAPPYWAN.equals(parse(task.request()).path("model_profile").asText()))
                return summary(task, stage);
            if (stage.startsWith("source_") && SOURCE_ISSUES.contains(stage) && (!stage.startsWith("source_model_")
                    || parse(task.request()).path("source_portrait_confirmed").asBoolean())) {
                var time = data.path("issue_second");
                double seconds = time.asDouble(-1);
                var issue = sourceIssue(task, data.path("source_issue"));
                boolean onTimeline = issue == null || "source".equals(issue.subject());
                return summary(task, stage, onTimeline && time.isNumber() && seconds >= 0 && seconds <= 86400
                        ? seconds : null, issue);
            }
            if ((data.path("reference_repair_available").asBoolean(false)||"muse_reference_repair_available".equals(stage))
                    &&!isReferenceRepair(task))
                return summary(task, "reference_repair_available");
            if ("muse_review_refreshed".equals(stage)) return summary(task, "review_refreshed");
        } catch (RuntimeException ex) {
            return summary(task);
        }
        return summary(task);
    }
    private List<String> auditIssues(JsonNode data) {
        return auditItems(data, "blocking");
    }
    private List<String> auditWarnings(JsonNode data) {
        return auditItems(data, "warnings");
    }

    private List<String> consistencyIssues(JsonNode data) {
        var template = data.path("template_review");
        if (template.isObject() && template.path("approved").isBoolean() && !template.path("approved").booleanValue()) {
            var items = new ArrayList<String>();
            template.path("alignment").forEach(row -> {
                var time = row.path("template_seconds");
                String beat = row.path("beat").asText("").strip();
                if (items.size() < 8 && time.isNumber() && Double.isFinite(time.asDouble())
                        && time.asDouble() >= 0 && time.asDouble() <= 120.02
                        && row.path("output_seconds").isNull() && !beat.isBlank()) {
                    items.add("模板 " + time.asText() + " 秒缺少对应场次：" + beat.substring(0, Math.min(100, beat.length())));
                }
            });
            template.path("issues").valueStream().filter(JsonNode::isTextual).map(JsonNode::asText)
                    .filter(text -> !text.isBlank()).limit(8).forEach(items::add);
            return items.isEmpty() ? List.of("模板的关键场次、节奏或口播需要核对") : items.stream().distinct().limit(8).toList();
        }
        var failure = data.path("video_consistency_failure");
        if (!failure.isObject()) failure = data.path("result").path("video_consistency_failure");
        if (!failure.isObject()) return List.of();
        var items = new ArrayList<String>();
        String reasonCode = failure.path("reason").asText("");
        int shot = failure.path("shot_index").asInt(0);
        for (var retry : VideoRemakeGeneration.shotRetries(data)) {
            if (shot > 0 && retry.shotIndex() == shot && "pending".equals(retry.status())) {
                items.add("第 " + shot + " 分镜首次抽查未通过，正在重试");
                return List.copyOf(items);
            }
        }
        String detail = switch (reasonCode) {
            case "product_mismatch" -> "商品与参考图不一致";
            case "garbled_text" -> "画面出现无法辨认的乱码或伪文字";
            case "fake_brand" -> "画面出现仿造品牌或商标";
            case "sample_count_mismatch" -> "采样帧数量与抽查批次不一致";
            case "embedded_text" -> "画面出现与商品无关的内嵌文字";
            case "pure_product_people" -> "纯商品镜头出现人物";
            default -> null;
        };
        String first = "生成视频商品一致性检查未通过";
        if (shot > 0 && detail != null) first += "（第 " + shot + " 分镜：" + detail + "）";
        else if (shot > 0) first += "（第 " + shot + " 分镜）";
        else if (detail != null) first += "（" + detail + "）";
        items.add(first);
        var byImage = failure.path("product_matches_by_image");
        if (byImage.isArray() && byImage.size() > 0 && byImage.valueStream().noneMatch(JsonNode::asBoolean)) {
            items.add("无任何一张参考图与画面商品匹配");
        }
        var texts = new ArrayList<String>();
        failure.path("embedded_texts").forEach(entry -> {
            if (entry.isTextual()) {
                String text = entry.asText("");
                if (!text.isBlank()) texts.add(text);
            } else if (entry.isObject()) {
                String text = entry.path("text").asText("");
                if (!text.isBlank()) {
                    String kind = entry.path("kind").asText("");
                    String label = text;
                    if (entry.hasNonNull("frame_index")) label = "采样帧 " + entry.path("frame_index").asInt() + "：" + text;
                    texts.add(kind.isBlank() ? label : label + "（" + kind + "）");
                }
            }
        });
        if (!texts.isEmpty()) items.add("画面内嵌文字：" + String.join("；", texts));
        var frames = new ArrayList<String>();
        failure.path("failed_samples").forEach(sample -> {
            if (sample.hasNonNull("frame_index")) frames.add("采样帧 " + sample.path("frame_index").asInt());
        });
        if (!frames.isEmpty()) items.add("未通过的采样帧：" + String.join("、", frames));
        return List.copyOf(items);
    }

    private List<String> auditItems(JsonNode data, String field) {
        var audit = data.path("product_fact_audit");
        if ((audit.isMissingNode() || audit.isNull()) && data.has("result")) {
            audit = data.path("result").path("product_fact_audit");
        }
        if (!audit.isObject()) return List.of();
        var items = new java.util.LinkedHashSet<String>();
        if (audit.has(field)) {
            audit.path(field).valueStream().filter(JsonNode::isTextual).map(JsonNode::asText).forEach(items::add);
        }
        audit.fields().forEachRemaining(entry -> entry.getValue().path(field).valueStream().filter(JsonNode::isTextual).map(JsonNode::asText).forEach(items::add));
        return List.copyOf(items);
    }

    private List<String> productImageUrls(Task task) {
        String request = task.request();
        if (request == null || request.isBlank()) return List.of();
        var payload = parse(request);
        int limit = HAPPYWAN.equals(payload.path("model_profile").asText()) ? 48 : 6;
        var urls = payload.path("product").path("image_urls");
        if (!urls.isArray()) return List.of();
        return urls.valueStream().filter(JsonNode::isTextual).map(JsonNode::asText).map(String::strip)
                .filter(VideoRemakeService::isProductImageUrl).distinct().limit(limit).toList();
    }

    private JsonNode detail(Task task) {
        var result = engine.remake("GET", path(task) + scope(task.tenant()), null);
        if (!task.tenant().equals(result.path("store_id").asText()) || !task.engine().equals(result.path("id").asText()))
            throw input("复刻任务归属不匹配");
        return result;
    }

    private String path(Task task) { return "/tasks/" + identifier(task.engine(), "rpt_"); }
    private String scope(String tenant) { return "?store_id=" + CreationEngineClient.query(tenant); }
    private static String originalChargeKey(Task task) { return "remake:" + task.id(); }
    private static String continuationChargeKey(Task task) { return "remake-continuation:" + task.id(); }
    private static String referenceRepairChargeKey(Task task) { return "remake-reference-repair:" + task.id(); }
    private boolean isReferenceRepair(Task task) {
        return task.confirmation() != null && parse(task.confirmation()).path("_resume_reference_repair").asBoolean(false);
    }
    private JsonNode continuationPayload(Task task) {
        if (task.confirmation() == null) return null;
        var node = parse(task.confirmation()).get("_resume_checkpoint");
        return node != null && node.isObject() ? node : null;
    }
    private String chargeKey(Task task) {
        return isReferenceRepair(task) ? referenceRepairChargeKey(task)
                : continuationPayload(task) == null ? originalChargeKey(task) : continuationChargeKey(task);
    }

    private JsonNode parse(String value) {
        try { return json.readTree(value); }
        catch (java.io.IOException ex) { throw new IllegalStateException("Invalid stored remake request", ex); }
    }

    // Refresh expiring signatures only. Never guess a different path, variant, host or product.
    private String currentCatalogUrl(String url, List<String> catalog) {
        if (url != null && catalog.contains(url)) return url;
        if (url != null && isProductImageUrl(url)) {
            var matches = catalog.stream().filter(item -> catalogKey(item).equals(catalogKey(url))).toList();
            if (matches.size() == 1) return matches.getFirst();
        }
        throw input("商品图片已更新，请重新选择商品");
    }

    private static String catalogKey(String url) {
        int query = url.indexOf('?');
        if (query < 0) return url;
        String params = String.join("&", Arrays.stream(url.substring(query + 1).split("&"))
                .filter(p -> !p.matches("(?i)(expires|signature|ossaccesskeyid|x-expires|x-signature|x-oss-signature|x-oss-date|x-oss-expires)=.*"))
                .toList());
        return url.substring(0, query) + (params.isEmpty() ? "" : "?" + params);
    }

    private static boolean isProductImageUrl(String url) {
        if (url.length() > 4096) return false;
        try {
            URI parsed = URI.create(url);
            return "https".equalsIgnoreCase(parsed.getScheme()) && parsed.getHost() != null
                    && parsed.getUserInfo() == null && parsed.getFragment() == null
                    && (parsed.getPort() == -1 || parsed.getPort() == 443);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private String uuid(String value) {
        if (value == null || !value.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw input("任务标识无效");
        return value;
    }

    private String identifier(String value, String prefix) {
        if (value == null || !value.matches(prefix + "[a-f0-9]{32}")) throw input("复刻素材或任务标识无效");
        return value;
    }

    private String text(String value, int max) { return text(value, 1, max); }
    private String text(String value, int min, int max) {
        String normalized = value == null ? "" : value.strip();
        int size = normalized.codePointCount(0, normalized.length());
        if (size < min || size > max) throw input("请核对商品信息、人物名称或分镜的必填内容和字数");
        return normalized;
    }

    private BizException input(String message) { return new BizException(1402, message); }
}
