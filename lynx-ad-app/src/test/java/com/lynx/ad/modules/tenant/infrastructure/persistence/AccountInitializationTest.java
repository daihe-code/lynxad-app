package com.lynx.ad.modules.tenant.infrastructure.persistence;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.api.GlobalExceptionHandler;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.audit.application.AuditRecorder;
import com.lynx.ad.modules.admin.application.AdminAuthService;
import com.lynx.ad.modules.admin.application.AdminAccountModeration;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import com.lynx.ad.modules.billing.application.*;
import com.lynx.ad.modules.billing.domain.port.TrialRepository;
import com.lynx.ad.modules.billing.infrastructure.persistence.MpTrialRepository;
import com.lynx.ad.modules.tenant.api.*;
import com.lynx.ad.modules.tenant.application.*;
import com.lynx.ad.modules.tenant.domain.model.*;
import com.lynx.ad.modules.tenant.domain.port.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/** Real repository mappings, SQL row locks, transaction proxies, controllers, and signed sessions. */
class AccountInitializationTest {
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    AnnotationConfigApplicationContext context;
    JdbcTemplate jdbc;
    UserRepository users;
    TenantRepository tenants;
    BillingTrialService trials;
    AccountInitializationService initialization;
    AuthCommandService auth;
    InvitationStore invitations;
    OtpStore otp;
    JwtService jwt;
    MockMvc mvc;
    final ObjectMapper json = new ObjectMapper();

