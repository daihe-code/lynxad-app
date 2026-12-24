package com.lynx.ad.modules.delivery.application;

import com.lynx.ad.common.domain.Ids.PlanId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.delivery.domain.model.AdPlan;
import com.lynx.ad.modules.delivery.domain.port.AdPlanRepository;
import com.lynx.ad.modules.delivery.infrastructure.persistence.PlanTransferStore;
import java.util.LinkedHashSet;
import java.util.Set;

/** A transfer archive keeps settings for a future rebuild, not a second copy of the live creatives. */
final class PublishedPlanMembers {
    private PublishedPlanMembers() {}

    static Set<String> physicalIds(AdPlanRepository plans, AdPlan target, PlanTransferStore.Group group) {
        String requested = target.id().value();
        if (group == null) return Set.of(requested);
        var ids = new LinkedHashSet<String>();
        if (group.conservative() != null) ids.add(group.conservative());
        if (group.custom() != null) ids.add(group.custom());
        if (!ids.contains(requested)) throw changed();
        ids.removeIf(id -> {
            if (id.equals(requested)) return false;
            var peer = plans.findById(target.tenantId(), new PlanId(id)).orElseThrow(PublishedPlanMembers::changed);
            if (!peer.transferArchived()) return false;
            if (!requested.equals(group.active()) || peer.qcPlanId().isPresent()
                    || !target.accountId().equals(peer.accountId()) || !target.awemeId().equals(peer.awemeId())) {
                throw changed();
            }
            return true;
        });
        return ids;
    }

    private static BizException changed() {
        return new BizException(1404, "关联投放计划已变化，请重新核对");
    }
}
