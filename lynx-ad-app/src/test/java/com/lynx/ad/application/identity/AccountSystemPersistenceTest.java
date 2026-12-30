package com.lynx.ad.application.identity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.admin.application.AdminAuthService;
import com.lynx.ad.modules.admin.application.AdminPointService;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import com.lynx.ad.modules.identity.domain.model.*;
import com.lynx.ad.modules.billing.application.*;
import com.lynx.ad.modules.billing.domain.model.*;
import com.lynx.ad.modules.billing.domain.port.*;
import com.lynx.ad.modules.tenant.application.*;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.api.WorkspaceController;
import com.lynx.ad.modules.tenant.infrastructure.persistence.InboxOutboxStore;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.Duration;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

public class AccountSystemPersistenceTest {
    public static String md5(String value) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8)));}
    record Fixture(JdbcTemplate jdbc,TransactionTemplate tx,AccountBindingRegistry bindings,PointWalletService points) {}
    Fixture fixture(String mode) throws Exception { return fixture(mode,false); }
    Fixture fixture(String mode,boolean duplicates) throws Exception {return fixture(mode,duplicates,false);}
    Fixture fixture(String mode,boolean duplicates,boolean oldWallet) throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:accounts_"+UUID.randomUUID()+";MODE="+mode+";DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000","sa","");
        var jdbc=new JdbcTemplate(ds);
        jdbc.execute("CREATE ALIAS HASH_MD5 FOR 'com.lynx.ad.application.identity.AccountSystemPersistenceTest.md5'");
        jdbc.execute("CREATE TABLE sys_tenant(id VARCHAR(36) PRIMARY KEY,name VARCHAR(128),status VARCHAR(16),created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE billing_order(id VARCHAR(36),tenant_id VARCHAR(36),plan_code VARCHAR(32),type VARCHAR(24),status VARCHAR(24),list_price_fen INT,paid_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE sys_user(id VARCHAR(36) PRIMARY KEY,status VARCHAR(16))");
        jdbc.execute("CREATE TABLE tenant_member(tenant_id VARCHAR(36),user_id VARCHAR(36),member_role VARCHAR(16),created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,PRIMARY KEY(tenant_id,user_id))");
        jdbc.execute("CREATE TABLE oauth_account(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(36),platform VARCHAR(24),advertiser_id VARCHAR(64),authorized_by_user_id VARCHAR(36),grant_id VARCHAR(36),status VARCHAR(24),CONSTRAINT oauth_account_tenant_id_platform_advertiser_id_key UNIQUE(tenant_id,platform,advertiser_id))");
        jdbc.execute("CREATE TABLE oauth_authorization_session(id VARCHAR(36), tenant_id VARCHAR(36),user_id VARCHAR(36),grant_id VARCHAR(36),status VARCHAR(24),created_at TIMESTAMP)");
        for(String t:List.of("a","b")) {
            jdbc.update("INSERT INTO sys_tenant(id,name,status) VALUES(?,?,'ACTIVE')",t,t);
            jdbc.update("INSERT INTO sys_user VALUES(?,'ACTIVE')",t);
            jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role) VALUES(?,?,'OWNER')",t,t);
        }
        if(duplicates) {
            jdbc.update("INSERT INTO oauth_account VALUES('legacy-a','a','QIANCHUAN','1001','a','direct','ACTIVE')");
            jdbc.update("INSERT INTO oauth_account VALUES('legacy-b','b','QIANCHUAN','1001','b','agency','UNUSABLE')");
            jdbc.update("INSERT INTO oauth_account VALUES('unknown-owner','a','QIANCHUAN','1002','missing',NULL,'ACTIVE')");
        }
        String migration=new String(new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V52__workspace_account_system.sql").getInputStream().readAllBytes(),StandardCharsets.UTF_8).replace("md5(","HASH_MD5(");
        try(var c=ds.getConnection()){ScriptUtils.executeSqlScript(c,new org.springframework.core.io.ByteArrayResource(migration.getBytes(StandardCharsets.UTF_8)));}
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V53__workspace_team_and_points.sql"),
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V56__workspace_child_roles.sql"),
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V61__point_settlement_details.sql"),
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V64__ordinary_generation_points_overage.sql"),
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V65__workspace_member_grant_cutoff.sql"),
                new ClassPathResource("db/migration/V67__workspace_exit_and_handoff.sql")).execute(ds);
        if(oldWallet) {
            jdbc.update("UPDATE point_wallet SET available=75,frozen=25 WHERE tenant_id='a'");
            jdbc.update("""
                    INSERT INTO point_reservation(id,tenant_id,task_key,amount,status) VALUES('old-hold','a','in-flight',25,'HELD')
                    """);
            jdbc.update("UPDATE point_wallet SET debt=12 WHERE tenant_id='b'");
        }
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V72__point_batches.sql"),
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V80__generation_hold_deadlines.sql"),
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V82__generation_measured_usage.sql")).execute(ds);
        jdbc.execute("ALTER TABLE sys_tenant ADD COLUMN workspace_kind VARCHAR(16)");
        jdbc.execute("CREATE TABLE billing_subscription(tenant_id VARCHAR(36),plan_code VARCHAR(32))");
        jdbc.execute("ALTER TABLE workspace_point_order ADD COLUMN terms_version VARCHAR(32)");
        jdbc.execute("ALTER TABLE ad_account_binding ADD COLUMN usage_started_at TIMESTAMP");
        jdbc.execute("ALTER TABLE ad_account_binding ADD COLUMN usage_ended_at TIMESTAMP");
        var foundation=new WorkspaceFoundation(jdbc);var quotas=mock(EntitlementQueryService.class);when(quotas.adAccountLimit(any())).thenReturn(2);
        when(quotas.requireAuthorization(any())).thenReturn(2);
        return new Fixture(jdbc,new TransactionTemplate(new DataSourceTransactionManager(ds)),new AccountBindingRegistry(jdbc,quotas,foundation),
                new PointWalletService(jdbc, foundation, mock(PointActivityNotice.class), mock(ApplicationEventPublisher.class)));
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void existingBalanceHeldTaskAndDebtSurviveMigrationWithoutNewExpiry(String mode) throws Exception {
        var f=fixture(mode,false,true);
        assertEquals(new BigDecimal("75.0000"),f.points.balance("a").available());
        assertEquals(new BigDecimal("25.0000"),f.points.balance("a").frozen());
        assertEquals(new BigDecimal("-12.0000"),f.points.balance("b").available());
        f.tx.executeWithoutResult(s->{
            f.points.settle("a","in-flight",new BigDecimal("15"));
            f.points.credit("b","recharge:after-cutover",new BigDecimal("20"));
        });
        assertEquals(new BigDecimal("85.0000"),f.points.balance("a").available());
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(new BigDecimal("8.0000"),f.points.balance("b").available());
        assertEquals(2,f.jdbc.queryForObject("SELECT COUNT(*) FROM point_batch WHERE tenant_id='a' AND source_type='LEGACY' AND expires_at IS NULL",Integer.class));
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void spendsByExpiryBeforeSourceAndBreaksATieInFavorOfSubscription(String mode) throws Exception {
        var f=fixture(mode);
        var now=Instant.now();
        f.tx.executeWithoutResult(s->{
            f.points.credit("a","old",BigDecimal.TEN);
            f.points.creditRecharge("a","recharge:earliest",BigDecimal.TEN,null,now.plus(Duration.ofDays(1)));
            f.points.creditRecharge("a","recharge:tie",BigDecimal.TEN,null,now.plus(Duration.ofDays(2)));
            f.points.creditServiceMonth("a","contract-month:tie",BigDecimal.TEN,now.plus(Duration.ofDays(2)),now);
            f.points.reserve("a","lot-order",null,"a",new BigDecimal("25"));
        });
        assertEquals(List.of("recharge:earliest","contract-month:tie","recharge:tie"),
                f.jdbc.queryForList("""
                        SELECT b.source_key FROM point_batch_allocation a JOIN point_batch b ON b.id=a.batch_id
                        ORDER BY a.spend_order
                        """,String.class));
        assertEquals(new BigDecimal("15.0000"),f.points.balance("a").available());
        f.tx.executeWithoutResult(s->f.points.release("a","lot-order"));
        assertEquals(new BigDecimal("40.0000"),f.points.balance("a").available());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void switchingMovesOnlyUnexpiredServiceBalancesAndNeverReissuesOrExtendsTailMoney(String mode) throws Exception {
        var f=fixture(mode);
        var at=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        var old=at.plus(Duration.ofDays(5));
        var first=at.plus(Duration.ofDays(30));
        var later=at.plus(Duration.ofDays(40));
        f.tx.executeWithoutResult(s->{
            f.points.credit("a","historical",BigDecimal.ONE);
            f.points.creditServiceMonth("b","contract-month:else:1",BigDecimal.TEN,old,at);
            f.points.creditServiceMonth("a","contract-month:spent:1",BigDecimal.TEN,at.plusMillis(1000),at);
            f.points.creditServiceMonth("a","contract-month:trial:1",new BigDecimal("123.2500"),old,at);
            f.points.creditRecharge("a","recharge:topup",BigDecimal.TEN,null,at.plus(Duration.ofDays(36)));
            f.points.switchPoints("a","first",at.plusMillis(1000),first,748);
            f.points.switchPoints("a","second",at.plusSeconds(2),later,0);
        });
        assertEquals(new BigDecimal("882.2500"),f.points.balance("a").available());
        assertEquals(1,f.jdbc.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE event_key='contract-tail:first'",Integer.class));
        assertEquals(Timestamp.from(old),f.jdbc.queryForObject("SELECT expires_at FROM point_batch WHERE tenant_id='b'",Timestamp.class));
        assertEquals(Timestamp.from(later),f.jdbc.queryForObject("SELECT expires_at FROM point_batch WHERE source_key='contract-month:trial:1'",Timestamp.class));
        assertEquals(Timestamp.from(at.plus(Duration.ofDays(36))),f.jdbc.queryForObject("SELECT expires_at FROM point_batch WHERE source_key='recharge:topup'",Timestamp.class));
        var batches=new PointBatchQuery(f.jdbc,new com.fasterxml.jackson.databind.ObjectMapper()).wallet("a").batches();
        assertTrue(batches.stream().anyMatch(b->b.source()==PointBatchQuery.Source.SWITCH_TAIL&&b.expiresAt().equals(first)&&b.available().equals("748")));
        f.tx.executeWithoutResult(s->f.points.expire("a",first));
        assertEquals(new BigDecimal("134.2500"),f.points.balance("a").available());
        f.tx.executeWithoutResult(s->f.points.expire("a",later));
        assertEquals(new BigDecimal("1.0000"),f.points.balance("a").available());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void switchDoesNotMoveAnInflightHoldOrChangeItsOriginalExpiry(String mode) throws Exception {
        var f=fixture(mode);
        var at=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        var old=at.plus(Duration.ofDays(2));
        var until=at.plus(Duration.ofDays(31));
        f.tx.executeWithoutResult(s->{
            f.points.creditServiceMonth("a","contract-month:old:1",BigDecimal.TEN,old,at);
            f.points.reserve("a","held",null,"a",new BigDecimal("3"));
            f.points.switchPoints("a","switch",at,until,0);
        });
        assertEquals(Timestamp.from(old),f.jdbc.queryForObject("SELECT expires_at FROM point_batch WHERE source_key='contract-month:old:1'",Timestamp.class));
        assertEquals(new BigDecimal("3.0000"),f.points.balance("a").frozen());
        assertEquals(new BigDecimal("7.0000"),f.points.balance("a").available());
        var batches=new PointBatchQuery(f.jdbc,new com.fasterxml.jackson.databind.ObjectMapper()).wallet("a").batches();
        assertTrue(batches.stream().anyMatch(b->b.source()==PointBatchQuery.Source.CARRY&&b.expiresAt().equals(until)&&b.available().equals("7")));
        f.tx.executeWithoutResult(s->{f.points.release("a","held");f.points.expire("a",old);});
        assertEquals(new BigDecimal("7.0000"),f.points.balance("a").available());
        f.tx.executeWithoutResult(s->f.points.expire("a",until));
        assertEquals(0,f.points.balance("a").available().signum());
    }

    private void lifecycleTables(Fixture f) {
        f.jdbc.execute("CREATE TABLE oauth_grant(id VARCHAR(36),tenant_id VARCHAR(36),platform VARCHAR(24),status VARCHAR(24),created_at TIMESTAMP)");
        f.jdbc.execute("CREATE TABLE delivery_publish_attempt(tenant_id VARCHAR(36),request_key VARCHAR(36),status VARCHAR(24))");
        f.jdbc.execute("CREATE TABLE delivery_transfer_attempt(tenant_id VARCHAR(36),source_plan_id VARCHAR(36),status VARCHAR(24))");
        f.jdbc.execute("CREATE TABLE delivery_plan_settings_edit(tenant_id VARCHAR(36),plan_id VARCHAR(36),status VARCHAR(24))");
        f.jdbc.execute("CREATE TABLE ad_plan(tenant_id VARCHAR(36),id VARCHAR(36),oauth_account_id VARCHAR(36))");
    }

    @EnableTransactionManagement(proxyTargetClass = true)
    static class PointNoticeTransactions {}

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void pointInboxReportsCommittedChangesAndSurvivesInsufficientReservationRollback(String mode) throws Exception {
        var f = fixture(mode);
        String migrations = "db/migration" + (mode.equals("MySQL") ? "-mysql" : "") + "/";
        f.jdbc.execute("""
                CREATE TABLE notification(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(64),channel VARCHAR(16),
                title VARCHAR(128),body TEXT,biz_type VARCHAR(32),biz_id VARCHAR(64),sent_at TIMESTAMP)
                """);
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource(migrations + "V38__audit_notification_outbox.sql"),
                new ClassPathResource(migrations + "V46__notification_task_result.sql")).execute(f.jdbc.getDataSource());
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, f::jdbc);
            context.registerBean(PlatformTransactionManager.class, f.tx::getTransactionManager);
            context.register(PointNoticeTransactions.class, WorkspaceFoundation.class, PointWalletService.class,
                    PointActivityNotice.class, InboxOutboxStore.class);
            context.refresh();
            var wallet = context.getBean(PointWalletService.class);
            wallet.credit("a", "subscription:period:BASIC", new BigDecimal("4"));
            for (int retry = 0; retry < 2; retry++) {
                var rejected = assertThrows(BizException.class,
                        () -> wallet.reserve("a", "insufficient", null, "a", new BigDecimal("6")));
                assertEquals(1903, rejected.code());
            }
            assertEquals(new BigDecimal("4.0000"), wallet.balance("a").available());
            assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM inbox_outbox WHERE tenant_id='a'", Integer.class));

            wallet.credit("a", "recharge:one", new BigDecimal("10"));
            wallet.credit("a", "recharge:one", new BigDecimal("10"));
            wallet.reserve("a", "completed", null, "a", new BigDecimal("9"));
            wallet.settle("a", "completed", new BigDecimal("7"));
            wallet.settle("a", "completed", new BigDecimal("7"));
            wallet.reserve("a", "released", null, "a", BigDecimal.ONE);
            wallet.release("a", "released");
            f.tx.executeWithoutResult(status -> {
                wallet.credit("a", "recharge:aborted", BigDecimal.ONE);
                status.setRollbackOnly();
            });
            assertEquals(new BigDecimal("7.0000"), wallet.balance("a").available());

            context.publishEvent(new PointWalletService.Shortfall("b", null));
            context.publishEvent(new PointWalletService.Shortfall("b", null));
            var outbox = context.getBean(InboxOutboxStore.class);
            var tenant = new TenantId("a");
            for (String id : outbox.due(tenant, 10)) outbox.deliver(outbox.claim(id, tenant).orElseThrow());
            var messages = f.jdbc.query("SELECT biz_type,body FROM notification WHERE tenant_id='a'",
                    (r, i) -> r.getString(1) + "|" + r.getString(2));
            assertEquals(3, messages.size());
            assertEquals(Set.of(
                    "POINTS_INSUFFICIENT|本次需 6 积分，当前可用 4 积分。",
                    "POINTS_RECHARGED|已到账 10 积分，当前可用 14 积分。",
                    "POINTS_CONSUMED|本次消耗 7 积分，剩余 7 积分。"), Set.copyOf(messages));
            assertEquals(1, outbox.due(new TenantId("b"), 10).size());
        }
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void unsubmittedAdmissionNeverClearsAReservationOrChangesPoints(String mode) throws Exception {
        var f=fixture(mode);
        f.tx.executeWithoutResult(s->{
            f.points.credit("a","recharge:opening",new BigDecimal("100"));
            f.points.admitDelivery("a","postpaid:plan:missing");
            assertTrue(f.points.releaseUnsubmittedAdmission("a","postpaid:plan:missing"));
            assertFalse(f.points.releaseUnsubmittedAdmission("a","postpaid:plan:missing"));
            f.points.admitPlanned("a","used",new BigDecimal("10"));
            f.points.reserveAdmittedPlanned("a","used","job-one",null,"a",new BigDecimal("10"));
            f.points.admitPlanned("a","used",new BigDecimal("10"));
            assertFalse(f.points.releaseUnsubmittedAdmission("a","used"));
        });
        assertEquals(1,f.jdbc.queryForObject("SELECT COUNT(*) FROM workspace_generation_admission WHERE tenant_id='a' AND admission_key='used'",Integer.class));
        assertEquals(new BigDecimal("10.0000"),f.points.balance("a").frozen());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void admittedStoryboardSettlesOnlyDeliveryAsDebtAndRechargeRepaysWithoutDuplication(String mode) throws Exception {
        var f=fixture(mode);
        f.jdbc.execute("ALTER TABLE sys_user ADD phone VARCHAR(20)");
        f.jdbc.execute("CREATE TABLE user_profile(user_id VARCHAR(36) PRIMARY KEY, nickname VARCHAR(64))");
        f.tx.executeWithoutResult(s->f.points.credit("a","recharge:opening",new BigDecimal("100")));
        var rejected=assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->f.points.admitPlanned("a","too-much",new BigDecimal("101"))));
        assertEquals(1903,rejected.code());
        assertTrue(rejected.getMessage().contains("还差 1 积分"));
        f.tx.executeWithoutResult(s->f.points.admitPlanned("a","allowed",new BigDecimal("80")));
        f.tx.executeWithoutResult(s->f.points.admitPlanned("a","allowed",new BigDecimal("80")));
        assertEquals(new BigDecimal("100.0000"),f.points.balance("a").available());
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(1,f.points.ledger("a",1,10).size());
        assertEquals(1903,assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->
                f.points.reserveAdmittedPlanned("b","allowed","other-tenant",null,"b",new BigDecimal("1")))).code());
        assertEquals(1903,assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->
                f.points.reserveAdmittedPlanned("a","too-much","unadmitted",null,"a",new BigDecimal("1")))).code());
        assertEquals(1903,assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->
                f.points.reserve("a","strict",null,"a",new BigDecimal("130")))).code());
        assertThrows(BizException.class,()->f.tx.execute(s->f.points.reserveAdmittedPlanned("a","allowed","production",null,"a",new BigDecimal("130"))));
        // A pre-V4 reservation already funded only to 100 must still settle and repay once.
        var hold=f.tx.execute(s->f.points.reserveAdmittedPlanned("a","allowed","production",null,"a",new BigDecimal("100")));
        f.jdbc.update("UPDATE point_reservation SET amount=130 WHERE tenant_id='a' AND task_key='production'");

        assertEquals(0,f.jdbc.queryForObject("SELECT COUNT(*) FROM workspace_generation_admission",Integer.class));

        assertEquals(new BigDecimal("100.0000"),hold.fundedAmount());
        assertEquals(0,f.points.balance("a").available().signum());
        assertEquals(new BigDecimal("100.0000"),f.points.balance("a").frozen());
        for(int retry=0;retry<2;retry++) f.tx.executeWithoutResult(s->f.points.settle("a","production",new BigDecimal("125")));
        assertEquals(new BigDecimal("-25.0000"),f.points.balance("a").available());
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(new BigDecimal("125.0000"),f.points.balance("a").consumed());
        assertEquals(1903,assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->
                f.points.admitPlanned("a","do-not-add-debt",BigDecimal.ONE))).code());
        var ledger=new PointLedgerService(f.jdbc,new com.fasterxml.jackson.databind.ObjectMapper());
        var settled=ledger.history("a",null,PointLedgerService.Kind.SETTLE,1).records();
        assertEquals(1,settled.size());
        assertEquals("125.0000",settled.getFirst().amount());
        assertEquals("-25.0000",settled.getFirst().availableChange());
        for(int retry=0;retry<2;retry++) f.tx.executeWithoutResult(s->f.points.credit("a","recharge:partial",new BigDecimal("10")));
        assertEquals(new BigDecimal("-15.0000"),f.points.balance("a").available());
        f.tx.executeWithoutResult(s->f.points.credit("a","recharge:rest",new BigDecimal("20")));
        assertEquals(new BigDecimal("5.0000"),f.points.balance("a").available());
        for(int retry=0;retry<2;retry++) f.tx.executeWithoutResult(s->f.points.refund("a","production"));
        assertEquals(new BigDecimal("130.0000"),f.points.balance("a").available());
        assertEquals(0,f.points.balance("a").consumed().signum());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void concurrentEstimatesShareOneAdmissionBudgetAndAbandonedPlanningReleasesIt(String mode) throws Exception {
        var f=fixture(mode);
        f.tx.executeWithoutResult(s->f.points.credit("a","recharge:opening",new BigDecimal("100")));
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var attempts=new ArrayList<Future<String>>();
            for(String key:List.of("first","second")) attempts.add(pool.submit(()->{
                start.await();
                try { f.tx.executeWithoutResult(s->f.points.admitPlanned("a",key,new BigDecimal("60")));return key; }
                catch(BizException rejected) { assertEquals(1903,rejected.code());return ""; }
            }));
            start.countDown();
            var admissions=new ArrayList<String>();
            for(var attempt:attempts) { var won=attempt.get(15,TimeUnit.SECONDS);if(!won.isEmpty())admissions.add(won); }
            assertEquals(1,admissions.size());
            f.tx.executeWithoutResult(s->f.points.releasePlannedAdmission("a",admissions.getFirst()));
        }
        f.tx.executeWithoutResult(s->f.points.admitPlanned("a","next",new BigDecimal("100")));
        f.tx.executeWithoutResult(s->f.points.reserveAdmittedPlanned("a","next","unrendered",null,"a",new BigDecimal("100")));
        f.tx.executeWithoutResult(s->f.points.release("a","unrendered"));
        assertEquals(new BigDecimal("100.0000"),f.points.balance("a").available());
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(0,f.points.balance("a").consumed().signum());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void queuedAdmissionRechecksBalanceBeforeRendering(String mode) throws Exception {
        var f=fixture(mode);
        f.tx.executeWithoutResult(s->{
            f.points.credit("a","recharge:opening",new BigDecimal("100"));
            f.points.admitPlanned("a","first",new BigDecimal("50"));
            f.points.admitPlanned("a","second",new BigDecimal("50"));
            f.points.reserveAdmittedPlanned("a","first","job-one",null,"a",new BigDecimal("100"));
        });
        assertThrows(BizException.class,()->f.tx.execute(s->f.points.reserveAdmittedPlanned("a","second","job-two",null,"a",new BigDecimal("80"))));
        f.tx.executeWithoutResult(s->{
            f.points.release("a","job-one");
            f.points.reserveAdmittedPlanned("a","second","job-two",null,"a",new BigDecimal("80"));
        });
        assertEquals(new BigDecimal("20.0000"),f.points.balance("a").available());
        f.tx.executeWithoutResult(s->{
            f.points.settle("a","job-two",new BigDecimal("75"));

        });
        assertEquals(new BigDecimal("25.0000"),f.points.balance("a").available());
        assertEquals(new BigDecimal("75.0000"),f.points.balance("a").consumed());
        assertEquals(0,f.points.balance("a").frozen().signum());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void adminAdjustsPersonalPointsOnceWithoutTouchingReservations(String mode) throws Exception {
        var f = fixture(mode);
        var auth = mock(AdminAuthService.class);
        var admin = new AdminAccountStore.Account("admin", "operator", "测试管理员", "ACTIVE", null, null, false);
        when(auth.require()).thenReturn(admin);
        var audit = mock(AdminAccountStore.class);
        var service = new AdminPointService(auth, audit, f.jdbc, new WorkspaceFoundation(f.jdbc), mock(WorkspacePointOrders.class),
                f.points, new PointLedgerService(f.jdbc, new com.fasterxml.jackson.databind.ObjectMapper()), new com.fasterxml.jackson.databind.ObjectMapper());
        f.tx.executeWithoutResult(s -> {
            f.points.credit("a", "init", new BigDecimal("10"));
            f.points.reserve("a", "pending", null, "a", new BigDecimal("4"));
        });
        var before = f.tx.execute(s -> service.balance("a", "a"));
        UUID request = UUID.randomUUID();
        var add = new AdminPointService.Change(request, "a", AdminPointService.Direction.ADD, new BigDecimal("5.125"),
                before.version(), "活动补偿");
        var added = f.tx.execute(s -> service.adjust("a", add));
        assertEquals(new BigDecimal("11.1250"), added.available());
        assertEquals(added, f.tx.execute(s -> service.adjust("a", add)));

        var conflict = new AdminPointService.Change(request, "a", AdminPointService.Direction.ADD, new BigDecimal("5.125"),
                before.version(), "另一个原因");
        assertEquals(409, assertThrows(BizException.class, () -> f.tx.execute(s -> service.adjust("a", conflict))).code());
        var tooMuch = new AdminPointService.Change(UUID.randomUUID(), "a", AdminPointService.Direction.DEDUCT,
                new BigDecimal("12"), added.version(), "收回积分");
        assertEquals(1903, assertThrows(BizException.class, () -> f.tx.execute(s -> service.adjust("a", tooMuch))).code());
        var stale = new AdminPointService.Change(UUID.randomUUID(), "a", AdminPointService.Direction.DEDUCT,
                new BigDecimal("1"), before.version(), "收回积分");
        assertEquals(409, assertThrows(BizException.class, () -> f.tx.execute(s -> service.adjust("a", stale))).code());
        assertThrows(BizException.class, () -> f.tx.execute(s -> service.adjust("b", tooMuch)));

        var deduct = new AdminPointService.Change(UUID.randomUUID(), "a", AdminPointService.Direction.DEDUCT,
                added.available(), added.version(), "收回积分");
        var after = f.tx.execute(s -> service.adjust("a", deduct));
        assertEquals(0, after.available().signum());
        assertEquals(new BigDecimal("4.0000"), after.frozen());
        assertEquals(0, after.consumed().signum());
        assertEquals(after, f.tx.execute(s -> service.adjust("a", add)));
        assertEquals(0, f.points.balance("b").available().signum());
        assertEquals(List.of("ADMIN_CREDIT", "ADMIN_DEBIT"), f.jdbc.queryForList(
                "SELECT event_type FROM point_ledger WHERE tenant_id='a' AND event_type LIKE 'ADMIN%' ORDER BY event_type", String.class));
        verify(audit).audit(admin, "POINT_ADJUST", "SUCCESS", "a", "a", "增加 5.125 积分（6 → 11.125） · 活动补偿");
        verify(audit).audit(admin, "POINT_ADJUST", "SUCCESS", "a", "a", "扣减 11.125 积分（11.125 → 0） · 收回积分");
        f.jdbc.update("UPDATE sys_tenant SET workspace_kind='TEAM' WHERE id='a'");
        assertThrows(BizException.class, () -> f.tx.execute(s -> service.adjust("a", add)));
        verifyNoMoreInteractions(audit);
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void migrationPreservesIdsAndQuarantinesDuplicateOrUnknownResponsibility(String mode) throws Exception {
        var f=fixture(mode,true);
        assertEquals(3,f.jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE status='REVIEW_REQUIRED'",Integer.class));
        assertEquals(0,f.jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim",Integer.class));
        assertEquals("legacy-a",f.bindings.find("a","legacy-a").orElseThrow().id());
        assertThrows(BizException.class,()->f.bindings.executionScope("a","legacy-a","a"));
    }
        OauthAccount account(String tenant,String id,String adv,String status,String user,String grant) {
        return new OauthAccount(new AccountId(id),new TenantId(tenant),Platform.QIANCHUAN,new AdvertiserId(adv),"Account",new EncryptedToken("encrypted"),new EncryptedToken("encrypted-refresh"),Instant.now().plusSeconds(1000),Instant.now().plusSeconds(10000),status,List.of(),user).withAuthorizationBinding(grant,"app",null);
    }
    void bind(Fixture f,String tenant,String id,String adv,String status,String user,String grant) {f.tx.executeWithoutResult(s->f.bindings.synchronize(account(tenant,id,adv,status,user,grant)));}
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void planPauseSurvivesRefreshAndRequiresOwnerAndCapacityToResume(String mode) throws Exception {
        var f=fixture(mode);
        bind(f,"a","x","1001","ACTIVE","a","direct");
        f.jdbc.update("UPDATE ad_account_binding SET status='PLAN_PAUSED' WHERE id='x'");
        bind(f,"a","x","1001","ACTIVE","a","agency");
        assertEquals(0,f.bindings.releaseAndCount("a"));
        assertThrows(BizException.class,()->f.bindings.executionScope("a","x",null));
        assertThrows(BizException.class,()->f.bindings.resumePlanAccount("a","x","b"));
        f.tx.executeWithoutResult(s->f.bindings.resumePlanAccount("a","x","a"));
        assertNotNull(f.bindings.executionScope("a","x","a"));
        f.jdbc.update("UPDATE ad_account_binding SET status='PLAN_PAUSED' WHERE id='x'");
        bind(f,"a","y","1002","ACTIVE","a","direct");
        bind(f,"a","z","1003","ACTIVE","a","direct");
        assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->f.bindings.resumePlanAccount("a","x","a")));
        assertEquals("PLAN_PAUSED",f.bindings.find("a","x").orElseThrow().status());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void reauthorizationUsesOneSlotAndKeepsResponsibilityAcrossPaths(String mode) throws Exception {
        var f=fixture(mode);bind(f,"a","x","1001","ACTIVE","a","direct");bind(f,"a","x","1001","ACTIVE","a","agency");
        assertEquals(1,f.jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim",Integer.class));
        assertEquals(2,f.jdbc.queryForObject("SELECT COUNT(*) FROM account_grant_path",Integer.class));
        f.jdbc.update("INSERT INTO sys_user VALUES('colleague','ACTIVE')");f.jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,status,membership_id) VALUES('a','colleague','OWNER','ACTIVE','m2')");
        assertThrows(BizException.class,()->bind(f,"a","x","1001","ACTIVE","colleague","new"));
        assertEquals("a",f.bindings.find("a","x").orElseThrow().boundUserId());
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void currentClaimCanRenewAfterOtherWorkspaceBindingIsRetired(String mode) throws Exception {
        var f=fixture(mode);bind(f,"a","x","1001","ACTIVE","a","direct");
        lifecycleTables(f);
        f.jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,real_account_id,bound_user_id,status) VALUES('legacy-b','b',?,'b','REVIEW_REQUIRED')",
                f.bindings.find("a","x").orElseThrow().realAccountId());
        assertThrows(BizException.class,()->bind(f,"a","x","1001","ACTIVE","a","renewed"));
        f.tx.executeWithoutResult(s->f.bindings.release("b","legacy-b"));
        assertEquals("RELEASING",f.bindings.find("b","legacy-b").orElseThrow().status());
        f.jdbc.update("UPDATE ad_account_binding SET reusable_at=? WHERE id='legacy-b'",Timestamp.from(Instant.now().minusSeconds(20)));
        f.tx.executeWithoutResult(s->f.bindings.releaseAndCount("b"));
        bind(f,"a","x","1001","ACTIVE","a","renewed");
        assertEquals("x",f.bindings.executionScope("a","x","a").bindingId());
        assertEquals("RELEASED",f.bindings.find("b","legacy-b").orElseThrow().status());
        assertThrows(BizException.class,()->bind(f,"b","legacy-b","1001","ACTIVE","b","old"));
        assertEquals(2,f.jdbc.queryForObject("SELECT COUNT(*) FROM account_grant_path WHERE binding_id='x'",Integer.class));
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void invalidTokensStillOccupyCapacityAndGlobalClaim(String mode) throws Exception {
        var f=fixture(mode);bind(f,"a","x","1001","ACTIVE","a",null);bind(f,"a","x","1001","UNUSABLE","a",null);bind(f,"a","y","1002","ACTIVE","a",null);
        assertThrows(BizException.class,()->bind(f,"a","z","1003","ACTIVE","a",null));
        assertThrows(BizException.class,()->bind(f,"b","other","1001","ACTIVE","b",null));
        bind(f,"a","x","1001","UNBOUND","a",null);
        assertThrows(BizException.class,()->bind(f,"b","other","1001","ACTIVE","b",null)); // Release is not a cross-workspace handover.
        assertThrows(BizException.class,()->f.bindings.executionScope("a","x","a"));
        assertThrows(BizException.class,()->bind(f,"a","x","1001","ACTIVE","a",null));
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void concurrentCrossTenantBindHasExactlyOneWinner(String mode) throws Exception {
        var f=fixture(mode);var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var tasks=new ArrayList<Future<Boolean>>();for(String tenant:List.of("a","b"))tasks.add(pool.submit(()->{start.await();try{bind(f,tenant,tenant+"account","1001","ACTIVE",tenant,null);return true;}catch(RuntimeException ex){return false;}}));
            start.countDown();int wins=0;for(var task:tasks)if(task.get(20,TimeUnit.SECONDS))wins++;
            assertEquals(1,wins);assertEquals(1,f.jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim",Integer.class));
        }
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void unbindImmediatelyRevokesButRetainsCapacityAndUncertainWriteUntilSafe(String mode) throws Exception {
        var f=fixture(mode);
        lifecycleTables(f);
        bind(f,"a","x","1001","ACTIVE","a",null);
        bind(f,"a","y","1002","ACTIVE","a",null);
        var original=f.bindings.executionScope("a","x","a");
        f.tx.executeWithoutResult(s->f.bindings.release("a","x"));
        Timestamp until=f.jdbc.queryForObject("SELECT reusable_at FROM ad_account_binding WHERE id='x'",Timestamp.class);
        assertTrue(until.toInstant().isAfter(Instant.now().plus(Duration.ofHours(23))));
        f.tx.executeWithoutResult(s->f.bindings.release("a","x"));
        assertEquals(until,f.jdbc.queryForObject("SELECT reusable_at FROM ad_account_binding WHERE id='x'",Timestamp.class));
        assertThrows(BizException.class,()->f.bindings.validate(original));
        assertEquals(2,f.tx.<Integer>execute(s->f.bindings.releaseAndCount("a")).intValue());
        assertThrows(BizException.class,()->bind(f,"a","too-many","1003","ACTIVE","a",null));
        f.jdbc.update("UPDATE ad_account_binding SET reusable_at=? WHERE id='x'",Timestamp.from(Instant.now().minusSeconds(30)));
        f.jdbc.update("INSERT INTO delivery_publish_attempt VALUES('a','inflight','UNCERTAIN')");
        f.jdbc.update("INSERT INTO workspace_publish_scope(tenant_id,request_key,scope_json) VALUES('a','inflight','{\"bindingId\":\"x\"}')");
        assertEquals(2,f.tx.<Integer>execute(s->f.bindings.releaseAndCount("a")).intValue());
        f.jdbc.update("UPDATE delivery_publish_attempt SET status='CREATED' WHERE request_key='inflight'");
        assertEquals(1,f.tx.<Integer>execute(s->f.bindings.releaseAndCount("a")).intValue());
        assertEquals("RELEASED",f.bindings.find("a","x").orElseThrow().status());
        assertEquals(0,f.jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim WHERE binding_id='x'",Integer.class));
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void historicalHandoffCannotGrantEitherPartyANewBinding(String mode) throws Exception {
        var f=fixture(mode);
        lifecycleTables(f);
        f.jdbc.update("INSERT INTO sys_user VALUES('successor','ACTIVE')");
        f.jdbc.update("INSERT INTO oauth_account(id,tenant_id,platform,advertiser_id,authorized_by_user_id,grant_id,status) VALUES('x','a','QIANCHUAN','1001','a','old-grant','ACTIVE')");
        bind(f,"a","x","1001","ACTIVE","a","old-grant");
        f.jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES('a','successor','MEMBER','new-member')");
        f.jdbc.update("UPDATE ad_account_binding SET status='HANDOFF_PENDING',handoff_membership_id='new-member' WHERE id='x'");
        for (var actor:List.of("successor","a")) {
            assertThrows(BizException.class,()->f.tx.execute(s->f.bindings.prepareLiveBinding("a","1001",actor,"grant","session")));
        }
        assertEquals("HANDOFF_PENDING",f.bindings.find("a","x").orElseThrow().status());
        assertEquals(1,f.jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim WHERE binding_id='x'",Integer.class));
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void taskSnapshotCannotSurviveMembershipOrBindingVersionChange(String mode) throws Exception {
        var f=fixture(mode);bind(f,"a","x","1001","ACTIVE","a",null);var scope=f.bindings.executionScope("a","x","a");
        f.jdbc.update("UPDATE tenant_member SET permission_version=permission_version+1 WHERE tenant_id='a'");
        assertThrows(BizException.class,()->f.bindings.validate(scope));
        f.jdbc.update("UPDATE tenant_member SET status='REMOVED' WHERE tenant_id='a'");
        assertThrows(BizException.class,()->f.bindings.executionScope("a","x",null));
        assertThrows(BizException.class,()->new WorkspaceAccess(f.jdbc).member("a","a"));
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void walletIdempotencyPartialSettlementAndRefundAreTenantScoped(String mode) throws Exception {
        var f=fixture(mode);var p=f.points;
        f.tx.executeWithoutResult(s->{p.credit("a","payment",new BigDecimal("100"));p.credit("a","payment",new BigDecimal("100"));p.reserve("a","job",null,"a",new BigDecimal("60"));p.reserve("a","job",null,"a",new BigDecimal("60"));});
        assertEquals(0,new BigDecimal("40").compareTo(p.balance("a").available()));
        assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->p.reserve("a","job",null,"a",new BigDecimal("61"))));
        f.tx.executeWithoutResult(s->{p.settle("a","job",new BigDecimal("35"));p.settle("a","job",new BigDecimal("35"));});
        assertEquals(0,new BigDecimal("65").compareTo(p.balance("a").available()));
        f.tx.executeWithoutResult(s->{p.refund("a","job");p.refund("a","job");});
        assertEquals(0,new BigDecimal("100").compareTo(p.balance("a").available()));assertEquals(0,p.balance("a").frozen().signum());
        assertEquals(0,p.balance("b").available().signum());assertTrue(p.ledger("b",1,10).isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void concurrentReservationsCannotOverdrawSharedWallet(String mode) throws Exception {
        var f=fixture(mode);f.tx.executeWithoutResult(s->f.points.credit("a","payment",new BigDecimal("100")));var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var futures=new ArrayList<Future<Boolean>>();for(String key:List.of("x","y"))futures.add(pool.submit(()->{start.await();try{f.tx.executeWithoutResult(s->f.points.reserve("a",key,null,"a",new BigDecimal("70")));return true;}catch(BizException ex){return false;}}));
            start.countDown();int wins=0;for(var future:futures)if(future.get(20,TimeUnit.SECONDS))wins++;
            assertEquals(1,wins);assertEquals(0,new BigDecimal("30").compareTo(f.points.balance("a").available()));
            assertEquals(0,new BigDecimal("70").compareTo(f.points.balance("a").frozen()));
        }
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void simultaneousDeliveriesUseEachPointOnceAndOnlyLeaveTheShortfall(String mode) throws Exception {
        var f=fixture(mode);
        f.tx.executeWithoutResult(s->{
            f.points.credit("a","opening",BigDecimal.valueOf(100));
            for(var task:List.of("one","two"))f.points.registerDelivery("a",task,null,"a",BigDecimal.valueOf(90),null);
        });
        assertEquals(new BigDecimal("100.0000"),f.points.balance("a").available());
        assertEquals(0,f.points.balance("a").frozen().signum());
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var results=new ArrayList<Future<?>>();
            for(var task:List.of("one","two"))results.add(pool.submit(()->{
                start.await();
                return f.tx.execute(s->f.points.settle("a",task,BigDecimal.valueOf(70)));
            }));
            start.countDown();
            for(var result:results)result.get(15,TimeUnit.SECONDS);
        }
        assertEquals(new BigDecimal("-40.0000"),f.points.balance("a").available());
        assertEquals(new BigDecimal("140.0000"),f.points.balance("a").consumed());
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(0,f.jdbc.queryForObject("SELECT SUM(held) FROM point_batch_allocation",BigDecimal.class).signum());
        assertEquals(new BigDecimal("100.0000"),f.jdbc.queryForObject("SELECT SUM(charged) FROM point_batch_allocation",BigDecimal.class));
        f.tx.executeWithoutResult(s->f.points.creditRecharge("a","recharge:payoff",BigDecimal.valueOf(50),"a",null));
        assertEquals(new BigDecimal("10.0000"),f.points.balance("a").available());
        assertEquals(0,f.jdbc.queryForObject("SELECT SUM(open_debt) FROM point_reservation WHERE tenant_id='a'",BigDecimal.class).signum());
    }

    private record Recommendations(Fixture f,WorkflowBudgets budgets,RecommendationMeter meter,
                                   com.fasterxml.jackson.databind.ObjectMapper json) implements AutoCloseable {
        WorkflowBudgets.Budget policy() {
            return budgets.list().stream().filter(b->b.workflow()==WorkflowBudgets.Flow.RECOMMENDATION).findFirst().orElseThrow();
        }
        void authorize(long limit) {
            var policy=policy();
            f.tx.executeWithoutResult(s->budgets.change(policy.workflow(),new WorkflowBudgets.Change(
                    policy.month(),policy.revision(),limit,policy.tariff(),true)));
        }
        RecommendationMeter.Route begin() {return f.tx.execute(s->meter.begin("a","x"));}
        void finish(RecommendationMeter.Route route,String requestId,boolean delivered) {
            var receipt=json.createObjectNode().put("task",route.task());
            if(requestId!=null)receipt.putObject("usage").put("provider","provider").put("model","model")
                    .put("requestId",requestId).put("inputTokens",1000).put("cachedTokens",100).put("outputTokens",100);
            f.tx.executeWithoutResult(s->meter.finish("a",route,receipt,delivered));
        }
        public void close(){com.lynx.ad.common.security.TenantContext.clear();}
    }

    private Recommendations recommendations(String mode) throws Exception {
        var f=fixture(mode);
        bind(f,"a","x","1001","ACTIVE","a",null);
        var dir="db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/";
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource(dir+"V76__point_task_report_metadata.sql"),
                new ClassPathResource(dir+"V99__workflow_point_budget.sql")).execute(f.jdbc.getDataSource());
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var pricing=new WorkspacePricing();
        pricing.setEnabled(true);
        var tariff=new SupplierTariff(json,pricing,"""
                {"version":"test","provider":"provider","model":"model","fxVersion":"fx","cnyPerUnit":1,
                 "input":10,"cached":0,"output":20,"cap":10}
                """);
        var tenant=new TenantId("a");
        var subscriptions=mock(SubscriptionSupport.class);
        when(subscriptions.effective(eq(tenant),any())).thenReturn(Optional.of(activeSubscription(tenant,9900)));
        var charges=new GenerationCharges(pricing,mock(WorkspacePointOrders.class),new WorkspaceFoundation(f.jdbc),
                f.points,f.bindings,f.jdbc,json,subscriptions);
        var budgets=new WorkflowBudgets(f.jdbc,new WorkspaceAccess(f.jdbc),tariff);
        var meter=new RecommendationMeter(budgets,tariff,f.points,charges,f.bindings,f.jdbc,json);
        var owner=com.lynx.ad.common.security.MemberRole.OWNER;
        com.lynx.ad.common.security.TenantContext.set(new com.lynx.ad.common.security.TenantPrincipal(
                new com.lynx.ad.common.domain.Ids.UserId("a"),Optional.of(tenant),Optional.of(owner),com.lynx.ad.common.security.SysRole.USER));
        return new Recommendations(f,budgets,meter,json);
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void recommendationSettlesTrustedReceiptOnceAndLeavesMissingFactsForReview(String mode) throws Exception {
        try(var rec=recommendations(mode)) {
            var f=rec.f;
            f.tx.executeWithoutResult(s->f.points.credit("a","start",BigDecimal.valueOf(100)));
            rec.authorize(50);
            for(int i=0;i<4;i++) {
                var route=rec.begin();
                rec.finish(route,i<2?"same-request":null,i!=2);
                rec.finish(route,i<2?"same-request":null,i!=2);
                assertEquals(List.of("SETTLED","DUPLICATE","UNDELIVERED","REVIEW").get(i),f.jdbc.queryForObject(
                    "SELECT status FROM point_supplier_usage WHERE task_key=?",String.class,route.task()));
            }
            assertEquals(new BigDecimal("3.0000"),f.points.balance("a").consumed());
            assertEquals(new BigDecimal("0.0000"),f.points.balance("a").frozen());
            assertEquals(new BigDecimal("97.0000"),f.points.balance("a").available());
            var batchQuery=new PointBatchQuery(f.jdbc,rec.json);
            var id=f.jdbc.queryForObject("SELECT id FROM point_reservation WHERE status='SETTLED'",String.class);
            var detail=batchQuery.task(new PointTaskReport.Scope("a","a"),id);
            assertEquals("10",detail.quoted());
            assertEquals("0",detail.reserved());
            assertEquals("0",detail.released());
            assertEquals("3",detail.items().getFirst().points());
            // Historical charge data is retained internally but must not reach the customer.
            f.jdbc.update("UPDATE workspace_generation_charge SET rates_json=? WHERE task_key=(SELECT task_key FROM point_reservation WHERE id=?)",
                    """
                    {"requested":{"video_second":20,"image_unit":5,"happywan_points":3200,"narration":10},"rateVersion":"snapshot"}
                    """,id);
            var quoted=batchQuery.task(new PointTaskReport.Scope("a","a"),id);
            assertEquals(java.util.Map.of("video_second",20,"image_unit",5),quoted.requested());
            assertEquals("snapshot",quoted.rateVersion());
            var payload=rec.json.valueToTree(quoted);
            assertEquals("10",payload.path("quoted").asText());
            assertEquals("3",payload.path("charged").asText());
            for (var field:List.of("items","requested","rateVersion")) assertFalse(payload.has(field));
            assertThrows(BizException.class,()->batchQuery.task(new PointTaskReport.Scope("a","b"),id));
        }
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void recommendationsWithOnePointSettleAsDebtAndRechargeRepaysOnce(String mode) throws Exception {
        try(var rec=recommendations(mode)) {
            var f=rec.f;
            f.tx.executeWithoutResult(s->f.points.credit("a","start",BigDecimal.ONE));
            assertThrows(BizException.class,rec::begin); // Wallet balance is not owner consent.
            rec.authorize(50);
            var first=rec.begin();
            var second=rec.begin();
            assertEquals(new BigDecimal("1.0000"),f.points.balance("a").available());
            assertEquals(new BigDecimal("0.0000"),f.points.balance("a").frozen());
            assertEquals(20,rec.policy().held());
            var start=new CountDownLatch(1);
            try(var pool=Executors.newFixedThreadPool(2)) {
                var results=new ArrayList<Future<Void>>();
                for(var route:List.of(first,second))results.add(pool.submit(()->{
                    start.await();
                    rec.finish(route,route.task(),true);
                    return null;
                }));
                start.countDown();
                for(var result:results)result.get(15,TimeUnit.SECONDS);
            }
            assertEquals(6,rec.policy().spent());
            assertEquals(0,rec.policy().held());
            assertEquals(new BigDecimal("6.0000"),f.points.balance("a").consumed());
            assertEquals(new BigDecimal("-5.0000"),f.points.balance("a").available());
            assertEquals(2,f.jdbc.queryForObject("SELECT COUNT(*) FROM point_reservation WHERE status='SETTLED' AND open_debt>0",Integer.class));
            var id=f.jdbc.queryForObject("SELECT id FROM point_reservation WHERE task_key=?",String.class,first.task());
            var detail=new PointBatchQuery(f.jdbc,rec.json).task(new PointTaskReport.Scope("a","a"),id);
            assertEquals("3",detail.items().getFirst().points());
            for(int i=0;i<2;i++)f.tx.executeWithoutResult(s->f.points.creditRecharge("a","recharge:part",BigDecimal.valueOf(2),"a",null));
            assertEquals(new BigDecimal("-3.0000"),f.points.balance("a").available());
            f.tx.executeWithoutResult(s->f.points.creditRecharge("a","recharge:rest",BigDecimal.valueOf(3),"a",null));
            assertEquals(0,f.points.balance("a").available().signum());
            assertThrows(BizException.class,rec::begin);
            assertEquals(0,f.jdbc.queryForObject("SELECT COUNT(*) FROM point_reservation WHERE open_debt>0",Integer.class));
            f.tx.executeWithoutResult(s->f.points.creditRecharge("a","recharge:new",BigDecimal.TEN,"a",null));
            rec.finish(rec.begin(),"new",true);
            assertEquals(new BigDecimal("7.0000"),f.points.balance("a").available());
            var repaid=new PointBatchQuery(f.jdbc,rec.json).task(new PointTaskReport.Scope("a","a"),id);
            assertEquals("0",repaid.debt());
            assertTrue(repaid.batches().stream().anyMatch(PointBatchQuery.Split::repayment));
            assertEquals("3",repaid.charged());
        }
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void outstandingRecommendationKeepsOldNoDebtAgreement(String mode) throws Exception {
        try(var rec=recommendations(mode)) {
            var f=rec.f;
            f.tx.executeWithoutResult(s->f.points.credit("a","start",BigDecimal.TEN));
            rec.authorize(50);
            var route=rec.begin();
            f.jdbc.update("UPDATE point_reservation SET admission_key='postpaid:direct' WHERE task_key=?",route.task());
            f.jdbc.update("UPDATE point_workflow_consent SET tariff='prior-contract' WHERE tenant_id='a'");
            assertThrows(BizException.class,rec::begin);
            f.tx.executeWithoutResult(s->f.points.reserve("a","historical","x","a",BigDecimal.valueOf(9)));
            rec.finish(route,"old-request",true);
            assertEquals(new BigDecimal("0.0000"),f.points.balance("a").available());
            assertEquals(new BigDecimal("9.0000"),f.points.balance("a").frozen());
            assertEquals(1,rec.policy().spent());
            f.tx.executeWithoutResult(s->f.points.settle("a","historical",BigDecimal.valueOf(4)));
            rec.authorize(50);
            assertEquals(1,rec.policy().spent());
            assertEquals(new BigDecimal("5.0000"),f.points.balance("a").available());
        }
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void recommendationCanUseLastPartOfMonthlyBudgetButCannotExceedIt(String mode) throws Exception {
        try(var rec=recommendations(mode)) {
            var f=rec.f;
            f.tx.executeWithoutResult(s->f.points.credit("a","start",BigDecimal.TEN));
            rec.authorize(2);
            var route=rec.begin();
            assertEquals(2,rec.policy().held());
            assertThrows(BizException.class,rec::begin);
            rec.finish(route,"request",true);
            assertEquals(2,rec.policy().spent());
            assertEquals(new BigDecimal("8.0000"),f.points.balance("a").available());
            assertThrows(BizException.class,rec::begin);
        }
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void remakeAndMonitoringShareBalanceButNotAnAdmissionOrACharge(String mode) throws Exception {
        var f=fixture(mode);
        bind(f,"a","x","1001","ACTIVE","a",null);
        var pricing=new WorkspacePricing();
        pricing.setEnabled(true);
        String remake=WorkspacePricing.REMAKE_720P_SECOND, video=WorkspacePricing.VIDEO_SECOND;
        pricing.getGenerationPoints().put(remake,2L);
        pricing.getGenerationPoints().put(video,3L);
        var subscriptions=mock(SubscriptionSupport.class);
        var tenant=new TenantId("a");
        when(subscriptions.effective(eq(tenant),any())).thenReturn(Optional.of(activeSubscription(tenant,9900)));
        var charges=new GenerationCharges(pricing,mock(WorkspacePointOrders.class),new WorkspaceFoundation(f.jdbc),
                f.points,f.bindings,f.jdbc,new com.fasterxml.jackson.databind.ObjectMapper(),subscriptions);
        String admission="postpaid:remake:first", monitor="optimization:one";
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/V99__workflow_point_budget.sql"))
                .execute(f.jdbc.getDataSource());
        var access=mock(WorkspaceAccess.class);
        when(access.require(com.lynx.ad.common.security.MemberRole.OWNER)).thenReturn(new WorkspaceAccess(f.jdbc).member("a","a"));
        var budgets=new WorkflowBudgets(f.jdbc,access,new SupplierTariff(new com.fasterxml.jackson.databind.ObjectMapper(),pricing,""));
        org.springframework.test.util.ReflectionTestUtils.setField(charges,"budgets",budgets);
        f.tx.executeWithoutResult(s->f.points.credit("a","start",BigDecimal.valueOf(1)));
        assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->charges.beginDelivery("a",monitor,"x","a",Map.of(video,30))));
        assertEquals(0,f.points.balance("a").frozen().signum());
        var policy=budgets.list().stream().filter(b->b.workflow()==WorkflowBudgets.Flow.MONITORING).findFirst().orElseThrow();
        f.tx.executeWithoutResult(s->budgets.change(policy.workflow(),new WorkflowBudgets.Change(
                policy.month(),policy.revision(),500,policy.tariff(),true)));
        f.tx.executeWithoutResult(s->{
            charges.admitPlanning("a",admission,"x","a");
            charges.beginDelivery("a",monitor,"x","a",Map.of(video,30));
            charges.beginDelivery("a","remake:failed","x","a",Map.of(remake,60));
            charges.finish("a","remake:failed",Map.of());
            charges.beginRemakeContinuation("a","remake:failed","remake-continuation:r","x","a",60,15,0,BigDecimal.valueOf(30));
        });
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(1,f.points.ledger("a",1,10).size());
        assertNull(charges.receipt("a",monitor));
        assertEquals(0,charges.receipt("a","remake:failed").points().signum());
        for(int retry=0;retry<2;retry++) f.tx.executeWithoutResult(s->
                charges.finishMeasured("a",monitor,new GenerationCharges.MeasuredUsage(Map.of(video,20),List.of())));
        var receipt=charges.receipt("a",monitor);
        assertEquals(20,receipt.videoSeconds());
        assertEquals(0,new BigDecimal("3").compareTo(new BigDecimal(receipt.pointsPerSecond())));
        assertEquals(0,new BigDecimal("60").compareTo(receipt.points()));
        assertNull(charges.receipt("b",monitor));
        assertEquals(new BigDecimal("-59.0000"),f.points.balance("a").available());

        assertThrows(BizException.class,()->f.tx.executeWithoutResult(s->charges.beginDelivery("a","optimization:two","x","a",Map.of(video,41))));
        f.tx.executeWithoutResult(s->{
            charges.holdAdmittedPlanned("a","remake:first","x","a",Map.of(remake,45),admission);
            charges.validate("a","remake:first");
            charges.finishMeasured("a","remake:first",new GenerationCharges.MeasuredUsage(Map.of(remake,21),List.of()));
            charges.finishMeasured("a","remake-continuation:r",new GenerationCharges.MeasuredUsage(Map.of(remake,10),List.of()));
        });
        assertEquals(new BigDecimal("-121.0000"),f.points.balance("a").available());
        f.tx.executeWithoutResult(s->f.points.creditRecharge("a","recharge:clear",BigDecimal.valueOf(122),"a",null));
        assertEquals(new BigDecimal("1.0000"),f.points.balance("a").available());
        assertEquals(0,f.points.balance("a").frozen().signum());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void paidMediaCostIsPostedOnceFromPinnedDelivery(String mode) throws Exception {
        var f=fixture(mode);
        bind(f,"a","x","1001","ACTIVE","a",null);
        var pricing=new WorkspacePricing();
        pricing.setEnabled(true);
        var subscriptions=mock(SubscriptionSupport.class);
        var tenant=new TenantId("a");
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        when(subscriptions.effective(eq(tenant),any())).thenReturn(Optional.of(activeSubscription(tenant,9900)));
        var charges=new GenerationCharges(pricing,mock(WorkspacePointOrders.class),new WorkspaceFoundation(f.jdbc),
                f.points,f.bindings,f.jdbc,json,subscriptions);
        f.tx.executeWithoutResult(s->f.points.credit("a","first-credit",BigDecimal.valueOf(10000)));
        var video=new com.lynx.ad.modules.delivery.domain.model.CreationState.Material();
        video.id="one";
        video.type="VIDEO";
        com.lynx.ad.modules.delivery.application.MaterialPointUsage.readVideoDuration(video,json.readTree("""
                {"detail":{"speech_usage":[{"request_id":"tts","model":"qwen-audio-3.0-tts-plus","characters":400}],"happywan_clips":[
                  {"task_id":"first","model":"happywan-prime","resolution":720,"input_seconds":"0","output_seconds":"10.001"},
                  {"task_id":"last","model":"happywan-prime","resolution":720,"input_seconds":"0","output_seconds":"10.001"}]}}
                """));
        for(String task:List.of("addition:test","regenerate:test","planned:test")) {
            f.tx.executeWithoutResult(s->{
                var scope=task.startsWith("planned:")?Map.of("happywan_points",2835,"narration",21)
                        :com.lynx.ad.modules.delivery.application.MaterialPointUsage.reserve("VIDEO",1);
                assertTrue(charges.beginDelivery("a",task,"x","a",scope));
                var quote=charges.quote("a",task);
                var delivered=com.lynx.ad.modules.delivery.application.MaterialPointUsage.meter(quote,List.of(video,video));
                assertEquals(Map.of("happywan_points",2701,"narration",14),delivered.verified());
                charges.finishMeasured("a",task,delivered);
                charges.finishMeasured("a",task,delivered);
                assertEquals(2715,charges.receipt("a",task).points().intValueExact());
            });
        }
        assertEquals(8145,f.points.balance("a").consumed().intValueExact());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void positiveBalanceAdmitsEntireBatchAndOnlyActualDeliveryCreatesDebt(String mode) throws Exception {
        var f=fixture(mode);
        bind(f,"a","x","1001","ACTIVE","a",null);
        var pricing=new WorkspacePricing();
        pricing.setEnabled(true);
        pricing.getGenerationPoints().put(WorkspacePricing.VIDEO_SECOND,2L);
        pricing.getGenerationPoints().put(WorkspacePricing.IMAGE_UNIT,1L);
        var subscriptions=mock(SubscriptionSupport.class);
        var tenant=new TenantId("a");
        when(subscriptions.effective(eq(tenant),any())).thenReturn(Optional.of(activeSubscription(tenant,9900)));
        var charges=new GenerationCharges(pricing,mock(WorkspacePointOrders.class),new WorkspaceFoundation(f.jdbc),
                f.points,f.bindings,f.jdbc,new com.fasterxml.jackson.databind.ObjectMapper(),subscriptions);
        var scope=Map.of(WorkspacePricing.VIDEO_SECOND,4*22,WorkspacePricing.IMAGE_UNIT,4*12);
        f.tx.executeWithoutResult(s->f.points.credit("a","first-credit",BigDecimal.ONE));
        f.tx.executeWithoutResult(s->{
            charges.beginDelivery("a","unfunded","x","a",scope);
            charges.finish("a","unfunded",Map.of());
        });
        f.tx.executeWithoutResult(s->{
            charges.admitPlanning("a","postpaid:first","x","a");
            charges.admitPlanning("a","postpaid:queued","x","a");
            assertTrue(charges.holdAdmittedPlanned("a","batch","x","a",scope,"postpaid:first"));
            charges.validate("a","batch");
            assertTrue(charges.beginDelivery("a","failed","x","a",Map.of("title",1)));
            charges.finish("a","failed",Map.of());
        });
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(new BigDecimal("1.0000"),f.points.balance("a").available());

        var delivered=new GenerationCharges.MeasuredUsage(
                Map.of(WorkspacePricing.VIDEO_SECOND,4*22,WorkspacePricing.IMAGE_UNIT,4*5),List.of());
        assertFalse(charges.settledImagePlan("a","batch","x","a",26));
        f.tx.executeWithoutResult(s->{
            charges.finishMeasured("a","batch",delivered);
            charges.finishMeasured("a","batch",delivered);
        });
        assertTrue(charges.settledImagePlan("a","batch","x","a",26));
        assertFalse(charges.settledImagePlan("a","batch","x","a",49));
        assertFalse(charges.settledImagePlan("a","batch","other","a",26));
        assertFalse(charges.settledImagePlan("a","batch","x","other",26));
        assertFalse(charges.settledImagePlan("a","failed","x","a",1));
        assertEquals(new BigDecimal("-195.0000"),f.points.balance("a").available());
        assertEquals(new BigDecimal("196.0000"),f.points.balance("a").consumed());
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertThrows(BizException.class,()->f.tx.execute(s->charges.beginDelivery("a","next","x","a",scope)));
        f.tx.executeWithoutResult(s->{
            charges.holdAdmittedPlanned("a","queued","x","a",scope,"postpaid:queued");
            charges.finish("a","queued",Map.of());
        });
        assertEquals(new BigDecimal("-195.0000"),f.points.balance("a").available());

    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void museDeliveryNeverExceedsConfirmedCap(String mode) throws Exception {
        var f=fixture(mode);
        bind(f,"a","x","1001","ACTIVE","a",null);
        var pricing=new WorkspacePricing();
        pricing.setEnabled(true);
        pricing.getGenerationPoints().put(WorkspacePricing.VIDEO_SECOND,2L);
        pricing.getGenerationPoints().put(WorkspacePricing.IMAGE_UNIT,1L);
        var subscriptions=mock(SubscriptionSupport.class);
        var tenant=new TenantId("a");
        when(subscriptions.effective(eq(tenant),any())).thenReturn(Optional.of(activeSubscription(tenant,9900)));
        var charges=new GenerationCharges(pricing,mock(WorkspacePointOrders.class),new WorkspaceFoundation(f.jdbc),
                f.points,f.bindings,f.jdbc,new com.fasterxml.jackson.databind.ObjectMapper(),subscriptions);
        f.tx.executeWithoutResult(s->{
            f.points.credit("a","first-credit",new BigDecimal("100"));
            assertTrue(charges.hold("a","muse-v3","x","a",Map.of(WorkspacePricing.VIDEO_SECOND,30,WorkspacePricing.IMAGE_UNIT,1)));
        });
        var delivered=new GenerationCharges.MeasuredUsage(Map.of(WorkspacePricing.VIDEO_SECOND,65,WorkspacePricing.IMAGE_UNIT,5),List.of());
        f.tx.executeWithoutResult(s->{
            charges.finishMeasured("a","muse-v3",delivered);
            charges.finishMeasured("a","muse-v3",delivered);
        });
        assertEquals(0,new BigDecimal("61").compareTo(f.points.balance("a").consumed()));
        assertEquals(0,new BigDecimal("39").compareTo(f.points.balance("a").available()));
        assertEquals(0,f.points.balance("a").frozen().signum());
        f.tx.executeWithoutResult(s->{
            charges.hold("a","another","x","a",Map.of(WorkspacePricing.VIDEO_SECOND,20));
            charges.finish("a","another",Map.of());
        });
        f.tx.executeWithoutResult(s->f.points.credit("a","recharge",new BigDecimal("50")));
        assertEquals(0,new BigDecimal("89").compareTo(f.points.balance("a").available()));
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void generationUsesTheOriginalRateAndOnlyChargesDeliveredMaterials(String mode) throws Exception {
        var f=fixture(mode);
        bind(f,"a","x","1001","ACTIVE","a",null);
        var pricing=new WorkspacePricing();
        pricing.setEnabled(true);
        var subscriptions = mock(SubscriptionSupport.class);
        var tenant = new TenantId("a");
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.empty());
        var charges=new GenerationCharges(pricing,mock(WorkspacePointOrders.class),new WorkspaceFoundation(f.jdbc),f.points,
                f.bindings,f.jdbc,new com.fasterxml.jackson.databind.ObjectMapper(),subscriptions);
        f.tx.executeWithoutResult(s -> f.points.credit("a","test-credit",new BigDecimal("600")));
        assertFalse(charges.access("a").enabled());
        assertThrows(BizException.class, () -> f.tx.executeWithoutResult(s ->
                charges.hold("a","trial-generation","x","a",Map.of("video",1))));
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.of(activeSubscription(tenant, 9900)));
        assertEquals(GenerationCharges.BalanceStatus.SUFFICIENT, charges.access("a").balanceStatus());
        assertThrows(BizException.class, () -> charges.validate("a","unreserved"));
        f.tx.executeWithoutResult(s -> {
            assertTrue(charges.hold("a","generation","x","a",Map.of("video",2,"image",1)));
            charges.validate("a","generation");
        });
        assertEquals(GenerationCharges.BalanceStatus.SUFFICIENT, charges.access("a").balanceStatus());
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(new BigDecimal("600.0000"),f.points.balance("a").available());
        pricing.getGenerationPoints().put("video",900L);
        f.tx.executeWithoutResult(s -> {
            assertTrue(charges.hold("a","generation","x","a",Map.of("video",2,"image",1)));
            charges.finish("a","generation",Map.of("video",1));
            charges.finish("a","generation",Map.of("video",1));
        });
        assertEquals(0,new BigDecimal("240").compareTo(f.points.balance("a").consumed()));
        assertEquals(0,new BigDecimal("360").compareTo(f.points.balance("a").available()));
        assertEquals(0,f.points.balance("a").frozen().signum());
        assertEquals(0,f.points.balance("b").consumed().signum());
        f.tx.executeWithoutResult(s -> {
            charges.hold("a","retry","x","a",Map.of("image",1));
            charges.finish("a","retry",Map.of());
        });
        assertEquals(0,new BigDecimal("360").compareTo(f.points.balance("a").available()));

        String remakeUnit = WorkspacePricing.REMAKE_1080P_SECOND;
        f.tx.executeWithoutResult(s->{
            charges.hold("a","remake-long","x","a",Map.of(remakeUnit,16));
            charges.finish("a","remake-long",Map.of());
        });
        f.tx.executeWithoutResult(s -> charges.hold("a", "remake", "x", "a", Map.of(remakeUnit, 5)));
        assertEquals(new BigDecimal("300"), charges.quote("a", "remake").total());
        assertEquals(0, f.points.balance("a").frozen().signum());
        pricing.getGenerationPoints().put(remakeUnit, 50L);
        // A confirmed delivery whose usage is unknown must not settle its original estimate.
        f.tx.executeWithoutResult(s -> charges.finishMeasured("a", "remake", new GenerationCharges.MeasuredUsage(
                Map.of(),List.of(new GenerationCharges.UsageProbe(remakeUnit,null)))));
        assertEquals("HELD",f.jdbc.queryForObject("SELECT status FROM point_reservation WHERE tenant_id=? AND task_key=?",
                String.class,"a","remake"));
        assertEquals(0,new BigDecimal("240").compareTo(f.points.balance("a").consumed()));
        var actualRemake = new GenerationCharges.MeasuredUsage(Map.of(remakeUnit,4),List.of());
        f.tx.executeWithoutResult(s -> {
            charges.finishMeasured("a", "remake",actualRemake);
            charges.finishMeasured("a", "remake",actualRemake);
        });
        assertEquals(0, new BigDecimal("480").compareTo(f.points.balance("a").consumed()));
        assertEquals(0, new BigDecimal("120").compareTo(f.points.balance("a").available()));
        assertEquals(0, f.points.balance("a").frozen().signum());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void migrationShortensOnlyActiveStandardTrials(String mode) {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:trial_" + UUID.randomUUID() + ";MODE=" + mode
                + ";DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE billing_trial(tenant_id VARCHAR(36) PRIMARY KEY, started_at TIMESTAMP, expires_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE platform_package_adjustment(tenant_id VARCHAR(36), grant_type VARCHAR(24), after_end TIMESTAMP)");
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant start = now.minus(Duration.ofDays(1));
        Instant previousExpiry = start.plus(Duration.ofDays(7));
        Instant expiredStart = now.minus(Duration.ofDays(8));
        for (String tenant : List.of("standard", "admin", "expired", "custom")) {
            Instant trialStart = tenant.equals("expired") ? expiredStart : start;
            int trialDays = tenant.equals("custom") ? 10 : 7;
            jdbc.update("INSERT INTO billing_trial VALUES(?,?,?)", tenant, Timestamp.from(trialStart),
                    Timestamp.from(trialStart.plus(Duration.ofDays(trialDays))));
        }
        jdbc.update("INSERT INTO platform_package_adjustment VALUES('admin','TRIAL',?)", Timestamp.from(previousExpiry));
        String path = "db/" + (mode.equals("MySQL") ? "migration-mysql" : "migration")
                + "/V58__standard_trial_three_days.sql";
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new ClassPathResource(path)).execute(ds);
        var expiries = jdbc.query("SELECT tenant_id, expires_at FROM billing_trial", rs -> {
            Map<String, Instant> result = new HashMap<>();
            while (rs.next()) result.put(rs.getString(1), rs.getTimestamp(2).toInstant());
            return result;
        });
        assertEquals(Map.of("standard", start.plus(Duration.ofDays(3)), "admin", previousExpiry,
                "expired", now.minus(Duration.ofDays(1)), "custom", start.plus(Duration.ofDays(10))), expiries);
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void subscriptionPointsDifferByPlanAndAreGrantedOncePerPeriod(String mode) throws Exception {
        var f = fixture(mode);
        var pricing = new WorkspacePricing();
        pricing.setEnabled(true);
        var subscriptions = mock(SubscriptionSupport.class);
        var grants = new WorkspacePointOrders(pricing, null, new WorkspaceFoundation(f.jdbc), null, f.points,
                f.jdbc, subscriptions);
        var tenant = new TenantId("a");
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.empty());
        f.tx.executeWithoutResult(s -> grants.ensureCurrentGrant("a"));
        assertEquals(0, f.points.balance("a").available().signum());
        for (var entry : Map.of(PlanCode.BASIC, 2000, PlanCode.PROFESSIONAL, 3000, PlanCode.FLAGSHIP, 5000)
                .entrySet().stream().sorted(Map.Entry.comparingByValue()).toList()) {
            when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.of(new Subscription(tenant,
                    entry.getKey(), SubStatus.ACTIVE, now.minusSeconds(60), now.plusSeconds(3600),
                    false, "WECHAT", 9900, null, now)));
            f.tx.executeWithoutResult(s -> grants.ensureCurrentGrant("a"));
            f.tx.executeWithoutResult(s -> grants.ensureCurrentGrant("a"));
            assertEquals(entry.getValue().intValue(), f.points.balance("a").available().intValueExact());
        }
    }

    private Subscription activeSubscription(TenantId tenant, int paidFen) {
        Instant now = Instant.now();
        return new Subscription(tenant, PlanCode.BASIC, SubStatus.ACTIVE, now.minusSeconds(3600),
                now.plusSeconds(3600), false, "WECHAT", paidFen, null, now);
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void pointHistoryPreservesChildAttributionAndDistinguishesAvailableFromConsumed(String mode) throws Exception {
        var f = fixture(mode);
        f.jdbc.execute("ALTER TABLE sys_user ADD phone VARCHAR(20)");
        f.jdbc.execute("CREATE TABLE user_profile(user_id VARCHAR(36) PRIMARY KEY, nickname VARCHAR(64))");
        f.jdbc.update("INSERT INTO sys_user(id,status,phone) VALUES('child','ACTIVE','13900001234')");
        f.jdbc.update("INSERT INTO user_profile VALUES('child','素材运营')");
        bind(f, "a", "child-ad", "1001", "ACTIVE", "a", null);
        f.jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,status,membership_id) VALUES('a','child','OPERATOR','ACTIVE','child-member')");
        // Reconstruct the original ledger context without giving the retired operator a new binding.
        assertThrows(BizException.class, () -> bind(f, "a", "other-ad", "1002", "ACTIVE", "child", null));
        f.jdbc.update("UPDATE ad_account_binding SET bound_user_id='child' WHERE id='child-ad'");
        f.jdbc.update("UPDATE ad_account_claim SET bound_user_id='child' WHERE binding_id='child-ad'");
        var historicalBindings = mock(AccountBindingRegistry.class);
        when(historicalBindings.executionScope("a","child-ad","child")).thenReturn(
                new AccountBindingRegistry.ExecutionScope("a","child-ad",1,"child","child-member",1));
        var pricing = new WorkspacePricing();
        pricing.setEnabled(true);
        var subscriptions = mock(SubscriptionSupport.class);
        var tenant = new TenantId("a");
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.of(activeSubscription(tenant, 9900)));
        var generation = new GenerationCharges(pricing, mock(WorkspacePointOrders.class), new WorkspaceFoundation(f.jdbc),
                f.points, historicalBindings, f.jdbc, new com.fasterxml.jackson.databind.ObjectMapper(), subscriptions);
        f.tx.executeWithoutResult(s -> {
            f.points.credit("a", "recharge:order-a", new BigDecimal("1000"), "a");
            f.points.credit("a", "subscription:interval:PROFESSIONAL", new BigDecimal("100"));
            generation.hold("a", "remake:task-a", "child-ad", "child", Map.of(WorkspacePricing.REMAKE_1080P_SECOND, 4));
            generation.finish("a", "remake:task-a", Map.of(WorkspacePricing.REMAKE_1080P_SECOND, 3));
            f.points.refund("a", "remake:task-a");
            f.points.credit("b", "recharge:order-b", new BigDecimal("2000"), "b");
        });
        f.jdbc.update("UPDATE tenant_member SET status='REMOVED' WHERE user_id='child'");
        var ledger = new PointLedgerService(f.jdbc, new com.fasterxml.jackson.databind.ObjectMapper());
        var auth = mock(AdminAuthService.class);
        var audit = mock(AdminAccountStore.class);
        var recharge = mock(WorkspacePointOrders.class);
        var admin = new AdminPointService(auth, audit, f.jdbc, new WorkspaceFoundation(f.jdbc), recharge, f.points,
                ledger, new com.fasterxml.jackson.databind.ObjectMapper());
        var page = admin.history("a", "a", null, null, 1);
        assertEquals(4, page.records().size());
        assertEquals(List.of("a", "child"), page.accounts().stream().map(PointLedgerService.Account::userId).toList());
        var charges = ledger.history("a", "child", PointLedgerService.Kind.SETTLE, 1).records();
        assertEquals(1, charges.size());
        var expense = charges.getFirst();
        assertEquals(new PointLedgerService.Account("child", "素材运营", "1234", "OPERATOR"), expense.account());
        assertEquals("180.0000", expense.amount());
        assertEquals("-180.0000", expense.availableChange());
        assertEquals("remake:task-a", expense.reference());
        assertEquals("1001", expense.advertiserId());
        assertEquals(List.of(new GenerationCharges.SettledItem(WorkspacePricing.REMAKE_1080P_SECOND, 3, "60", "180")), expense.items());
        var access = mock(WorkspaceAccess.class);
        when(access.require(MemberRole.OWNER))
                .thenReturn(new WorkspaceAccess.Membership("m", "a", "a", MemberRole.OWNER, 1));
        var controller = new WorkspaceController(null, access, null, null, ledger);
        var history = controller.pointHistory("child", PointLedgerService.Kind.SETTLE, 1, null, null).data();
        var publicRow = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()
                .valueToTree(history.records().getFirst());
        assertEquals(expense.amount(), publicRow.path("amount").asText());
        assertEquals(expense.reference(), publicRow.path("reference").asText());
        assertFalse(publicRow.has("items"));
        assertEquals("0.0000", ledger.netConsumptionByAccount("a").get("child"));
        assertTrue(ledger.netConsumptionByAccount("b").isEmpty());
        f.jdbc.update("UPDATE point_ledger SET created_at=? WHERE tenant_id='a' AND event_type='SETTLE'",
                java.sql.Timestamp.from(Instant.parse("2026-11-18T16:00:00Z")));
        f.jdbc.update("UPDATE point_ledger SET created_at=? WHERE tenant_id='a' AND event_type='REFUND'",
                java.sql.Timestamp.from(Instant.parse("2026-11-19T16:00:00Z")));
        var november19 = java.time.LocalDate.of(2026, 11, 19);
        var day = ledger.history("a", "child", PointLedgerService.Kind.SETTLE, 1, november19, november19);
        assertEquals(1, day.records().size());
        assertEquals("180.0000", day.netConsumed());
        assertEquals("-180.0000",
                ledger.history("a", "child", null, 1, november19.plusDays(1), november19.plusDays(1)).netConsumed());
        var receipt = ledger.history("a", null, PointLedgerService.Kind.RECHARGE, 1).records().getFirst();
        assertEquals("order-a", receipt.reference());
        assertEquals("OWNER", receipt.account().role());
        assertEquals("1000.0000", receipt.availableChange());
        assertEquals(f.points.balance("a").available(), page.records().stream()
                .map(item -> new BigDecimal(item.availableChange())).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertTrue(ledger.history("a", "b", null, 1).records().isEmpty());
        assertThrows(BizException.class, () -> admin.history("a", "b", null, null, 1));
        verifyNoInteractions(audit, recharge);

        f.jdbc.update("UPDATE sys_user SET status='DELETED' WHERE id='child'");
        var historical = ledger.history("a", "child", PointLedgerService.Kind.SETTLE, 1).records().getFirst().account();
        assertEquals(new PointLedgerService.Account("child", null, null, "OPERATOR"), historical);
        f.tx.executeWithoutResult(s -> {
            for (int index = 0; index < 20; index++) f.points.credit("a", "additional:" + index, BigDecimal.ONE);
        });
        assertTrue(ledger.history("a", null, null, 1).hasMore());
        assertEquals(4, ledger.history("a", null, null, 2).records().size());
        assertFalse(ledger.history("a", null, null, 2).hasMore());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void personalGenerationRechargeAndAdminDeductionUseTheSameLockedWallet(String mode) throws Exception {
        var f = fixture(mode);
        bind(f, "a", "video-one", "1001", "ACTIVE", "a", null);
        bind(f, "a", "video-two", "1002", "ACTIVE", "a", null);
        var tenant = new TenantId("a");
        var foundation = new WorkspaceFoundation(f.jdbc);
        var pricing = new WorkspacePricing();
        pricing.setEnabled(true);
        pricing.setPeriodPoints(Map.of());
        var subscriptions = mock(SubscriptionSupport.class);
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.of(activeSubscription(tenant, 9900)));
        var orders = mock(OrderRepository.class);
        var access = mock(WorkspaceAccess.class);
        var owner = com.lynx.ad.common.security.MemberRole.OWNER;
        when(access.require(owner)).thenReturn(new WorkspaceAccess.Membership("owner", "a", "a", owner, 1));
        var recharge = new WorkspacePointOrders(pricing, access, foundation, orders, f.points, f.jdbc, subscriptions);
        var order = org.mockito.ArgumentCaptor.forClass(BillingOrder.class);
        when(orders.findById(eq(tenant), anyString())).thenReturn(Optional.empty());
        f.tx.execute(s -> recharge.create("TOPUP_120_V41", "combined-recharge"));
        verify(orders).save(order.capture());
        order.getValue().markPaid(Instant.now());
        var auth = mock(AdminAuthService.class);
        when(auth.require()).thenReturn(new AdminAccountStore.Account("admin", "operator", "平台管理员", "ACTIVE", null, null, false));
        var audit = mock(AdminAccountStore.class);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var admin = new AdminPointService(auth, audit, f.jdbc, foundation, recharge, f.points, new PointLedgerService(f.jdbc, new com.fasterxml.jackson.databind.ObjectMapper()), json);
        var charges = new GenerationCharges(pricing, recharge, foundation, f.points, f.bindings, f.jdbc, json, subscriptions);
        f.tx.execute(s -> f.points.credit("a", "initial", new BigDecimal("400")));
        f.tx.execute(s -> charges.hold("a", "video-task-one", "video-one", "a", Map.of("video", 1)));
        f.tx.execute(s -> charges.hold("a", "video-task-two", "video-two", "a", Map.of("video", 1)));
        f.tx.executeWithoutResult(s -> charges.finish("a","video-task-two",Map.of()));
        var balance = f.tx.execute(s -> admin.balance("a", "a"));
        var deduct = new AdminPointService.Change(UUID.randomUUID(), "a", AdminPointService.Direction.DEDUCT,
                new BigDecimal("100"), balance.version(), "测试扣减");
        var latch = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var credit = pool.submit(() -> {
                latch.await();
                f.tx.executeWithoutResult(s -> recharge.settle(order.getValue()));
                return true;
            });
            var adjustment = pool.submit(() -> {
                latch.await();
                try { f.tx.execute(s -> admin.adjust("a", deduct)); return true; }
                catch (BizException conflict) { assertEquals(409, conflict.code()); return false; }
            });
            latch.countDown();
            assertTrue(credit.get(15, TimeUnit.SECONDS));
            if (!adjustment.get(15, TimeUnit.SECONDS)) {
                var current = f.tx.execute(s -> admin.balance("a", "a"));
                f.tx.execute(s -> admin.adjust("a", new AdminPointService.Change(UUID.randomUUID(), "a", deduct.direction(),
                        deduct.amount(), current.version(), deduct.reason())));
            }
        }
        f.tx.executeWithoutResult(s -> {
            recharge.settle(order.getValue());
            charges.finishMeasured("a", "video-task-one",new GenerationCharges.MeasuredUsage(Map.of("video",1),List.of()));
        });
        var personal = f.tx.execute(s -> admin.balance("a", "a"));
        assertEquals(new BigDecimal("9660.0000"), personal.available());
        assertEquals(new BigDecimal("240.0000"), personal.consumed());
        assertEquals(0, personal.frozen().signum());
        assertEquals(0, f.points.balance("b").available().signum());
        assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE tenant_id='a' AND event_key=?", Integer.class,
                "recharge:" + order.getValue().id()));
        verify(audit, times(1)).audit(any(AdminAccountStore.Account.class), eq("POINT_ADJUST"), eq("SUCCESS"), eq("a"), eq("a"), anyString());
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void rechargeUsesPurchasedPointsAndOnlyCreditsAValidCallbackOnce(String mode) throws Exception {
        var f=fixture(mode);
        var tenant=new TenantId("a");
        var foundation=new WorkspaceFoundation(f.jdbc);
        var access=mock(WorkspaceAccess.class);
        var role=com.lynx.ad.common.security.MemberRole.OWNER;
        when(access.require(role)).thenReturn(new WorkspaceAccess.Membership("member","a","a",role,1));
        var pricing=spy(new WorkspacePricing());
        pricing.setEnabled(true);
        var orders=mock(OrderRepository.class);
        var payments=mock(PaymentRepository.class);
        var subscriptions=mock(SubscriptionSupport.class);
        var recharge=new WorkspacePointOrders(pricing,access,foundation,orders,f.points,f.jdbc,subscriptions);
        var orderState=new java.util.concurrent.atomic.AtomicReference<BillingOrder>();
        when(orders.findById(eq(tenant),anyString())).thenAnswer(call -> Optional.ofNullable(orderState.get()));
        when(orders.findByIdForUpdate(eq(tenant),anyString())).thenAnswer(call -> Optional.ofNullable(orderState.get()));
        doAnswer(call -> { orderState.set(call.getArgument(0)); return null; }).when(orders).save(any());
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.empty());
        assertTrue(recharge.options().isEmpty());
        assertEquals(WorkspacePointOrders.RechargeAvailability.PAID_SUBSCRIPTION_REQUIRED, recharge.catalog().availability());
        assertEquals(pricing.options(), recharge.catalog().options());
        assertEquals(pricing.rechargeQuote(12_000), recharge.quote(12_000));
        assertThrows(BizException.class, () -> f.tx.execute(s -> recharge.create("TOPUP_120_V41","recharge-request")));
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.of(activeSubscription(tenant, 9900)));
        assertEquals(WorkspacePointOrders.RechargeAvailability.AVAILABLE, recharge.catalog().availability());
        Instant now = Instant.now();
        var adminPlan = new Subscription(tenant, PlanCode.PROFESSIONAL, SubStatus.ACTIVE, now.minusSeconds(60),
                now.plusSeconds(3600), false, "ADMIN", 0, null, now);
        when(subscriptions.effective(eq(tenant), any())).thenReturn(Optional.of(adminPlan));
        assertEquals(WorkspacePointOrders.RechargeAvailability.AVAILABLE, recharge.catalog().availability());
        assertEquals(pricing.options(), recharge.options());
        assertEquals(recharge.options(), recharge.catalog().options());
        assertEquals(pricing.rechargeQuote(120_000), recharge.quote(120_000));
        assertThrows(BizException.class, () -> f.tx.execute(s -> recharge.create("fen-9900","legacy-fresh")));
        assertThrows(BizException.class, () -> f.tx.execute(s -> recharge.create("r99","legacy-fresh")));
        var created=f.tx.execute(s -> recharge.create("TOPUP_120_V41","recharge-request"));
        assertNotNull(created);
        assertEquals(PlanCode.PROFESSIONAL.name(), created.planCode());
        var order=orderState.get();
        when(orders.findPendingRecharge(tenant)).thenReturn(Optional.of(order));
        pricing.setEnabled(false);
        var disabledCatalog = recharge.catalog();
        assertEquals(WorkspacePointOrders.RechargeAvailability.DISABLED, disabledCatalog.availability());
        assertTrue(disabledCatalog.options().isEmpty());
        assertEquals(created, disabledCatalog.pending());
        assertThrows(BizException.class, () -> recharge.quote(12_000));
        pricing.setEnabled(true);
        assertEquals(created,f.tx.execute(s -> recharge.create("TOPUP_120_V41","recharge-request")));
        assertEquals(1902,assertThrows(BizException.class,()->f.tx.execute(s->recharge.create("TOPUP_360_V41","recharge-request"))).code());
        var payment=new BillingPayment("wechat-payment",tenant,order.id(),PayChannel.WECHAT,PaymentStatus.CREATED,
                12000,null,null,Instant.now(),null);
        when(payments.findByIdOnly(payment.id())).thenReturn(Optional.of(payment));
        var paymentGateway=mock(PaymentPort.class);
        var checkout=new PaymentCommandService(orders,payments,mock(SubscriptionRepository.class),subscriptions,
                paymentGateway,null,null,null,null,null);
        org.springframework.test.util.ReflectionTestUtils.setField(checkout,"pointOrders",recharge);
        org.springframework.test.util.ReflectionTestUtils.setField(checkout,"foundation",foundation);
        when(paymentGateway.parseAndVerifyNotify(eq("callback"),anyMap()))
                .thenReturn(new PaymentPort.PaymentNotify(payment.id(),true,"wechat-trade",11999));
        assertThrows(BizException.class,() -> f.tx.execute(s -> checkout.wechatNotify("callback",Map.of())));
        assertEquals(0,f.points.balance("a").available().signum());
        Instant paidByChannel=Instant.now().minus(Duration.ofDays(12)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        when(paymentGateway.parseAndVerifyNotify(eq("callback"),anyMap()))
                .thenReturn(new PaymentPort.PaymentNotify(payment.id(),true,"wechat-trade",12000,paidByChannel));
        var zone=java.time.ZoneId.of("Asia/Shanghai");
        var earliest=Instant.now().atZone(zone).plusMonths(12).toInstant();
        f.tx.execute(s -> checkout.wechatNotify("callback",Map.of()));
        var latest=Instant.now().atZone(zone).plusMonths(12).toInstant();
        f.tx.execute(s -> checkout.wechatNotify("callback",Map.of()));
        assertEquals(OrderStatus.PAID,order.status());
        assertEquals(0,new BigDecimal("9600").compareTo(f.points.balance("a").available()));
        var expiry=
                f.jdbc.queryForObject("SELECT expires_at FROM point_batch WHERE tenant_id='a' AND source_key=?",
                        Timestamp.class,"recharge:"+order.id()).toInstant();
        // point_batch.expires_at is TIMESTAMP(3): storage may round up to the next millisecond.
        assertTrue(!expiry.isBefore(earliest.truncatedTo(java.time.temporal.ChronoUnit.MILLIS))
                && expiry.isBefore(latest.plusMillis(1)), () -> "Expiry " + expiry + " outside grant window " + earliest + " – " + latest);
        assertEquals(1,f.points.ledger("a",1,10).size());
        assertEquals(0,f.points.balance("b").available().signum());
    }
}