    void database(String mode) throws Exception {
        DataSource ds = new DriverManagerDataSource("jdbc:h2:mem:registration_" + UUID.randomUUID()
                + ";MODE=" + mode + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE sys_user(id VARCHAR(36) PRIMARY KEY,phone VARCHAR(20) UNIQUE NOT NULL,password_hash VARCHAR(128),status VARCHAR(16),created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE sys_tenant(id VARCHAR(36) PRIMARY KEY,name VARCHAR(128) NOT NULL,status VARCHAR(16),created_at TIMESTAMP,workspace_kind VARCHAR(16) DEFAULT 'PERSONAL' NOT NULL)");
        jdbc.execute("CREATE TABLE tenant_member(tenant_id VARCHAR(36) REFERENCES sys_tenant(id),user_id VARCHAR(36) REFERENCES sys_user(id),member_role VARCHAR(16),created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,PRIMARY KEY(tenant_id,user_id))");
        jdbc.execute("CREATE TABLE user_profile(user_id VARCHAR(36) PRIMARY KEY REFERENCES sys_user(id),nickname VARCHAR(64),email VARCHAR(128),avatar_url VARCHAR(512),company_name VARCHAR(128),industry VARCHAR(64),position VARCHAR(64),monthly_budget VARCHAR(64),ad_experience VARCHAR(64),core_demand VARCHAR(128),company_scale VARCHAR(64),completed_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE billing_trial(tenant_id VARCHAR(36) PRIMARY KEY,started_at TIMESTAMP NOT NULL,expires_at TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE user_welcome_ack(user_id VARCHAR(36) PRIMARY KEY REFERENCES sys_user(id),acknowledged_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE tenant_legal_profile(tenant_id VARCHAR(36) PRIMARY KEY,company_name VARCHAR(128),credit_code VARCHAR(18),verification_status VARCHAR(16),review_reason VARCHAR(512),revision INT,submitted_at TIMESTAMP,reviewed_at TIMESTAMP,contact_name VARCHAR(64),industry VARCHAR(64),email VARCHAR(128),company_scale VARCHAR(64),contact_user_id VARCHAR(36))");
        jdbc.execute("ALTER TABLE tenant_member ADD membership_id VARCHAR(64)");
        jdbc.execute("ALTER TABLE tenant_member ADD status VARCHAR(16) DEFAULT 'ACTIVE' NOT NULL");
        jdbc.execute("ALTER TABLE tenant_member ADD permission_version BIGINT DEFAULT 1 NOT NULL");
        jdbc.execute("CREATE TABLE client_space(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(36),name VARCHAR(128),is_default BOOLEAN)");
        jdbc.execute("CREATE TABLE point_wallet(tenant_id VARCHAR(36) PRIMARY KEY,available NUMERIC(20,4) DEFAULT 0,frozen NUMERIC(20,4) DEFAULT 0,consumed NUMERIC(20,4) DEFAULT 0,version BIGINT DEFAULT 1)");
        jdbc.execute("CREATE TABLE point_reservation(id VARCHAR(36),tenant_id VARCHAR(36),task_key VARCHAR(128),binding_id VARCHAR(36),actor_user_id VARCHAR(36),amount NUMERIC(20,4),status VARCHAR(16))");
        jdbc.execute("CREATE TABLE point_ledger(id VARCHAR(36),tenant_id VARCHAR(36),event_key VARCHAR(160),event_type VARCHAR(16),amount NUMERIC(20,4),reservation_id VARCHAR(36),binding_id VARCHAR(36),actor_user_id VARCHAR(36),created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE workspace_session_revocation(session_id VARCHAR(64) PRIMARY KEY,expires_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE ad_account_binding(id VARCHAR(36),client_space_id VARCHAR(36),tenant_id VARCHAR(36),bound_user_id VARCHAR(36),status VARCHAR(24),real_account_id VARCHAR(64),binding_version BIGINT DEFAULT 1,updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE oauth_account(id VARCHAR(36),account_name VARCHAR(128),status VARCHAR(20),authorized_at TIMESTAMP,refresh_expires_at TIMESTAMP,grant_id VARCHAR(36),tenant_id VARCHAR(36),platform VARCHAR(24),advertiser_id VARCHAR(32),CONSTRAINT oauth_account_tenant_id_platform_advertiser_id_key UNIQUE(tenant_id,platform,advertiser_id))");
        jdbc.execute("CREATE TABLE oauth_authorization_session(id VARCHAR(36),tenant_id VARCHAR(36),grant_id VARCHAR(36),catalog_json TEXT,created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE account_grant_path(binding_id VARCHAR(36))");
        jdbc.execute("CREATE TABLE workspace_cross_team_handoff(source_binding_id VARCHAR(36),source_tenant_id VARCHAR(36),status VARCHAR(20))");
        jdbc.execute("CREATE TABLE real_ad_account(id VARCHAR(64),advertiser_id VARCHAR(64))");
        jdbc.execute("CREATE TABLE ad_plan(tenant_id VARCHAR(36),status VARCHAR(24),oauth_account_id VARCHAR(36),id VARCHAR(36),name VARCHAR(50),qc_status VARCHAR(32),qc_plan_id VARCHAR(32),budget DECIMAL(14,2),created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE billing_order(tenant_id VARCHAR(36),status VARCHAR(24))");
        jdbc.execute("CREATE TABLE billing_subscription(tenant_id VARCHAR(36),plan_code VARCHAR(16),status VARCHAR(24),period_end TIMESTAMP)");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V53__workspace_team_and_points.sql"),
                new org.springframework.core.io.ClassPathResource("db/" + ("MySQL".equals(mode) ? "migration-mysql" : "migration") + "/V54__platform_account_moderation.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V56__workspace_child_roles.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V61__point_settlement_details.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V64__ordinary_generation_points_overage.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V65__workspace_member_grant_cutoff.sql"),
                new org.springframework.core.io.ClassPathResource("db/" + ("MySQL".equals(mode) ? "migration-mysql" : "migration") + "/V66__team_join_sms.sql"),
                new org.springframework.core.io.ClassPathResource("db/" + ("MySQL".equals(mode) ? "migration-mysql" : "migration") + "/V97__team_join_receipt.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V67__workspace_exit_and_handoff.sql")).execute(ds);
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        for (Class<?> mapper : List.of(UserMapper.class, UserProfileMapper.class, TenantMapper.class, TenantMemberMapper.class)) config.addMapper(mapper);
        Class<?> trialMapper = Class.forName("com.lynx.ad.modules.billing.infrastructure.persistence.TrialMapper");
        config.addMapper(trialMapper);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());
        users = new MpUserRepository(session.getMapper(UserMapper.class), session.getMapper(UserProfileMapper.class));
        TrialRepository trialRepository = (TrialRepository) MpTrialRepository.class.getConstructor(trialMapper).newInstance(session.getMapper(trialMapper));
        otp = mock(OtpStore.class);
        when(otp.verifyAndConsume(any(), eq("123456"))).thenReturn(true);
        invitations = mock(InvitationStore.class);
        var properties = new LynxAdProperties();
        properties.getJwt().setSecret("registration-tests-only-32-bytes-secret");
        jwt = new JwtService(properties, users);
        trials = spy(new BillingTrialService(trialRepository, mock(SubscriptionSupport.class)));
        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(ds));
        context.registerBean(JdbcTemplate.class, () -> jdbc);
        context.registerBean(WorkspaceFoundation.class, () -> new WorkspaceFoundation(jdbc));
        context.registerBean(WorkspaceAccess.class);
        context.registerBean(WorkspaceTeamIdentity.class);
        context.registerBean(com.lynx.ad.modules.tenant.application.WorkspaceTerminationService.class,
                () -> mock(com.lynx.ad.modules.tenant.application.WorkspaceTerminationService.class));
        context.registerBean(PhoneAccess.class);
        context.registerBean(AccountClosureInbox.class);
        context.registerBean(AccountClosureService.class);
        context.registerBean(AdminAuthService.class, () -> mock(AdminAuthService.class));
        context.registerBean(AdminAccountStore.class, () -> mock(AdminAccountStore.class));
        context.registerBean(AdminAccountModeration.class);
        context.registerBean(WorkspacePricing.class);
        context.registerBean(EntitlementQueryService.class, () -> {
            var limits=mock(EntitlementQueryService.class);
            when(limits.childAccountLimit(any())).thenReturn(1);
            return limits;
        });
        context.registerBean(WorkspaceTeamService.class);
        context.registerBean(WorkspaceOwnerTransferService.class);
        context.registerBean(com.lynx.ad.modules.tenant.application.WorkspaceTeamJoinService.class);
        context.registerBean(PointLedgerService.class, () -> new PointLedgerService(jdbc, json));
        context.registerBean(UserRepository.class, () -> users);
        context.registerBean(TenantRepository.class, () -> new MpTenantRepository(session.getMapper(TenantMapper.class), session.getMapper(TenantMemberMapper.class)));
        context.registerBean(BillingTrialService.class, () -> trials);
        context.registerBean(OtpStore.class, () -> otp);
        context.registerBean(InvitationStore.class, () -> invitations);
        context.registerBean(SmsGateway.class, () -> mock(SmsGateway.class));
        context.registerBean(PasswordHasher.class, () -> new PasswordHasher() {
            public String hash(String raw) { return "test-hash:" + raw; }
            public boolean matches(String raw, String hashed) { return hash(raw).equals(hashed); }
        });
        context.registerBean(JwtService.class, () -> jwt);
        context.registerBean(LynxAdProperties.class, () -> properties);
        context.registerBean(AuditRecorder.class, () -> mock(AuditRecorder.class));
        context.registerBean(PasswordLoginGuard.class, () -> mock(PasswordLoginGuard.class));
        context.registerBean(AccountInitializationService.class);
        context.registerBean(AuthCommandService.class);
        context.registerBean(TenantQuerySupport.class, () -> new TenantQuerySupport(
                users, context.getBean(TenantRepository.class), trials, mock(SubscriptionQueryService.class), properties));
        context.registerBean(AccountCommandService.class);
        context.refresh();
        users = context.getBean(UserRepository.class);
        tenants = context.getBean(TenantRepository.class);
        initialization = context.getBean(AccountInitializationService.class);
        auth = context.getBean(AuthCommandService.class);
        var queries = context.getBean(TenantQuerySupport.class);
        var workspaces = new WorkspaceController(mock(WorkspaceQueryService.class), context.getBean(WorkspaceAccess.class),
                mock(PointWalletService.class), mock(ClientSpaceService.class), context.getBean(WorkspaceTeamService.class),
                context.getBean(WorkspaceTeamJoinService.class), context.getBean(PointLedgerService.class));
        org.springframework.test.util.ReflectionTestUtils.setField(workspaces,"ownership",context.getBean(WorkspaceOwnerTransferService.class));
        mvc = MockMvcBuilders.standaloneSetup(
                new TenantAuthController(auth, mock(UserLoginJournal.class)),
                new TenantUserController(queries, mock(OnboardingCommandService.class), context.getBean(AccountCommandService.class), auth),
                new AccountLegalController(new AccountLegalService(jdbc, queries, mock(AdminAuthService.class), mock(AdminAccountStore.class), mock(AuditRecorder.class))),
                workspaces,
                new WelcomeController(jdbc, context.getBean(PlatformTransactionManager.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).addFilters(new JwtAuthFilter(jwt)).build();
    }

    @AfterEach void close() { TenantContext.clear(); if (context != null) context.close(); }

    JsonNode call(String method, String path, String body, String token) throws Exception {
        var request = switch (method) { case "POST" -> post(path); case "PUT" -> put(path); case "PATCH" -> org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(path); default -> get(path); };
        request.contentType(MediaType.APPLICATION_JSON);
        if (body != null) request.content(body);
        if (token != null) request.header("Authorization", "Bearer " + token);
        return json.readTree(mvc.perform(request).andReturn().getResponse().getContentAsString());
    }
    JsonNode login(String phone) throws Exception {
        var result = call("POST", "/api/v1/tenant/auth/sms/login", "{\"phone\":\"" + phone + "\",\"code\":\"123456\"}", null);
        assertEquals(0, result.path("code").asInt(), result.toString());
        return result.path("data");
    }
    int count(String table) { return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class); }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void blacklistBlocksRegistrationAndLoginAndUnblockingNeverRevivesOldSessions(String mode) throws Exception {
        database(mode);
        var moderation = context.getBean(AdminAccountModeration.class);
        String phone = "13900008820";
        moderation.block(phone, null, "测试拉黑");
        assertEquals(1, moderation.blacklist(phone, 1, 20).total());
        assertEquals(1121, call("POST", "/api/v1/tenant/auth/sms/send", "{\"phone\":\"" + phone + "\"}", null).path("code").asInt());
        assertEquals(1121, call("POST", "/api/v1/tenant/auth/sms/login", "{\"phone\":\"" + phone + "\",\"code\":\"123456\"}", null).path("code").asInt());
        assertEquals(0, count("sys_user"));

        moderation.unblock(phone);
        String token = login(phone).path("token").asText();
        var user = jwt.parse(token).userId();
        moderation.block(phone, user.value(), "重复违规");
        assertEquals(401, call("GET", "/api/v1/tenant/users/me", null, token).path("code").asInt());
        assertEquals(1121, call("POST", "/api/v1/tenant/auth/password/login",
                "{\"phone\":\"" + phone + "\",\"password\":\"Password123\"}", null).path("code").asInt());
        assertEquals(1121, call("POST", "/api/v1/tenant/auth/password/reset",
                "{\"phone\":\"" + phone + "\",\"code\":\"123456\",\"password\":\"Password123\"}", null).path("code").asInt());
        moderation.unblock(phone);
        assertThrows(BizException.class, () -> jwt.parse(token));
        String newToken = login(phone).path("token").asText();
        assertEquals(user, jwt.parse(newToken).userId());
        assertEquals(0, moderation.blacklist(phone, 1, 20).total());
        assertEquals(2L, jdbc.queryForObject("SELECT permission_version FROM tenant_member WHERE user_id=?", Long.class, user.value()));
        String nextPhone = "13900008823";
        String rebind = "{\"phone\":\"" + nextPhone + "\",\"code\":\"123456\"}";
        moderation.block(nextPhone, null, "测试拉黑");
        assertEquals(403, call("PUT", "/api/v1/tenant/users/me/phone", rebind, newToken).path("code").asInt());
        moderation.unblock(nextPhone);
        assertEquals(403, call("PUT", "/api/v1/tenant/users/me/phone", rebind, newToken).path("code").asInt());
        assertEquals(422, call("PUT", "/api/v1/tenant/users/me/profile", rebind, newToken).path("code").asInt());
        String profile="/api/v1/tenant/users/me/profile";
        assertEquals(422,call("PATCH",profile,"{\"nickname\":\"ok\",\"login_identity\":\"other\"}",newToken).path("code").asInt());
        assertEquals(422,call("PATCH",profile,"{\"nickname\":null}",newToken).path("code").asInt());
        assertEquals("New Name",call("PATCH",profile,"{\"nickname\":\" New Name \"}",newToken).at("/data/nickname").asText());
        assertTrue(users.findByPhone(new PhoneNumber(nextPhone)).isEmpty());
        assertEquals(user, jwt.parse(login(phone).path("token").asText()).userId());
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void aBlacklistEntryCreatedDuringOtpVerificationPreventsRegistration(String mode) throws Exception {
        database(mode);
        var phone = new PhoneNumber("13900008822");
        var checkingOtp = new CountDownLatch(1);
        var finishOtp = new CountDownLatch(1);
        when(otp.verifyAndConsume(phone, "123456")).thenAnswer(call -> {
            checkingOtp.countDown();
            return finishOtp.await(5, TimeUnit.SECONDS);
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var registration = pool.submit(() -> assertThrows(BizException.class, () -> auth.smsLogin(phone, "123456")));
            try {
                assertTrue(checkingOtp.await(5, TimeUnit.SECONDS));
                context.getBean(AdminAccountModeration.class).block(phone.value(), null, "测试拉黑");
            } finally {
                finishOtp.countDown();
            }
            assertEquals(1121, registration.get(5, TimeUnit.SECONDS).code());
        }
        assertEquals(0, count("sys_user"));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void deletionProtectsSharedPointsAndRetainsAccountHistoryWithoutAllowingLogin(String mode) throws Exception {
        database(mode);
        var moderation = context.getBean(AdminAccountModeration.class);
        String phone = "13900008821";
        String token = login(phone).path("token").asText();
        var principal = jwt.parse(token);
        String user = principal.userId().value(), tenant = principal.tenantId().orElseThrow().value();
        jdbc.update("UPDATE point_wallet SET available=5 WHERE tenant_id=?", tenant);
        assertThrows(BizException.class, () -> moderation.delete(user, "测试删除"));
        assertEquals(principal.userId(), jwt.parse(token).userId());
        jdbc.update("UPDATE point_wallet SET available=0 WHERE tenant_id=?", tenant);
        jdbc.update("UPDATE point_wallet SET debt=5 WHERE tenant_id=?", tenant);
        assertThrows(BizException.class, () -> moderation.delete(user, "不能销户免除欠分"));
        jdbc.update("UPDATE point_wallet SET debt=0 WHERE tenant_id=?", tenant);
        jdbc.update("INSERT INTO workspace_generation_admission(tenant_id,admission_key,amount) VALUES(?,'admitted',5)", tenant);
        assertThrows(BizException.class, () -> moderation.delete(user, "规划仍有在途估算"));
        jdbc.update("DELETE FROM workspace_generation_admission WHERE tenant_id=?", tenant);
        jdbc.update("INSERT INTO point_reservation(tenant_id,amount,status,funded_amount,admission_key) VALUES(?,5,'HELD',0,'admitted')",tenant);
        assertThrows(BizException.class, () -> moderation.delete(user, "零实付预占仍待结算"));
        jdbc.update("UPDATE point_reservation SET status='SETTLED' WHERE tenant_id=?", tenant);
        moderation.block(phone, user, "测试拉黑");
        moderation.delete(user, "测试删除");
        moderation.delete(user, "重复提交");
        moderation.unblock(phone);
        assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM sys_tenant WHERE id=?", String.class, tenant));
        assertEquals("REMOVED", jdbc.queryForObject("SELECT status FROM tenant_member WHERE user_id=?", String.class, user));
        assertEquals(1, count("billing_trial"));
        assertEquals(1121, call("POST", "/api/v1/tenant/auth/sms/login",
                "{\"phone\":\"" + phone + "\",\"code\":\"123456\"}", null).path("code").asInt());
        assertThrows(BizException.class, () -> jwt.parse(token));
        verify(context.getBean(AdminAccountStore.class), times(1))
                .audit(isNull(AdminAccountStore.Account.class), eq("USER_DELETE"), eq("SUCCESS"), eq(user), eq(tenant), anyString());
    }

    private String sentClosureCode(String phone) {
        var cap = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(context.getBean(SmsGateway.class), atLeastOnce()).sendClosure(eq(new PhoneNumber(phone)), cap.capture());
        return cap.getValue();
    }

    private void configureLoginSmsTemplate() {
        var smsConfig = context.getBean(LynxAdProperties.class).getSms();
        smsConfig.setMode("live");
        var live = smsConfig.getLive();
        live.setVendor("aliyun");
        live.setEndpoint("dysmsapi.aliyuncs.com");
        live.setAccessKey("test-key");
        live.setAccessSecret("test-secret");
        live.setSignName("测试签名");
        live.setTemplateCode("SMS_EXISTING_LOGIN");
    }

    private void closureDatabase(String mode) throws Exception {
        database(mode);
        String dir = "MySQL".equals(mode) ? "db/migration-mysql/" : "db/migration/";
        if ("PostgreSQL".equals(mode)) jdbc.execute("CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE");
        new ResourceDatabasePopulator(
                new ClassPathResource(dir + "V68__self_account_closure.sql"),
                new ClassPathResource(dir + "V69__closure_recent_sms_login.sql"),
                new ClassPathResource(dir + "V94__release_self_closed_phone.sql")).execute(jdbc.getDataSource());
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void selfClosureReleasesTheNumberWithoutRestoringThePreviousIdentityOrWorkspace(String mode) throws Exception {
        closureDatabase(mode);
        String number = "13900008822";
        login(number);
        jdbc.update("UPDATE sys_user SET password_hash='previous' WHERE phone=?", number);
        String oldToken = login(number).path("token").asText();
        var old = jwt.parse(oldToken);
        String user = old.userId().value(), tenant = old.tenantId().orElseThrow().value();
        jdbc.update("INSERT INTO user_profile(user_id,nickname) VALUES(?,'原用户')", user);
        jdbc.update("UPDATE point_wallet SET available=716 WHERE tenant_id=?", tenant);
        jdbc.update("INSERT INTO billing_subscription VALUES(?,'PRO','ACTIVE',TIMESTAMP '2099-01-01 00:00:00')", tenant);
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,bound_user_id,status) VALUES('original',?,?,'ACTIVE')",tenant,user);
        jdbc.update("INSERT INTO ad_plan(tenant_id,status) VALUES(?,'DRAFT')",tenant);

        var closure = context.getBean(AccountClosureService.class);
        var preview = new AccountClosurePreviewService(jdbc);
        TenantContext.set(old);
        var request = closure.start(preview.preview().scopeRevision());
        String id = request.progress().id();
        assertEquals(user, users.findByPhone(new PhoneNumber(number)).orElseThrow().id().value());
        assertThrows(BizException.class, () -> closure.submit(id, null, true));
        configureLoginSmsTemplate();
        clearInvocations(otp);
        assertEquals(id, closure.send(preview.preview().scopeRevision()).progress().id());
        String closureCode = sentClosureCode(number);
        String loginCode = closureCode.equals("123456") ? "654321" : "123456";
        when(otp.verifyAndConsume(new PhoneNumber(number), loginCode)).thenReturn(true);
        assertEquals(400, assertThrows(BizException.class, () -> closure.submit(id, loginCode, true)).code());
        verifyNoInteractions(otp);
        assertEquals("COMPLETED", closure.submit(id, closureCode, true).status());
        TenantContext.clear();
        assertEquals(number, jdbc.queryForObject("SELECT closed_phone FROM account_closure WHERE id=?", String.class, id));
        assertTrue(users.findByPhone(new PhoneNumber(number)).isEmpty());
        assertTrue(users.findById(old.userId()).isEmpty());
        assertTrue(users.findByIdForUpdate(old.userId()).isEmpty());
        assertThrows(BizException.class, () -> jwt.parse(oldToken));
        assertEquals(716, jdbc.queryForObject("SELECT available FROM point_wallet WHERE tenant_id=?", Integer.class, tenant));
        assertEquals("MEMBER_SUSPENDED", jdbc.queryForObject("SELECT status FROM ad_account_binding WHERE bound_user_id=?", String.class, user));

        var fresh = jwt.parse(login(number).path("token").asText());
        String nextTenant = fresh.tenantId().orElseThrow().value();
        assertNotEquals(old.userId(), fresh.userId());
        assertNotEquals(tenant, nextTenant);
        var registered = users.findByPhone(new PhoneNumber(number)).orElseThrow();
        assertEquals(fresh.userId(), registered.id());
        assertTrue(registered.profile().isEmpty());
        assertNull(registered.passwordHash());
        assertEquals(0, jdbc.queryForObject("SELECT available FROM point_wallet WHERE tenant_id=?", Integer.class, nextTenant));
        for (String table : List.of("billing_subscription","ad_account_binding","ad_plan")) {
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE tenant_id=?", Integer.class, nextTenant));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE tenant_id=?", Integer.class, tenant));
        }
        context.getBean(AdminAccountModeration.class).delete(user,"重复删除旧账号");
        assertEquals(fresh.userId(), jwt.parse(login(number).path("token").asText()).userId());
        assertThrows(BizException.class, () -> jwt.parse(oldToken));
        assertEquals("COMPLETED", closure.readReceipt(id, request.receipt()).status());
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void closureScopeChangesReuseTheCaseAndOnlyNotifyNewTeams(String mode) throws Exception {
        closureDatabase(mode);
        var one = jwt.parse(login("13900008825").path("token").asText()).tenantId().orElseThrow().value();
        var two = jwt.parse(login("13900008826").path("token").asText()).tenantId().orElseThrow().value();
        var applicant = jwt.parse(login("13900008827").path("token").asText());
        TenantContext.set(applicant);
        var closure = context.getBean(AccountClosureService.class);
        var preview = new AccountClosurePreviewService(jdbc);
        String join = "INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER',?)";
        jdbc.update(join,one,applicant.userId().value(),"first-team");
        String revision = preview.preview().scopeRevision();
        String id = closure.send(revision).progress().id();
        String code = sentClosureCode("13900008827");
        jdbc.update(join,two,applicant.userId().value(),"second-team");
        assertEquals("STALE",closure.submit(id,code,true).status());
        assertThrows(BizException.class,()->closure.start(revision));
        assertEquals(id,closure.start(preview.preview().scopeRevision()).progress().id());
        assertEquals(2,count("account_closure_notice"));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(DISTINCT tenant_id) FROM account_closure_notice WHERE request_id=? AND stage='STARTED'",Integer.class,id));
        assertThrows(BizException.class,()->closure.submit(id,code,true));
        jdbc.update("INSERT INTO billing_subscription VALUES(?,'E1','ACTIVE',TIMESTAMP '2099-01-01 00:00:00')", applicant.tenantId().orElseThrow().value());
        assertThrows(BizException.class,()->closure.start(preview.preview().scopeRevision()));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void teamNoticesReleaseOnlyOnCompletionAndTheNumberCanBeReleasedAgain(String mode) throws Exception {
        closureDatabase(mode);
        var owner = jwt.parse(login("13900008823").path("token").asText());
        String teamId = owner.tenantId().orElseThrow().value();
        var number = new PhoneNumber("13900008824");
        var member = User.register(number);
        users.save(member);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER','leaver')",
                owner.tenantId().orElseThrow().value(), member.id().value());
        var closure = context.getBean(AccountClosureService.class);
        var preview = new AccountClosurePreviewService(jdbc);
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,bound_user_id,status) VALUES('team-one',?,?,'ACTIVE'),('team-other',?,?,'ACTIVE')",
                teamId,member.id().value(),teamId,owner.userId().value());
        jdbc.update("INSERT INTO oauth_account(id,tenant_id,platform,advertiser_id,status,grant_id) VALUES('team-one',?,'QIANCHUAN','1890000000056235121','ACTIVE','g1'),('team-other',?,'QIANCHUAN','1890000000056235120','ACTIVE','g1')",teamId,teamId);
        jdbc.update("INSERT INTO oauth_authorization_session(id,tenant_id,grant_id,catalog_json) VALUES('discovery',?,'g1',?)",
                teamId,"[{\"advertiserId\":\"1890000000056235120\",\"accountRole\":\"ADVERTISER\"},{\"advertiserId\":\"1890000000056235121\",\"accountRole\":\"AGENT\"}]");
        var query = new WorkspaceQueryService(jdbc,context.getBean(WorkspaceAccess.class),null,users,jwt,null,null,null);
        TenantContext.set(jwt.parse(login(number.value()).path("token").asText()));
        assertEquals(1,query.bindings().size());
        String id = closure.start(preview.preview().scopeRevision()).progress().id();
        assertEquals(id, closure.start(preview.preview().scopeRevision()).progress().id());
        assertEquals(1, count("account_closure_notice"));
        assertThrows(BizException.class, () -> query.closureBindings(java.util.UUID.fromString(id)));
        assertEquals(id, closure.send(preview.preview().scopeRevision()).progress().id());
        assertEquals(member.id(), users.findByPhone(number).orElseThrow().id());
        assertNull(jdbc.queryForObject("SELECT closed_phone FROM account_closure WHERE id=?", String.class, id));
        assertEquals("COMPLETED", closure.submit(id, sentClosureCode(number.value()), true).status());
        assertEquals(2, count("account_closure_notice"));
        TenantContext.set(owner);
        var filtered = query.closureBindings(java.util.UUID.fromString(id));
        assertEquals(1,filtered.size());
        assertEquals("1890000000056235121",filtered.getFirst().get("advertiser_id"));
        assertEquals("AGENT",filtered.getFirst().get("account_role"));
        assertEquals(1,filtered.getFirst().get("holder_deleted"));
        assertFalse(filtered.getFirst().containsKey("discovery_catalog"));
        assertFalse(json.writeValueAsString(filtered).contains("1890000000056235120"));
        assertFalse(json.writeValueAsString(filtered).contains("\"ADVERTISER\""));
        assertThrows(BizException.class, () -> query.closureBindings(java.util.UUID.randomUUID()));
        assertTrue(closure.approvals().isEmpty());
        assertThrows(BizException.class, () -> closure.decide(id, true));
        assertTrue(users.findByPhone(number).isEmpty());
        TenantContext.clear();
        var next = jwt.parse(login(number.value()).path("token").asText());
        assertNotEquals(member.id(), next.userId());
        assertNotEquals(owner.tenantId(), next.tenantId());
        TenantContext.set(next);
        var second = closure.send(preview.preview().scopeRevision());
        assertEquals("COMPLETED", closure.submit(second.progress().id(), sentClosureCode(number.value()), true).status());
        TenantContext.clear();
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(DISTINCT user_id) FROM account_closure WHERE closed_phone=? AND status='COMPLETED'",
                Integer.class, number.value()));
        assertTrue(users.findByPhone(number).isEmpty());
        var again = jwt.parse(login(number.value()).path("token").asText());
        assertNotEquals(next.userId(), again.userId());
        assertNotEquals(member.id(), again.userId());
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void firstLoginCreatesUsableOwnerSessionAndTrialWithoutCollectingProfile(String mode) throws Exception {
        database(mode);
        JsonNode result = login("13900008801");
        assertFalse(result.path("needOnboarding").asBoolean());
        String token = result.path("token").asText();
        var principal = jwt.parse(token);
        assertEquals(SysRole.USER, principal.sysRole());
        assertEquals(MemberRole.OWNER, principal.memberRole().orElseThrow());
        assertTrue(principal.tenantId().isPresent());
        var me = call("GET", "/api/v1/tenant/users/me", null, token).path("data");
        assertFalse(me.path("needOnboarding").asBoolean());
        assertTrue(me.path("trialActive").asBoolean());
        assertFalse(me.path("hasPassword").asBoolean());
        assertTrue(me.path("teamWorkspace").isBoolean());
        assertFalse(me.path("teamWorkspace").asBoolean());
        assertTrue(me.path("email").isNull());
        assertTrue(me.path("companyName").isNull());
        assertEquals(0, count("user_profile"));
        assertNull(users.findById(principal.userId()).orElseThrow().passwordHash());
        assertEquals("我的工作空间", tenants.findByUserId(principal.userId()).orElseThrow().name());
        var legal = call("GET", "/api/v1/tenant/account/legal-profile", null, token).path("data");
        assertTrue(legal.path("companyName").isNull(), "A workspace display name is not a supplied company name");
        assertEquals("UNSUBMITTED", legal.path("verificationStatus").asText());
        var trial = trials.current(principal.tenantId().orElseThrow(), Instant.now());
        assertEquals(Duration.ofDays(3), Duration.between(trial.startedAt(), trial.expiresAt()));
        assertFalse(call("GET", "/api/v1/tenant/users/me/welcome", null, token).path("data").path("acknowledged").asBoolean());
        assertTrue(call("PUT", "/api/v1/tenant/users/me/welcome", "{}", token).path("data").path("acknowledged").asBoolean());
        assertTrue(call("GET", "/api/v1/tenant/users/me/welcome", null, token).path("data").path("acknowledged").asBoolean());
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void simultaneousInitializationCreatesOnlyOneWorkspaceAndNeverRenewsTrial(String mode) throws Exception {
        database(mode);
        User user = User.register(new PhoneNumber("13900008802")); users.save(user);
        var ready = new CountDownLatch(6); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 6; i++) results.add(pool.submit(() -> { ready.countDown(); assertTrue(start.await(5, TimeUnit.SECONDS)); return initialization.initialize(user.id()).id().value(); }));
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            Set<String> ids = new HashSet<>();
            for (var result : results) ids.add(result.get(10, TimeUnit.SECONDS));
            assertEquals(1, ids.size());
        }
        assertEquals(1, count("sys_tenant")); assertEquals(1, count("tenant_member")); assertEquals(1, count("billing_trial"));
        var tenant = tenants.findByUserId(user.id()).orElseThrow();
        var expired = Instant.parse("2025-01-08T00:00:00Z");
        jdbc.update("UPDATE billing_trial SET started_at=?,expires_at=?", java.sql.Timestamp.from(expired.minus(Duration.ofDays(7))), java.sql.Timestamp.from(expired));
        var again = login(user.phone().value());
        assertEquals(tenant.id(), jwt.parse(again.path("token").asText()).tenantId().orElseThrow());
        assertEquals(expired, trials.current(tenant.id(), Instant.now()).expiresAt());
        assertFalse(trials.current(tenant.id(), Instant.now()).active());
        verify(trials, times(1)).start(eq(tenant.id()), any());
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void dedicatedJoinCodeDoesNotReserveSeatsOrSetPasswordsAndCannotBeReplayed(String mode) throws Exception {
        database(mode);
        String owner = login("13900008803").path("token").asText();
        String path = "/api/v1/tenant/workspaces/current/team";
        String phone = "13900008804";
        assertEquals(1911, call("POST",path+"/invitations","{}",owner).path("code").asInt());
        assertThrows(BizException.class, () -> auth.smsLogin(new PhoneNumber(phone),"123456","retired-token"));
        var send = call("POST",path+"/join-codes", joinPayload(phone,"MEMBER",null),owner);
        assertEquals(0,send.path("code").asInt(),send.toString());
        assertEquals(0,call("GET",path,null,owner).path("data").path("used").asInt());
        var captor=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(context.getBean(SmsGateway.class)).sendTeamJoin(eq(new PhoneNumber(phone)),captor.capture());
        String code=captor.getValue();
        var join=path+"/join-codes/"+send.path("data").path("id").asText()+"/join";
        assertEquals(1101,call("POST",join,joinPayload(phone,"ADMIN",code),owner).path("code").asInt());
        assertEquals(1101,call("POST",join,joinPayload("13900008805","MEMBER",code),owner).path("code").asInt());
        assertEquals(1101,call("POST",join,joinPayload(phone,"MEMBER",code.equals("000000")?"111111":"000000"),owner).path("code").asInt());
        var first=call("POST",join,joinPayload(phone,"MEMBER",code),owner);
        assertEquals(0,first.path("code").asInt());
        var retry=call("POST",join,joinPayload(phone,"MEMBER",code),owner);
        assertEquals(0,retry.path("code").asInt());
        assertEquals(first.at("/data/membershipId"),retry.at("/data/membershipId"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_event WHERE event_type='JOIN_SMS'",Integer.class));
        assertEquals(1910,call("POST",path+"/join-codes",joinPayload("13900008805","MEMBER",null),owner).path("code").asInt());
        var memberToken=login(phone).path("token").asText();
        var member=jwt.parse(memberToken);
        assertEquals(jwt.parse(owner).tenantId(),member.tenantId());
        assertEquals(MemberRole.MEMBER,member.memberRole().orElseThrow());
        assertTrue(call("GET","/api/v1/tenant/users/me",null,owner).path("data").path("teamWorkspace").asBoolean());
        assertTrue(call("GET","/api/v1/tenant/users/me",null,memberToken).path("data").path("teamWorkspace").asBoolean());
        assertEquals(1,count("sys_tenant"));assertEquals(1,count("billing_trial"));assertEquals(2,count("tenant_member"));
        assertFalse(users.findByPhone(new PhoneNumber(phone)).orElseThrow().canPasswordLogin());
        assertEquals(403,call("GET",path,null,memberToken).path("code").asInt());
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM workspace_team_join_code",Integer.class));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void usesExistingLiveSmsConfigurationWithoutSharingLoginChallenges(String mode) throws Exception {
        database(mode);
        String owner = login("13900008803").path("token").asText();
        configureLoginSmsTemplate();

        String path = "/api/v1/tenant/workspaces/current/team/join-codes";
        String phone = "13900008804";
        var target = new PhoneNumber(phone);
        clearInvocations(otp);
        var send = call("POST", path, joinPayload(phone, "MEMBER", null), owner);
        assertEquals(0, send.path("code").asInt(), send.toString());
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(context.getBean(SmsGateway.class)).sendTeamJoin(eq(target), captor.capture());
        String joinCode = captor.getValue();
        String loginCode = joinCode.equals("123456") ? "654321" : "123456";
        when(otp.verifyAndConsume(target, joinCode)).thenReturn(false);
        when(otp.verifyAndConsume(target, loginCode)).thenReturn(true);

        String join = path + "/" + send.path("data").path("id").asText() + "/join";
        assertEquals(1101, call("POST", join, joinPayload(phone, "MEMBER", loginCode), owner).path("code").asInt());
        assertTrue(users.findByPhone(target).isEmpty());
        verifyNoInteractions(otp);
        assertEquals(1101, assertThrows(BizException.class, () -> auth.smsLogin(target, joinCode)).code());
        assertEquals(0, call("POST", join, joinPayload(phone, "MEMBER", joinCode), owner).path("code").asInt());
        assertEquals(2, count("tenant_member"));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void administratorCannotInviteAdministratorsAndLastSeatIsCheckedAgainAtJoin(String mode) throws Exception {
        database(mode);
        String owner=login("13900008803").path("token").asText();
        var limits=context.getBean(EntitlementQueryService.class);
        when(limits.childAccountLimit(any())).thenReturn(2);
        var cap=org.mockito.ArgumentCaptor.forClass(String.class);
        String path="/api/v1/tenant/workspaces/current/team";
        String adminPhone="13900008804", memberPhone="13900008805";
        var sent=call("POST",path+"/join-codes",joinPayload(adminPhone,"ADMIN",null),owner);
        assertEquals(0,sent.path("code").asInt(),sent.toString());
        verify(context.getBean(SmsGateway.class)).sendTeamJoin(eq(new PhoneNumber(adminPhone)),cap.capture());
        var join=path+"/join-codes/"+sent.path("data").path("id").asText()+"/join";
        assertEquals(0,call("POST",join,joinPayload(adminPhone,"ADMIN",cap.getValue()),owner).path("code").asInt());
        var admin=login(adminPhone).path("token").asText();
        assertEquals(403,call("POST",path+"/join-codes",joinPayload(memberPhone,"ADMIN",null),admin).path("code").asInt());
        sent=call("POST",path+"/join-codes",joinPayload(memberPhone,"MEMBER",null),admin);
        assertEquals(0,sent.path("code").asInt(),sent.toString());
        verify(context.getBean(SmsGateway.class)).sendTeamJoin(eq(new PhoneNumber(memberPhone)),cap.capture());
        join=path+"/join-codes/"+sent.path("data").path("id").asText()+"/join";
        when(limits.childAccountLimit(any())).thenReturn(1);
        assertEquals(1910,call("POST",join,joinPayload(memberPhone,"MEMBER",cap.getValue()),admin).path("code").asInt());
        assertTrue(users.findByPhone(new PhoneNumber(memberPhone)).isEmpty());
        when(limits.childAccountLimit(any())).thenReturn(2);
        assertEquals(0,call("POST",join,joinPayload(memberPhone,"MEMBER",cap.getValue()),admin).path("code").asInt());
    }

    private String joinPayload(String phone,String role,String code) throws Exception {
        var body=json.createObjectNode().put("phone",phone).put("role",role);
        if (code != null) body.put("code",code);
        return json.writeValueAsString(body);
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void accountPlansAreReadOnlyAndScopedToTheCurrentRoleAndTenant(String mode) throws Exception {
        database(mode);
        jwt.memberships(context.getBean(WorkspaceAccess.class));
        var owner=jwt.parse(login("13900008828").path("token").asText());
        var tenant=owner.tenantId().orElseThrow();
        var user=User.register(new PhoneNumber("13900008829")); users.save(user);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER','staff')",tenant.value(),user.id().value());
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,bound_user_id,status) VALUES('a',?,?,'ACTIVE')",tenant.value(),owner.userId().value());
        String plan="INSERT INTO ad_plan(tenant_id,oauth_account_id,id,name,status) VALUES(?,'a',?,?,'RUNNING')";
        jdbc.update(plan,tenant.value(),"1","Current");
        jdbc.update(plan,"another","2","Foreign");
        jdbc.update("UPDATE ad_plan SET budget=135.50,qc_plan_id='qc-id' WHERE id='1'");
        var query=new WorkspaceQueryService(jdbc,context.getBean(WorkspaceAccess.class),null,users,jwt,null,null,null);
        var cached = mock(com.lynx.ad.modules.delivery.application.PlanStatisticsService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(query, "statistics", cached);
        var data = new com.lynx.ad.modules.delivery.application.PlanStatisticsService.Snapshot(java.util.Map.of(
                "qc-id", new com.lynx.ad.modules.delivery.application.PlanStatisticsService.Metrics(
                        new java.math.BigDecimal("13.60"), null, null, null)), java.time.Instant.now());
        when(cached.accountSummaryArchive(eq(tenant),eq("a"),any()))
                .thenReturn(new com.lynx.ad.modules.delivery.application.PlanStatisticsService.ArchivedBinding(null,null))
                .thenReturn(new com.lynx.ad.modules.delivery.application.PlanStatisticsService.ArchivedBinding(null,data));
        TenantContext.set(jwt.parse(jwt.issueForUser(user,Optional.of(tenant),MemberRole.MEMBER)));
        assertThrows(BizException.class,()->query.accountPlans("a",1));
        jdbc.update("UPDATE tenant_member SET member_role='ADMIN',permission_version=permission_version+1 WHERE membership_id='staff'");
        TenantContext.set(jwt.parse(jwt.issueForUser(user,Optional.of(tenant),MemberRole.ADMIN)));
        verifyNoInteractions(cached);
        var views = "SELECT COUNT(*) FROM workspace_team_event WHERE tenant_id=? AND actor_user_id=? AND target_id='a' AND event_type='VIEW_TEAM_PLANS'";
        assertEquals(0,jdbc.queryForObject(views,Integer.class,tenant.value(),user.id().value()));
        var initial = query.accountPlans("a",1);
        assertEquals(1,initial.total());
        assertEquals(1,jdbc.queryForObject(views,Integer.class,tenant.value(),user.id().value()));
        assertNull(initial.records().get(0).todayCost());
        var current = query.accountPlans("a",1).records().get(0);
        assertEquals("Current",current.name());
        assertEquals("135.50",current.budget().toPlainString());
        assertEquals("13.60",current.todayCost().toPlainString());
        assertTrue(query.accountPlans("a",2).records().isEmpty());
        assertThrows(BizException.class,()->query.accountPlans("a",0));
        jdbc.update("UPDATE ad_account_binding SET status='RELEASED' WHERE id='a'");
        assertThrows(BizException.class,()->query.accountPlans("a",1));
        assertEquals(2,jdbc.queryForObject(views,Integer.class,tenant.value(),user.id().value()));
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void stoppingOneBindingIsScopedVersionedAndDoesNotPauseAdvertising(String mode) throws Exception {
        database(mode);
        jwt.memberships(context.getBean(WorkspaceAccess.class));
        String owner=login("13900008803").path("token").asText();
        var tenant=jwt.parse(owner).tenantId().orElseThrow();
        var user=User.register(new PhoneNumber("13900008804")); users.save(user);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER','holder')",tenant.value(),user.id().value());
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,bound_user_id,status,binding_version) VALUES('first',?,?,'ACTIVE',7),('other',?,?,'ACTIVE',3)",
                tenant.value(),user.id().value(),tenant.value(),user.id().value());
        jdbc.update("INSERT INTO ad_plan(tenant_id,status) VALUES(?,'RUNNING')",tenant.value());
        String member=jwt.issueForUser(user,Optional.of(tenant),MemberRole.MEMBER);
        String base="/api/v1/tenant/workspaces/current/accounts/", path=base+"first/stop", body="{\"bindingVersion\":7}";
        assertEquals(403,call("POST",path,body,member).path("code").asInt());
        assertEquals(404,call("POST",base+"absent/stop",body,owner).path("code").asInt());
        assertEquals(409,call("POST",path,"{\"bindingVersion\":6}",owner).path("code").asInt());
        for (int i=0;i<2;i++) assertEquals(0,call("POST",path,body,owner).path("code").asInt());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_event WHERE event_type='STOP_ACCOUNT_SERVICE'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE id='first' AND bound_user_id=? AND status='MEMBER_SUSPENDED' AND binding_version=8 AND requires_grant_after IS NOT NULL",Integer.class,user.id().value()));
        assertEquals("ACTIVE",jdbc.queryForObject("SELECT status FROM ad_account_binding WHERE id='other'",String.class));
        assertEquals("RUNNING",jdbc.queryForObject("SELECT status FROM ad_plan WHERE tenant_id=?",String.class,tenant.value()));
        assertDoesNotThrow(()->jwt.parse(member));
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void leavingRevokesOnlyThatWorkspaceAndDoesNotPausePlans(String mode) throws Exception {
        database(mode);
        jwt.memberships(context.getBean(WorkspaceAccess.class));
        String owner=login("13900008803").path("token").asText();
        var tenant=jwt.parse(owner).tenantId().orElseThrow();
        String phone="13900008804";
        var user=User.register(new PhoneNumber(phone)); users.save(user);
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER','leaver')",tenant.value(),user.id().value());
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,bound_user_id,status,binding_version) VALUES('basketball',?,?,'ACTIVE',1)",tenant.value(),user.id().value());
        jdbc.update("INSERT INTO ad_plan(tenant_id,status) VALUES(?,'RUNNING')",tenant.value());
        String member=jwt.issueForUser(user,Optional.of(tenant),MemberRole.MEMBER);
        assertEquals(1911,call("POST","/api/v1/tenant/workspaces/current/team/leave","{}",owner).path("code").asInt());
        assertEquals(0,call("POST","/api/v1/tenant/workspaces/current/team/leave","{}",member).path("code").asInt());
        assertThrows(BizException.class,()->jwt.parse(member));
        assertDoesNotThrow(()->jwt.parse(owner));
        assertEquals("REMOVED",jdbc.queryForObject("SELECT status FROM tenant_member WHERE membership_id='leaver'",String.class));
        assertEquals("MEMBER_SUSPENDED",jdbc.queryForObject("SELECT status FROM ad_account_binding WHERE id='basketball'",String.class));
        assertEquals("RUNNING",jdbc.queryForObject("SELECT status FROM ad_plan WHERE tenant_id=?",String.class,tenant.value()));
        String personal=login(phone).path("token").asText();
        assertNotEquals(tenant,jwt.parse(personal).tenantId().orElseThrow());
        jdbc.update("UPDATE tenant_member SET status='ACTIVE',membership_id='rejoined' WHERE membership_id='leaver'");
        assertThrows(BizException.class,()->jwt.parse(member));
        assertDoesNotThrow(()->jwt.parse(personal));
        assertDoesNotThrow(()->jwt.parse(jwt.issueForUser(user,Optional.of(tenant),MemberRole.MEMBER)));
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void verifiedTransferRequiresRecipientAndKeepsBindingsAndBillingUntouched(String mode) throws Exception {
        database(mode);
        String ownerPhone="13900008803";
        String owner=login(ownerPhone).path("token").asText();
        var former=jwt.parse(owner);
        var tenant=former.tenantId().orElseThrow();
        // The recipient may own a personal workspace, but not a second team.
        String personal=login("13900008804").path("token").asText();
        var own=jwt.parse(personal);
        var recipient=own.userId();
        var user=users.findById(recipient).orElseThrow();
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER','recipient')",tenant.value(),recipient.value());
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,bound_user_id,status,binding_version) VALUES('original',?,?,'ACTIVE',7)",tenant.value(),former.userId().value());
        String recipientToken=jwt.issueForUser(user,Optional.of(tenant),MemberRole.MEMBER);
        var path="/api/v1/tenant/workspaces/current/team/ownership";
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id) VALUES(?,?,'MEMBER','another-team-member')",own.tenantId().orElseThrow().value(),former.userId().value());
        assertEquals(1911,call("POST",path,"{\"membershipId\":\"recipient\"}",owner).path("code").asInt());
        jdbc.update("DELETE FROM tenant_member WHERE membership_id='another-team-member' AND tenant_id=?",own.tenantId().orElseThrow().value());
        var sent=call("POST",path,"{\"membershipId\":\"recipient\"}",owner);
        assertEquals(0,sent.path("code").asInt(),sent.toString());
        var id=sent.path("data").path("id").asText();
        var code=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(context.getBean(SmsGateway.class)).send(eq(new PhoneNumber(ownerPhone)),code.capture());
        assertEquals(1911,call("POST",path+"/"+id+"/accept","{}",recipientToken).path("code").asInt());
        String wrong=code.getValue().equals("000000")?"111111":"000000";
        assertEquals(1911,call("POST",path+"/"+id+"/confirm","{\"code\":\""+wrong+"\"}",owner).path("code").asInt());
        assertEquals(0,call("POST",path+"/"+id+"/confirm","{\"code\":\""+code.getValue()+"\"}",owner).path("code").asInt());
        assertTrue(call("GET",path,null,recipientToken).path("data").path("canAccept").asBoolean());
        assertEquals(403,call("POST",path+"/"+id+"/accept","{}",owner).path("code").asInt());
        for(int retry=0;retry<2;retry++) assertEquals(0,call("POST",path+"/"+id+"/accept","{}",recipientToken).path("code").asInt());
        assertEquals("OWNER",jdbc.queryForObject("SELECT member_role FROM tenant_member WHERE membership_id='recipient'",String.class));
        assertEquals("ADMIN",jdbc.queryForObject("SELECT member_role FROM tenant_member WHERE tenant_id=? AND user_id=?",String.class,tenant.value(),former.userId().value()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND member_role='OWNER'",Integer.class,tenant.value()));
        assertEquals(former.userId().value(),jdbc.queryForObject("SELECT bound_user_id FROM ad_account_binding WHERE id='original'",String.class));
        assertEquals(7L,jdbc.queryForObject("SELECT binding_version FROM ad_account_binding WHERE id='original'",Long.class));
        assertEquals(2,count("billing_trial"));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void oldTenantlessSessionCanInitializeAndRefreshItsClaimsIdempotently(String mode) throws Exception {
        database(mode);
        User legacy = User.register(new PhoneNumber("13900008805")); users.save(legacy);
        String old = jwt.issue(legacy.id(), Optional.empty(), null, SysRole.USER);
        assertTrue(call("GET", "/api/v1/tenant/users/me", null, old).path("data").path("needOnboarding").asBoolean());
        var initialized = call("POST", "/api/v1/tenant/users/me/initialize", "{}", old);
        assertEquals(0, initialized.path("code").asInt());
        String token = initialized.path("data").path("token").asText();
        var principal = jwt.parse(token);
        assertEquals(legacy.id(), principal.userId());
        assertEquals(MemberRole.OWNER, principal.memberRole().orElseThrow());
        assertTrue(principal.tenantId().isPresent());
        assertFalse(call("GET", "/api/v1/tenant/users/me", null, token).path("data").path("needOnboarding").asBoolean());
        assertTrue(call("GET", "/api/v1/tenant/users/me", null, old).path("data").path("needOnboarding").asBoolean(), "A pre-existing tenantless JWT must still request refreshed claims after another session initializes the workspace");
        var replay = call("POST", "/api/v1/tenant/users/me/initialize", "{}", old);
        assertEquals(principal.tenantId(), jwt.parse(replay.path("data").path("token").asText()).tenantId());
        assertEquals(1, count("sys_tenant")); assertEquals(1, count("billing_trial"));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void failedAuthenticationAndAnonymousRequestsCannotInitialize(String mode) throws Exception {
        database(mode);
        assertEquals(1101, call("POST", "/api/v1/tenant/auth/sms/login", "{\"phone\":\"13900008806\",\"code\":\"000000\"}", null).path("code").asInt());
        assertEquals(1101, call("POST", "/api/v1/tenant/auth/password/login", "{\"phone\":\"13900008806\",\"password\":\"WrongPass123\"}", null).path("code").asInt());
        assertEquals(401, call("POST", "/api/v1/tenant/users/me/initialize", "{}", null).path("code").asInt());
        assertEquals(0, count("sys_user")); assertEquals(0, count("sys_tenant")); assertEquals(0, count("billing_trial"));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void initializationFailureRollsBackUserWorkspaceAndMembershipTogether(String mode) throws Exception {
        database(mode);
        doThrow(new IllegalStateException("test trial storage failure")).when(trials).start(any(), any());
        assertThrows(IllegalStateException.class, () -> auth.smsLogin(new PhoneNumber("13900008807"), "123456"));
        assertEquals(0, count("sys_user")); assertEquals(0, count("sys_tenant")); assertEquals(0, count("tenant_member")); assertEquals(0, count("billing_trial"));
    }

    @ParameterizedTest @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void existingWorkspaceWithoutTrialIsNotGrantedANewTrialAndPasswordLoginKeepsProfile(String mode) throws Exception {
        database(mode);
        User existing = User.register(new PhoneNumber("13900008808"));
        existing.profileOrCreate().updateAccount("已有昵称", "old@example.test", "已有企业", "零售", null);
        existing.setPassword("ExistingPass123", context.getBean(PasswordHasher.class)); users.save(existing);
        Tenant tenant = Tenant.createForFirstOnboarding(existing.id(), "已有企业"); tenants.save(tenant);
        var response = auth.passwordLogin(existing.phone(), "ExistingPass123");
        assertFalse(response.needOnboarding());
        assertEquals(tenant.id(), jwt.parse(response.token()).tenantId().orElseThrow());
        var current = call("GET", "/api/v1/tenant/users/me", null, response.token()).path("data");
        assertFalse(current.path("needOnboarding").asBoolean());
        assertEquals("已有昵称", current.path("nickname").asText());
        assertEquals("old@example.test", current.path("email").asText());
        assertEquals(0, count("billing_trial"));
        assertFalse(users.findById(existing.id()).orElseThrow().profile().orElseThrow().isCompleted());
    }
}
