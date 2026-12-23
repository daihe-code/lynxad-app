package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.billing.application.MediaCost;
import com.lynx.ad.modules.delivery.domain.model.CreationState.Material;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Map;

public final class MaterialPointUsage {
    private static final int MAX_VIDEO_SECONDS = 30;
    private static final int MAX_CAROUSEL_IMAGES = 6;
    private static final long STANDARD_IMAGE_PIXELS = 2_610_000L;

    private MaterialPointUsage() {}

    public static Map<String, Integer> reserve(String type, int quantity) {
        return reserve(type,quantity,MAX_VIDEO_SECONDS);
    }

    static int videoCeiling(int configured) { return Math.clamp(configured,MAX_VIDEO_SECONDS,60); }

    public static Map<String, Integer> reserve(String type, int quantity,int perVideoCeiling) {
        return switch (GenerationCharges.kind(type)) {
            case "video" -> Map.of(MediaCost.FLEX, Math.multiplyExact(videoCeiling(perVideoCeiling),quantity),
                    MediaCost.NARRATION,Math.multiplyExact(MediaCost.voiceLimit(videoCeiling(perVideoCeiling)),quantity));
            case "image" -> Map.of(WorkspacePricing.IMAGE_UNIT, 2 * quantity);
            case "native_image_text" -> Map.of(WorkspacePricing.IMAGE_UNIT, 2 * MAX_CAROUSEL_IMAGES * quantity,
                    MediaCost.NARRATION,Math.multiplyExact(MediaCost.voiceLimit(MAX_VIDEO_SECONDS),quantity));
            default -> throw new IllegalArgumentException("Unsupported material charge: " + type);
        };
    }

    public static void readVideoDuration(Material material, JsonNode item) {
        var detail = item.path("detail");
        material.speechUsage = detail.get("speech_usage");
        material.generationImageTier = detail.path("image_tier").asText(null);
        if (!"VIDEO".equals(material.type)) return;
        material.happyWanClips = detail.get("happywan_clips");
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
        var seen=new java.util.HashSet<String>();
        if(quote!=null)for(var material:materials) {
            if("product_reference".equals(material.deliverySource))continue;
            if(material.id!=null&&!seen.add(material.id))continue;
            var units=quote.requested();
            if(material.speechUsage!=null && units.containsKey(MediaCost.NARRATION)
                    && ("VIDEO".equals(material.type) || "CAROUSEL".equals(material.type))) {
                var amount=MediaCost.speech(material.speechUsage);
                if(amount!=null)totals.merge(MediaCost.NARRATION,amount,Math::addExact);
            }
            String kind=GenerationCharges.kind(material.type);
            if(quote.requested().containsKey(kind)) {
                // Honor previously quoted fixed-price delivery counts without inventing seconds or image sizes.
                totals.merge(kind,1,Math::addExact);
            } else if("VIDEO".equals(material.type) && (units.containsKey(MediaCost.HAPPY)
                    || units.containsKey(MediaCost.FLEX) && material.happyWanClips!=null)) {
                var clips=material.happyWanClips;
                Integer amount=clips==null?null:MediaCost.measured(clips,clips.path(0).path("model").asText(),
                        clips.path(0).path("resolution").asInt(),clips.size(),false);
                if(amount==null)probes.add(new GenerationCharges.UsageProbe(MediaCost.HAPPY,null));
                else totals.merge(MediaCost.HAPPY,amount,Math::addExact);
            } else if("VIDEO".equals(material.type)&&(units.containsKey(WorkspacePricing.VIDEO_SECOND)||units.containsKey(MediaCost.FLEX))) {
                Integer seconds=material.actualVideoDuration?verifiedSeconds(material.durationSec):null;
                if(seconds!=null)totals.merge(WorkspacePricing.VIDEO_SECOND,seconds,Math::addExact);
                else probes.add(new GenerationCharges.UsageProbe(WorkspacePricing.VIDEO_SECOND,material.videoAssetId));
            } else if(!"VIDEO".equals(material.type)&&quote.requested().containsKey(WorkspacePricing.IMAGE_UNIT)) {
                // Each image slot must have a registered delivered object. Do not infer a missing slot from the preview.
                String imageProbe=WorkspacePricing.RATE_VERSION.equals(quote.rateVersion())
                        && "1k".equals(material.generationImageTier)?MediaCost.IMAGE_1K:WorkspacePricing.IMAGE_UNIT;
                var sourceFrames=material.sourceUrls.keySet().stream().filter(k->k.startsWith("IMAGE_")).sorted().toList();
                if(!sourceFrames.isEmpty())for(var slot:sourceFrames) {
                    probes.add(new GenerationCharges.UsageProbe(imageProbe,material.importedAssets.get(slot)));
                }
                else if(!material.imageAssetIds.isEmpty())for(var id:material.imageAssetIds) {
                    probes.add(new GenerationCharges.UsageProbe(imageProbe,id));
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
