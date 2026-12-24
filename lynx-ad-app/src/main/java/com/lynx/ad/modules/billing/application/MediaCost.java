package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.HashSet;

/** Beijing SDR list prices (CNY). Settlement uses the server's stored quote version. */
public final class MediaCost {
    public static final String HAPPY = "happywan_points";
    public static final String NARRATION = "narration";
    public static final String FLEX = "video_ceiling_second";
    public static final String IMAGE_1K = "generated_1k";
    private static final BigDecimal FACTOR = new BigDecimal("0.6");
    private static final BigDecimal V5_FACTOR = new BigDecimal("0.8");
    private MediaCost() {}

    public static long image(String yuan) { return WorkspacePricing.costPoints(new BigDecimal(yuan)); }

    /** Budget only: 20 billed characters/s at 2 CNY per 10k. Never settle from this estimate. */
    public static int voiceLimit(int seconds) {
        return Math.toIntExact(WorkspacePricing.costPoints(new BigDecimal("0.0002")
                .multiply(BigDecimal.valueOf(20L * seconds))));
    }

    public static Integer speech(JsonNode usage) {
        if(usage==null || !usage.isArray() || usage.isEmpty())return null;
        var seen=new java.util.HashMap<String,JsonNode>();
        BigDecimal total=BigDecimal.ZERO;
        for(var line:usage) {
            var id=line.path("request_id").asText("");
            var count=line.path("characters");
            if(!id.matches("[\\w.:-]{1,192}") || !count.isIntegralNumber() || !count.canConvertToInt()
                    || count.intValue()<=0)return null;
            var previous=seen.putIfAbsent(id,line);
            if(previous!=null) {
                if(!previous.equals(line))return null;
                continue;
            }
            String perTenThousand=switch(line.path("model").asText()) {
                case "qwen-audio-3.0-tts-plus","qwen-audio-3.1-tts-plus" -> "1.4";
                case "qwen-audio-3.0-tts-flash","cosyvoice-v3-flash" -> "1";
                case "cosyvoice-v3-plus","cosyvoice-v2" -> "2";
                case "cosyvoice-v3.5-plus" -> "1.5";
                case "cosyvoice-v3.5-flash" -> "0.8";
                default -> null;
            };
            if(perTenThousand==null)return null;
            total=total.add(count.decimalValue().multiply(new BigDecimal(perTenThousand).movePointLeft(4)));
        }
        return Math.toIntExact(WorkspacePricing.costPoints(total));
    }

    // https://help.aliyun.com/zh/model-studio/model-pricing
    public static int video(String model, int resolution, BigDecimal input, BigDecimal output) {
        return video(model, resolution, input, output, FACTOR);
    }

    private static int video(String model, int resolution, BigDecimal input, BigDecimal output, BigDecimal factor) {
        if(input.signum()<0 || output.signum()<=0) throw new IllegalArgumentException("Invalid video duration");
        int scale = switch(resolution) {
            case 480 -> 1;
            case 720 -> 2;
            case 1080 -> 4;
            default -> throw new IllegalArgumentException("Unsupported resolution");
        };
        BigDecimal cost = switch(model) {
            case "happywan-prime" -> input.multiply(new BigDecimal("0.27")).add(output.multiply(new BigDecimal("0.45")));
            case "happywan" -> input.add(output).multiply(new BigDecimal("0.30"));
            default -> throw new IllegalArgumentException("Unpriced video model");
        };
        return Math.toIntExact(WorkspacePricing.costPoints(cost.multiply(BigDecimal.valueOf(scale)).multiply(factor)));
    }

    public static BigDecimal seconds(JsonNode value) {
        if(!value.asText().matches("[0-9]{1,3}(?:[.][0-9]{1,16})?"))throw new IllegalArgumentException("Invalid duration");
        return new BigDecimal(value.asText());
    }

    /** One rounding boundary per film, not per segment, poll or second. */
    public static Integer measured(JsonNode clips, String model, int resolution, int count, boolean inputAllowed,
                                   String rateVersion) {
        BigDecimal factor;
        if (WorkspacePricing.RATE_VERSION.equals(rateVersion)) factor = FACTOR;
        else if (WorkspacePricing.MEDIA_V5.equals(rateVersion)) factor = V5_FACTOR;
        else return null; // No verified tariff: leave this usage pending instead of repricing it.
        if(!clips.isArray() || count<1 || count>60 || clips.size()!=count)return null;
        var seen = new HashSet<String>();
        BigDecimal input = BigDecimal.ZERO, output = BigDecimal.ZERO;
        try {
            for(var clip:clips) {
                String id=clip.path("task_id").asText("");
                if(!id.matches("[\\w.:-]{1,192}") || !seen.add(id) || !model.equals(clip.path("model").asText())
                        || resolution!=clip.path("resolution").asInt())return null;
                var in=seconds(clip.path("input_seconds"));
                var out=seconds(clip.path("output_seconds"));
                if(!inputAllowed && in.signum()!=0 || in.compareTo(BigDecimal.valueOf(46))>0 ||
                        out.signum()<=0 || out.compareTo(BigDecimal.valueOf(46))>0)return null;
                input=input.add(in);
                output=output.add(out);
            }
            return video(model,resolution,input,output,factor);
        } catch(IllegalArgumentException invalid) { return null; }
    }
}
