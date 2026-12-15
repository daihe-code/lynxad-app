package com.lynx.ad.application.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.modules.billing.application.GenerationCharges;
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
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,90),reserved);
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,60),MaterialPointUsage.reserve("VIDEO",2));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,60),MaterialPointUsage.reserve("VIDEO",1,200));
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
