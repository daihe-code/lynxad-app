package com.lynx.ad.modules.delivery;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.BillingTrialService;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.application.CreationWorkflowService;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class CreationDirectorTest {
    @Test void readsOnlyAPacketOwnedByTheCurrentCampaignTenantGroupAndSku() throws Exception {
        var store=mock(CreationStore.class); var engine=mock(CreationEngineClient.class);var json=new ObjectMapper();
        var state=new CreationState(); var m=new CreationState.Material();
        m.id="local";m.engineMaterialId="material";m.enginePlanId="engine-plan";m.groupId="group-1";m.productId="sku";
        m.type="IMAGE";m.directorAvailable=true;state.materials.add(m);
        var service=new CreationWorkflowService(store,null,null,null,engine,json,null,null,null,null,
                mock(BillingTrialService.class),mock(PlatformTransactionManager.class));
        var tenant=new TenantId("tenant"); when(store.get("tenant","plan")).thenReturn(state);
        assertThrows(BizException.class,()->service.generationDirector(tenant,"plan","material"));
        verifyNoInteractions(engine);
        String material="""
            {"id":"material","store_id":"tenant","ai_plan_task_id":"engine-plan","group_id":"group-1",
             "material_type":"product_card","content":{"target_product_id":"sku",
               "director_packet":{"version":"muse_campaign_director_v1","prompts":[{"text":"本素材"}]}}}
            """;
        when(engine.get("/api/v1/materials/material")).thenReturn(json.readTree(material));
        assertEquals("本素材",service.generationDirector(tenant,"plan","local").path("prompts").path(0).path("text").asText());
        when(engine.get("/api/v1/materials/material")).thenReturn(json.readTree(material.replace("\"sku\"","\"other\"")));
        assertThrows(BizException.class,()->service.generationDirector(tenant,"plan","local"));
        state.removedMaterialIds.add("local");clearInvocations(engine);
        assertThrows(BizException.class,()->service.generationDirector(tenant,"plan","local"));
        verifyNoInteractions(engine);
    }
}
