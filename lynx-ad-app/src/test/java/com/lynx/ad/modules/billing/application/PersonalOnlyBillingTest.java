package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.billing.domain.port.SubscriptionRepository;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import com.lynx.ad.modules.tenant.application.PersonalAccountScope;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class PersonalOnlyBillingTest {
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void oldQuotesCannotBeCheckedOutAndLateMoneyGoesToReview(String mode) throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:old_"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1","sa","");
        var jdbc=new JdbcTemplate(ds);
        var json=new ObjectMapper();
        var orders=mock(OrderRepository.class);
        var wallet=mock(PointWalletService.class);
        var service=new PlanContractService(jdbc,json,new WorkspaceFoundation(jdbc),new PersonalAccountScope(jdbc),
                wallet,orders,mock(SubscriptionRepository.class),new DataSourceTransactionManager(ds),mock(ContractRetention.class));
        jdbc.execute("CREATE TABLE sys_tenant(id VARCHAR,status VARCHAR,workspace_kind VARCHAR)");
        jdbc.execute("INSERT INTO sys_tenant VALUES ('user','ACTIVE','PERSONAL'),('old','ACTIVE','TEAM')");
        jdbc.execute("CREATE TABLE tenant_member(tenant_id VARCHAR,member_role VARCHAR,status VARCHAR)");
        jdbc.execute("CREATE TABLE billing_subscription(tenant_id VARCHAR, plan_code VARCHAR)");
        jdbc.execute("""
                CREATE TABLE billing_contract_quote(id VARCHAR,tenant_id VARCHAR,sku_json TEXT,term VARCHAR,action VARCHAR,
                    amount_fen INT,bonus_points BIGINT,coverage_start TIMESTAMP,coverage_end TIMESTAMP,expires_at TIMESTAMP,
                    status VARCHAR,new_team_name VARCHAR,fulfilled_team_id VARCHAR,source_fingerprint VARCHAR,
                    anchor_day INT, monthly_point_batches BOOLEAN,new_team_owner_id VARCHAR,retention_json TEXT)
                """);
        jdbc.execute("CREATE TABLE billing_order(id VARCHAR)");
        var personal=new TenantId("user");
        assertEquals(4,service.catalog(personal,null).size());
        assertThrows(BizException.class,()->service.catalog(new TenantId("old"),null));
        assertThrows(BizException.class,()->service.quoteForOwner(personal,"user","E1",ContractCatalog.Term.MONTH,null));
        for(var plan:java.util.List.of(PlanCode.E1,PlanCode.E2,PlanCode.E3)) {
            assertNull(ContractCatalog.find(plan));
            var sku=new ContractCatalog.Sku(plan,plan.displayName(),"TEAM",1,299900,249900,0,0,120000,20,5,true,
                    ContractCatalog.VERSION,ContractCatalog.TERMS_VERSION);
            var id=plan.name();
            jdbc.update("""
                    INSERT INTO billing_contract_quote(id,tenant_id,sku_json,term,action,amount_fen,expires_at,status,new_team_owner_id)
                    VALUES(?,'user',?,'MONTH','START',?,?,'AWAITING_PAYMENT',?)
                    """,id,json.writeValueAsString(sku),sku.monthFen(),java.sql.Timestamp.from(Instant.now().plusSeconds(300)),
                    plan==PlanCode.E1?null:"user");
            assertThrows(BizException.class,()->service.checkout(personal,id,sku.termsVersion(),"user"));
            jdbc.update("INSERT INTO billing_order VALUES (?)",id);
            var paid=new BillingOrder(id,personal,plan,null,OrderType.FIRST_SUBSCRIBE,OrderStatus.PAID,
                    sku.monthFen(),sku.monthFen(),null,Instant.now(),Instant.now());
            assertTrue(service.recordReceipt(paid,false));
            assertEquals("REVIEW_REQUIRED",service.orderStatus(personal,id).status());
            assertFalse(service.prepareRecovery(paid,paid.paidAt()));
        }
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM sys_tenant",Integer.class));
        verifyNoInteractions(orders,wallet);
    }
}
