package com.lynx.ad.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.persistence.DbVendorFlywayConfig;
import com.lynx.ad.common.persistence.JsonbStringTypeHandler;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.common.security.TenantPrincipal;
import com.lynx.ad.modules.billing.application.PointWalletService;
import com.lynx.ad.modules.dataops.infrastructure.persistence.MetricSnapshotMapper;
import com.lynx.ad.modules.dataops.infrastructure.persistence.MetricSnapshotPo;
import com.lynx.ad.modules.tenant.application.AccountClosurePreviewService;
import com.lynx.ad.modules.tenant.application.AccountClosureService;
import com.lynx.ad.modules.tenant.domain.model.PasswordHasher;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.starter.LynxAdApplication;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(classes = LynxAdApplication.class)
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class MysqlSchemaSmokeIT {

    private static final String LATEST_VERSION = "104";

    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("lynx_ad_app")
            .withUsername("lynx")
            .withPassword("lynx_dev")
            .withCommand(
                    "mysqld",
                    "--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_as_cs");

    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        MYSQL.start();
        REDIS.start();
    }

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MetricSnapshotMapper metricSnapshotMapper;
    @Autowired
    private com.lynx.ad.modules.creative.domain.port.CreativeTaskRepository creativePackages;

    @Autowired
    private PointWalletService points;

    @Autowired
    private AccountClosurePreviewService closurePreview;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired private PasswordHasher closureHashes;
    @Autowired private LynxAdProperties properties;
    @Autowired private com.lynx.ad.common.security.JwtService closureJwt;
    @Autowired private com.lynx.ad.modules.tenant.application.WorkspaceTerminationService workspaceTermination;
    @Autowired private com.lynx.ad.modules.tenant.domain.port.UserRepository closureUsers;
    @Autowired private com.lynx.ad.modules.billing.application.PlanContractService contractService;
    @Autowired private com.lynx.ad.modules.billing.application.PaymentCommandService contractPayments;
    @Autowired private com.lynx.ad.modules.billing.application.PaymentBillQuery paymentBills;
    @Autowired private com.lynx.ad.modules.billing.application.PointTaskReport pointTasks;
    @Autowired private com.lynx.ad.modules.billing.application.PointBatchQuery pointBatches;
    @Autowired private com.lynx.ad.modules.billing.application.BillingExpiryReminders expiryReminders;
    @Autowired private com.lynx.ad.modules.billing.application.FinancialReconciliation reconciliation;
    @Autowired private com.lynx.ad.modules.billing.application.RefundQuoteQuery refundQuotes;
    @Autowired private com.lynx.ad.modules.billing.application.ApprovedOriginalRefunds approvedRefunds;

    @Test
    void financialReconciliationUsesMysqlReadOnlySnapshot() {
        var day=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).minusDays(1);
        var line=new com.lynx.ad.modules.billing.application.FinancialReconciliation.Line(
                com.lynx.ad.modules.billing.application.FinancialReconciliation.Kind.CAPTURE,UUID.randomUUID().toString(),
                "mysql-fixture-"+UUID.randomUUID(),null,null,BigDecimal.valueOf(9900));
        var statement=new com.lynx.ad.modules.billing.application.FinancialReconciliation.Statement(
                com.lynx.ad.modules.billing.domain.model.PayChannel.MOCK,day,"MySQL 模拟对账",true,java.util.List.of(line));
        var report=reconciliation.inspect(statement);
        assertEquals(1,report.captures());
        assertEquals(com.lynx.ad.modules.billing.application.FinancialReconciliation.Issue.CAPTURE_NOT_RECORDED,
                report.differences().getFirst().issue());
    }

    @Test
    void approvedRechargeRefundWritesSeparateCashAndPointRecordsOnMysql() {
        var jdbc=jdbc(); String tenant=UUID.randomUUID().toString(),order=UUID.randomUUID().toString(),payment=UUID.randomUUID().toString();
        String actor=UUID.randomUUID().toString(),trade="mock_"+payment;
        var approval=UUID.randomUUID(); var now=Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'MySQL 原路退款')",tenant);
        jdbc.update("""
                INSERT INTO billing_order(id,tenant_id,plan_code,type,status,list_price_fen,payable_fen,paid_at)
                VALUES(?,?,'P0','POINT_RECHARGE','PAID',9900,9900,?)
                """,order,tenant,now);
        jdbc.update("""
                INSERT INTO billing_payment(id,tenant_id,order_id,channel,status,amount_fen,channel_trade_no,completed_at)
                VALUES(?,?,?,'MOCK','SUCCEEDED',9900,?,?)
                """,payment,tenant,order,trade,now);
        jdbc.update("""
                INSERT INTO billing_payment_receipt(payment_id,tenant_id,order_id,primary_order_id,channel,trade_no,amount_fen,kind,status,paid_at,received_at)
                VALUES(?,?,?,?,'MOCK',?,9900,'UNFULFILLED','FULFILLED',?,?)
                """,payment,tenant,order,order,trade,now,now);
        jdbc.update("INSERT INTO workspace_point_order(order_id,tenant_id,actor_user_id,sku,points) VALUES(?,?,?,'fen-9900',1630)",order,tenant,actor);
        points.creditRecharge(tenant,"recharge:"+order,BigDecimal.valueOf(1630),actor,Instant.now().plusSeconds(86400));
        points.reserve(tenant,"keep-generation-hold",null,actor,BigDecimal.valueOf(300));
        var pending=refundQuotes.quote(UUID.fromString(order)).basis();
        assertEquals(com.lynx.ad.modules.billing.application.RefundQuoteQuery.Eligibility.MANUAL_REVIEW,pending.eligibility());
        assertEquals(0,pending.estimatedRefundFen());
        points.settle(tenant,"keep-generation-hold",BigDecimal.valueOf(300));
        var q=refundQuotes.quote(UUID.fromString(order));
        assertTrue(q.basis().estimatedRefundFen()>0);
        jdbc.update("""
                INSERT INTO billing_refund_review(id,tenant_id,order_id,payment_id,active_order_id,kind,amount_fen,basis_digest,
                    snapshot_json,status,requested_by,request_note,requested_at)
                VALUES(?,?,?,?,?,'POINT_RECHARGE',?,?,?,'APPROVED',?,?,?)
                """,approval.toString(),tenant,order,payment,order,q.basis().estimatedRefundFen(),q.fingerprint(),"{}",actor,"模拟审批",now);
        var refund=approvedRefunds.start(approval,actor).execution();
        assertEquals("1330",refund.refundPoints());
        approvedRefunds.tick();approvedRefunds.tick();
        assertEquals("SUCCEEDED",approvedRefunds.status(approval).status().name());
        assertEquals(0,points.balance(tenant).frozen().intValueExact());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM billing_mock_refund_provider WHERE refund_id=?",Integer.class,refund.refundId()));
        assertEquals("FULFILLED",jdbc.queryForObject("SELECT status FROM billing_payment_receipt WHERE payment_id=?",String.class,payment));
    }

    @Test
    void expiryRemindersUseSavedDatesAndDeduplicateOnMysql() {
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        var tenant=UUID.randomUUID().toString();var owner=UUID.randomUUID().toString();var batch=UUID.randomUUID().toString();
        var now=Instant.now();var end=Timestamp.from(now.plusSeconds(86400));
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'MySQL 到期提醒测试')",tenant);
        jdbc.update("INSERT INTO sys_user(id,phone) VALUES(?,'13901009510')",owner);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,membership_id,member_role) VALUES(?,?,?,'OWNER')",tenant,owner,UUID.randomUUID().toString());
        jdbc.update("INSERT INTO point_wallet(tenant_id) VALUES(?)",tenant);
        jdbc.update("""
                INSERT INTO billing_subscription(tenant_id,plan_code,status,period_start,period_end,auto_renew,pay_method,paid_fen_this_period)
                VALUES(?,'BASIC','ACTIVE',?,?,FALSE,'MOCK',29900)
                """,tenant,Timestamp.from(now.minusSeconds(86400)),end);
        jdbc.update("""
                INSERT INTO point_batch(id,tenant_id,source_key,source_type,issued,available,expires_at)
                VALUES(?,?,?,'RECHARGE',25,10,?)
                """,batch,tenant,batch,end);
        expiryReminders.scan(now);expiryReminders.scan(now);
        var notices=jdbc.queryForList("SELECT biz_type FROM inbox_outbox WHERE tenant_id=? ORDER BY biz_type",String.class,tenant);
        assertEquals(java.util.List.of("BILLING_PLAN_EXPIRING","POINTS_BATCH_EXPIRING"),notices);
        assertEquals(10,jdbc.queryForObject("SELECT available FROM point_batch WHERE id=?",Integer.class,batch));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_order WHERE tenant_id=?",Integer.class,tenant));
    }

    @Test
    void pointTaskDatesAndExportWorkOnMysql() {
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        var tenant=UUID.randomUUID().toString();
        var task="planned:"+UUID.randomUUID()+":demo";
        var submitted=Instant.parse("2026-04-10T15:59:00Z");
        var posted=Timestamp.from(Instant.parse("2026-04-10T16:00:00Z"));
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,'MySQL 测试积分明细')",tenant);
        points.credit(tenant,"fixture:point-report",BigDecimal.TEN);
        var hold=points.reserve(tenant,task,null,null,BigDecimal.TEN);
        jdbc.update("""
                INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json,report_submitted_at,report_types)
                VALUES(?,?,'{}',?,'CAROUSEL')
                """,tenant,task,Timestamp.from(submitted));
        points.settle(tenant,task,BigDecimal.valueOf(8));
        jdbc.update("UPDATE point_ledger SET created_at=? WHERE reservation_id=? AND event_type='SETTLE'",posted,hold.id());
        var date=java.time.LocalDate.of(2026,4,11);
        var scope=new com.lynx.ad.modules.billing.application.PointTaskReport.Scope(tenant,null);
        var filter=new com.lynx.ad.modules.billing.application.PointTaskReport.Filter("UNBOUND",null,
                com.lynx.ad.modules.billing.application.PointTaskReport.Type.CAROUSEL,null,date,date);
        var page=pointTasks.list(scope,filter,1,10);
        assertEquals("8",page.totals().used());
        assertEquals("2",page.totals().returned());
        assertEquals(submitted,page.items().getFirst().submittedAt());
        assertEquals(page.items(),pointTasks.export(scope,filter));
        var wallet=pointBatches.wallet(tenant);
        assertEquals("2",wallet.available());
        assertEquals("0",wallet.batches().getFirst().held());
        var taskBatches=pointBatches.task(scope,hold.id());
        assertEquals("8",taskBatches.batches().getFirst().charged());
        assertEquals("LEGACY",taskBatches.batches().getFirst().source().name());
    }

    @Test
    void paymentBillsUseSameCashAndBeijingDateFiltersOnMysql() {
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        var tenant=new TenantId(UUID.randomUUID().toString());
        var order=UUID.randomUUID().toString();
        var boundary=Timestamp.from(Instant.parse("2026-04-10T16:00:00Z"));
        jdbc.update("""
                INSERT INTO billing_order(id,tenant_id,plan_code,type,status,list_price_fen,payable_fen,created_at,paid_at)
                VALUES(?,?,'P1','FIRST_SUBSCRIBE','PAID',4900,4900,?,?)
                """,order,tenant.value(),boundary,boundary);
        jdbc.update("""
                INSERT INTO billing_payment_receipt(payment_id,tenant_id,order_id,primary_order_id,channel,trade_no,amount_fen,kind,status,paid_at,received_at)
                VALUES(?,?,?,?,'MOCK',?,4900,'UNFULFILLED','FULFILLED',?,?)
                """,UUID.randomUUID().toString(),tenant.value(),order,order,UUID.randomUUID().toString(),boundary,boundary);
        var day=java.time.LocalDate.of(2026,4,11);
        var filter=new com.lynx.ad.modules.billing.application.PaymentBillQuery.Filter(null,null,day,day,order);
        var page=paymentBills.list(tenant,filter,1,10);
        assertEquals(4900,page.totals().netFen());
        assertEquals(page.items(),paymentBills.export(tenant,filter));
    }

    @Test
    void annualContractUsesTheOriginalPriceAndOnlyOneInitialGrantOnMysql() {
        var tenant=new TenantId(UUID.randomUUID().toString());
        var owner=new UserId(UUID.randomUUID().toString());
        var jdbc=jdbc();
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,?)",tenant.value(),"MySQL 套餐履约测试");
        jdbc.update("INSERT INTO sys_user(id,phone,status) VALUES(?,?,'ACTIVE')",owner.value(),"13900009991");
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'OWNER',?)",
                tenant.value(),owner.value(),UUID.randomUUID().toString());
        TenantContext.set(new TenantPrincipal(owner,Optional.of(tenant),Optional.of(MemberRole.OWNER),SysRole.USER));
        try {
            var offer=contractService.quote(tenant,"P2",com.lynx.ad.modules.billing.application.ContractCatalog.Term.YEAR);
            assertEquals(2038980,offer.amountFen());
            var order=contractService.checkout(tenant,offer.id(),offer.sku().termsVersion());
            var terms=contractPayments.checkoutRules(tenant,order.orderId());
            assertEquals(offer.sku().termsVersion(),terms.version());
            assertTrue(terms.digest()!=null && terms.digest().matches("[0-9a-f]{64}"));
            var payment=contractPayments.prepareCheckout(tenant,order.orderId(),terms.version()+":"+terms.digest()).payment();
            assertTrue(payment.mockReady());
            contractPayments.mockComplete(tenant,payment.paymentId(),true,payment.mockNonce(),null);
            assertEquals("PAYMENT_RECORDED",contractService.orderStatus(tenant,order.orderId()).status());
            contractService.refresh(tenant);contractService.refresh(tenant);
            assertEquals("FULFILLED",contractService.orderStatus(tenant,order.orderId()).status());
            assertEquals(96000,points.balance(tenant.value()).available().intValueExact());
            var quoted=refundQuotes.quote(UUID.fromString(order.orderId())).basis();
            assertEquals(com.lynx.ad.modules.billing.application.RefundQuoteQuery.Eligibility.AVAILABLE,quoted.eligibility());
            assertEquals(169915,quoted.contract().lockedMonthFen());
            assertEquals(2038980-169915,quoted.estimatedRefundFen());
            assertEquals(96000,points.balance(tenant.value()).available().intValueExact());
        } finally {TenantContext.clear();}
    }

    @Test
    void legacyTerminationFinishesWithoutRewritingTheWalletOnMysql() {
        var tenant=new TenantId(UUID.randomUUID().toString());
        var owner=new UserId(UUID.randomUUID().toString());
        var member=new UserId(UUID.randomUUID().toString());
        var jdbc=jdbc();
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,?)",tenant.value(),"MySQL 终止测试");
        jdbc.update("INSERT INTO sys_user(id,phone,status) VALUES(?,?,'ACTIVE'),(?,?,'ACTIVE')",
                owner.value(),"13900009981",member.value(),"13900009982");
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'OWNER',?),(?,?,'MEMBER',?)",
                tenant.value(),owner.value(),UUID.randomUUID().toString(),tenant.value(),member.value(),UUID.randomUUID().toString());
        points.credit(tenant.value(),"initial-team-test-points",BigDecimal.TEN);
        var id=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO workspace_termination(id,tenant_id,owner_user_id,confirmed_name,affected_members,status,requested_at,deadline_at,receipt_until)
                VALUES(?,?,?,'历史服务',2,'TERMINATING',NOW(),DATE_ADD(NOW(),INTERVAL 48 HOUR),DATE_ADD(NOW(),INTERVAL 30 DAY))
                """,id,tenant.value(),owner.value());
        jdbc.update("UPDATE sys_tenant SET status='TERMINATING' WHERE id=?",tenant.value());
        try {
            workspaceTermination.reconcile();
            var record=org.springframework.test.util.ReflectionTestUtils.invokeMethod(workspaceTermination,"byTenant",tenant.value());
            String receipt=org.springframework.test.util.ReflectionTestUtils.invokeMethod(workspaceTermination,"key",record);
            var progress=workspaceTermination.progress(id,receipt);
            assertEquals("TERMINATED",progress.serviceStatus());
            assertEquals("REVIEW_REQUIRED",progress.equityStatus());
            assertEquals(10,points.balance(tenant.value()).available().intValueExact());
        } finally {TenantContext.clear();}
    }

    @Test
    void selfClosureVerifiesAndCompletesWithoutThirdPartyApprovalOnMysql() {
        var tenant=new TenantId(UUID.randomUUID().toString());
        var applicant=new UserId(UUID.randomUUID().toString());
        var reviewer=new UserId(UUID.randomUUID().toString());
        var jdbc=jdbc();
        jdbc.update("INSERT INTO sys_tenant(id,name) VALUES(?,?)",tenant.value(),"注销审批测试团队");
        jdbc.update("INSERT INTO sys_user(id,phone,status) VALUES(?,?,'ACTIVE'),(?,?,'ACTIVE')",
                applicant.value(),"13900009971",reviewer.value(),"13900009972");
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER',?),(?,?,'OWNER',?)",
                tenant.value(),applicant.value(),UUID.randomUUID().toString(),tenant.value(),reviewer.value(),UUID.randomUUID().toString());
        var sandboxSms=new java.util.concurrent.atomic.AtomicReference<String>();
        var service=new AccountClosureService(jdbc,new com.lynx.ad.modules.tenant.domain.port.SmsGateway() {
            public void send(com.lynx.ad.common.domain.PhoneNumber phone,String otp) { throw new AssertionError("login SMS"); }
            public void sendClosure(com.lynx.ad.common.domain.PhoneNumber phone,String otp) { sandboxSms.set(otp); }
        },closureHashes,properties,transactionManager);
        TenantContext.set(new TenantPrincipal(applicant,Optional.of(tenant),Optional.of(MemberRole.MEMBER),SysRole.USER));
        try {
            var receipt=service.send(closurePreview.preview().scopeRevision());
            assertEquals("COMPLETED",service.submit(receipt.progress().id(),sandboxSms.get(),true).status());
            TenantContext.clear();
            assertEquals("COMPLETED",service.readReceipt(receipt.progress().id(),receipt.receipt()).status());
            assertEquals("DELETED",jdbc.queryForObject("SELECT status FROM sys_user WHERE id=?",String.class,applicant.value()));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM account_closure_notice WHERE request_id=?",Integer.class,receipt.progress().id()));
        } finally { TenantContext.clear(); }
    }

    @Test
    void closurePreviewIsReadOnlyOnMysqlWithoutCreatingBillingOrWalletRows() {
        var tenant=new TenantId(UUID.randomUUID().toString());
        var user=new UserId(UUID.randomUUID().toString());
        jdbc().update("INSERT INTO sys_tenant(id,name) VALUES(?,?)",tenant.value(),"注销预检测试");
        jdbc().update("INSERT INTO sys_user(id,phone,status) VALUES(?,?,'ACTIVE')",user.value(),"13900009908");
        jdbc().update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'OWNER',?)",tenant.value(),user.value(),UUID.randomUUID().toString());
        TenantContext.set(new TenantPrincipal(user,Optional.of(tenant),Optional.of(MemberRole.OWNER),SysRole.USER));
        try {
            var preview=closurePreview.preview();
            assertEquals("139****9908",preview.maskedPhone());
            assertEquals(1,preview.services().size());
            assertEquals(AccountClosurePreviewService.Kind.PERSONAL,preview.services().getFirst().kind());
            assertNull(preview.services().getFirst().personalBilling());
            assertEquals(0,jdbc().queryForObject("SELECT COUNT(*) FROM billing_subscription WHERE tenant_id=?",Integer.class,tenant.value()));
            assertEquals(0,jdbc().queryForObject("SELECT COUNT(*) FROM point_wallet WHERE tenant_id=?",Integer.class,tenant.value()));
            assertEquals("ACTIVE",jdbc().queryForObject("SELECT status FROM sys_user WHERE id=?",String.class,user.value()));
        } finally { TenantContext.clear(); }
    }

    @Test
    void sharedWalletChecksCurrentBalanceEvenWithAnOlderMysqlSnapshot() {
        String tenant = UUID.randomUUID().toString();
        jdbc().update("INSERT INTO sys_tenant(id,name) VALUES(?,?)", tenant, "Shared points test");
        var charge = new BigDecimal("240.0000");
        points.credit(tenant, "initial-recharge", new BigDecimal("400"));
        var checkout = new TransactionTemplate(transactionManager);
        checkout.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);

        try (var pool = Executors.newSingleThreadExecutor()) {
            var conflict = assertThrows(BizException.class, () -> checkout.executeWithoutResult(status -> {
                assertEquals(new BigDecimal("400.0000"), points.balance(tenant).available());
                try {
                    pool.submit(() -> points.reserve(tenant, "first-task", null, "first-child", charge))
                            .get(15, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
                    throw new AssertionError(ex);
                }
                points.reserve(tenant, "second-task", null, "second-child", charge);
            }));
            assertEquals(1903, conflict.code());
        }
        var shared = points.balance(tenant);
        assertEquals(new BigDecimal("160.0000"), shared.available());
        assertEquals(charge, shared.frozen());
    }

    @Test
    void generationAdmissionUsesCurrentCommitmentWithAnOlderMysqlSnapshot() {
        String tenant=UUID.randomUUID().toString();
        jdbc().update("INSERT INTO sys_tenant(id,name) VALUES(?,?)",tenant,"Generation admission test");
        points.credit(tenant,"initial-recharge",new BigDecimal("400"));
        var checkout=new TransactionTemplate(transactionManager);
        checkout.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var rejected=assertThrows(BizException.class,()->checkout.executeWithoutResult(status->{
                assertEquals(new BigDecimal("400.0000"),points.balance(tenant).available());
                try {
                    pool.submit(()->points.admitPlanned(tenant,"first",new BigDecimal("240"))).get(15,TimeUnit.SECONDS);
                } catch(InterruptedException ex) {
                    Thread.currentThread().interrupt();throw new AssertionError(ex);
                } catch(java.util.concurrent.ExecutionException|java.util.concurrent.TimeoutException ex) {
                    throw new AssertionError(ex);
                }
                points.admitPlanned(tenant,"insufficient-uncommitted",new BigDecimal("240"));
            }));
            assertEquals(1903,rejected.code());
        }
        assertEquals(new BigDecimal("400.0000"),points.balance(tenant).available());
        assertEquals(1903,assertThrows(BizException.class,()->points.reserveAdmittedPlanned(
                tenant,"first","planned",null,"owner",new BigDecimal("500"))).code());
        assertEquals(new BigDecimal("400.0000"),points.balance(tenant).available());
        points.reserveAdmittedPlanned(tenant,"first","planned",null,"owner",new BigDecimal("400"));
        assertEquals(new BigDecimal("0.0000"),points.balance(tenant).available());
        points.settleActualVideo(tenant,"planned",new BigDecimal("450"));
        assertEquals(new BigDecimal("-50.0000"),points.balance(tenant).available());
        points.credit(tenant,"recharge:after-debt",new BigDecimal("80"));
        assertEquals(new BigDecimal("30.0000"),points.balance(tenant).available());
    }

    @Test
    void creativePackageConfirmationRoundTrips() {
        CreativePackagePersistenceAssertions.verifyConfirmationRoundTrip(jdbc(),creativePackages);
    }

    private org.springframework.jdbc.core.JdbcTemplate jdbc() {
        return new org.springframework.jdbc.core.JdbcTemplate(dataSource);
    }

    @DynamicPropertySource
    static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MysqlSchemaSmokeIT::mysqlUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("lynx.ad.db.vendor", () -> "mysql");
        registry.add("mybatis-plus.global-config.db-config.column-format", () -> "`%s`");
    }

    @Test
    void migratedSchemaRoundTrips() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            assertEquals(LATEST_VERSION, latestVersion(connection));
            assertTrue(businessTableCount(connection) >= 24);
            assertEquals("timestamp", scalar(connection,
                    "SELECT data_type FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='ad_account_binding' AND column_name='requires_grant_after'"));
            assertEquals("bigint", scalar(connection,
                    "SELECT data_type FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='workspace_team_join_code' AND column_name='actor_permission_version'"));
            assertEquals("YES", scalar(connection,
                    "SELECT is_nullable FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='platform_material_catalog' AND column_name='created_at'"));
            for (String table : java.util.List.of("notification", "inbox_outbox")) {
                assertEquals("text", scalar(connection,
                        "SELECT data_type FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='" + table + "' AND column_name='result_json'"));
            }

            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE billing_plan SET benefits_json = ? WHERE code = 'BASIC'")) {
                new JsonbStringTypeHandler().setNonNullParameter(update, 1, "[\"roundtrip\"]", null);
                assertEquals(1, update.executeUpdate());
            }
            assertEquals("[\"roundtrip\"]", normalizeJson(scalar(connection,
                    "SELECT benefits_json FROM billing_plan WHERE code = 'BASIC'")));

            String planId = UUID.randomUUID().toString();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO ad_plan (id, tenant_id, aweme_id, name, status, audience_json) VALUES (?,?,?,?,?,?)")) {
                insert.setString(1, planId);
                insert.setString(2, "tenant-audience");
                insert.setString(3, "aweme-audience");
                insert.setString(4, "audience-plan");
                insert.setString(5, "draft");
                insert.setString(6, "{\"city\":\"hz\"}");
                insert.executeUpdate();
            }
            try (PreparedStatement read = connection.prepareStatement(
                    "SELECT audience_json FROM ad_plan WHERE id = ?")) {
                read.setString(1, planId);
                try (ResultSet rows = read.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals("{\"city\":\"hz\"}", normalizeJson(rows.getString(1)));
                }
            }

            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO plan_metric_snapshot (tenant_id, snapshot_ts) VALUES (?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                insert.setString(1, "tenant-metric");
                insert.setTimestamp(2, Timestamp.from(Instant.parse("2026-10-04T00:00:00Z")));
                insert.executeUpdate();
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    assertTrue(keys.next());
                    assertTrue(keys.getLong(1) > 0);
                }
            }

            Instant written = Instant.parse("2026-10-04T08:00:00.123Z");
            String instantPlan = UUID.randomUUID().toString();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO ad_plan (id, tenant_id, aweme_id, name, status, created_at) VALUES (?,?,?,?,?,?)")) {
                insert.setString(1, instantPlan);
                insert.setString(2, "tenant-instant");
                insert.setString(3, "aweme-instant");
                insert.setString(4, "instant-plan");
                insert.setString(5, "draft");
                insert.setTimestamp(6, Timestamp.from(written));
                insert.executeUpdate();
            }
            try (PreparedStatement read = connection.prepareStatement("SELECT created_at FROM ad_plan WHERE id = ?")) {
                read.setString(1, instantPlan);
                try (ResultSet rows = read.executeQuery()) {
                    assertTrue(rows.next());
                    long delta = Math.abs(rows.getTimestamp(1).toInstant().toEpochMilli() - written.toEpochMilli());
                    assertTrue(delta <= 1, "instant delta " + delta);
                }
            }

            assertUniqueName(connection);
            assertPriceScale(connection);
        }
    }

    @Test
    void refusesMismatchedVendorBeforeMigrate() throws Exception {
        DataSource postgresUrl = dataSourceReturning("jdbc:postgresql://127.0.0.1/lynx_ad_app");
        IllegalStateException mysqlVendor = assertThrows(IllegalStateException.class,
                () -> DbVendorFlywayConfig.prepare(postgresUrl, "mysql"));
        assertTrue(mysqlVendor.getMessage().contains("does not match"));

        DataSource mysqlUrl = dataSourceReturning(mysqlUrl());
        IllegalStateException postgresVendor = assertThrows(IllegalStateException.class,
                () -> DbVendorFlywayConfig.prepare(mysqlUrl, "postgresql"));
        assertTrue(postgresVendor.getMessage().contains("does not match"));

        try (Connection connection = dataSource.getConnection()) {
            assertEquals(LATEST_VERSION, latestVersion(connection));
        }
        assertThrows(IllegalStateException.class, () -> DbVendorFlywayConfig.prepare(dataSource, "postgresql"));
        try (Connection connection = dataSource.getConnection()) {
            assertEquals(LATEST_VERSION, latestVersion(connection));
        }
    }

    @Test
    void refusesDirtyDatabaseWithoutDroppingTables() throws Exception {
        String adminUrl = mysqlUrl().replace("/lynx_ad_app", "/mysql");
        try (Connection admin = DriverManager.getConnection(adminUrl, "root", MYSQL.getPassword());
                Statement statement = admin.createStatement()) {
            statement.execute(
                    "CREATE DATABASE IF NOT EXISTS dirty_check CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs");
        }
        String dirtyUrl = mysqlUrl().replace("/lynx_ad_app", "/dirty_check");
        try (Connection dirty = DriverManager.getConnection(dirtyUrl, "root", MYSQL.getPassword());
                Statement statement = dirty.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS stray");
            statement.execute("CREATE TABLE stray (id INT)");
        }
        DriverManagerDataSource dirtySource = new DriverManagerDataSource(dirtyUrl, "root", MYSQL.getPassword());
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> DbVendorFlywayConfig.prepare(dirtySource, "mysql"));
        assertTrue(failure.getMessage().contains("flyway_schema_history"));
        try (Connection dirty = DriverManager.getConnection(dirtyUrl, "root", MYSQL.getPassword())) {
            assertEquals(1, countNamedTable(dirty, "stray"));
            assertEquals(0, countNamedTable(dirty, "flyway_schema_history"));
        }
    }

    private static void assertUniqueName(Connection connection) throws SQLException {
        insertPlan(connection, "tenant-name", "aweme-name", "same-name", "draft");
        SQLException duplicate = assertThrows(SQLException.class,
                () -> insertPlan(connection, "tenant-name", "aweme-name", "same-name", "paused"));
        assertEquals(1062, duplicate.getErrorCode());
        insertPlan(connection, "tenant-name", "aweme-name", "finished-name", "finished");
        insertPlan(connection, "tenant-name", "aweme-name", "finished-name", "draft");
    }

    @Test
    void quotedConvertRoundTrips() {
        Instant ts = Instant.parse("2026-10-04T01:00:00Z");
        MetricSnapshotPo twelve = snapshot("tenant-convert-12", ts, 12L);
        metricSnapshotMapper.insert(twelve);
        assertEquals(12L, metricSnapshotMapper.selectById(twelve.getId()).getConvert());

        MetricSnapshotPo zero = snapshot("tenant-convert-0", ts.plusSeconds(1), 0L);
        metricSnapshotMapper.insert(zero);
        assertEquals(0L, metricSnapshotMapper.selectById(zero.getId()).getConvert());
    }

    private static MetricSnapshotPo snapshot(String tenantId, Instant snapshotTs, Long convert) {
        MetricSnapshotPo po = new MetricSnapshotPo();
        po.setTenantId(tenantId);
        po.setSnapshotTs(snapshotTs);
        po.setConvert(convert);
        return po;
    }

    private static void assertPriceScale(Connection connection) throws SQLException {
        String id = UUID.randomUUID().toString();
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO product (id, tenant_id, aweme_id, qc_product_id, price) VALUES (?,?,?,?,?)")) {
            insert.setString(1, id);
            insert.setString(2, "tenant-price");
            insert.setString(3, "aweme-price");
            insert.setString(4, "qc-price");
            insert.setBigDecimal(5, new BigDecimal("12.34"));
            insert.executeUpdate();
        }
        try (PreparedStatement read = connection.prepareStatement("SELECT price FROM product WHERE id = ?")) {
            read.setString(1, id);
            try (ResultSet rows = read.executeQuery()) {
                assertTrue(rows.next());
                BigDecimal price = rows.getBigDecimal(1);
                assertEquals(0, price.compareTo(new BigDecimal("12.34")));
                assertEquals(2, price.scale());
            }
        }
    }

    private static void insertPlan(Connection connection, String tenant, String aweme, String name, String status)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO ad_plan (id, tenant_id, aweme_id, name, status) VALUES (?,?,?,?,?)")) {
            insert.setString(1, UUID.randomUUID().toString());
            insert.setString(2, tenant);
            insert.setString(3, aweme);
            insert.setString(4, name);
            insert.setString(5, status);
            insert.executeUpdate();
        }
    }

    private static DataSource dataSourceReturning(String url) throws SQLException {
        Connection connection = mock(Connection.class);
        java.sql.DatabaseMetaData meta = mock(java.sql.DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(meta);
        when(meta.getURL()).thenReturn(url);
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenReturn(connection);
        return dataSource;
    }

    private static String mysqlUrl() {
        String base = MYSQL.getJdbcUrl();
        String params = "characterEncoding=utf8&connectionCollation=utf8mb4_0900_as_cs"
                + "&serverTimezone=UTC&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";
        return base + (base.contains("?") ? "&" : "?") + params;
    }

    private static int countNamedTable(Connection connection, String table) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'dirty_check' AND table_name = ?")) {
            query.setString(1, table);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        }
    }

    private static String latestAvailableVersion() throws java.io.IOException {
        var resources = new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                .getResources("classpath:db/migration-mysql/V*__*.sql");
        var shared = new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                .getResources("classpath:db/shared/V*__*.class");
        return java.util.stream.Stream.concat(java.util.Arrays.stream(resources), java.util.Arrays.stream(shared))
                .map(resource -> resource.getFilename())
                .filter(name -> !name.contains("$"))
                .map(name -> name.substring(1, name.indexOf("__")))
                .map(org.flywaydb.core.api.MigrationVersion::fromVersion)
                .max(org.flywaydb.core.api.MigrationVersion::compareTo)
                .orElseThrow(() -> new IllegalStateException("MySQL migrations are missing"))
                .getVersion();
    }

    private static String latestVersion(Connection connection) throws SQLException {
        return scalar(connection,
                "SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1");
    }

    private static int businessTableCount(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.tables "
                                + "WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private static String scalar(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    private static String normalizeJson(String raw) {
        return raw == null ? null : raw.replace(" ", "");
    }
}
