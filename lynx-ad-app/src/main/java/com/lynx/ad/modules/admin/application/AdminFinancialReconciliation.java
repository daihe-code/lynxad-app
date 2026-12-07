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
import java.util.Objects;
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
    public enum Resolution { NOT_A_DIFFERENCE, CONFIRMED_RECORDED, AFTER_SALES_REQUIRED }
    public record Run(int captures, int refunds, int limitedLegacyChecks, int issues, int newCases) {}
    public record Handler(String id,String name) {}
    public record Case(String id, PayChannel channel, Kind kind, String reference, Issue issue, String tenantId, String orderId,
                       String paymentId, LocalDate statementDay, String source, String evidence, Status status, long version,
                       Instant firstSeen, Instant lastSeen, String reviewedBy, Instant reviewedAt, String reviewNote,
                       String assigneeId, Instant assignedAt, Resolution resolution) {}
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
                            UPDATE billing_recon_case SET status='OPEN',version=version+1,reviewed_by=NULL,reviewed_at=NULL,review_note=NULL,resolution=NULL WHERE id=?
                            """, previous.id());
            }
        }
        return new Run(scan.captures(),scan.refunds(),scan.limitedLegacyChecks(),groups.size(),created);
    }

    public List<Handler> handlers() {
        auth.require();
        return admins.phoneAdmins().stream().filter(a->"ACTIVE".equals(a.status()))
                .map(a->new Handler(a.id(),a.displayName()+" · "+a.phone().substring(Math.max(0,a.phone().length()-4)))).toList();
    }

    public Case get(UUID id) {
        auth.require();
        return find(id,false);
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
    public Case assign(UUID id,long version,UUID assignee) {
        var admin=auth.require();
        if(assignee==null)throw new BizException(1001,"请选择处理人");
        var item=find(id,true);
        if(item.status()!=Status.OPEN)throw new BizException(409,"此工单已记录核对结论");
        ensureHandlerMayAct(item,admin);
        if(assignee.toString().equals(item.assigneeId()))return item;
        checkVersion(item,version);
        var target=admins.account(assignee.toString()).filter(a->"ACTIVE".equals(a.status())&&a.phone()!=null)
                .orElseThrow(()->new BizException(409,"处理人已不可用，请重新选择"));
        jdbc.update("""
                UPDATE billing_recon_case SET assignee_id=?,assigned_at=?,version=version+1 WHERE id=?
                """,target.id(),Timestamp.from(Instant.now()),item.id());
        admins.audit(admin,"FINANCE_RECON_ASSIGN","SUCCESS",null,item.tenantId(),
                "工单 "+item.id()+" · 处理人 "+Objects.toString(item.assigneeId(),"未指派")+" → "+target.id());
        return find(id,false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Case review(UUID id, long version, Resolution resolution, String note) {
        var admin = auth.require();
        String reason = note == null ? "" : note.strip();
        if(resolution==null)throw new BizException(1001,"请选择核对结论");
        if (reason.length() < 2 || reason.length() > 300)
            throw new BizException(1001, "请填写 2 至 300 字的核对备注");
        var item=find(id,true);
        if (item.status() == Status.REVIEWED) {
            if (admin.id().equals(item.reviewedBy())&&resolution==item.resolution()&&reason.equals(item.reviewNote())) return item;
            throw new BizException(409, "此工单已记录核对结论");
        }
        checkVersion(item,version);
        ensureHandlerMayAct(item,admin);
        var when=Timestamp.from(Instant.now());
        jdbc.update("""
                UPDATE billing_recon_case SET status='REVIEWED',reviewed_by=?,reviewed_at=?,review_note=?,resolution=?,version=version+1,
                    assignee_id=?,assigned_at=? WHERE id=?
                """, admin.id(),when,reason,resolution.name(),Objects.requireNonNullElse(item.assigneeId(),admin.id()),
                item.assignedAt()==null?when:Timestamp.from(item.assignedAt()),item.id());
        admins.audit(admin,"FINANCE_RECON_REVIEW","SUCCESS",null,item.tenantId(),"工单 " + item.id() + " · " + resolution.name() + " · " + reason);
        return find(id,false);
    }

    private void ensureHandlerMayAct(Case item,AdminAccountStore.Account admin) {
        if(item.assigneeId()!=null && !item.assigneeId().equals(admin.id()) && !admin.canManageAdmins())
            throw new BizException(409,"此工单由处理人或有管理员管理权限的账号操作");
    }

    private static void checkVersion(Case item,long version) {
        if(item.version()!=version)throw new BizException(409,"工单证据或处理人已变化，请刷新后再处理");
    }

    private Case find(UUID id,boolean locked) {
        return jdbc.query("SELECT * FROM billing_recon_case WHERE id=?"+(locked?" FOR UPDATE":""),this::map,id.toString())
                .stream().findFirst().orElseThrow(()->new BizException(404,"财务对账工单不存在"));
    }

    private Case map(ResultSet r, int i) throws SQLException {
        var reviewed = r.getTimestamp("reviewed_at");
        var assigned=r.getTimestamp("assigned_at");
        var resolution=r.getString("resolution");
        return new Case(r.getString("id"),PayChannel.valueOf(r.getString("channel")),Kind.valueOf(r.getString("kind")),
                r.getString("reference_no"),Issue.valueOf(r.getString("issue")),r.getString("tenant_id"),r.getString("order_id"),
                r.getString("payment_id"),r.getObject("statement_day",LocalDate.class),r.getString("source_label"),
                r.getString("evidence"),Status.valueOf(r.getString("status")),r.getLong("version"),r.getTimestamp("first_seen_at").toInstant(),
                r.getTimestamp("last_seen_at").toInstant(),r.getString("reviewed_by"),reviewed == null ? null : reviewed.toInstant(),
                r.getString("review_note"),r.getString("assignee_id"),assigned==null?null:assigned.toInstant(),
                resolution==null?null:Resolution.valueOf(resolution));
    }
}
