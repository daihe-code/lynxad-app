package com.lynx.ad.modules.creative.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.creative.infrastructure.persistence.StudioOrders;
import org.springframework.stereotype.Component;

/** Carry the approved title and cover, never an engine job for legacy regeneration. */
@Component
public class StudioMaterials {
    private final StudioOrders orders;
    private final com.fasterxml.jackson.databind.ObjectMapper json;
    public StudioMaterials(StudioOrders orders, com.fasterxml.jackson.databind.ObjectMapper json) {
        this.orders = orders;
        this.json = json;
    }
    public record Metadata(String title, String cover, String aweme) {}
    public Metadata resolve(String tenant, String binding, String product, String video) {
        return orders.byVideo(tenant, video).map(order -> {
            if (!order.binding().equals(binding) || !order.product().equals(product))
                throw new BizException(1503, "工作台成片仅可用于创作时选择的账户与商品");
            if (!"succeeded".equals(order.phase()) || order.cover()==null)
                throw new BizException(1503, "工作台成片尚未保存完成");
            try {
                return new Metadata(order.title(), order.cover(), json.readTree(order.payload()).path("aweme").asText(null));
            } catch (java.io.IOException invalid) {
                throw new BizException(1503, "无法核对工作台成片归属");
            }
        }).orElse(null);
    }
}
