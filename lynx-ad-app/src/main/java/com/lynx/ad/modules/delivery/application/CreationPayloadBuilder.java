package com.lynx.ad.modules.delivery.application;

import com.lynx.ad.modules.delivery.domain.service.CreationRecommendationPolicy;
import com.lynx.ad.modules.delivery.domain.service.CreationSyncRecovery;
import com.lynx.ad.modules.delivery.domain.service.DeliveryInputPolicy;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.application.*;
import com.lynx.ad.modules.creative.infrastructure.persistence.AssetUploadRepository.Sync;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.model.SmartBidType;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class CreationPayloadBuilder {
    private final ObjectMapper json;
    private final AssetUploadService assets;
    private final CarouselPlatformService carousels;
    private final CreationQianchuanGateway gateway;
    public CreationPayloadBuilder(ObjectMapper json,AssetUploadService assets,CarouselPlatformService carousels,CreationQianchuanGateway gateway){this.json=json;this.assets=assets;this.carousels=carousels;this.gateway=gateway;}
    public static void settings(CreationState s) {
        if(s.publishedEdit!=null)return;
        var mode=DeliveryInputPolicy.mode(s.smartBidType);
        DeliveryInputPolicy.budget(s.budget,mode,DeliveryInputPolicy.RULES.creation());
        if(mode==SmartBidType.CUSTOM)DeliveryInputPolicy.roi(s.roi2Goal,DeliveryInputPolicy.RULES.creation());
        DeliveryInputPolicy.schedule(s.scheduleType,s.startDate,s.endDate);
        DeliveryInputPolicy.name(s.name);
    }
    public AssetUploadService.Detail approved(CreationState s,String id,String kind) {
        if(id==null||id.isBlank())throw new BizException(1503,"商品素材尚未补齐");
        var a=assets.detail(new TenantId(s.tenantId),id);
        boolean ready=a.aiReview()!=null&&("APPROVED".equals(a.aiReview().status())||("engine_oss".equals(a.storageMode())&&"NOT_REQUIRED".equals(a.aiReview().status())));
        if(!kind.equals(a.kind())||!"STORED".equals(a.storageStatus())||!ready)throw new BizException(1503,"上传素材尚未审核通过，或引擎素材引用尚未就绪");
        return a;
    }
    public Sync uploaded(CreationState s,String id,String kind) {
        var a=approved(s,id,kind);
        return a.syncs().stream().filter(x->s.accountId.equals(x.accountId())&&"UPLOADED".equals(x.status())&&!"REJECTED".equals(x.reviewStatus())&&x.objectId()!=null&&!x.objectId().isBlank()).findFirst().orElseThrow(()->new BizException(1503,"素材尚未同步所选千川账户或已被平台拒绝"));
    }
    static String effectiveTitleAssetId(CreationState s,CreationState.Material m) {
        var pool=s.titlePools.get(m.productId);
        String title=pool==null?null:"IMAGE".equals(m.type)?pool.cardTextAssetId:pool.customTextAssetId;
        return title==null?m.textAssetId:title;
    }
    public void materialReady(CreationState s,CreationState.Material m) {
        validateReceipt(s,m,true);
    }
    void validateReceipt(CreationState s,CreationState.Material m,boolean allowAssembly) {
        var pool=s.titlePools.get(m.productId);
        var copy=pool==null?m.titles:"IMAGE".equals(m.type)?pool.cardTitles:pool.customTitles;
        if(copy.isEmpty())copy=m.titles;
        try {DeliveryInputPolicy.titles(copy,false);}
        catch(BizException invalid){throw new BizException(1520,invalid.getMessage());}
        approved(s,effectiveTitleAssetId(s,m),"TEXT");
        switch(m.type) {
            case "VIDEO" -> {uploaded(s,m.videoAssetId,"VIDEO");uploaded(s,m.coverAssetId,"IMAGE");}
            case "IMAGE" -> {if(m.imageAssetIds.isEmpty())throw new BizException(1503,"图片素材未补齐");for(String id:m.imageAssetIds){cardImage(approved(s,id,"IMAGE"));uploaded(s,id,"IMAGE");}}
            case "CAROUSEL" -> {
                if(m.carouselId==null)throw new BizException(1503,"图文尚未组装");
                var tenant=new TenantId(s.tenantId);
                if(allowAssembly)carousels.ensure(tenant,m.carouselId,s.accountId);
                else {
                    var receipt=carousels.receipt(tenant,m.carouselId,s.accountId);
                    if(!"SUCCEEDED".equals(receipt.status())||receipt.objectId()==null||receipt.objectId().isBlank())
                        throw new BizException(1503,"图文同步尚未确认");
                }
            }
            default -> throw new BizException(1503,"不支持的投放素材类型");
        }
    }
    /** A library image can be stored successfully without being eligible for a square product card. */
    public static void cardImage(AssetUploadService.Detail image) {
        if(image.width()==null||image.height()==null||image.width()<=0||image.height()<=0)
            throw new BizException(1520,"商品卡图片缺少可核验的尺寸，请在素材中心补齐文件信息");
        if(!image.width().equals(image.height()))throw new BizException(1520,"商品卡图片须为 1:1 方图，请裁切为方图或选择其他图片");
    }
    public void validateDraft(CreationState s) {
        settings(s);
        var basic=com.lynx.ad.modules.delivery.domain.service.ProductBasicAnalysisService.analyze(s.products);
        if(!basic.canContinue())throw new BizException(1503,"商品基础检查未通过，请处理不可投商品后再发布");
        if(s.confirmedVersion==null||s.confirmedVersion!=s.packageVersion)throw new BizException(1503,"素材包已变更，请重新确认当前版本");
    }
    public ObjectNode build(CreationState s) {
        validateDraft(s);
        var mode=DeliveryInputPolicy.mode(s.smartBidType);
        var tenant=new TenantId(s.tenantId);var c=gateway.credential(tenant,s.accountId,s.awemeId);
        var root=json.createObjectNode();root.put("advertiser_id",CreationQianchuanGateway.numericId(c.advertiserId().value()));
        root.put("aweme_id",CreationQianchuanGateway.numericId(s.awemeId));root.put("name",DeliveryInputPolicy.name(s.name));root.put("marketing_goal","VIDEO_PROM_GOODS");
        var ids=root.putArray("product_ids");s.products.forEach(p->ids.add(CreationQianchuanGateway.numericId(p.qcProductId())));
        var setting=root.putObject("delivery_setting");setting.put("smart_bid_type",mode.oceanValue());setting.put("budget",s.budget);
        setting.put("deep_external_action","AD_CONVERT_TYPE_LIVE_PURE_PAY_ROI");
        if(mode==SmartBidType.CUSTOM)setting.put("roi2_goal",s.roi2Goal);
        else if(recommendationMatches(s))CreationRecommendationPolicy.applyBudgetEstimate(setting,s.recommendations,s.budget);
        setting.put("video_schedule_type","DATE_RANGE".equals(s.scheduleType)?"SCHEDULE_START_END":"SCHEDULE_FROM_NOW");
        if("DATE_RANGE".equals(s.scheduleType)){setting.put("start_time",s.startDate);setting.put("end_time",s.endDate);}
        root.set("multi_product_creative_list",creatives(s));
        return root;
    }
    /** Build creative bindings independently of creation-only budget and future-date validation. */
    public ArrayNode creatives(CreationState s) {
        return creatives(s,null);
    }
    /** A published edit verifies new media, while retained receipts are used for identity only. */
    ArrayNode editCreatives(CreationState s,Set<String> retainedMedia) {return creatives(s,retainedMedia);}
    private Sync binding(CreationState s,String id,String kind,boolean retained) {
        if(!retained)return uploaded(s,id,kind);
        if(id==null)throw new BizException(1503,"原投放素材缺少平台绑定，请先同步计划");
        var a=assets.detail(new TenantId(s.tenantId),id);
        if(!kind.equals(a.kind()))throw new BizException(1503,"原投放素材的类型与绑定不一致");
        return a.syncs().stream().filter(row->s.accountId.equals(row.accountId())&&"UPLOADED".equals(row.status())&&row.objectId()!=null&&!row.objectId().isBlank())
                .findFirst().orElseThrow(()->new BizException(1503,"原投放素材缺少平台绑定，请先同步计划"));
    }
    private String carouselBinding(CreationState s,CreationState.Material m,boolean retained) {
        var tenant=new TenantId(s.tenantId);
        if(m.carouselId==null)throw new BizException(1503,"图文尚未组装");
        if(!retained)return carousels.ensure(tenant,m.carouselId,s.accountId);
        var receipt=carousels.receipt(tenant,m.carouselId,s.accountId);
        if(receipt==null||!"SUCCEEDED".equals(receipt.status())||receipt.objectId()==null||receipt.objectId().isBlank())
            throw new BizException(1503,"原图文缺少平台绑定，请先同步计划");
        return receipt.objectId();
    }
    private ArrayNode creatives(CreationState s,Set<String> retainedMedia) {
        boolean edit=retainedMedia!=null;
        if(!edit&&s.materials.stream().anyMatch(m->CreationSyncRecovery.awaitingReceipt(s,m)))
            throw new BizException(1503,"素材准备中，暂不可发布");
        var list=json.createArrayNode();
        var tenant=new TenantId(s.tenantId);
        for(var product:s.products) {
            var materials=s.activeMaterials().stream().filter(m->product.qcProductId().equals(m.productId)).toList();
            if(materials.isEmpty())throw new BizException(1503,"商品尚无投放素材："+product.name());
            var creative=list.addObject();creative.put("product_id",CreationQianchuanGateway.numericId(product.qcProductId()));creative.put("hide_in_aweme",s.hideInAweme);
            var titles=new LinkedHashSet<String>();String cardImageId=null,cardTitle=null;
            var pool=s.titlePools.get(product.qcProductId());
            if(pool!=null){titles.addAll(pool.customTitles);if(!pool.cardTitles.isEmpty())cardTitle=pool.cardTitles.getFirst();}
            for(var m:materials) {
                boolean retained=edit&&retainedMedia.contains(m.id);
                if(!edit)materialReady(s,m);
                if(pool==null||("IMAGE".equals(m.type)?pool.cardTitles:pool.customTitles).isEmpty())m.titles.stream().map(DeliveryInputPolicy::text).forEach(titles::add);
                if("VIDEO".equals(m.type)) {
                    var v=creative.has("video_material")?(ArrayNode)creative.get("video_material"):creative.putArray("video_material");
                    v.addObject().put("image_mode",m.imageMode==null?"VIDEO_VERTICAL":m.imageMode).put("video_id",binding(s,m.videoAssetId,"VIDEO",retained).objectId()).put("video_cover_id",binding(s,m.coverAssetId,"IMAGE",retained).objectId());
                }else if("IMAGE".equals(m.type)) {
                    var images=creative.has("image_material")?(ArrayNode)creative.get("image_material"):creative.putArray("image_material");
                    if(!retained&&(m.imageAssetIds.isEmpty()||m.imageMode!=null&&!"SQUARE".equals(m.imageMode)))throw new BizException(1503,"商品卡图片仅支持 SQUARE 方图");
                    for(String id:m.imageAssetIds) {
                        if(edit&&!retained)cardImage(approved(s,id,"IMAGE"));
                        String imageId=binding(s,id,"IMAGE",retained).objectId();
                        images.addObject().put("image_mode","SQUARE").putArray("image_ids").add(imageId);
                        if(cardImageId==null){cardImageId=imageId;if(cardTitle==null)cardTitle=DeliveryInputPolicy.text(m.titles.getFirst());}
                    }
                }else if("CAROUSEL".equals(m.type)) {
                    var cards=creative.has("carousel_material")?(ArrayNode)creative.get("carousel_material"):creative.putArray("carousel_material");
                    cards.addObject().put("carousel_id",CreationQianchuanGateway.numericId(carouselBinding(s,m,retained)));
                }else throw new BizException(1503,"不支持的投放素材类型");
            }
            // Product-card images require their own title regardless of the aweme relationship type.
            boolean commodityTitle=creative.has("image_material")||gateway.commodityCardTitle(tenant,s.accountId,s.awemeId);
            if(commodityTitle && cardTitle!=null)titles.add(cardTitle);
            if(titles.isEmpty()||(!edit&&titles.size()>30))throw new BizException(1503,"每个商品最多使用 30 条不同的标题（包含商品卡标题）");
            var titleList=creative.putArray("title_material");
            String commodityCopy=commodityTitle?(cardTitle==null?titles.iterator().next():cardTitle):null;
            if(commodityTitle)titleList.addObject().put("title",commodityCopy).put("title_type","COMMODITY_CARD");
            // Qianchuan rejects identical copy even when it is submitted under different title types.
            titles.stream().filter(t->!t.equals(commodityCopy)).forEach(t->titleList.addObject().put("title",t).put("title_type","CUSTOM"));
            // Every bound-aweme product needs a promotion card. Reuse an image already synced to this account.
            if(cardImageId==null) {
                var video=materials.stream().filter(m->"VIDEO".equals(m.type)).findFirst();
                if(video.isPresent())cardImageId=binding(s,video.get().coverAssetId,"IMAGE",edit&&retainedMedia.contains(video.get().id)).objectId();
                else {
                    var image=materials.stream().filter(m->!m.imageAssetIds.isEmpty()).findFirst()
                            .orElseThrow(()->new BizException(1503,"商品缺少已同步千川的投放卡片配图："+product.name()));
                    cardImageId=binding(s,image.imageAssetIds.getFirst(),"IMAGE",edit&&retainedMedia.contains(image.id)).objectId();
                }
            }
            var card=creative.putObject("creative_card");card.put("promotion_card_image_id",cardImageId);
            card.put("promotion_card_title","视频同款商品");card.put("promotion_card_action_button","查看详情");
            card.put("promotion_card_button_smart_optimization",false);
            // Prefer an existing complete title; a neutral fallback avoids inventing product claims or truncating copy.
            String sellingPoint=titles.stream().filter(t->platformLength(t)>=11&&platformLength(t)<=18).findFirst().orElse("查看商品详细信息");
            card.putArray("promotion_card_selling_points").add(sellingPoint);
        }
        return list;
    }
    private static boolean recommendationMatches(CreationState s) {
        if(s.recommendations==null)return false;
        // Old snapshots do not prove an account/selection binding; do not send their quote fields.
        if(!s.accountId.equals(s.recommendations.path("accountId").asText())||!s.awemeId.equals(s.recommendations.path("awemeId").asText()))return false;
        var ids=new HashSet<String>();s.recommendations.path("productIds").forEach(id->ids.add(id.asText()));
        return ids.equals(new HashSet<>(s.products.stream().map(CreationState.Product::qcProductId).toList()));
    }
    /** Bind one generated visual only; no changes to product membership or delivery settings. */
    public ObjectNode optimizationMaterial(CreationState s,CreationState.Material m){
        materialReady(s,m);var node=json.createObjectNode();node.put("product_id",CreationQianchuanGateway.numericId(m.productId));
        if("VIDEO".equals(m.type))node.putArray("video_material").addObject().put("image_mode",m.imageMode).put("video_id",uploaded(s,m.videoAssetId,"VIDEO").objectId()).put("video_cover_id",uploaded(s,m.coverAssetId,"IMAGE").objectId());
        else if("IMAGE".equals(m.type)){if(m.imageAssetIds.size()!=1)throw new BizException(1503,"自动商品卡只允许一张图片");node.putArray("image_material").addObject().put("image_mode","SQUARE").putArray("image_ids").add(uploaded(s,m.imageAssetIds.getFirst(),"IMAGE").objectId());}
        else if("CAROUSEL".equals(m.type))node.putArray("carousel_material").addObject().put("carousel_id",CreationQianchuanGateway.numericId(carousels.ensure(new TenantId(s.tenantId),m.carouselId,s.accountId)));
        else throw new BizException(1503,"不支持的自动生成形式");
        node.putArray("title_material").addObject().put("title",m.titles.getFirst()).put("title_type","IMAGE".equals(m.type)?"COMMODITY_CARD":"CUSTOM");return node;
    }
    private static int platformLength(String text) {
        return DeliveryInputPolicy.platformLength(text);
    }
}
