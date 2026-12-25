package com.lynx.ad.modules.identity.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only safeguards for bindings reserved before individual accounts became mandatory. */
@Service
public class BindingHistory {
    private final JdbcTemplate jdbc;

    public BindingHistory(JdbcTemplate jdbc) {
        this.jdbc=jdbc;
    }

    boolean protectedClaim(String real) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM workspace_cross_team_handoff
                              WHERE active_account_id=? AND status='PROTECTED')
                """,Boolean.class,real));
    }

    String latestTenant(String real) {
        return jdbc.queryForList("""
                SELECT tenant_id FROM ad_account_binding WHERE real_account_id=? AND usage_started_at IS NOT NULL
                ORDER BY usage_started_at DESC,id DESC LIMIT 1
                """,String.class,real).stream().findFirst().orElse(null);
    }
}
