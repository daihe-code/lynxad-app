package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.exception.BizException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** New teams are explicit even before their first invitation. Existing workspaces are not reclassified in storage. */
@Service
public class WorkspaceTeamIdentity {
    // Shared by queries using the sys_tenant alias t, including closure preview and final verification.
    static final String TEAM="""
            (t.workspace_kind='TEAM' OR EXISTS (SELECT 1 FROM tenant_member h WHERE h.tenant_id=t.id AND h.member_role<>'OWNER')
             OR EXISTS (SELECT 1 FROM billing_subscription s WHERE s.tenant_id=t.id AND s.plan_code IN ('E1','E2','E3')))
            """;
    private final JdbcTemplate jdbc;
    private final WorkspaceFoundation foundation;

    public WorkspaceTeamIdentity(JdbcTemplate jdbc,WorkspaceFoundation foundation) {
        this.jdbc=jdbc;
        this.foundation=foundation;
    }

    public boolean isTeam(String tenant) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM sys_tenant t WHERE t.id=? AND "+TEAM+")",Boolean.class,tenant));
    }

    public String ownedTeam(String user,String except) {
        return jdbc.queryForList("""
                SELECT t.id FROM sys_tenant t JOIN tenant_member m ON m.tenant_id=t.id
                WHERE m.user_id=? AND m.member_role='OWNER' AND m.status='ACTIVE'
                  AND t.id<>? AND t.status IN ('ACTIVE','TERMINATING') AND
                """+TEAM+" ORDER BY t.id LIMIT 1",String.class,user,except).stream().findFirst().orElse(null);
    }

    /** Acquire before existing-workspace locks; ownership acceptance uses the same user lock. */
    public boolean lockActiveOwner(String user) {
        return !jdbc.queryForList("SELECT id FROM sys_user WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,user).isEmpty();
    }

    public boolean owns(String tenant,String user) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM tenant_member WHERE tenant_id=? AND user_id=? AND member_role='OWNER' AND status='ACTIVE')
                """,Boolean.class,tenant,user));
    }

    /** Only called in the transaction that verifies and fulfills the original paid team order. */
    public String createPaidTeam(String owner,String name) {
        String id=UUID.randomUUID().toString();
        if (jdbc.update("INSERT INTO sys_tenant(id,name,status,workspace_kind) VALUES(?,?,'ACTIVE','TEAM')",id,name)!=1)
            throw new BizException(409,"团队开通结果待核对");
        jdbc.update("""
                INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status,permission_version)
                VALUES(?,?,'OWNER',?,'ACTIVE',1)
                """,id,owner,UUID.randomUUID().toString());
        foundation.ensure(id);
        return id;
    }
}
