package com.lynx.ad.modules.audit.infrastructure.persistence;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.audit.application.AuditQueryService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class AccountActivityTest {
    @AfterEach void reset() { TenantContext.clear(); }

    @ParameterizedTest
    @ValueSource(strings = {"PostgreSQL", "MySQL"})
    void pageMergesOnlyVisibleEventsAndPreservesFilters(String mode) {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=" + mode + ";DB_CLOSE_DELAY=-1","sa",""));
        db.execute("CREATE TABLE audit_record(id varchar,tenant_id varchar,user_id varchar,actor_name varchar,action_type varchar,object_type varchar,object_label varchar,result varchar,ip varchar,created_at timestamp)");
        db.execute("CREATE TABLE workspace_team_event(id varchar,tenant_id varchar,actor_user_id varchar,event_type varchar,created_at timestamp)");
        db.execute("CREATE TABLE sys_user(id varchar,status varchar)");
        db.execute("CREATE TABLE user_profile(user_id varchar,nickname varchar)");
        db.execute("CREATE TABLE tenant_member(tenant_id varchar,user_id varchar,status varchar,member_role varchar)");
        db.execute("CREATE TABLE point_reservation(id varchar,tenant_id varchar,task_key varchar,actor_user_id varchar,status varchar,reconciliation_started_at timestamp,created_at timestamp)");
        db.execute("CREATE TABLE workspace_generation_charge(tenant_id varchar,task_key varchar,report_submitted_at timestamp,report_outcome varchar)");
        db.update("INSERT INTO tenant_member VALUES('team','self','ACTIVE','ADMIN')");
        db.update("INSERT INTO user_profile VALUES('other','林妍')");
        db.update("INSERT INTO audit_record VALUES('1','team','self','本人','LOGIN','LOGIN','登录','SUCCESS','10.1.2.3',CURRENT_TIMESTAMP)");
        db.update("INSERT INTO workspace_team_event VALUES('2','team','other','JOIN_SMS',CURRENT_TIMESTAMP),('3','foreign','other','JOIN_SMS',CURRENT_TIMESTAMP)");
        db.update("INSERT INTO point_reservation VALUES('4','team','key','other','SETTLED',NULL,CURRENT_TIMESTAMP)");
        db.update("INSERT INTO workspace_generation_charge VALUES('team','key',NULL,NULL),('foreign','key',NULL,NULL)");
        TenantContext.set(new TenantPrincipal(new UserId("self"), Optional.of(new TenantId("team")), Optional.of(MemberRole.ADMIN), SysRole.USER));
        var service = new AuditQueryService(new MpAuditRecordRepository(null, db));
        var page = service.page(null,null,null,null,1,2);
        assertEquals(3,page.total());
        assertEquals(2,page.list().size());
        assertEquals(1,service.page(null,null,null,null,2,2).list().size());
        var member = service.page("ACCOUNT",null,null,"添加成员",1,10).list().getFirst();
        assertEquals("林妍",member.actorName());
        assertTrue(member.authority().contains("专用验证"));
        var task = service.page("CREATIVE",null,null,null,1,10).list().getFirst();
        assertEquals("小灵",task.executor());
        assertEquals("SETTLED",task.result());
        db.update("INSERT INTO workspace_team_event VALUES('5','team','other','VIEW_TEAM_PLANS',CURRENT_TIMESTAMP)");
        var viewed = service.page("PLAN",null,null,"只读查看",1,10).list().getFirst();
        assertEquals("团队管理查看权限",viewed.authority());
        assertEquals("林妍",viewed.actorName());
        db.update("UPDATE tenant_member SET member_role='MEMBER'");
        assertEquals(1,service.page(null,null,null,null,1,10).total());
        assertEquals("10.1.*.*",service.page(null,null,null,null,1,10).list().getFirst().ipMasked());
    }
}
