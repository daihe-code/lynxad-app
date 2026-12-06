package com.lynx.ad.modules.tenant.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.domain.model.PasswordHasher;
import com.lynx.ad.modules.tenant.domain.port.SmsGateway;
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
public class WorkspaceOwnerTransferService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final WorkspaceTeamService team;
    private final WorkspaceAccess access;
    private final LynxAdProperties properties;
    private final SmsGateway sms;
    private final PasswordHasher hashes;
    private final TransactionTemplate tx;

    public WorkspaceOwnerTransferService(JdbcTemplate jdbc, WorkspaceTeamService team, WorkspaceAccess access,
            LynxAdProperties properties, SmsGateway sms, PasswordHasher hashes, PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.team=team; this.access=access; this.properties=properties; this.sms=sms; this.hashes=hashes;
        tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private record Transfer(String id,String owner,long ownerVersion,String recipient,long recipientVersion,
                            String hash,int attempts,String status,Instant expiresAt) {}
    public record Pending(String id,boolean canAccept,Instant expiresAt) {}

    public String send(String recipientId) {
        var config=properties.getSms();
        if (config.isOff() || config.isLive() && !config.isLiveConfigured()) throw new BizException(1114,"短信服务未配置");
        String id=UUID.randomUUID().toString();
        String code=String.format(Locale.ROOT,"%06d",RANDOM.nextInt(1_000_000));
        String hash=hashes.hash(id+":"+code);
        String phone=tx.execute(s -> {
            var owner=lockOwner();
            var recipient=recipient(owner.tenantId(),recipientId,owner.id());
            ensureNoOtherOwnership(owner.tenantId(),recipient.userId());
            Instant now=Instant.now();
            if (jdbc.queryForObject("SELECT COUNT(*) FROM workspace_owner_transfer WHERE tenant_id=? AND owner_membership_id=? AND created_at>?",
                    Integer.class,owner.tenantId(),owner.id(),Timestamp.from(now.minusSeconds(60)))>0
                    || jdbc.queryForObject("SELECT COUNT(*) FROM workspace_owner_transfer WHERE tenant_id=? AND owner_membership_id=? AND created_at>?",
                    Integer.class,owner.tenantId(),owner.id(),Timestamp.from(now.minusSeconds(86400)))>=10)
                throw new BizException(1115,"发送过于频繁，请稍后再试");
            jdbc.update("UPDATE workspace_owner_transfer SET status='CANCELLED',code_hash=NULL WHERE tenant_id=? AND status IN ('SENDING','CHALLENGE','PENDING')",owner.tenantId());
            jdbc.update("""
                    INSERT INTO workspace_owner_transfer(id,tenant_id,owner_membership_id,owner_version,
                        recipient_membership_id,recipient_version,code_hash,status,created_at,expires_at)
                    VALUES(?,?,?,?,?,?,?,'SENDING',?,?)
                    """,id,owner.tenantId(),owner.id(),owner.version(),recipient.id(),recipient.version(),hash,
                    Timestamp.from(now),Timestamp.from(now.plusSeconds(300)));
            return jdbc.queryForObject("SELECT phone FROM sys_user WHERE id=? AND status='ACTIVE'",String.class,owner.userId());
        });
        try { sms.send(new PhoneNumber(phone),code); }
        catch (RuntimeException ex) {
            jdbc.update("UPDATE workspace_owner_transfer SET status='CANCELLED',code_hash=NULL WHERE id=? AND status='SENDING'",id);
            throw ex;
        }
        if (jdbc.update("UPDATE workspace_owner_transfer SET status='CHALLENGE' WHERE id=? AND status='SENDING' AND expires_at>CURRENT_TIMESTAMP",id)!=1)
            throw invalid();
        return id;
    }

    public void confirm(String id,String code) {
        if (code==null || !code.matches("[0-9]{6}")) throw invalid();
        boolean verified=Boolean.TRUE.equals(tx.execute(s -> {
            var owner=lockOwner();
            var row=load(owner.tenantId(),id);
            if (!owner.id().equals(row.owner()) || owner.version()!=row.ownerVersion()) throw invalid();
            if ("PENDING".equals(row.status()) && row.expiresAt().isAfter(Instant.now())) return true;
            if (!"CHALLENGE".equals(row.status()) || !row.expiresAt().isAfter(Instant.now()) || row.attempts()>=5) throw invalid();
            var recipient=recipient(owner.tenantId(),row.recipient(),owner.id());
            if (recipient.version()!=row.recipientVersion()) throw invalid();
            if (!hashes.matches(id+":"+code,row.hash())) {
                jdbc.update("UPDATE workspace_owner_transfer SET attempts=attempts+1 WHERE id=?",id);
                return false;
            }
            jdbc.update("UPDATE workspace_owner_transfer SET status='PENDING',code_hash=NULL,expires_at=? WHERE id=?",
                    Timestamp.from(Instant.now().plusSeconds(86400)),id);
            team.event(owner,id,"OFFER_OWNERSHIP");
            return true;
        }));
        if (!verified) throw invalid();
    }

    public Pending pending() {
        var member=access.current();
        return jdbc.query("""
                SELECT id,recipient_membership_id,expires_at FROM workspace_owner_transfer
                WHERE tenant_id=? AND status='PENDING' AND expires_at>CURRENT_TIMESTAMP
                  AND (owner_membership_id=? OR recipient_membership_id=?) ORDER BY created_at DESC LIMIT 1
                """,(r,i)->new Pending(r.getString(1),member.id().equals(r.getString(2)),r.getTimestamp(3).toInstant()),
                member.tenantId(),member.id(),member.id()).stream().findFirst().orElse(null);
    }

    public void cancel(String id) {
        tx.executeWithoutResult(s -> {
            var owner=lockOwner();
            if (jdbc.update("UPDATE workspace_owner_transfer SET status='CANCELLED',code_hash=NULL WHERE tenant_id=? AND id=? AND owner_membership_id=? AND status IN ('SENDING','CHALLENGE','PENDING')",
                    owner.tenantId(),id,owner.id())==1) team.event(owner,id,"CANCEL_OWNERSHIP");
        });
    }

    public void accept(String id) {
        var initial=access.current();
        tx.executeWithoutResult(s -> {
            // Serialize gains of ownership across different teams for the same user.
            if (jdbc.queryForList("SELECT id FROM sys_user WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,initial.userId()).isEmpty()) throw invalid();
            team.lock(initial.tenantId());
            var member=access.current();
            var row=load(member.tenantId(),id);
            if (!row.recipient().equals(member.id())) throw new BizException(403,"仅接收人本人可接受转让");
            if ("ACCEPTED".equals(row.status()) && member.role()==MemberRole.OWNER) return;
            if (!"PENDING".equals(row.status()) || !row.expiresAt().isAfter(Instant.now()) || row.recipientVersion()!=member.version()) throw invalid();
            var formerOwner=jdbc.query("SELECT user_id FROM tenant_member WHERE tenant_id=? AND membership_id=? AND status='ACTIVE' AND member_role='OWNER' AND permission_version=? FOR UPDATE",
                    (r,i)->r.getString(1),member.tenantId(),row.owner(),row.ownerVersion()).stream().findFirst().orElseThrow(WorkspaceOwnerTransferService::invalid);
            if (formerOwner.equals(member.userId())) throw invalid();
            ensureNoOtherOwnership(member.tenantId(),member.userId());
            if (jdbc.queryForObject("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND member_role='OWNER' AND status='ACTIVE'",Integer.class,member.tenantId())!=1) throw invalid();
            jdbc.update("UPDATE tenant_member SET member_role='ADMIN',child_roles=NULL,permission_version=permission_version+1 WHERE tenant_id=? AND membership_id=?",member.tenantId(),row.owner());
            jdbc.update("UPDATE tenant_member SET member_role='OWNER',child_roles=NULL,permission_version=permission_version+1 WHERE tenant_id=? AND membership_id=?",member.tenantId(),member.id());
            jdbc.update("UPDATE workspace_owner_transfer SET status='ACCEPTED' WHERE id=?",id);
            team.event(member,id,"ACCEPT_OWNERSHIP");
        });
    }

    private WorkspaceAccess.Membership lockOwner() {
        var owner=access.require(MemberRole.OWNER);
        team.lock(owner.tenantId());
        return access.require(MemberRole.OWNER);
    }
    private WorkspaceAccess.Membership recipient(String tenant,String id,String ownerMembership) {
        if (id==null || id.equals(ownerMembership)) throw invalid();
        String user=jdbc.query("SELECT user_id FROM tenant_member WHERE tenant_id=? AND membership_id=? AND status='ACTIVE' AND member_role IN ('ADMIN','MEMBER')",
                (r,i)->r.getString(1),tenant,id).stream().findFirst().orElseThrow(WorkspaceOwnerTransferService::invalid);
        return access.member(tenant,user);
    }
    private void ensureNoOtherOwnership(String tenant,String recipient) {
        // A personal workspace is not a second owned team. Legacy teams are identified by actual member history.
        if (jdbc.queryForObject("""
                SELECT COUNT(*) FROM tenant_member m JOIN sys_tenant t ON t.id=m.tenant_id
                WHERE m.user_id=? AND m.member_role='OWNER' AND m.status='ACTIVE' AND t.status IN ('ACTIVE','TERMINATING') AND m.tenant_id<>?
                  AND (t.workspace_kind='TEAM'
                    OR EXISTS (SELECT 1 FROM billing_subscription s WHERE s.tenant_id=t.id AND s.plan_code IN ('E1','E2','E3'))
                    OR EXISTS (SELECT 1 FROM tenant_member c WHERE c.tenant_id=m.tenant_id AND c.member_role<>'OWNER'))
                """,Integer.class,recipient,tenant)>0) throw new BizException(1911,"接收人已有自有团队，请先处理原所有权");
    }
    private Transfer load(String tenant,String id) {
        return jdbc.query("SELECT * FROM workspace_owner_transfer WHERE tenant_id=? AND id=? FOR UPDATE",(r,i)->new Transfer(
                id,r.getString("owner_membership_id"),r.getLong("owner_version"),r.getString("recipient_membership_id"),
                r.getLong("recipient_version"),r.getString("code_hash"),r.getInt("attempts"),r.getString("status"),r.getTimestamp("expires_at").toInstant()),tenant,id)
                .stream().findFirst().orElseThrow(WorkspaceOwnerTransferService::invalid);
    }
    private static BizException invalid() {return new BizException(1911,"转让请求或验证码已失效，请重新发起");}
}
