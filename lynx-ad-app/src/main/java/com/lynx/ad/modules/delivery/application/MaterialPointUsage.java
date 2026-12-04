package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.delivery.domain.model.CreationState.Material;
import java.util.HashMap;
import java.util.Map;

public final class MaterialPointUsage {
    private static final int MAX_VIDEO_SECONDS = 30;
    private static final int DEFAULT_VIDEO_SECONDS = 15;
    private static final int MAX_CAROUSEL_IMAGES = 6;
    private static final long STANDARD_IMAGE_PIXELS = 2_610_000L;

    private MaterialPointUsage() {}

    public static Map<String, Integer> reserve(String type, int quantity) {
        return reserve(type,quantity,MAX_VIDEO_SECONDS);
    }

    static int videoCeiling(int configured) { return Math.clamp(configured,MAX_VIDEO_SECONDS,60); }

    /** The usual short ad is a pre-submit estimate, neither a forced length nor a rendering cap. */
    static int estimatedVideoSeconds(int quantity) { return DEFAULT_VIDEO_SECONDS * quantity; }

    public static Map<String, Integer> reserve(String type, int quantity,int perVideoCeiling) {
        return switch (GenerationCharges.kind(type)) {
            case "video" -> Map.of(WorkspacePricing.VIDEO_SECOND, videoCeiling(perVideoCeiling) * quantity);
            case "image" -> Map.of(WorkspacePricing.IMAGE_UNIT, 2 * quantity);
            case "native_image_text" -> Map.of(WorkspacePricing.IMAGE_UNIT, 2 * MAX_CAROUSEL_IMAGES * quantity);
            default -> throw new IllegalArgumentException("Unsupported material charge: " + type);
        };
    }

    public static void readVideoDuration(Material material, JsonNode item) {
        if (!"VIDEO".equals(material.type)) return;
        var detail = item.path("detail");
        double seconds = detail.path("duration_seconds")
                .asDouble(item.path("content").path("duration_seconds").asDouble());
        if (Double.isFinite(seconds) && seconds > 0 && seconds <= Integer.MAX_VALUE) {
            material.durationSec = seconds;
            material.actualVideoDuration = "muse_actual_v1".equals(detail.path("video_duration_policy").asText());
        }
    }

    public static int imageUnits(Integer width, Integer height) {
        return width != null && height != null && (long) width * height > STANDARD_IMAGE_PIXELS ? 2 : 1;
    }

    public static Map<String, Integer> delivered(GenerationCharges.Quote quote, Iterable<Material> materials) {
        return delivered(quote,materials,MAX_VIDEO_SECONDS);
    }

    public static Map<String, Integer> delivered(GenerationCharges.Quote quote, Iterable<Material> materials,int perVideoCeiling) {
        var totals = new HashMap<String, Integer>();
        if (quote == null) return totals;
        for (var material : materials) {
            String legacyKind = GenerationCharges.kind(material.type);
            // Previously accepted jobs retain their per-material rate and quantities.
            if (quote.requested().containsKey(legacyKind)) {
                totals.merge(legacyKind, 1, Integer::sum);
            } else if ("VIDEO".equals(material.type)) {
                int seconds = material.durationSec == null ? DEFAULT_VIDEO_SECONDS
                        : Math.clamp(Math.round(material.durationSec), 1,
                                material.actualVideoDuration ? Integer.MAX_VALUE : videoCeiling(perVideoCeiling));
                totals.merge(WorkspacePricing.VIDEO_SECOND, seconds, Math::addExact);
            } else if (!"product_reference".equals(material.deliverySource)) {
                int units = material.billingImageUnits != null ? material.billingImageUnits
                        : Math.max(1, material.imageAssetIds.size()) * imageUnits(material.width, material.height);
                totals.merge(WorkspacePricing.IMAGE_UNIT, units, Integer::sum);
            }
        }
        return totals;
    }
}
