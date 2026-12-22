package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.domain.service.CreationSyncRecovery;
import java.util.*;

/** Stable confirmation data only. Receipt status and signed preview URLs may change during publication. */
final class CreationPublishSelection {
    private CreationPublishSelection() {}

    static List<CreationState.Material> selected(CreationState s) {
        return s.materials.stream().filter(m->!m.pendingVersion()
                && (!m.excludedFromDelivery || CreationSyncRecovery.awaitingReceipt(s,m))).toList();
    }

    static String snapshot(ObjectMapper json,CreationState s) {
        var items=selected(s).stream().map(m->new Object[]{m.productId,m.id,m.type,m.engineMaterialId,
                m.videoAssetId,m.coverAssetId,m.audioAssetId,m.imageAssetIds,m.carouselId,m.imageMode,
                m.textAssetId,m.titles}).toList();
        return json.valueToTree(new Object[]{s.planId,s.tenantId,s.accountId,s.awemeId,s.packageVersion,s.name,
                s.smartBidType,s.budget,s.roi2Goal,s.scheduleType,s.startDate,s.endDate,s.hideInAweme,
                s.products.stream().map(CreationState.Product::qcProductId).toList(),s.titlePools,items}).toString();
    }

    static void requireComplete(CreationState s) {
        var items=selected(s);
        if(items.isEmpty()||items.size()>100||s.products.isEmpty()
                ||s.products.stream().anyMatch(p->items.stream().noneMatch(m->p.qcProductId().equals(m.productId)))
                ||items.stream().anyMatch(m->s.removedMaterialIds.contains(m.id)
                    ||s.products.stream().noneMatch(p->p.qcProductId().equals(m.productId)))
                ||items.stream().map(m->m.id).distinct().count()!=items.size())
            throw new BizException(1503,"请核对本次发布的商品及素材");
    }
}
