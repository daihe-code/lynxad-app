package com.lynx.ad.modules.admin.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import com.lynx.ad.modules.billing.application.FinancialReconciliation;
import com.lynx.ad.modules.billing.application.FinancialReconciliation.*;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** The only mutations here are to reconciliation cases and their review audit logs. */
@Service
public class AdminFinancialReconciliation {
    private final JdbcTemplate jdbc;
    private final AdminAuthService auth;
    private final AdminAccountStore admins;
    private final FinancialReconciliation inspector;

    public AdminFinancialReconciliation(JdbcTemplate jdbc, AdminAuthService auth, AdminAccountStore admins,
                                        FinancialReconciliation inspector) {
        this.jdbc = jdbc;
        this.auth = auth;
        this.admins = admins;
        this.inspector = inspector;
    }

    public enum Status { OPEN, REVIEWED }
    public record Run(int captures, int refunds, int limitedLegacyChecks, int issues, int newCases) {}
    public record ChannelRun(PayChannel channel, LocalDate day, String status, int attempts, Instant updatedAt,
                             Instant retryAt, Integer captures, Integer refunds, Integer issues, Integer newCases) {}
    public record Case(String id, PayChannel channel, Kind kind, String reference, Issue issue, String tenantId, String orderId,
                       String paymentId, LocalDate statementDay, String source, String evidence, Status status, long version,
                       Instant firstSeen, Instant lastSeen, String reviewedBy, Instant reviewedAt, String reviewNote) {}
    public record Page(List<Case> records, long total, int pageNum, int pageSize) {}
    private record Key(Kind kind, String reference, Issue issue) {}
    private record Previous(String id, String evidence) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Run scan(Statement statement) {
        var admin = auth.require();
        var result = scan(statement, admin.id(), false);
        admins.audit(admin,"FINANCE_RECONCILIATION","SUCCESS",null,null,
                statement.channel().name() + " · " + statement.day() + " · 收款 " + result.captures() + " / 退款 "
                        + result.refunds() + " · 差异 " + result.issues() + " · 新工单 " + result.newCases());
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Run scanChannelStatement(Statement statement) {
        if (statement == null || (statement.channel() != PayChannel.WECHAT && statement.channel() != PayChannel.ALIPAY))
            throw new IllegalArgumentException("Unsupported automatic reconciliation channel");
        return scan(statement, "SYSTEM_DAILY_RECON", true);
    }

    private Run scan(Statement statement, String actor, boolean automatic) {
        if (statement == null || statement.channel() == null) throw new BizException(1001, "请选择渠道");
        // Serialize scans for each statement channel without locking any order, payment or wallet.
        jdbc.queryForObject("SELECT channel FROM billing_recon_channel WHERE channel=? FOR UPDATE",
                String.class, statement.channel().name());
        var scan = automatic ? inspector.inspectChannelStatement(statement) : inspector.inspect(statement);
        var groups = new LinkedHashMap<Key,List<Difference>>();
        for (var issue : scan.differences())
            groups.computeIfAbsent(new Key(issue.kind(), issue.reference(), issue.issue()), key -> new ArrayList<>()).add(issue);
        var now = Timestamp.from(Instant.now());
        int created = 0;
        for (var group : groups.values()) {
            var first = group.getFirst();
            var evidenceParts = group.stream().map(Difference::evidence).collect(Collectors.toCollection(LinkedHashSet::new));
            String evidence = evidenceParts.stream().collect(Collectors.joining(",", "[", "]"));
            var previous = jdbc.query("""
                    SELECT id,evidence FROM billing_recon_case WHERE channel=? AND kind=? AND reference_no=? AND issue=? FOR UPDATE
                    """, (r,i) -> new Previous(r.getString(1),r.getString(2)),
                    statement.channel().name(),first.kind().name(),first.reference(),first.issue().name()).stream().findFirst().orElse(null);
            if (previous == null) {
                jdbc.update("""
                        INSERT INTO billing_recon_case(id,channel,kind,reference_no,issue,tenant_id,order_id,payment_id,
                            statement_day,source_label,evidence,status,first_seen_at,last_seen_at,first_seen_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,'OPEN',?,?,?)
                        """, UUID.randomUUID().toString(),statement.channel().name(),first.kind().name(),first.reference(),first.issue().name(),
                        first.tenantId(),first.orderId(),first.paymentId(),statement.day(),statement.source().strip(),evidence,now,now,actor);
                created++;
            } else {
                jdbc.update("""
                        UPDATE billing_recon_case SET last_seen_at=?,statement_day=?,source_label=?,tenant_id=?,order_id=?,payment_id=?,evidence=?
                        WHERE id=?
                        """,now,statement.day(),statement.source().strip(),first.tenantId(),first.orderId(),first.paymentId(),evidence,previous.id());
                if (!previous.evidence().equals(evidence))
                    jdbc.update("""
                            UPDATE billing_recon_case SET status='OPEN',version=version+1,reviewed_by=NULL,reviewed_at=NULL,review_note=NULL WHERE id=?
                            """, previous.id());
            }
        }
        return new Run(scan.captures(),scan.refunds(),scan.limitedLegacyChecks(),groups.size(),created);
    }

