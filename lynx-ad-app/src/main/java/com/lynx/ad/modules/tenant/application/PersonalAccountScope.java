package com.lynx.ad.modules.tenant.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Historical shared workspaces must never be adopted as individual accounts. */
@Service
public class PersonalAccountScope {
    // Shared by queries using the sys_tenant alias t, including closure preview and final verification.
    static final String SHARED="""
            (COALESCE(t.workspace_kind,'PERSONAL')='TEAM' OR EXISTS (SELECT 1 FROM tenant_member h WHERE h.tenant_id=t.id AND h.member_role<>'OWNER')
             OR (SELECT COUNT(*) FROM tenant_member h WHERE h.tenant_id=t.id AND h.member_role='OWNER' AND h.status='ACTIVE')>1
             OR EXISTS (SELECT 1 FROM billing_subscription s WHERE s.tenant_id=t.id AND s.plan_code IN ('E1','E2','E3')))
            """;
    public static final String PERSONAL="NOT "+SHARED;
    public static final String PERSONAL_IDS="SELECT t.id FROM sys_tenant t WHERE t.status='ACTIVE' AND "+PERSONAL;
    private final JdbcTemplate jdbc;

    public PersonalAccountScope(JdbcTemplate jdbc) {
        this.jdbc=jdbc;
    }

    public boolean isShared(String tenant) {
        return isShared(jdbc,tenant);
    }

    public static boolean isShared(JdbcTemplate jdbc,String tenant) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM sys_tenant t WHERE t.id=? AND "+SHARED+")",Boolean.class,tenant));
    }

    public boolean lockActiveOwner(String user) {
        return !jdbc.queryForList("SELECT id FROM sys_user WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,user).isEmpty();
    }

    public boolean owns(String tenant,String user) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM tenant_member WHERE tenant_id=? AND user_id=? AND member_role='OWNER' AND status='ACTIVE')
                """,Boolean.class,tenant,user));
    }
}
