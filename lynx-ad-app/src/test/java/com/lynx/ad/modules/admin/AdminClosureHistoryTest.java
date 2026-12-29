package com.lynx.ad.modules.admin;

import static org.junit.jupiter.api.Assertions.*;

import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.admin.infrastructure.AdminUserQuery;
import com.lynx.ad.modules.tenant.application.PhoneAccess;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class AdminClosureHistoryTest {
    private JdbcTemplate database(String mode) {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:closure_"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1","sa",""));
        jdbc.execute("""
                CREATE TABLE sys_user(id VARCHAR PRIMARY KEY,phone VARCHAR(20) NOT NULL UNIQUE,status VARCHAR NOT NULL,created_at TIMESTAMP WITH TIME ZONE,password_hash VARCHAR);
                CREATE TABLE platform_phone_access(phone VARCHAR(20) PRIMARY KEY,blocked BOOLEAN NOT NULL DEFAULT FALSE);
                INSERT INTO platform_phone_access VALUES ('13900000001',TRUE);
                CREATE TABLE user_profile(user_id VARCHAR,nickname VARCHAR,company_name VARCHAR,email VARCHAR,industry VARCHAR,
                    avatar_url VARCHAR,company_scale VARCHAR,position VARCHAR,monthly_budget VARCHAR,ad_experience VARCHAR,core_demand VARCHAR,completed_at TIMESTAMP);
                CREATE TABLE sys_tenant(id VARCHAR PRIMARY KEY,name VARCHAR,status VARCHAR,workspace_kind VARCHAR);
                CREATE TABLE tenant_member(user_id VARCHAR,tenant_id VARCHAR,status VARCHAR,member_role VARCHAR);
                CREATE TABLE billing_subscription(tenant_id VARCHAR,status VARCHAR,plan_code VARCHAR,period_end TIMESTAMP);
                CREATE TABLE billing_trial(tenant_id VARCHAR,expires_at TIMESTAMP);
                CREATE TABLE user_login_record(user_id VARCHAR,result VARCHAR,created_at TIMESTAMP WITH TIME ZONE);
                CREATE TABLE account_closure(id VARCHAR PRIMARY KEY,user_id VARCHAR,status VARCHAR,
                    created_at TIMESTAMP WITH TIME ZONE,updated_at TIMESTAMP WITH TIME ZONE);
                CREATE TABLE platform_package_adjustment(request_id VARCHAR,actor_name VARCHAR,user_id VARCHAR,tenant_id VARCHAR,
                    grant_type VARCHAR,plan_code VARCHAR,days INTEGER,before_end TIMESTAMP,after_end TIMESTAMP,
                    reason VARCHAR,created_at TIMESTAMP WITH TIME ZONE);
                INSERT INTO platform_package_adjustment(request_id,user_id,tenant_id,created_at) VALUES
                    ('before','closed','one','2026-01-10 00:00:00+00'),
                    ('other','pending','one','2026-01-11 00:00:00+00'),
                    ('later','closed','one','2026-02-20 00:00:00+00');
                INSERT INTO sys_user(id,phone,status,created_at) VALUES
                    ('closed','13900000001','DELETED','2026-01-01 00:00:00+00'),
                    ('deleted','13900000002','DELETED',CURRENT_TIMESTAMP),
                    ('blocked','13900000003','BLOCKED',CURRENT_TIMESTAMP),
                    ('pending','13900000004','ACTIVE',CURRENT_TIMESTAMP);
                INSERT INTO account_closure VALUES
                    ('a','closed','CANCELLED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP),
                    ('b','closed','COMPLETED','2026-02-01 10:00:00+00','2026-02-01 11:00:00+00'),
                    ('c','deleted','REJECTED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP),
                    ('d','pending','PENDING_APPROVAL',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP);
                INSERT INTO user_profile(user_id,nickname,company_name) VALUES('closed','老用户','青山公司');
                INSERT INTO user_login_record VALUES('closed','SUCCESS','2026-01-31 01:00:00+00'),('closed','FAILURE',CURRENT_TIMESTAMP);
                INSERT INTO sys_tenant(id,name,status) VALUES ('one','旧店甲','ACTIVE'),('two','旧店乙','ACTIVE');
                INSERT INTO tenant_member VALUES ('closed','one','REMOVED','OWNER'),('closed','two','REMOVED','ADMIN');
                INSERT INTO billing_trial VALUES('one',TIMESTAMP '2099-01-01 00:00:00');
                """);
        String dir="MySQL".equals(mode) ? "migration-mysql" : "migration";
        new ResourceDatabasePopulator(new ClassPathResource("db/"+dir+"/V94__release_self_closed_phone.sql"))
                .execute(jdbc.getDataSource());
        return jdbc;
    }

    @ParameterizedTest
    @ValueSource(strings={"PostgreSQL","MySQL"})
    void registrationTrialNeverBecomesASubscriptionOrAnExpiredPlan(String mode) {
        var jdbc=database(mode);
        jdbc.execute("""
                ALTER TABLE billing_trial ADD started_at TIMESTAMP;
                CREATE TABLE ad_plan(tenant_id VARCHAR);
                CREATE TABLE oauth_account(tenant_id VARCHAR);
                INSERT INTO tenant_member VALUES ('pending','one','ACTIVE','OWNER');
                """);
        var query=new AdminUserQuery(jdbc);
        for(String state : new String[]{"TRIAL","EXPIRED"}) {
            var detail=query.detail("pending");
            assertEquals(state,detail.trial().status());
            assertNull(detail.trial().planCode());
            assertNull(detail.subscription());
            var user=detail.user();
            assertEquals("NONE",user.packageStatus());
            assertEquals("NONE",user.packageType());
            assertNull(user.planCode());
            assertNull(user.expiresAt());
            assertEquals(user,query.users("pending","NONE",1,20).records().getFirst());
            assertEquals(2,query.overview().unopenedPackages());
            assertEquals(0,query.users(null,"EXPIRED",1,20).total());
            jdbc.update("UPDATE billing_trial SET expires_at=TIMESTAMP '2000-01-01 00:00:00'");
        }
        jdbc.update("INSERT INTO billing_subscription VALUES ('one','ACTIVE','P0',TIMESTAMP '2099-01-01 00:00:00')");
        assertEquals("P0",query.users(null,"ACTIVE",1,20).records().getFirst().planCode());
        assertEquals(1,query.overview().unopenedPackages());
        jdbc.update("UPDATE billing_subscription SET plan_code='PROFESSIONAL',period_end=TIMESTAMP '2000-01-01 00:00:00'");
        jdbc.update("UPDATE billing_trial SET expires_at=TIMESTAMP '2099-01-01 00:00:00'");
        assertEquals("PROFESSIONAL",query.users(null,"EXPIRED",1,20).records().getFirst().planCode());
        assertEquals(1,query.users(null,"NONE",1,20).total());
    }

    @ParameterizedTest
    @ValueSource(strings={"PostgreSQL","MySQL"})
    void onlyCompletedSelfClosuresAreVisibleAndHistoricalMembershipsStayReadOnly(String mode) {
        var jdbc=database(mode);
        assertNull(jdbc.queryForObject("SELECT phone FROM sys_user WHERE id='closed'",String.class));
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(phone) FROM sys_user",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(closed_phone) FROM account_closure",Integer.class));
        var access=new PhoneAccess(jdbc);
        var number=new PhoneNumber("13900000001");
        assertEquals(1121,assertThrows(BizException.class,()->access.requireAllowed(number)).code());
        assertEquals(1121,assertThrows(BizException.class,()->access.requireAllowed(new PhoneNumber("13900000002"))).code());
        jdbc.update("UPDATE platform_phone_access SET blocked=FALSE WHERE phone=?",number.value());
        access.requireAllowed(number);
        var query=new AdminUserQuery(jdbc);
        assertEquals(2,query.overview().users());
        assertEquals(1,query.overview().selfClosedUsers());
        assertEquals(3,query.users(null,null,1,20).total());
        assertEquals(0,query.users("13900000002",null,1,20).total());
        assertEquals("pending",query.users(null,null,"ACTIVE",1,20).records().getFirst().id());
        assertEquals("blocked",query.users(null,null,"BLOCKED",1,20).records().getFirst().id());
        assertEquals(2,query.users(null,"NONE",1,20).total());
        assertEquals(0,query.users(null,"TRIAL","SELF_CLOSED",1,20).total());
        assertThrows(BizException.class,()->query.users(null,null,"DELETED",1,20));
        for (String term : new String[]{"13900000001","closed","老用户","青山公司","旧店"}) {
            var matches=query.users(term,null,"SELF_CLOSED",1,1);
            assertEquals(1,matches.total());
            assertEquals("closed",matches.records().getFirst().id());
            assertTrue(query.users(term,null,"SELF_CLOSED",2,1).records().isEmpty());
        }
        var detail=query.detail("closed");
        var user=detail.user();
        assertEquals("SELF_CLOSED",user.status());
        assertEquals(number.value(),user.phone());
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"),user.registeredAt());
        assertEquals(Instant.parse("2026-01-31T01:00:00Z"),user.lastLoginAt());
        assertEquals(1,user.loginCount());
        assertEquals(Instant.parse("2026-02-01T10:00:00Z"),user.closureStartedAt());
        assertEquals(Instant.parse("2026-02-01T11:00:00Z"),user.closedAt());
        assertNull(user.tenantId());
        assertNull(detail.trial());
        assertEquals(2,detail.formerAccounts().size());
        assertThrows(BizException.class,()->query.detail("closed","one"));
        var history=query.adjustments("closed",1,20);
        assertEquals(1,history.total());
        assertEquals("before",history.records().getFirst().requestId());
        assertEquals(3,query.adjustments(null,1,20).total());
        String insert="INSERT INTO sys_user(id,phone,status,created_at) VALUES(?,?,'ACTIVE',CURRENT_TIMESTAMP)";
        jdbc.update(insert,"fresh",number.value());
        assertThrows(DataIntegrityViolationException.class,()->jdbc.update(insert,"duplicate",number.value()));
        assertThrows(DataIntegrityViolationException.class,()->jdbc.update(insert,"missing",null));
        assertEquals(2,query.users(number.value(),null,1,20).total());
        assertEquals("fresh",query.users(number.value(),null,"ACTIVE",1,20).records().getFirst().id());
        assertEquals("closed",query.users(number.value(),null,"SELF_CLOSED",1,20).records().getFirst().id());
        assertTrue(query.detail("fresh").formerAccounts().isEmpty());
    }
}
