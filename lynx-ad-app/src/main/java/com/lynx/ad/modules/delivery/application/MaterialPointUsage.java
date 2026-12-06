package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.delivery.domain.model.CreationState.Material;
import java.util.HashMap;
import java.util.ArrayList;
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
            material.actualVideoDuration = detail.path("duration_seconds").isNumber()
                    && "muse_actual_v1".equals(detail.path("video_duration_policy").asText());
        }
    }

    public static int imageUnits(Integer width, Integer height) {
        return width != null && height != null && (long) width * height > STANDARD_IMAGE_PIXELS ? 2 : 1;
    }

    public static Integer verifiedSeconds(Double duration) {
        return duration!=null&&Double.isFinite(duration)&&duration>0&&duration<=Integer.MAX_VALUE
                ? (int)Math.max(1L,Math.round(duration)) : null;
    }

    /** The caller supplies only delivered items. Unknown units retain their bound asset for read-only verification. */
    public static GenerationCharges.MeasuredUsage meter(GenerationCharges.Quote quote,Iterable<Material> materials) {
        var totals=new HashMap<String,Integer>();
        var probes=new ArrayList<GenerationCharges.UsageProbe>();
        if(quote!=null)for(var material:materials) {
            if("product_reference".equals(material.deliverySource))continue;
            String kind=GenerationCharges.kind(material.type);
            if(quote.requested().containsKey(kind)) {
                // Honor previously quoted fixed-price delivery counts without inventing seconds or image sizes.
                totals.merge(kind,1,Math::addExact);
            } else if("VIDEO".equals(material.type)&&quote.requested().containsKey(WorkspacePricing.VIDEO_SECOND)) {
                Integer seconds=material.actualVideoDuration?verifiedSeconds(material.durationSec):null;
                if(seconds!=null)totals.merge(WorkspacePricing.VIDEO_SECOND,seconds,Math::addExact);
                else probes.add(new GenerationCharges.UsageProbe(WorkspacePricing.VIDEO_SECOND,material.videoAssetId));
            } else if(!"VIDEO".equals(material.type)&&quote.requested().containsKey(WorkspacePricing.IMAGE_UNIT)) {
                // Each image slot must have a registered delivered object. Do not infer a missing slot from the preview.
                var sourceFrames=material.sourceUrls.keySet().stream().filter(k->k.startsWith("IMAGE_")).sorted().toList();
                if(!sourceFrames.isEmpty())for(var slot:sourceFrames) {
                    probes.add(new GenerationCharges.UsageProbe(WorkspacePricing.IMAGE_UNIT,material.importedAssets.get(slot)));
                }
                else if(!material.imageAssetIds.isEmpty())for(var id:material.imageAssetIds) {
                    probes.add(new GenerationCharges.UsageProbe(WorkspacePricing.IMAGE_UNIT,id));
                }
                else probes.add(new GenerationCharges.UsageProbe(WorkspacePricing.IMAGE_UNIT,null));
            }
        }
        return new GenerationCharges.MeasuredUsage(totals,probes);
    }

    public static Map<String, Integer> delivered(GenerationCharges.Quote quote, Iterable<Material> materials) {
        return delivered(quote,materials,MAX_VIDEO_SECONDS);
    }

    public static Map<String, Integer> delivered(GenerationCharges.Quote quote, Iterable<Material> materials,int perVideoCeiling) {
        return meter(quote,materials).verified();
    }
}
