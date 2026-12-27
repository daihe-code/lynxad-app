package com.lynx.ad.application.identity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.*;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import com.lynx.ad.modules.tenant.infrastructure.persistence.InboxOutboxStore;
import java.sql.Timestamp;
import java.time.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;

class QianchuanTrialAccessTest {
    private static final Duration WINDOW=Duration.ofHours(72);

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void bindingHistoryIsTheClockEvenAfterUnlink(String mode) throws Exception {
        var f=new AccountSystemPersistenceTest().fixture(mode);
        var db=f.jdbc();
        db.execute("CREATE TABLE billing_contract(tenant_id VARCHAR(36))");
        var service=spy(new EntitlementQueryService(mock(SubscriptionSupport.class),null,null));
        ReflectionTestUtils.setField(service,"jdbc",db);
        var tenant=new TenantId("a");
        assertEquals("ELIGIBLE",service.authorization(tenant).status());
        assertFalse(service.authorization(tenant).usable());
        assertEquals(1,service.requireAuthorization(tenant));
        assertEquals(0,service.adAccountLimit(tenant));
        var accounts=new AccountSystemPersistenceTest();
        ReflectionTestUtils.setField(f.bindings(),"entitlements",service);
        f.tx().executeWithoutResult(tx->{
            f.bindings().synchronize(accounts.account("a","first","1001","ACTIVE","a","grant"));
            tx.setRollbackOnly();
        });
        assertEquals("ELIGIBLE",service.authorization(tenant).status());
        accounts.bind(f,"a","first","1001","ACTIVE","a","grant");
        var start=db.queryForObject("SELECT usage_started_at FROM ad_account_binding WHERE id='first'",Timestamp.class).toInstant();
        accounts.bind(f,"a","first","1001","ACTIVE","a","renewal");
        assertEquals(start.plus(WINDOW),service.authorization(tenant).expiresAt());
        assertEquals(1206,assertThrows(BizException.class,()->accounts.bind(f,"a","second","1002","ACTIVE","a","other")).code());
        assertTrue(service.authorization(tenant).usable());
        db.update("UPDATE ad_account_binding SET status='RELEASED',usage_started_at=?",Timestamp.from(start.minus(WINDOW)));
        assertEquals(1904,assertThrows(BizException.class,()->service.requireAuthorization(tenant)).code());
        assertFalse(service.authorization(tenant).usable());
        assertEquals("ELIGIBLE",service.authorization(new TenantId("b")).status());
        doReturn(5).when(service).adAccountLimit(tenant);
        assertTrue(service.authorization(tenant).usable());
        assertEquals(5,service.requireAuthorization(tenant));
        db.update("INSERT INTO billing_subscription VALUES('b','P1')");
        assertEquals("SUBSCRIPTION_ENDED",service.authorization(new TenantId("b")).status());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void slotsAreDeduplicatedAndMergeLowBalanceWithPlanExpiry(String mode) throws Exception {
        var f=new AccountSystemPersistenceTest().fixture(mode);
        var db=f.jdbc();
        String path="db/migration"+(mode.equals("MySQL")?"-mysql":"")+"/";
        db.execute("CREATE TABLE notification(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(64),channel VARCHAR(16),title VARCHAR(128),body TEXT,biz_type VARCHAR(32),biz_id VARCHAR(64),sent_at TIMESTAMP)");
        new ResourceDatabasePopulator(new ClassPathResource(path+"V38__audit_notification_outbox.sql"),
                new ClassPathResource(path+"V46__notification_task_result.sql")).execute(db.getDataSource());
        db.execute("CREATE TABLE billing_contract(tenant_id VARCHAR(36),id VARCHAR(36),paid_fen INT,starts_at TIMESTAMP,ends_at TIMESTAMP,status VARCHAR(32),pay_method VARCHAR(16))");
        db.execute("CREATE TABLE billing_contract_quote(tenant_id VARCHAR(36),id VARCHAR(36),coverage_start TIMESTAMP,action VARCHAR(32),status VARCHAR(32))");
        db.execute("DROP TABLE billing_subscription");
        db.execute("CREATE TABLE billing_subscription(tenant_id VARCHAR(36),plan_code VARCHAR(12),status VARCHAR(32),paid_fen_this_period INT,period_start TIMESTAMP,period_end TIMESTAMP,auto_renew BOOLEAN,pay_method VARCHAR(16))");
        var now=Instant.parse("2026-12-25T01:00:00Z");
        bind(db,now.minusSeconds(10));
        db.update("INSERT INTO billing_subscription VALUES('b','PROFESSIONAL','ACTIVE',100,?,?,FALSE,'MOCK')",
                Timestamp.from(now.minusSeconds(60)),Timestamp.from(now.plus(WINDOW)));
        db.update("UPDATE point_wallet SET available=999 WHERE tenant_id='b'");
        var tx=f.tx().getTransactionManager();
        var reminders=new BillingExpiryReminders(db,new WorkspaceFoundation(db),new InboxOutboxStore(db,tx),new LynxAdProperties(),tx);
        for(int hours:new int[]{-1,0,0,4,8,9,14})reminders.scan(now.plus(Duration.ofHours(hours)));
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM inbox_outbox WHERE tenant_id='a' AND biz_type='QIANCHUAN_TRIAL_EXPIRING'",Integer.class));
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM inbox_outbox WHERE tenant_id='b' AND biz_type='BILLING_PLAN_EXPIRING' AND body LIKE '%999%'",Integer.class));
        db.update("UPDATE billing_subscription SET period_end=?",Timestamp.from(now.plus(Duration.ofDays(30))));
        db.update("UPDATE point_wallet SET available=1000 WHERE tenant_id='b'");
        reminders.scan(now.plus(Duration.ofDays(1)));
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM inbox_outbox WHERE tenant_id='b'",Integer.class));
        db.update("UPDATE point_wallet SET available=0 WHERE tenant_id='b'");
        reminders.scan(now.plus(WINDOW));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM inbox_outbox WHERE biz_type='POINTS_LOW_BALANCE'",Integer.class));
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM inbox_outbox WHERE tenant_id='a'",Integer.class));
        db.update("UPDATE billing_subscription SET plan_code='P1',pay_method='CREDIT',paid_fen_this_period=0 WHERE tenant_id='b'");
        db.update("INSERT INTO billing_contract VALUES('b','switched',0,?,?,'ACTIVE','CREDIT')",
                Timestamp.from(now),Timestamp.from(now.plus(Duration.ofDays(5))));
        reminders.scan(now.plus(Duration.ofDays(4)));
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM inbox_outbox WHERE tenant_id='b' AND biz_type='BILLING_PLAN_EXPIRING'",Integer.class));
    }

    private void bind(org.springframework.jdbc.core.JdbcTemplate db,Instant at){
        db.update("INSERT INTO real_ad_account(id,platform,id_namespace,advertiser_id) VALUES('real','QIANCHUAN','advertiser','1001')");
        db.update("INSERT INTO ad_account_binding(id,tenant_id,real_account_id,bound_user_id,client_space_id,status,usage_started_at) VALUES('bound','a','real','a','a','ACTIVE',?)",Timestamp.from(at));
    }
}
