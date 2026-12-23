package com.lynx.ad.modules.agentops.application;

import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only projection. A read receipt never changes an optimization event. */
@Service
public class OptimizationInboxAdvice {
    public record Decision(String planName, String kind, boolean pending) {}
    private final JdbcTemplate jdbc;

    public OptimizationInboxAdvice(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Map<String, Decision> decisions(String tenant) {
        var result = new HashMap<String, Decision>();
        jdbc.query("""
                SELECT n.id, e.plan_name, e.kind,
                       CASE WHEN e.status='RECOMMENDED' AND p.enabled=TRUE AND p.hold_reason IS NULL
                            AND e.policy_version=p.policy_version THEN 1 ELSE 0 END AS pending
                FROM notification n
                JOIN optimization_event e ON e.tenant_id=n.tenant_id AND e.id=n.id AND e.plan_id=n.biz_id
                LEFT JOIN optimization_policy p ON p.tenant_id=e.tenant_id AND p.plan_id=e.plan_id
                WHERE n.tenant_id=? AND n.channel='INBOX' AND n.biz_type='OPTIMIZATION_ADVICE'
                  AND e.proposal_json IS NOT NULL
                """, row -> {
                    result.put(row.getString("id"), new Decision(row.getString("plan_name"),
                            row.getString("kind"), row.getBoolean("pending")));
                }, tenant);
        return result;
    }
}
