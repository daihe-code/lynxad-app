package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository;
import com.lynx.ad.modules.delivery.domain.model.*;
import com.lynx.ad.modules.delivery.domain.port.*;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.delivery.infrastructure.adapter.QianchuanCreativeBindings;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

/** Query the platform's video verdicts without changing any plan, draft, or upload receipt. */
@Component
public class PublishedVideoAudits {
    private final AdPlanRepository plans;
    private final CreationQianchuanGateway gateway;
    private final AdManagementPort platform;
    private final AssetUploadRepository assets;
    public PublishedVideoAudits(AdPlanRepository plans,CreationQianchuanGateway gateway,AdManagementPort platform,AssetUploadRepository assets) {
        this.plans=plans;this.gateway=gateway;this.platform=platform;this.assets=assets;
    }
    public Map<String,String> read(TenantId tenant,String requested,CreationState state) {
        String target=state.publishedEdit!=null?state.publishedEdit.targetPlanId:"CREATED".equals(state.publishStatus)?requested:null;
        if(target==null)return Map.of();
        var plan=plans.findById(tenant,new PlanId(target)).orElse(null);
        if(plan==null||plan.qcPlanId().isEmpty()||plan.status()==PlanStatus.DELETED||plan.transferArchived()
                ||plan.accountId()==null||!plan.accountId().value().equals(state.accountId)||!plan.awemeId().value().equals(state.awemeId))return Map.of();
        var bindings=new ArrayList<Video>();
        for(var m:state.activeMaterials()) {
            if(!"VIDEO".equals(m.type)||m.videoAssetId==null)continue;
            try {
                var a=assets.require(tenant.value(),m.videoAssetId);
                if(a.canonicalId()!=null)a=assets.require(tenant.value(),a.canonicalId());
                if(!"VIDEO".equals(a.kind()))continue;
                for(var sync:assets.syncs(tenant.value(),a.id()))if(state.accountId.equals(sync.accountId())&&"UPLOADED".equals(sync.status())
                        &&sync.objectId()!=null&&!sync.objectId().isBlank())bindings.add(new Video(m.id,m.productId,sync.objectId(),sync.materialId()));
            }catch(BizException unavailable){/* No owned video receipt; leave its audit unknown. */}
        }
        if(bindings.isEmpty())return Map.of();
        String qc=plan.qcPlanId().orElseThrow().value();
        var credential=gateway.credential(tenant,state.accountId,state.awemeId);
        var detail=platform.detail(credential,qc);
        if(detail==null||!qc.equals(detail.path("ad_id").asText()))return Map.of();
        var day=LocalDate.now(ZoneId.of("Asia/Shanghai"));
        // Include the preceding days: an already-published paused plan may not spend today.
        return match(qc,QianchuanCreativeBindings.groups(detail),bindings,platform.materialReport(credential,qc,day.minusDays(6),day,"VIDEO"));
    }

    record Video(String localId,String product,String object,String material) {}

    static Map<String,String> match(String qc,JsonNode groups,List<Video> assets,List<JsonNode> report) {
        var confirmed=new HashMap<String,Set<String>>();
        for(var group:groups) {
            String product=group.path("product_id").asText();
            for(var video:group.path("video_material")) {
                String object=video.path("video_id").asText();
                if(!object.isBlank())confirmed.computeIfAbsent(object,k->new HashSet<>()).add(product);
            }
        }
        var bound=assets.stream().filter(a->confirmed.getOrDefault(a.object,Set.of()).contains(a.product)).toList();
        var result=new LinkedHashMap<String,String>();var ambiguous=new HashSet<String>();
        for(var row:report) {
            if((row.hasNonNull("ad_id")&&!qc.equals(row.path("ad_id").asText()))||row.path("is_delete").asBoolean())continue;
            var info=row.path("material_info");
            if(info.hasNonNull("material_type")&&!"VIDEO".equals(info.path("material_type").asText()))continue;
            var video=info.path("video_material");
            String object=video.path("video_id").asText(), material=video.path("material_id").asText();
            String verdict=row.path("audit_status").asText();
            if(!Set.of("PASS","REJECT","IN_PROGRESS").contains(verdict)||(object.isBlank()&&material.isBlank()))continue;
            var products=new HashSet<String>();
            row.path("product_info").forEach(item->products.add(item.path("product_id").asText()));
            row.path("product_id_list").forEach(item->products.add(item.asText()));
            for(var candidate:bound) {
                if((!object.isBlank()&&!object.equals(candidate.object))
                        ||(!material.isBlank()&&candidate.material!=null&&!material.equals(candidate.material))
                        ||(object.isBlank()&&!material.equals(candidate.material)))continue;
                if(products.isEmpty() ? confirmed.get(candidate.object).size()!=1 : !products.contains(candidate.product))continue;
                String old=result.putIfAbsent(candidate.localId,verdict);
                if(old!=null&&!old.equals(verdict))ambiguous.add(candidate.localId);
            }
        }
        ambiguous.forEach(result::remove);
        return Map.copyOf(result);
    }
}
