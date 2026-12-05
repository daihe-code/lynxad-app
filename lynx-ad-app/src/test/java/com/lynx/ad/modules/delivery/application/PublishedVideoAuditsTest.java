package com.lynx.ad.modules.delivery.application;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.modules.delivery.application.PublishedVideoAudits.Video;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

class PublishedVideoAuditsTest {
    private final ObjectMapper mapper=new ObjectMapper();

    @Test void resultsAreMappedToIndividualVideosNotByReportOrder() throws Exception {
        var groups=mapper.readTree("""
            [{"product_id":123,"video_material":[{"video_id":"a"},{"video_id":"b"},{"video_id":"c"}]}]
            """);
        var assets=List.of(new Video("one","123","a","101"),new Video("two","123","b","102"),new Video("three","123","c","103"));
        var report=rows("""
            [{"ad_id":99,"audit_status":"REJECT","material_info":{"material_type":"VIDEO","video_material":{"video_id":"c","material_id":103}}},
             {"ad_id":99,"audit_status":"PASS","material_info":{"video_material":{"video_id":"a"}}},
             {"ad_id":99,"audit_status":"PASS","product_info":[{"product_id":123}],"material_info":{"video_material":{"material_id":102}}}]
            """);
        assertEquals(Map.of("one","PASS","two","PASS","three","REJECT"),PublishedVideoAudits.match("99",groups,assets,report));
    }

    @Test void foreignOrUnboundRowsCannotApplyARejection() throws Exception {
        var groups=mapper.readTree("""
            [{"product_id":123,"video_material":[{"video_id":"a"}]}]
            """);
        var assets=List.of(new Video("one","123","a","101"),new Video("new-draft-video","123","b","102"));
        var report=rows("""
            [{"ad_id":98,"audit_status":"REJECT","material_info":{"video_material":{"video_id":"a"}}},
             {"ad_id":99,"audit_status":"REJECT","is_delete":true,"material_info":{"video_material":{"video_id":"a"}}},
             {"ad_id":99,"audit_status":"REJECT","product_info":[{"product_id":124}],"material_info":{"video_material":{"video_id":"a"}}},
             {"ad_id":99,"audit_status":"REJECT","material_info":{"material_type":"IMAGE","video_material":{"video_id":"a"}}},
             {"ad_id":99,"audit_status":"REJECT","material_info":{"video_material":{"video_id":"wrong","material_id":101}}},
             {"ad_id":99,"audit_status":"REJECT","material_info":{"video_material":{"video_id":"a","material_id":999}}},
             {"ad_id":99,"audit_status":"REJECT","material_info":{"video_material":{"video_id":"b","material_id":102}}}]
            """);
        assertEquals(Map.of(),PublishedVideoAudits.match("99",groups,assets,report));
    }

    @Test void conflictingOrAmbiguousVerdictsStayUnknown() throws Exception {
        var groups=mapper.readTree("""
            [{"product_id":123,"video_material":[{"video_id":"a"},{"video_id":"b"}]},
             {"product_id":124,"video_material":[{"video_id":"a"}]}]
            """);
        var assets=List.of(new Video("shared","123","a","101"),new Video("two","123","b","102"));
        var report=rows("""
            [{"audit_status":"REJECT","material_info":{"video_material":{"video_id":"a"}}},
             {"audit_status":"PASS","material_info":{"video_material":{"video_id":"b"}}},
             {"audit_status":"REJECT","material_info":{"video_material":{"video_id":"b"}}}]
            """);
        assertEquals(Map.of(),PublishedVideoAudits.match("99",groups,assets,report));
    }

    private List<JsonNode> rows(String json) throws Exception {
        return StreamSupport.stream(mapper.readTree(json).spliterator(),false).toList();
    }
}
