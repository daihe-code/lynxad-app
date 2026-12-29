package com.lynx.ad.application.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.application.billing.BillingItSupport;
import com.lynx.ad.common.domain.Ids.AdvertiserId;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.identity.domain.model.EncryptedToken;
import com.lynx.ad.modules.identity.domain.model.OauthAccount;
import com.lynx.ad.modules.identity.infrastructure.adapter.MockQianchuanClient;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

@SpringBootTest(classes = LynxAdApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountLimitIT extends AbstractContainerIT {
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired com.lynx.ad.modules.billing.application.EntitlementQueryService entitlements;
    @MockitoSpyBean MockQianchuanClient mockQianchuan;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void freeAuthorizationHasOneSlotAndPaidProfessionalGetsTen() throws Exception {
        String token = BillingItSupport.onboard(mvc, mapper, "13904000012");
        var scope = new TenantId(BillingItSupport.tenantId(mapper,mvc,token));
        assertEquals(0,entitlements.adAccountLimit(scope));
        assertEquals(1,entitlements.requireAuthorization(scope));
        // The shared integration database already contains other tenants' fixed demo advertiser.
        // Use a unique one so this test exercises the quota rather than the exclusive-claim conflict.
        var fixture=OauthAccount.authorize(scope,new AdvertiserId("quota-"+UUID.randomUUID().toString().substring(0,18)),"额度测试账户",
                new EncryptedToken("fixture-access"),new EncryptedToken("fixture-refresh"),
                Instant.now().plusSeconds(3600),Instant.now().plusSeconds(7200),List.of());
        org.mockito.Mockito.doReturn(fixture).when(mockQianchuan).bindDemo(scope);
        JsonNode first = BillingItSupport.json(
                mapper,
                mvc,
                MockMvcRequestBuilders.post("/api/v1/identity/oauth/accounts/mock-bind")
                        .header("Authorization", "Bearer " + token));
        assertEquals(0, first.path("code").asInt(), first.toString());
        String account = first.path("data").path("accountId").asText();
        String tenant = jdbc.queryForObject("SELECT tenant_id FROM oauth_account WHERE id=?",String.class,account);
        assertEquals("ACTIVE",entitlements.authorization(scope).status());
        assertEquals(1206,BillingItSupport.json(mapper,mvc,MockMvcRequestBuilders.post("/api/v1/identity/oauth/accounts/mock-bind")
                .header("Authorization","Bearer "+token)).path("code").asInt());
        com.lynx.ad.application.billing.BillingFlowHelper.subscribeAndPay(mvc,mapper,token,"PROFESSIONAL");
        assertEquals(10,entitlements.adAccountLimit(new TenantId(tenant)));
        assertEquals(10,entitlements.requireAuthorization(scope));
        // The demo binder uses a fixed advertiser ID; distinct isolated fixtures exercise the quota guard.
        for(int i=2;i<=10;i++) jdbc.update("INSERT INTO oauth_account(id,tenant_id,platform,advertiser_id,account_name,access_token_enc,status) SELECT ?,tenant_id,platform,?,account_name,access_token_enc,status FROM oauth_account WHERE id=?",java.util.UUID.randomUUID().toString(),"quota-fixture-"+i,account);
        JsonNode second = BillingItSupport.json(
                mapper,
                mvc,
                MockMvcRequestBuilders.post("/api/v1/identity/oauth/accounts/mock-bind")
                        .header("Authorization", "Bearer " + token));
        assertEquals(1206, second.path("code").asInt(), second.toString());
        org.mockito.Mockito.verify(mockQianchuan,org.mockito.Mockito.times(1)).bindDemo(scope);
    }
}
