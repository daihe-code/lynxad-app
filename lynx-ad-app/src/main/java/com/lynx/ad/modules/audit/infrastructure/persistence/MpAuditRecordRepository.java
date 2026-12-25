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
        SELECT r.id,r.tenant_id,r.actor_user_id,
               CASE WHEN u.status='DELETED' THEN '已注销用户'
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
        var args = new ArrayList<Object>(List.of(tenantId.value(), tenantId.value(), actor, actor));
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
