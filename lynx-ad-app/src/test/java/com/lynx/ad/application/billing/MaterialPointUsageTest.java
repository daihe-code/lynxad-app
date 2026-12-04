package com.lynx.ad.application.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.delivery.application.MaterialPointUsage;
import com.lynx.ad.modules.delivery.domain.model.CreationState.Material;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MaterialPointUsageTest {
    @Test
    void settlesDeliveredSecondsAndEachCarouselImageAtItsResolution() {
        var video = new Material();
        video.type = "VIDEO";
        video.durationSec = 17.0;
        var carousel = new Material();
        carousel.type = "CAROUSEL";
        carousel.billingImageUnits = MaterialPointUsage.imageUnits(1200, 1200)
                + MaterialPointUsage.imageUnits(1440, 2560);
        var quote = new GenerationCharges.Quote(null,
                Map.of(WorkspacePricing.VIDEO_SECOND, 30, WorkspacePricing.IMAGE_UNIT, 12),
                Map.of(WorkspacePricing.VIDEO_SECOND, BigDecimal.valueOf(65), WorkspacePricing.IMAGE_UNIT, BigDecimal.valueOf(15)));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND, 17, WorkspacePricing.IMAGE_UNIT, 3),
                MaterialPointUsage.delivered(quote, List.of(video, carousel)));
    }

    @Test
    void keepsTheReservationUnitForPreviouslyAcceptedJobs() {
        var video = new Material();
        video.type = "VIDEO";
        video.durationSec = 17.0;
        var quote = new GenerationCharges.Quote(null, Map.of("video", 1), Map.of("video", BigDecimal.valueOf(240)));
        assertEquals(Map.of("video", 1), MaterialPointUsage.delivered(quote, List.of(video)));
    }

    @Test
    void onlyThePinnedLongFormReservationChangesTheCeiling() {
        var video = new Material(); video.type="VIDEO"; video.durationSec=37.8;
        var reserved=MaterialPointUsage.reserve("VIDEO",2,45);
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,90),reserved);
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,60),MaterialPointUsage.reserve("VIDEO",2));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,60),MaterialPointUsage.reserve("VIDEO",1,200));
        var quote=new GenerationCharges.Quote(null,reserved,Map.of(WorkspacePricing.VIDEO_SECOND,BigDecimal.valueOf(65)));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,38),MaterialPointUsage.delivered(quote,List.of(video),45));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,30),MaterialPointUsage.delivered(quote,List.of(video)));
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
        MaterialPointUsage.readVideoDuration(oldVideo,json.readTree("""
                {"detail":{"duration_seconds":63.51},"content":{"video_duration_policy":"muse_actual_v1"}}
                """));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,64),MaterialPointUsage.delivered(quote,List.of(newVideo)));
        assertEquals(Map.of(WorkspacePricing.VIDEO_SECOND,30),MaterialPointUsage.delivered(quote,List.of(oldVideo)));
    }
}
