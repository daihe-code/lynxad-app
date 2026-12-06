package com.lynx.ad.application.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.application.billing.BillingItSupport;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

@SpringBootTest(classes = LynxAdApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountLimitIT extends AbstractContainerIT {
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired com.lynx.ad.modules.billing.application.EntitlementQueryService entitlements;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void unpaidTrialCannotBindAndPaidProfessionalRetainsThreeAccountQuota() throws Exception {
        String token = BillingItSupport.onboard(mvc, mapper, "13904000012");
        String scope = BillingItSupport.tenantId(mapper,mvc,token);
        assertEquals(0,entitlements.adAccountLimit(new com.lynx.ad.common.domain.Ids.TenantId(scope)));
        JsonNode denied = BillingItSupport.json(mapper,mvc,MockMvcRequestBuilders.post("/api/v1/identity/oauth/accounts/mock-bind")
                .header("Authorization","Bearer "+token));
        assertEquals(1904,denied.path("code").asInt());
        com.lynx.ad.application.billing.BillingFlowHelper.subscribeAndPay(mvc,mapper,token,"PROFESSIONAL");
        JsonNode first = BillingItSupport.json(
                mapper,
                mvc,
                MockMvcRequestBuilders.post("/api/v1/identity/oauth/accounts/mock-bind")
                        .header("Authorization", "Bearer " + token));
        assertEquals(0, first.path("code").asInt());
        String account = first.path("data").path("accountId").asText();
        String tenant = jdbc.queryForObject("SELECT tenant_id FROM oauth_account WHERE id=?",String.class,account);
        assertEquals(3,entitlements.adAccountLimit(new com.lynx.ad.common.domain.Ids.TenantId(tenant)));
        // The demo binder uses a fixed advertiser ID; distinct isolated fixtures exercise the quota guard.
        for(int i=2;i<=3;i++) jdbc.update("INSERT INTO oauth_account(id,tenant_id,platform,advertiser_id,account_name,access_token_enc,status) SELECT ?,tenant_id,platform,?,account_name,access_token_enc,status FROM oauth_account WHERE id=?",java.util.UUID.randomUUID().toString(),"quota-fixture-"+i,account);
        JsonNode second = BillingItSupport.json(
                mapper,
                mvc,
                MockMvcRequestBuilders.post("/api/v1/identity/oauth/accounts/mock-bind")
                        .header("Authorization", "Bearer " + token));
        assertEquals(1206, second.path("code").asInt());
    }
}
