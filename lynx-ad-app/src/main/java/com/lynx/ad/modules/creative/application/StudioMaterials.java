package com.lynx.ad.modules.creative.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.infrastructure.persistence.StudioOrders;
import org.springframework.stereotype.Component;

/** Carry the approved title and cover, never an engine job for legacy regeneration. */
@Component
public class StudioMaterials {
    private final StudioOrders orders;
    public StudioMaterials(StudioOrders orders) { this.orders = orders; }
    public record Metadata(String title, String cover) {}
    public Metadata resolve(String tenant, String binding, String product, String video) {
        return orders.byVideo(tenant, video).map(order -> {
            if (!order.binding().equals(binding) || !order.product().equals(product))
                throw new BizException(1503, "工作台成片仅可用于创作时选择的账户与商品");
            return new Metadata(order.title(), order.cover());
        }).orElse(null);
    }
}
