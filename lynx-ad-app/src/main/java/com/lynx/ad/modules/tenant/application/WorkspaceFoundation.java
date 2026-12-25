package com.lynx.ad.modules.tenant.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.lynx.ad.common.exception.BizException;

@Service
public class WorkspaceFoundation {
    private final JdbcTemplate jdbc;
    public WorkspaceFoundation(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public boolean hasMembership(String userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM tenant_member m JOIN sys_tenant t ON t.id=m.tenant_id
                WHERE m.user_id=? AND m.member_role='OWNER' AND NOT (m.status='REMOVED' AND m.voluntarily_left_at IS NOT NULL) AND
                """+PersonalAccountScope.PERSONAL+")", Boolean.class,userId));
    }

    @Transactional
    public void ensure(String tenant) {
        if(jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,tenant).isEmpty())
            throw new BizException(403,"工作空间不可用");
        jdbc.update("INSERT INTO client_space(id,tenant_id,name,is_default) SELECT ?,?,'我的业务',TRUE WHERE NOT EXISTS (SELECT 1 FROM client_space WHERE tenant_id=? AND is_default=TRUE)",tenant,tenant,tenant);
        jdbc.update("INSERT INTO point_wallet(tenant_id) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM point_wallet WHERE tenant_id=?)",tenant,tenant);
    }

    public boolean isStopping(String tenant) {
        return jdbc.queryForList("SELECT status FROM sys_tenant WHERE id=?",String.class,tenant).stream()
                .anyMatch(WorkspaceFoundation::stopped);
    }

    /** Only for existing reservations or verified payment receipts, never admission or provisioning. */
    @Transactional
    public boolean lockForSettlement(String tenant) {
        String state=jdbc.queryForList("SELECT status FROM sys_tenant WHERE id=? FOR UPDATE",String.class,tenant)
                .stream().findFirst().orElse("");
        if(stopped(state))return true;
        ensure(tenant);
        return false;
    }

    public boolean lockForDispatch(String tenant) {
        String state=jdbc.queryForList("SELECT status FROM sys_tenant WHERE id=? FOR UPDATE",String.class,tenant)
                .stream().findFirst().orElse("");
        return "ACTIVE".equals(state);
    }

    static boolean stopped(String state) {return "TERMINATING".equals(state)||"TERMINATED".equals(state);}
}
