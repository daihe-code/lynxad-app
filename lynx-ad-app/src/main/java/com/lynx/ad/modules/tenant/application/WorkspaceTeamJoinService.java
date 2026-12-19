package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.domain.model.PasswordHasher;
import com.lynx.ad.modules.tenant.domain.model.User;
import com.lynx.ad.modules.tenant.domain.port.SmsGateway;
import com.lynx.ad.modules.tenant.domain.port.UserRepository;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class WorkspaceTeamJoinService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TTL = 300, COOLDOWN = 60, MAX_ATTEMPTS = 5;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final WorkspaceTeamService team;
    private final WorkspaceAccess access;
    private final PhoneAccess phones;
    private final UserRepository users;
    private final PasswordHasher hasher;
    private final SmsGateway sms;
    private final LynxAdProperties properties;

    public WorkspaceTeamJoinService(JdbcTemplate jdbc, PlatformTransactionManager transactions, WorkspaceTeamService team,
            WorkspaceAccess access, PhoneAccess phones, UserRepository users, PasswordHasher hasher, SmsGateway sms, LynxAdProperties properties) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.team = team;
        this.access = access;
        this.phones = phones;
        this.users = users;
        this.hasher = hasher;
        this.sms = sms;
        this.properties = properties;
    }

    public record Sent(String id,int ttlSec,int cooldownSec) {}
    private record Challenge(long version,String hash,int attempts,Instant expiresAt,String status,String resultId) {}

    public Sent send(PhoneNumber phone,MemberRole role) {
        var initial = access.require(MemberRole.OWNER, MemberRole.ADMIN);
        requireRole(initial,role);
        var config = properties.getSms();
        if (config.isOff()) throw new BizException(1112,"短信网关已关闭");
        if (config.isLive() && !config.isLiveConfigured()) throw new BizException(1114,"短信服务未配置");
        String id = UUID.randomUUID().toString();
        String code = String.format(Locale.ROOT,"%06d",RANDOM.nextInt(1_000_000));
        String hash = hasher.hash(id + ":" + code);
        tx.executeWithoutResult(s -> {
            phones.lockAllowed(phone);
            var manager = team.lockManager();
            requireRole(manager,role);
            assertJoinable(manager.tenantId(),phone);
            team.requireSeat(manager.tenantId()); // Hint only; a code does not occupy a seat.
            Instant now = Instant.now();
            int sentToPhone = jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_join_code WHERE phone=? AND created_at>?",
                    Integer.class,phone.value(),Timestamp.from(now.minusSeconds(COOLDOWN)));
            int actorBurst = jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_join_code WHERE actor_user_id=? AND created_at>?",
                    Integer.class,manager.userId(),Timestamp.from(now.minusSeconds(COOLDOWN)));
            int actorDaily = jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_join_code WHERE actor_user_id=? AND created_at>?",
                    Integer.class,manager.userId(),Timestamp.from(now.minusSeconds(86400)));
            int phoneHour = jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_join_code WHERE phone=? AND created_at>?",
                    Integer.class,phone.value(),Timestamp.from(now.minusSeconds(3600)));
            int phoneDay = jdbc.queryForObject("SELECT COUNT(*) FROM workspace_team_join_code WHERE phone=? AND created_at>?",
                    Integer.class,phone.value(),Timestamp.from(now.minusSeconds(86400)));
            if (sentToPhone > 0 || phoneHour >= 5 || phoneDay >= 10 || actorBurst >= 3 || actorDaily >= 50) throw new BizException(1115,"发送过于频繁，请稍后再试");
            jdbc.update("UPDATE workspace_team_join_code SET status='REVOKED' WHERE tenant_id=? AND actor_user_id=? AND status IN ('CREATED','SENT')",
                    manager.tenantId(),manager.userId());
            jdbc.update("""
                    INSERT INTO workspace_team_join_code(id,tenant_id,actor_user_id,actor_membership_id,actor_permission_version,phone,target_role,code_hash,status,created_at,expires_at)
                    VALUES(?,?,?,?,?,?,?,?,'CREATED',?,?)
                    """,id,manager.tenantId(),manager.userId(),manager.id(),manager.version(),phone.value(),role.name(),hash,
                    Timestamp.from(now),Timestamp.from(now.plusSeconds(TTL)));
        });
        try {
            var invitation = jdbc.queryForObject("""
                    SELECT t.name,u.phone FROM sys_tenant t JOIN sys_user u ON u.id=?
                    WHERE t.id=?
                    """, (r,i)->new SmsGateway.Invitation(r.getString(1),role==MemberRole.ADMIN?"管理员":"协作成员",
                    AuthCommandService.maskPhone(r.getString(2))),initial.userId(),initial.tenantId());
            sms.sendTeamJoin(phone,code,invitation);
        } catch (RuntimeException error) {
            jdbc.update("UPDATE workspace_team_join_code SET status='REVOKED' WHERE id=? AND status='CREATED'",id);
            throw error;
        }
        if (jdbc.update("UPDATE workspace_team_join_code SET status='SENT' WHERE id=? AND status='CREATED' AND expires_at>CURRENT_TIMESTAMP",id) != 1)
            throw invalid();
        return new Sent(id,TTL,COOLDOWN);
    }

    public String join(String id,PhoneNumber phone,MemberRole role,String code) {
        var initial = access.require(MemberRole.OWNER, MemberRole.ADMIN);
        requireRole(initial,role);
        if (code == null || !code.matches("[0-9]{6}")) throw invalid();
        String result = tx.execute(s -> {
            phones.lockAllowed(phone);
            // Same phone -> user -> workspace lock order as login and account moderation.
            var person = users.findByPhone(phone);
            var lockedUser = person.map(u -> users.findByIdForUpdate(u.id()).orElseThrow(WorkspaceTeamJoinService::invalid));
            var manager = team.lockManager();
            requireRole(manager,role);
            var challenge = jdbc.query("""
                    SELECT actor_permission_version,code_hash,attempts,expires_at,status,joined_membership_id FROM workspace_team_join_code
                    WHERE id=? AND tenant_id=? AND actor_user_id=? AND actor_membership_id=? AND phone=? AND target_role=? FOR UPDATE
                    """,(r,i) -> new Challenge(r.getLong(1),r.getString(2),r.getInt(3),r.getTimestamp(4).toInstant(),r.getString(5),r.getString(6)),
                    id,manager.tenantId(),manager.userId(),manager.id(),phone.value(),role.name()).stream().findFirst().orElseThrow(WorkspaceTeamJoinService::invalid);
            if (challenge.version() != manager.version() || !java.util.List.of("SENT","USED").contains(challenge.status())
                    || !challenge.expiresAt().isAfter(Instant.now()) || challenge.attempts() >= MAX_ATTEMPTS) throw invalid();
            if (!hasher.matches(id + ":" + code,challenge.hash())) {
                jdbc.update("UPDATE workspace_team_join_code SET attempts=attempts+1 WHERE id=?",id);
                return null; // Commit the attempt before sending the error back.
            }
            if ("USED".equals(challenge.status())) {
                // Replay the same receipt only; never re-create an old membership on a retry.
                if (challenge.resultId()==null || lockedUser.isEmpty() || jdbc.queryForObject("""
                        SELECT COUNT(*) FROM tenant_member WHERE membership_id=? AND tenant_id=?
                        AND user_id=? AND member_role=? AND status='ACTIVE'
                        """,Integer.class,challenge.resultId(),manager.tenantId(),lockedUser.get().id().value(),role.name())!=1)
                    throw invalid();
                return challenge.resultId();
            }
            assertJoinable(manager.tenantId(),phone);
            team.requireSeat(manager.tenantId());
            var user = lockedUser.orElseGet(() -> {
                var created = User.register(phone);
                users.save(created);
                return created;
            });
            if (!user.isActive() || !user.phone().equals(phone)) throw new BizException(1911,"该用户身份不可用");
            String member = UUID.randomUUID().toString();
            int reopened = jdbc.update("""
                    UPDATE tenant_member SET membership_id=?,member_role=?,child_roles=NULL,status='ACTIVE',permission_version=permission_version+1
                    WHERE tenant_id=? AND user_id=? AND status='REMOVED'
                    """,member,role.name(),manager.tenantId(),user.id().value());
            if (reopened == 0) jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status) VALUES(?,?,?,?,'ACTIVE')",
                    manager.tenantId(),user.id().value(),role.name(),member);
            if (reopened == 1) jdbc.update("UPDATE ad_account_binding SET requires_grant_after=CURRENT_TIMESTAMP WHERE tenant_id=? AND bound_user_id=? AND requires_grant_after IS NOT NULL",
                    manager.tenantId(),user.id().value());
            jdbc.update("UPDATE workspace_team_join_code SET status='USED',joined_membership_id=? WHERE id=?",member,id);
            team.event(manager,member,"JOIN_SMS");
            return member;
        });
        if (result == null) throw invalid();
        return result;
    }

    public void cancel(String id) {
        var manager = access.require(MemberRole.OWNER, MemberRole.ADMIN);
        jdbc.update("UPDATE workspace_team_join_code SET status='REVOKED' WHERE id=? AND tenant_id=? AND actor_user_id=? AND actor_membership_id=? AND status IN ('CREATED','SENT')",
                id,manager.tenantId(),manager.userId(),manager.id());
    }

    private void assertJoinable(String tenant,PhoneNumber phone) {
        if (jdbc.queryForObject("""
                SELECT COUNT(*) FROM tenant_member m JOIN sys_user u ON u.id=m.user_id
                WHERE m.tenant_id=? AND u.phone=? AND m.status<>'REMOVED'
                """,Integer.class,tenant,phone.value()) > 0) throw new BizException(1911,"该手机号已是团队成员，已停用成员请直接恢复");
    }

    private static void requireRole(WorkspaceAccess.Membership actor,MemberRole target) {
        if (target != MemberRole.MEMBER && !(target == MemberRole.ADMIN && actor.role() == MemberRole.OWNER))
            throw new BizException(403,"不能添加该角色");
    }

    private static BizException invalid() { return new BizException(1101,"加入验证码不正确或已失效，请重新获取"); }
}
