package com.lynx.ad.application.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.MediaCost;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.delivery.application.MaterialPointUsage;
import com.lynx.ad.modules.delivery.domain.model.CreationState.Material;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MaterialPointUsageTest {
    @Test
    void providerChargesUseDecimalPricesAndDoNotRoundComponents() throws Exception {
        assertEquals(50,MediaCost.image("0.20"));
        assertEquals(51,MediaCost.image("0.200001"));
        assertEquals(3024,MediaCost.video("happywan-prime",720,new BigDecimal("14"),new BigDecimal("14")));
        assertEquals(1800,MediaCost.video("happywan",720,BigDecimal.ZERO,new BigDecimal("20")));
        assertEquals(2700,MediaCost.video("happywan-prime",720,BigDecimal.ZERO,new BigDecimal("20")));
        assertEquals(5400,MediaCost.video("happywan-prime",1080,BigDecimal.ZERO,new BigDecimal("20")));
        assertEquals(270,new WorkspacePricing().rate(MediaCost.FLEX).intValueExact());
        assertEquals(1,MediaCost.video("happywan-prime",720,new BigDecimal("0.001"),new BigDecimal("0.001")));
        var json=new ObjectMapper();
        var lines=json.createArrayNode();
        var first=lines.addObject().put("request_id","a").put("characters",1).put("model","qwen-audio-3.0-tts-plus");
        lines.add(first.deepCopy());
        lines.addObject().put("request_id","b").put("characters",399).put("model","qwen-audio-3.0-tts-plus");
        assertEquals(14,MediaCost.speech(lines));
        lines.add(first.deepCopy().put("characters",2));
        org.junit.jupiter.api.Assertions.assertNull(MediaCost.speech(lines));
        org.junit.jupiter.api.Assertions.assertNull(MediaCost.speech(json.readTree("[{}]")));
    }

    @Test
    void settlesVideoUsingTheStoredQuoteAndLeavesUnknownTariffsPending() throws Exception {
        var video = new Material();
        video.type = "VIDEO";
        MaterialPointUsage.readVideoDuration(video,new ObjectMapper().readTree("""
            {"detail":{"happywan_clips":[{"task_id":"one","model":"happywan","resolution":720,
                "input_seconds":"0","output_seconds":"20"}]}}
            """));
        var scope = Map.of(MediaCost.HAPPY,2400);
        var rates = Map.of(MediaCost.HAPPY,BigDecimal.ONE);
        var legacy = new GenerationCharges.Quote(null,scope,rates,"cny-004-media-v5");
        var current = new GenerationCharges.Quote(null,scope,rates);
        assertEquals(Map.of(MediaCost.HAPPY,2400), MaterialPointUsage.meter(legacy,List.of(video)).verified());
        assertEquals(Map.of(MediaCost.HAPPY,1800), MaterialPointUsage.meter(current,List.of(video)).verified());
        var unknown = new GenerationCharges.Quote(null,scope,rates,"unrecognized");
        var usage = MaterialPointUsage.meter(unknown,List.of(video));
        assertEquals(Map.of(),usage.verified());
        assertEquals(List.of(new GenerationCharges.UsageProbe(MediaCost.HAPPY,null)),usage.missing());
    }

    @Test
    void deliveredCarouselUsesSupplierTierAndOnlyAnActualSpeechReceipt() throws Exception {
        var carousel=new Material();
        carousel.type="CAROUSEL";
        carousel.imageAssetIds.addAll(List.of("a","b"));
        MaterialPointUsage.readVideoDuration(carousel,new ObjectMapper().readTree("""
            {"detail":{"image_tier":"1k","speech_usage":[
                {"request_id":"tts","characters":41,"model":"qwen-audio-3.0-tts-flash"}]}}
            """));
        var silent=MaterialPointUsage.reserve("CAROUSEL",1);
        assertEquals(Map.of(WorkspacePricing.IMAGE_UNIT,12),silent);
        assertEquals(Map.of(),MaterialPointUsage.meter(new GenerationCharges.Quote(null,silent,Map.of()),List.of(carousel)).verified());
        // A previously quoted job can still deliver a billable speech receipt.
        var scope=Map.of(WorkspacePricing.IMAGE_UNIT,12,MediaCost.NARRATION,30);
        var usage=MaterialPointUsage.meter(new GenerationCharges.Quote(null,scope,Map.of()),List.of(carousel));
        assertEquals(Map.of("narration",2),usage.verified());
        assertEquals(List.of(new GenerationCharges.UsageProbe(MediaCost.IMAGE_1K,"a"),
                new GenerationCharges.UsageProbe(MediaCost.IMAGE_1K,"b")),usage.missing());
        var v5 = new GenerationCharges.Quote(null,scope,Map.of(),"cny-004-media-v5");
        assertEquals(usage, MaterialPointUsage.meter(v5,List.of(carousel)));
        var old=MaterialPointUsage.meter(new GenerationCharges.Quote(null,Map.of("image_unit",12),
                Map.of("image_unit",BigDecimal.TEN),"cny-004-v4.1"),List.of(carousel));
        assertEquals(Map.of(),old.verified());
        assertEquals("image_unit",old.missing().getFirst().unit());
    }

    @Test
    void metersVerifiedSecondsAndLooksUpEachDeliveredCarouselImage() {
        var video = new Material();
        video.type = "VIDEO";
        video.durationSec = 17.0;
        video.actualVideoDuration = true;
        var carousel = new Material();
        carousel.type = "CAROUSEL";
        carousel.imageAssetIds.addAll(List.of("first", "second"));
        var quote = new GenerationCharges.Quote(null,
                Map.of(WorkspacePricing.VIDEO_SECOND, 30, WorkspacePricing.IMAGE_UNIT, 12),
                Map.of(WorkspacePricing.VIDEO_SECOND, BigDecimal.valueOf(65), WorkspacePricing.IMAGE_UNIT, BigDecimal.valueOf(15)));
        var usage=MaterialPointUsage.meter(quote,List.of(video,carousel));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,17),usage.verified());
        assertEquals(List.of(new GenerationCharges.UsageProbe(WorkspacePricing.IMAGE_UNIT,"first"),
                new GenerationCharges.UsageProbe(WorkspacePricing.IMAGE_UNIT,"second")),usage.missing());
        assertEquals(1,MaterialPointUsage.imageUnits(1200,1200));
        assertEquals(2,MaterialPointUsage.imageUnits(1440,2560));
    }

    @Test
    void keepsTheReservationUnitForPreviouslyAcceptedJobs() {
        var video = new Material();
        video.type = "VIDEO";
        video.durationSec = 17.0;
        var quote = new GenerationCharges.Quote(null, Map.of("video", 1), Map.of("video", BigDecimal.valueOf(240)));
        assertEquals(Map.of("video", 1), MaterialPointUsage.delivered(quote, List.of(video)));
    }

    @ParameterizedTest
    @ValueSource(ints={5,6,7,8})
    void probesOnlyTheDeliveredCarouselFrames(int count) {
        var carousel = new Material();
        carousel.type = "CAROUSEL";
        var quote = new GenerationCharges.Quote(null, MaterialPointUsage.reserve("CAROUSEL",1),
                Map.of(WorkspacePricing.IMAGE_UNIT,BigDecimal.ONE));
        var expected = new ArrayList<GenerationCharges.UsageProbe>();
        for(int i=0;i<count;i++) {
            carousel.sourceUrls.put("IMAGE_"+i,"https://storage.example/"+i+".png");
            carousel.importedAssets.put("IMAGE_"+i,"asset-"+i);
            expected.add(new GenerationCharges.UsageProbe(WorkspacePricing.IMAGE_UNIT,"asset-"+i));
        }
        var usage = MaterialPointUsage.meter(quote,List.of(carousel));
        assertEquals(expected, usage.missing());
        assertEquals(Map.of(), usage.verified());
    }

    @Test
    void onlyThePinnedLongFormReservationChangesTheCeiling() {
        var video = new Material(); video.type="VIDEO"; video.durationSec=37.8;
        video.actualVideoDuration=true;
        var reserved=MaterialPointUsage.reserve("VIDEO",2,45);
        assertEquals(Map.of("video_ceiling_second",90,"narration",90),reserved);
        assertEquals(Map.of("video_ceiling_second",60,"narration",60),MaterialPointUsage.reserve("VIDEO",2));
        assertEquals(Map.of("video_ceiling_second",60,"narration",60),MaterialPointUsage.reserve("VIDEO",1,200));
        var quote=new GenerationCharges.Quote(null,reserved,Map.of(WorkspacePricing.VIDEO_SECOND,BigDecimal.valueOf(65)));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,38),MaterialPointUsage.delivered(quote,List.of(video),45));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,38),MaterialPointUsage.delivered(quote,List.of(video)));
    }

    @Test
    void acceptsMeasuredUncappedSecondsOnlyWithTheEngineDetailMarker() throws Exception {
        var json=new ObjectMapper();
        var quote=new GenerationCharges.Quote(null,Map.of(WorkspacePricing.VIDEO_SECOND,30),
                Map.of(WorkspacePricing.VIDEO_SECOND,BigDecimal.ONE));
        var newVideo=new Material();newVideo.type="VIDEO";
        MaterialPointUsage.readVideoDuration(newVideo,json.readTree("""
                {"detail":{"duration_seconds":63.51,"video_duration_policy":"muse_actual_v1"}}
                """));
        var oldVideo=new Material();oldVideo.type="VIDEO";
        oldVideo.videoAssetId="old-video";
        MaterialPointUsage.readVideoDuration(oldVideo,json.readTree("""
                {"detail":{"duration_seconds":63.51},"content":{"video_duration_policy":"muse_actual_v1"}}
                """));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,64),MaterialPointUsage.delivered(quote,List.of(newVideo)));
        var oldUsage=MaterialPointUsage.meter(quote,List.of(oldVideo));
        assertEquals(Map.of(),oldUsage.verified());
        assertEquals(List.of(new GenerationCharges.UsageProbe(WorkspacePricing.VIDEO_SECOND,"old-video")),oldUsage.missing());
    }
}
