package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.modules.tenant.api.dto.InboxMessageVo;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Durable, per-recipient inbox entries. Nothing is sent outside the app. */
@Repository
public class AccountClosureInbox {
    private static final String MANAGER = """
            EXISTS (SELECT 1 FROM tenant_member m JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                    JOIN sys_tenant t ON t.id=m.tenant_id AND t.status='ACTIVE'
                    WHERE m.tenant_id=account_closure_notice.tenant_id AND m.user_id=account_closure_notice.recipient_user_id
                      AND m.status='ACTIVE' AND m.member_role IN ('OWNER','ADMIN'))
            """;
    private final JdbcTemplate jdbc;
    public AccountClosureInbox(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    void record(String request, String tenant, String applicant, String maskedPhone, String stage, Instant now) {
        // Scope reconfirmation may add teams. Do not replay a prior notification to a new manager.
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM account_closure_notice WHERE request_id=? AND tenant_id=? AND stage=?)
                """, Boolean.class, request,tenant,stage))) return;
        var recipients = jdbc.queryForList("""
                SELECT m.user_id FROM tenant_member m JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                JOIN sys_tenant t ON t.id=m.tenant_id AND t.status='ACTIVE'
                WHERE m.tenant_id=? AND m.user_id<>? AND m.status='ACTIVE' AND m.member_role IN ('OWNER','ADMIN')
                """, String.class, tenant, applicant);
        for (String recipient : recipients) jdbc.update("""
                INSERT INTO account_closure_notice(id,request_id,tenant_id,recipient_user_id,stage,member_label,sent_at)
                VALUES(?,?,?,?,?,?,?)
                """, UUID.randomUUID().toString(),request,tenant,recipient,stage,maskedPhone,Timestamp.from(now));
    }

    List<InboxMessageVo> list(String tenant,String user) {
        return jdbc.query("""
                SELECT id,request_id,stage,member_label,sent_at,read_at,
                    (SELECT t.name FROM sys_tenant t WHERE t.id=account_closure_notice.tenant_id) AS team_name
                FROM account_closure_notice WHERE tenant_id=? AND recipient_user_id=? AND
                """ + MANAGER + " ORDER BY sent_at DESC,stage ASC LIMIT 100", (r,i) -> {
            boolean completed = "COMPLETED".equals(r.getString("stage"));
            String member = "「" + r.getString("team_name") + "」成员 " + r.getString("member_label");
            return new InboxMessageVo("closure:"+r.getString("id"), completed ? "成员已完成账号注销" : "成员发起账号注销",
                    completed ? member + " 的账号已注销，已撤销其在本团队的权限。已有广告仍按原状态投放。"
                            : member + " 发起了本人账号注销，尚未撤销权限。仅作知会，无需审批。",
                    "ACCOUNT_CLOSURE",r.getString("request_id"),r.getTimestamp("read_at")==null,r.getTimestamp("sent_at").toInstant(),null);
        },tenant,user);
    }

    int markRead(String tenant,String user,String id) {
        return jdbc.update("""
                UPDATE account_closure_notice SET read_at=COALESCE(read_at,CURRENT_TIMESTAMP)
                WHERE tenant_id=? AND recipient_user_id=? AND id=? AND
                """ + MANAGER,tenant,user,id);
    }

    int markAllRead(String tenant,String user,Instant before) {
        return jdbc.update("""
                UPDATE account_closure_notice SET read_at=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND recipient_user_id=? AND read_at IS NULL AND sent_at<=? AND
                """ + MANAGER,tenant,user,Timestamp.from(before));
    }
}
