package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.common.security.TenantPrincipal;
import com.lynx.ad.modules.tenant.domain.model.PasswordHasher;
import com.lynx.ad.modules.tenant.domain.port.SmsGateway;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AccountClosureService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration RECEIPT_LIFETIME = Duration.ofDays(7);
    private final JdbcTemplate jdbc;
    private final SmsGateway sms;
    private final PasswordHasher hashes;
    private final LynxAdProperties properties;
    private final AccountClosureInbox inbox;
    private final JwtService jwt;
    private final TransactionTemplate tx;

    public AccountClosureService(JdbcTemplate jdbc, SmsGateway sms, PasswordHasher hashes,
                                 LynxAdProperties properties, AccountClosureInbox inbox, JwtService jwt, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.sms = sms;
        this.hashes = hashes;
        this.properties = properties;
        this.inbox = inbox;
        this.jwt = jwt;
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private record Subject(String user, String phone, long version, String status) {}
    private record Case(String id, String user, String revision, long version, String status, String hash,
                        Instant codeExpires, int attempts, Instant created, Instant updated, String recentLoginSession) {}
    private record Send(Case request, String phone, String nonce) {}
    private record Relation(String tenant, String tenantStatus, String member, long version, String role,
                            String status, boolean recordedTeam) {
        boolean open() { return !List.of("TERMINATED", "DELETED").contains(tenantStatus); }
        boolean ownedTeam() { return open() && "OWNER".equals(role) && recordedTeam; }
        boolean needsApproval() { return "ACTIVE".equals(tenantStatus) && !"OWNER".equals(role); }
    }
    public record Progress(String id, String status, int approved, int required, Instant updatedAt) {}
    public record Receipt(Progress progress, String receipt, Instant codeExpiresAt, boolean recentSmsLoginBound) {
        @Override public String toString() { return "AccountClosureReceipt[" + progress + "]"; }
    }
    public record Approval(String requestId, String maskedPhone, Instant submittedAt) {}

    public Receipt current() {
        String user = user();
        Case request = latest(user);
        return request == null || expired(request, Instant.now()) ? null : receipt(request);
    }

    public Receipt startWithRecentLogin(String confirmedRevision) {
        checkRevision(confirmedRevision);
        String user = user();
        Case request = tx.execute(status -> {
            Subject subject = active(lockSubject(user));
            var relations = lockScope(user);
            Instant now = Instant.now();
            String session = requireRecentLogin(now);
            Case current = startCase(subject, confirmedRevision, relations, now);
            if (session.equals(current.recentLoginSession)) return current;
            if (current.recentLoginSession != null || jdbc.queryForObject(
                    "SELECT COUNT(*) FROM account_closure WHERE sms_login_session_id=?", Integer.class,session) > 0)
                throw recentLoginUnavailable();
            jdbc.update("UPDATE account_closure SET sms_login_session_id=? WHERE id=?", session,current.id);
            return load(current.id);
        });
        return receipt(request);
    }

    public Receipt send(String confirmedRevision) {
        checkRevision(confirmedRevision);
        var config = properties.getSms();
        if (config.isOff() || config.isLive() && !config.isLiveConfigured()) throw new BizException(1114, "短信服务未配置");
        String user = user();
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        var reservation = tx.execute(status -> {
            Subject subject = active(lockSubject(user));
            List<Relation> relations = lockScope(user);
            Instant now = Instant.now();
            Case current = startCase(subject, confirmedRevision, relations, now);
            if (sendCount(user, now.minusSeconds(60)) > 0 || sendCount(user, now.minusSeconds(86_400)) >= 10)
                throw new BizException(1115, "发送过于频繁，请稍后再试");
            String nonce = UUID.randomUUID().toString();
            if (current.attempts >= 5) throw new BizException(409, "验证码错误次数过多，请取消后重新发起");
            jdbc.update("INSERT INTO account_closure_sms_send(id,user_id,sent_at) VALUES(?,?,?)", nonce, user, ts(now));
            jdbc.update("UPDATE account_closure SET send_nonce=?,code_hash=NULL,code_expires_at=NULL,updated_at=? WHERE id=?",
                    nonce, ts(now), current.id);
            return new Send(current, subject.phone, nonce);
        });
        // No external call while holding the account/workspace locks. Only this reservation may activate its code.
        sms.send(new PhoneNumber(reservation.phone), code);
        Instant now = Instant.now();
        if (jdbc.update("""
                UPDATE account_closure SET code_hash=?,code_expires_at=?,send_nonce=NULL,updated_at=?
                WHERE id=? AND send_nonce=? AND status='STARTED'
                """, hashes.hash(proof(reservation.request.id, code)), ts(now.plusSeconds(300)), ts(now),
                reservation.request.id, reservation.nonce) != 1) throw changed();
        return receipt(load(reservation.request.id));
    }

    private Case startCase(Subject subject, String confirmedRevision, List<Relation> relations, Instant now) {
        if (!digest(relations).equals(confirmedRevision)) throw changed();
        if (relations.stream().anyMatch(Relation::ownedTeam)) throw ownerBlocked();
        Case current = latest(subject.user);
        if (current != null && "PENDING_APPROVAL".equals(current.status) && !expired(current, now))
            throw new BizException(409, "已有账号注销申请待审批");
        if (current != null && "STARTED".equals(current.status) && !expired(current, now)
                && current.version == subject.version && current.revision.equals(confirmedRevision)) return current;
        if (current != null && isOpen(current)) setState(current.id, "STALE", now);
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO account_closure(id,user_id,scope_revision,session_version,status,created_at,updated_at)
                VALUES(?,?,?,?,'STARTED',?,?)
                """, id,subject.user,confirmedRevision,subject.version,ts(now),ts(now));
        for (Relation relation : relations) if (relation.needsApproval())
            inbox.record(id,relation.tenant,subject.user,AuthCommandService.maskPhone(subject.phone),"STARTED",now);
        return load(id);
    }

    public Progress submit(String id, String code, boolean confirmed) {
        if (!confirmed) throw new BizException(400, "请先确认注销影响");
        if (code != null && !code.matches("[0-9]{6}")) throw invalidCode();
        String user = user();
        Progress outcome = tx.execute(status -> {
            Subject subject = active(lockSubject(user));
            Case request = own(id, user);
            if (!"STARTED".equals(request.status)) return progress(request);
            List<Relation> relations = lockScope(user);
            Instant now = Instant.now();
            if (!scopeMatches(request, subject, relations) || expired(request, now)) {
                setState(id, "STALE", now);
                return progress(load(id));
            }
            if (code == null) {
                if (request.recentLoginSession == null || !request.recentLoginSession.equals(requireRecentLogin(now)))
                    throw recentLoginUnavailable();
            } else if (request.hash == null || request.codeExpires == null || !now.isBefore(request.codeExpires)
                    || request.attempts >= 5) return null;
            else if (!hashes.matches(proof(id, code), request.hash)) {
                jdbc.update("UPDATE account_closure SET attempts=attempts+1 WHERE id=?", id);
                return null;
            }
            List<Relation> approvals = relations.stream().filter(Relation::needsApproval).toList();
            for (Relation r : approvals) jdbc.update("""
                    INSERT INTO account_closure_approval(request_id,tenant_id,owner_only,status) VALUES(?,?,?,'PENDING')
                    """, id, r.tenant, "ADMIN".equals(r.role));
            if (approvals.isEmpty()) complete(request, subject, relations, now);
            else setState(id, "PENDING_APPROVAL", now);
            return progress(load(id));
        });
        if (outcome == null) throw invalidCode();
        return outcome;
    }

    public void cancel(String id) {
        String user = user();
        tx.executeWithoutResult(t -> {
            active(lockSubject(user));
            Case request = own(id, user);
            if ("CANCELLED".equals(request.status)) return;
            if (!"STARTED".equals(request.status)) throw new BizException(409, "已提交的申请不能在这里取消");
            setState(id, "CANCELLED", Instant.now());
        });
    }

    public Progress readReceipt(String id, String key) {
        if (key == null || !key.matches("[0-9a-f]{64}")) throw invalidReceipt();
        Case request = find(id);
        if (request == null || !MessageDigest.isEqual(key.getBytes(StandardCharsets.US_ASCII),
                receiptKey(request).getBytes(StandardCharsets.US_ASCII)) || expired(request, Instant.now())) throw invalidReceipt();
        return progress(request);
    }

    public List<Approval> approvals() {
        String reviewer = user();
        String tenant = TenantContext.requireTenantId().value();
        String role = manager(tenant, reviewer);
        return jdbc.query("""
                SELECT c.id,u.phone,c.updated_at FROM account_closure_approval a
                JOIN account_closure c ON c.id=a.request_id
                JOIN sys_user u ON u.id=c.user_id AND u.status='ACTIVE'
                WHERE a.tenant_id=? AND a.status='PENDING' AND c.status='PENDING_APPROVAL'
                      AND c.user_id<>? AND (a.owner_only=FALSE OR ?='OWNER') AND c.updated_at>?
                ORDER BY c.updated_at,c.id
                """, (r,i) -> new Approval(r.getString(1), AuthCommandService.maskPhone(r.getString(2)), r.getTimestamp(3).toInstant()),
                tenant, reviewer, role, ts(Instant.now().minus(RECEIPT_LIFETIME)));
    }

    public void decide(String id, boolean approve) {
        String reviewer = user();
        String tenant = TenantContext.requireTenantId().value();
        manager(tenant, reviewer);
        tx.executeWithoutResult(t -> {
            Case initial = load(id);
            if (reviewer.equals(initial.user)) throw forbidden();
            Subject subject = lockSubject(initial.user);
            Case request = load(id);
            // Prove this case belongs to the current team before touching any relationships.
            var eligible = jdbc.query("SELECT owner_only,status FROM account_closure_approval WHERE request_id=? AND tenant_id=?",
                    (r,i) -> new Decision(r.getBoolean(1), r.getString(2)), id, tenant).stream().findFirst().orElseThrow(AccountClosureService::forbidden);
            List<Relation> relations = lockScope(subject.user, tenant);
            String reviewerRole = manager(tenant, reviewer);
            if (eligible.ownerOnly && !"OWNER".equals(reviewerRole)) throw forbidden();
            if ((approve && "APPROVED".equals(eligible.status)) || (!approve && "REJECTED".equals(eligible.status))) return;
            if (!"ACTIVE".equals(subject.status) || !"PENDING_APPROVAL".equals(request.status) || !"PENDING".equals(eligible.status))
                throw new BizException(409, "申请状态已变更");
            Instant now = Instant.now();
            if (!scopeMatches(request, subject, relations) || expired(request, now)) {
                setState(id, "STALE", now);
                return;
            }
            jdbc.update("""
                    UPDATE account_closure_approval SET status=?,approver_user_id=?,decided_at=? WHERE request_id=? AND tenant_id=?
                    """, approve ? "APPROVED" : "REJECTED", reviewer, ts(now), id, tenant);
            if (!approve) setState(id, "REJECTED", now);
            else {
                Progress approvals = progress(request);
                if (approvals.approved == approvals.required) complete(request, subject, relations, now);
            }
        });
    }

    private record Decision(boolean ownerOnly, String status) {}

    private void complete(Case request, Subject subject, List<Relation> relations, Instant now) {
        // Only the applicant's identity and local authority change. Do not release advertiser slots,
        // transfer OAuth credentials, touch delivery plans, or call the advertising platform.
        if (jdbc.update("""
                UPDATE account_closure SET closed_phone=?
                WHERE id=? AND user_id=? AND status IN ('STARTED','PENDING_APPROVAL') AND closed_phone IS NULL
                """, subject.phone, request.id, subject.user) != 1) throw changed();
        if (jdbc.update("""
                UPDATE sys_user SET status='DELETED',session_version=session_version+1,password_hash=NULL,phone=NULL
                WHERE id=? AND status='ACTIVE' AND phone=?
                """, subject.user, subject.phone) != 1) throw changed();
        jdbc.update("UPDATE workspace_team_join_code SET status='REVOKED' WHERE actor_membership_id IN (SELECT membership_id FROM tenant_member WHERE user_id=?) AND status IN ('CREATED','SENT')", subject.user);
        jdbc.update("""
                UPDATE workspace_owner_transfer SET status='CANCELLED',code_hash=NULL
                WHERE recipient_membership_id IN (SELECT membership_id FROM tenant_member WHERE user_id=?)
                  AND status IN ('SENDING','CHALLENGE','PENDING')
                """, subject.user);
        jdbc.update("UPDATE tenant_member SET status='REMOVED',permission_version=permission_version+1 WHERE user_id=? AND status IN ('ACTIVE','DISABLED')", subject.user);
        jdbc.update("""
                UPDATE ad_account_binding SET status='MEMBER_SUSPENDED',binding_version=binding_version+1,updated_at=?,requires_grant_after=?
                WHERE bound_user_id=? AND status='ACTIVE'
                """, ts(now), ts(now), subject.user);
        setState(request.id, "COMPLETED", now);
        for (Relation r : relations) if (r.needsApproval())
            inbox.record(request.id, r.tenant, subject.user, AuthCommandService.maskPhone(subject.phone), "COMPLETED", now);
    }

    static String scopeRevision(JdbcTemplate jdbc, String user) { return digest(scope(jdbc, user)); }

    static Instant availableSmsLoginUntil(JdbcTemplate jdbc, TenantPrincipal actor, Instant now) {
        var validUntil = actor.recentSmsLoginUntil(now).orElse(null);
        if (validUntil == null) return null;
        Case used = jdbc.query("SELECT * FROM account_closure WHERE sms_login_session_id=?",AccountClosureService::map,
                actor.sessionId().orElseThrow()).stream().findFirst().orElse(null);
        return used == null || "STARTED".equals(used.status) && !expired(used,now) ? validUntil : null;
    }

    private String requireRecentLogin(Instant now) {
        var principal = TenantContext.require();
        if (!jwt.matchesCurrentSmsLogin(principal,now)) throw recentLoginUnavailable();
        String session = principal.sessionId().orElseThrow();
        if (jdbc.queryForObject("SELECT COUNT(*) FROM workspace_session_revocation WHERE session_id=? AND expires_at>?",
                Integer.class,session,ts(now)) > 0) throw recentLoginUnavailable();
        return session;
    }

    private List<Relation> lockScope(String user, String... extra) {
        var active = scope(jdbc, user);
        java.util.stream.Stream.concat(active.stream().map(Relation::tenant), java.util.Arrays.stream(extra))
                .distinct().sorted().forEach(tenant -> jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? FOR UPDATE", String.class, tenant));
        return scope(jdbc, user);
    }

    private static List<Relation> scope(JdbcTemplate jdbc, String user) {
        return jdbc.query("""
                SELECT m.tenant_id,t.status,m.membership_id,m.permission_version,m.member_role,m.status,
                  (COALESCE(t.workspace_kind,'')='TEAM' OR EXISTS(SELECT 1 FROM tenant_member h WHERE h.tenant_id=m.tenant_id AND h.user_id<>m.user_id AND h.member_role<>'OWNER'))
                FROM tenant_member m JOIN sys_tenant t ON t.id=m.tenant_id
                WHERE m.user_id=? AND m.status IN ('ACTIVE','DISABLED') ORDER BY m.tenant_id
                """, (r,i) -> new Relation(r.getString(1),r.getString(2),r.getString(3),r.getLong(4),r.getString(5),r.getString(6),r.getBoolean(7)), user);
    }

    private static String digest(List<Relation> relations) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(relations.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private boolean scopeMatches(Case request, Subject subject, List<Relation> relations) {
        return request.version == subject.version && request.revision.equals(digest(relations)) && relations.stream().noneMatch(Relation::ownedTeam);
    }

    private String receiptKey(Case request) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.getJwt().getSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("lynxad:account-closure-progress:v1:" + request.id + ":" + request.user)
                    .getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private String manager(String tenant, String user) {
        return jdbc.query("""
                SELECT m.member_role FROM tenant_member m JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                JOIN sys_tenant t ON t.id=m.tenant_id AND t.status='ACTIVE'
                WHERE m.tenant_id=? AND m.user_id=? AND m.status='ACTIVE' AND m.member_role IN ('OWNER','ADMIN')
                """, (r,i) -> r.getString(1), tenant,user).stream().findFirst().orElseThrow(AccountClosureService::forbidden);
    }

    private int sendCount(String user, Instant after) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM account_closure_sms_send WHERE user_id=? AND sent_at>?", Integer.class, user, ts(after));
    }

    private Subject lockSubject(String user) {
        return jdbc.query("SELECT id,phone,session_version,status FROM sys_user WHERE id=? FOR UPDATE",
                (r,i) -> new Subject(r.getString(1),r.getString(2),r.getLong(3),r.getString(4)),user)
                .stream().findFirst().orElseThrow(() -> new BizException(401, "账号身份不可用"));
    }

    private static Subject active(Subject subject) {
        if (!"ACTIVE".equals(subject.status)) throw new BizException(401, "账号身份不可用");
        return subject;
    }

    private static boolean isOpen(Case request) { return List.of("STARTED","PENDING_APPROVAL").contains(request.status); }
    private static boolean expired(Case request, Instant now) {
        Instant until = ("STARTED".equals(request.status) ? request.created.plus(Duration.ofDays(1)) : request.updated.plus(RECEIPT_LIFETIME));
        return !now.isBefore(until);
    }

    private static String user() {
        var principal = TenantContext.require();
        if (principal.sysRole() != SysRole.USER) throw forbidden();
        return principal.userId().value();
    }

    private Receipt receipt(Case request) {
        return new Receipt(progress(request), receiptKey(request), request.codeExpires, request.recentLoginSession != null
                && TenantContext.require().sessionId().filter(request.recentLoginSession::equals).isPresent());
    }
    private Progress progress(Case request) {
        int[] counts = jdbc.queryForObject("""
                SELECT COUNT(*),COALESCE(SUM(CASE WHEN status='APPROVED' THEN 1 ELSE 0 END),0)
                FROM account_closure_approval WHERE request_id=?
                """, (r,i) -> new int[]{r.getInt(1),r.getInt(2)},request.id);
        String status = isOpen(request) && expired(request,Instant.now()) ? "EXPIRED" : request.status;
        return new Progress(request.id, status, counts[1], counts[0], request.updated);
    }

    private void setState(String id, String status, Instant now) {
        jdbc.update("""
                UPDATE account_closure SET status=?,updated_at=?,code_hash=NULL,code_expires_at=NULL,send_nonce=NULL WHERE id=?
                """, status,ts(now),id);
    }

    private Case own(String id,String user) {
        Case request = load(id);
        if (!Objects.equals(user,request.user)) throw forbidden();
        return request;
    }
    private Case latest(String user) {
        return jdbc.query("SELECT * FROM account_closure WHERE user_id=? ORDER BY created_at DESC,id DESC LIMIT 1", AccountClosureService::map,user)
                .stream().findFirst().orElse(null);
    }
    private Case load(String id) {
        Case request = find(id);
        if (request == null) throw forbidden();
        return request;
    }
    private Case find(String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) return null;
        return jdbc.query("SELECT * FROM account_closure WHERE id=?", AccountClosureService::map,id).stream().findFirst().orElse(null);
    }
    private static Case map(java.sql.ResultSet r,int i) throws java.sql.SQLException {
        Timestamp expires = r.getTimestamp("code_expires_at");
        return new Case(r.getString("id"),r.getString("user_id"),r.getString("scope_revision"),r.getLong("session_version"),
                r.getString("status"),r.getString("code_hash"),expires == null ? null : expires.toInstant(),r.getInt("attempts"),
                r.getTimestamp("created_at").toInstant(),r.getTimestamp("updated_at").toInstant(),r.getString("sms_login_session_id"));
    }
    private static void checkRevision(String revision) { if (revision == null || !revision.matches("[0-9a-f]{64}")) throw changed(); }
    private static String proof(String id,String code) { return "ACCOUNT_CLOSURE:" + id + ":" + code; }
    private static Timestamp ts(Instant now) { return Timestamp.from(now); }
    private static BizException changed() { return new BizException(409,"账号关联已变化，请重新核对注销范围"); }
    private static BizException invalidCode() { return new BizException(400,"注销验证码无效、已过期或错误次数过多"); }
    private static BizException recentLoginUnavailable() { return new BizException(409,"本次短信登录不能用于此申请，请获取注销验证码"); }
    private static BizException invalidReceipt() { return new BizException(403,"注销进度凭证无效或已过期"); }
    private static BizException forbidden() { return new BizException(403,"无权操作此注销申请"); }
    private static BizException ownerBlocked() { return new BizException(409,"请先完成自有团队的所有权转让或团队终止"); }
}