    @Transactional(readOnly = true)
    public List<ChannelRun> recentChannelRuns() {
        auth.require();
        return jdbc.query("""
                SELECT channel,statement_day,status,attempts,updated_at,next_attempt_at,captures,refunds,differences,new_cases
                FROM billing_recon_run ORDER BY statement_day DESC,channel LIMIT 14
                """, (r,i) -> {
                    var next=r.getTimestamp("next_attempt_at");
                    return new ChannelRun(PayChannel.valueOf(r.getString("channel")),r.getObject("statement_day",LocalDate.class),
                            r.getString("status"),r.getInt("attempts"),r.getTimestamp("updated_at").toInstant(),
                            next==null?null:next.toInstant(),r.getObject("captures",Integer.class),r.getObject("refunds",Integer.class),
                            r.getObject("differences",Integer.class),r.getObject("new_cases",Integer.class));
                });
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page list(Status status, PayChannel channel, String reference, int page) {
        auth.require();
        if (page < 1 || page > 100000 || (reference != null && reference.length() > 64))
            throw new BizException(1001, "查询参数有误");
        var sql = new StringBuilder(" FROM billing_recon_case WHERE 1=1");
        var args = new ArrayList<Object>();
        if (status != null) { sql.append(" AND status=?"); args.add(status.name()); }
        if (channel != null) { sql.append(" AND channel=?"); args.add(channel.name()); }
        if (reference != null && !reference.isBlank()) {
            sql.append(" AND (reference_no=? OR order_id=? OR payment_id=?)");
            for (int i=0;i<3;i++) args.add(reference.strip());
        }
        long count = jdbc.queryForObject("SELECT COUNT(*)" + sql,Long.class,args.toArray());
        args.add((long)(page-1)*20);
        var data = jdbc.query("SELECT *" + sql + " ORDER BY last_seen_at DESC,id LIMIT 20 OFFSET ?",this::map,args.toArray());
        return new Page(data,count,page,20);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Case review(UUID id, long version, String note) {
        var admin = auth.require();
        String reason = note == null ? "" : note.strip();
        if (reason.length() < 2 || reason.length() > 300)
            throw new BizException(1001, "请填写 2 至 300 字的核对备注");
        var item = jdbc.query("SELECT * FROM billing_recon_case WHERE id=? FOR UPDATE",this::map,id.toString()).stream()
                .findFirst().orElseThrow(() -> new BizException(404,"财务对账工单不存在"));
        if (item.version() != version) throw new BizException(409,"工单证据已变化，请刷新后再核对");
        if (item.status() == Status.REVIEWED) {
            if (reason.equals(item.reviewNote())) return item;
            throw new BizException(409, "此工单已记录核对结果");
        }
        jdbc.update("""
                UPDATE billing_recon_case SET status='REVIEWED',reviewed_by=?,reviewed_at=?,review_note=? WHERE id=?
                """, admin.id(),Timestamp.from(Instant.now()),reason,item.id());
        admins.audit(admin,"FINANCE_RECON_REVIEW","SUCCESS",null,item.tenantId(),"工单 " + item.id() + " · " + reason);
        return jdbc.queryForObject("SELECT * FROM billing_recon_case WHERE id=?",this::map,item.id());
    }

    private Case map(ResultSet r, int i) throws SQLException {
        var reviewed = r.getTimestamp("reviewed_at");
        return new Case(r.getString("id"),PayChannel.valueOf(r.getString("channel")),Kind.valueOf(r.getString("kind")),
                r.getString("reference_no"),Issue.valueOf(r.getString("issue")),r.getString("tenant_id"),r.getString("order_id"),
                r.getString("payment_id"),r.getObject("statement_day",LocalDate.class),r.getString("source_label"),
                r.getString("evidence"),Status.valueOf(r.getString("status")),r.getLong("version"),r.getTimestamp("first_seen_at").toInstant(),
                r.getTimestamp("last_seen_at").toInstant(),r.getString("reviewed_by"),reviewed == null ? null : reviewed.toInstant(),
                r.getString("review_note"));
    }
}
