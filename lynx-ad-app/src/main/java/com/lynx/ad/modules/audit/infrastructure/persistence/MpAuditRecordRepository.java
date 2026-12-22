package com.lynx.ad.modules.audit.infrastructure.persistence;

import com.lynx.ad.common.security.TenantContext;
import java.sql.Timestamp;
import java.util.ArrayList;
import org.springframework.jdbc.core.JdbcTemplate;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.modules.audit.domain.model.AuditActionType;
import com.lynx.ad.modules.audit.domain.model.AuditRecord;
import com.lynx.ad.modules.audit.domain.port.AuditRecordRepository;
import com.lynx.ad.modules.audit.domain.service.TenantWideVisibilityPolicy;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class MpAuditRecordRepository implements AuditRecordRepository {

    private final AuditRecordMapper mapper;

    private final JdbcTemplate jdbc;

    public MpAuditRecordRepository(AuditRecordMapper mapper, JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public void append(AuditRecord record) {
        AuditRecordPo po = new AuditRecordPo();
        po.setId(record.id());
        po.setTenantId(record.tenantId() == null ? null : record.tenantId().value());
        po.setUserId(record.userId() == null ? null : record.userId().value());
        po.setActorName(record.actorName());
        po.setActionType(record.actionType().name());
        po.setObjectType(record.objectType());
        po.setObjectId(record.objectId());
        po.setObjectLabel(record.objectLabel());
        po.setResult(record.result());
        po.setIp(record.ip());
        po.setSessionId(record.sessionId());
        po.setUserAgent(record.userAgent());
        po.setExtra(record.extra());
        po.setCreatedAt(record.createdAt());
        mapper.insert(po);
    }

    private static final String ACTIVITY = """
        SELECT a.id,a.tenant_id,a.user_id,
               CASE WHEN a.actor_name='商家' THEN COALESCE(NULLIF(profile.nickname,''),a.actor_name)
                    ELSE a.actor_name END AS actor_name,a.action_type,a.object_type,
               a.object_label,a.result,a.ip,a.created_at
        FROM audit_record a LEFT JOIN user_profile profile ON profile.user_id=a.user_id
        WHERE a.tenant_id=?
        UNION ALL
        SELECT e.id,e.tenant_id,e.actor_user_id,
               CASE WHEN u.status='DELETED' THEN '已注销成员'
                    ELSE COALESCE(NULLIF(p.nickname,''),'团队成员') END,
               CASE WHEN e.event_type='VIEW_TEAM_PLANS' THEN 'PLAN' ELSE 'ACCOUNT' END,e.event_type,
               CASE e.event_type
                 WHEN 'VIEW_TEAM_PLANS' THEN '只读查看团队广告账户计划'
                 WHEN 'JOIN_SMS' THEN '验证码验证并添加成员'
                 WHEN 'UPDATE_MEMBER' THEN '修改成员角色'
                 WHEN 'DISABLE_MEMBER' THEN '停用成员'
                 WHEN 'RESTORE_MEMBER' THEN '恢复成员身份'
                 WHEN 'REMOVE_MEMBER' THEN '移除成员'
                 WHEN 'LEAVE_TEAM' THEN '退出团队'
                 WHEN 'OFFER_OWNERSHIP' THEN '发起团队所有权转让'
                 WHEN 'ACCEPT_OWNERSHIP' THEN '接收团队所有权'
                 WHEN 'CANCEL_OWNERSHIP' THEN '撤回团队所有权转让'
                 WHEN 'STOP_ACCOUNT_SERVICE' THEN '停止广告账户服务'
                 WHEN 'ACCOUNT_HANDOFF' THEN '发起广告账户交接'
                 WHEN 'ACCEPT_HANDOFF' THEN '接收广告账户交接'
                 WHEN 'TERMINATE_TEAM' THEN '发起停止团队服务'
                 WHEN 'TERMINATION_REVIEWED' THEN '核对停止团队服务申请'
                 WHEN 'CROSS_REQUEST' THEN '发起跨团队交接'
                 WHEN 'CROSS_SOURCE_CONFIRM' THEN '确认跨团队交接'
                 WHEN 'CROSS_CHANGE_RECIPIENT' THEN '更换交接接收人'
                 WHEN 'CROSS_RELEASE_SCOPE' THEN '释放原服务绑定'
                 WHEN 'CROSS_ACCEPT' THEN '接收跨团队交接'
                 WHEN 'CROSS_CANCEL' THEN '取消跨团队交接'
                 WHEN 'CROSS_COMPLETE' THEN '完成跨团队交接'
                 ELSE '团队服务操作' END,
               'SUCCESS',NULL,e.created_at
        FROM workspace_team_event e
        LEFT JOIN sys_user u ON u.id=e.actor_user_id
        LEFT JOIN user_profile p ON p.user_id=e.actor_user_id
        WHERE e.tenant_id=? AND (e.actor_user_id=? OR EXISTS (
            SELECT 1 FROM tenant_member m WHERE m.tenant_id=e.tenant_id
            AND m.user_id=? AND m.status='ACTIVE' AND m.member_role IN ('ADMIN','OWNER')))
        UNION ALL
        SELECT r.id,r.tenant_id,r.actor_user_id,
               CASE WHEN u.status='DELETED' THEN '已注销成员'
                    ELSE COALESCE(NULLIF(p.nickname,''),'服务用户') END,
               'CREATIVE','GENERATION_TASK','计费生成任务',
               CASE WHEN r.status='SETTLED' AND g.report_outcome='PARTIAL' THEN 'PARTIAL'
                    WHEN r.status IN ('SETTLED','REFUNDED','RELEASED') THEN r.status
                    WHEN r.reconciliation_started_at IS NOT NULL THEN 'REVIEW'
                    ELSE 'RUNNING' END,
               NULL, COALESCE(g.report_submitted_at,r.created_at)
        FROM point_reservation r
        JOIN workspace_generation_charge g ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
        LEFT JOIN sys_user u ON u.id=r.actor_user_id
        LEFT JOIN user_profile p ON p.user_id=r.actor_user_id
        WHERE r.tenant_id=? AND (r.actor_user_id=? OR EXISTS (
            SELECT 1 FROM tenant_member m WHERE m.tenant_id=r.tenant_id
            AND m.user_id=? AND m.status='ACTIVE' AND m.member_role IN ('ADMIN','OWNER')))
        """;

    @Override
    public Page pageByTenant(TenantId tenantId, AuditActionType actionType, Instant from, Instant to,
                             String q, int offset, int limit) {
        // Filter and paginate all activity streams together. Never return raw extra data or session credentials.
        String actor = TenantContext.userId().value();
        var args = new ArrayList<Object>(List.of(tenantId.value(), tenantId.value(), actor, actor,
                tenantId.value(), actor, actor));
        String where = " FROM (" + ACTIVITY + ") history WHERE tenant_id=?";
        args.add(tenantId.value());
        if (actionType != null) { where += " AND action_type=?"; args.add(actionType.name()); }
        if (from != null) { where += " AND created_at>=?"; args.add(Timestamp.from(from)); }
        if (to != null) { where += " AND created_at<=?"; args.add(Timestamp.from(to)); }
        if (q != null && !q.isBlank()) {
            where += " AND (actor_name LIKE ? OR object_label LIKE ?)";
            args.add("%" + q + "%");
            args.add("%" + q + "%");
        }
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        args.add(limit);
        args.add(offset);
        var rows = jdbc.query("SELECT *" + where + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                (r,i) -> AuditRecord.restore(r.getString("id"), new TenantId(r.getString("tenant_id")),
                        r.getString("user_id") == null ? null : new UserId(r.getString("user_id")),
                        r.getString("actor_name"), AuditActionType.valueOf(r.getString("action_type")),
                        r.getString("object_type"), null, r.getString("object_label"), r.getString("result"),
                        r.getString("ip"), null, null, null, r.getTimestamp("created_at").toInstant()),
                args.toArray());
        return new Page(rows.stream().filter(row -> TenantWideVisibilityPolicy.visibleToTenant(
                row.tenantId().value(), tenantId.value())).toList(), total);
    }
}
