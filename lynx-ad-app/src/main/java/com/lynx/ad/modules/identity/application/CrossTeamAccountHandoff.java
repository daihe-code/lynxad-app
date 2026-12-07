package com.lynx.ad.modules.identity.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.billing.application.EntitlementQueryService;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import com.lynx.ad.modules.tenant.application.WorkspaceTeamIdentity;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Formal handoff of a local binding. No provider writes, credential copying, or resource migration. */
@Service
public class CrossTeamAccountHandoff {
    private final JdbcTemplate jdbc;
    private final WorkspaceAccess access;
    private final WorkspaceTeamIdentity teams;
    private final EntitlementQueryService entitlements;
    public CrossTeamAccountHandoff(JdbcTemplate jdbc,WorkspaceAccess access,WorkspaceTeamIdentity teams,EntitlementQueryService entitlements) {
        this.jdbc=jdbc;this.access=access;this.teams=teams;this.entitlements=entitlements;
    }
    enum Status { SOURCE_REVIEW, WAITING_ACCEPTANCE, PROTECTED, COMPLETED, CANCELLED, EXPIRED }
    record Transfer(String id,String real,String source,String binding,long version,String owner,String sourceMember,String sourceUser,
                    String target,String recipient,String recipientUser,Status status,Instant expires,Instant confirmedAt,Instant readyAt,Instant assignedAt) {}
    private record Source(String id,String tenant,String real,String user,String advertiser,String status,long version,Instant endedAt) {}
    public record View(String id,String sourceBindingId,String sourceTenantId,String targetTenantId,String sourceName,String targetName,
                       String accountName,String advertiserId,String status,String recipientId,Instant createdAt,Instant reusableAt,
                       boolean canConfirmSource,boolean canAccept,boolean canAuthorize,boolean canCancel) {}

    @Transactional(readOnly=true)
    public List<View> list() {
        var actor=access.current();
        if(!teams.isTeam(actor.tenantId()))return List.of();
        boolean owner=actor.role()==MemberRole.OWNER;
        var now=Instant.now();
        return jdbc.query("""
                SELECT h.*,st.name AS source_name,tt.name AS target_name,r.advertiser_id,a.account_name
                FROM workspace_cross_team_handoff h JOIN sys_tenant st ON st.id=h.source_tenant_id
                JOIN sys_tenant tt ON tt.id=h.target_tenant_id JOIN real_ad_account r ON r.id=h.real_account_id
                LEFT JOIN oauth_account a ON a.id=h.source_binding_id AND a.tenant_id=h.source_tenant_id
                WHERE (h.source_tenant_id=? AND (? OR h.source_member_id=?))
                  OR (h.target_tenant_id=? AND h.source_confirmed_at IS NOT NULL AND (? OR h.recipient_id=?))
                ORDER BY CASE WHEN h.status IN ('SOURCE_REVIEW','WAITING_ACCEPTANCE','PROTECTED') THEN 0 ELSE 1 END,h.created_at DESC
                LIMIT 100
                """,(r,i)->{
                    var x=map(r);boolean source=x.source.equals(actor.tenantId()), exactRecipient=actor.id().equals(x.recipient);
                    var state=stateAt(x,now);
                    return new View(x.id,x.binding,x.source,x.target,r.getString("source_name"),r.getString("target_name"),
                            r.getString("account_name"),r.getString("advertiser_id"),state.name(),x.recipient,time(r,"created_at"),x.readyAt,
                            source&&state==Status.SOURCE_REVIEW&&actor.id().equals(x.sourceMember),
                            !source&&owner&&(state==Status.WAITING_ACCEPTANCE||state==Status.PROTECTED),
                            !source&&exactRecipient&&state==Status.PROTECTED&&x.readyAt!=null&&!now.isBefore(x.readyAt),
                            owner&&state!=Status.CANCELLED&&state!=Status.COMPLETED&&state!=Status.EXPIRED);
                },actor.tenantId(),owner,actor.id(),actor.tenantId(),owner,actor.id());
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public String request(UUID binding,UUID receivingTeam) {
        var actor=access.require(MemberRole.OWNER);
        if(receivingTeam==null||actor.tenantId().equals(receivingTeam.toString()))
            throw new BizException(1211,"请输入接收团队的识别码，不能选择当前团队");
        String target=receivingTeam.toString();
        lockTeams(actor.tenantId(),target);
        requireOwner(actor.tenantId(),actor.userId());
        entitlements.requirePaid(new TenantId(actor.tenantId()));
        var old=source(actor.tenantId(),binding.toString());
        lockReal(old.real);
        old=requireTransferable(source(actor.tenantId(),old.id));
        var existing=active(old.real);
        var now=Instant.now();
        if(existing!=null) {
            if(stateAt(existing,now)==Status.EXPIRED)finish(existing.id,Status.EXPIRED);
            else if(existing.source.equals(old.tenant)&&existing.binding.equals(old.id)&&existing.target.equals(target))return existing.id;
            else throw new BizException(409,"该账户已有进行中的跨团队交接");
        }
        String sourceMember="ACTIVE".equals(old.status)?membership(old.tenant,old.user):null;
        if("ACTIVE".equals(old.status)&&sourceMember==null)throw new BizException(409,"请先核对广告账户责任人");
        var state=sourceMember!=null&&!actor.userId().equals(old.user)?Status.SOURCE_REVIEW:Status.WAITING_ACCEPTANCE;
        String id=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO workspace_cross_team_handoff(id,real_account_id,active_account_id,source_tenant_id,source_binding_id,
                    source_binding_version,source_owner_id,source_member_id,source_user_id,target_tenant_id,status,created_at,expires_at,source_confirmed_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,id,old.real,old.real,old.tenant,old.id,old.version,actor.userId(),sourceMember,old.user,target,
                state.name(),ts(now),ts(now.plus(Duration.ofDays(7))),state==Status.WAITING_ACCEPTANCE?ts(now):null);
        event(old.tenant,actor.userId(),id,"CROSS_REQUEST");
        return id;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void confirmSource(UUID id) {
        var actor=access.current();var x=locked(id,actor.tenantId(),true);
        if(!x.source.equals(actor.tenantId())||!actor.id().equals(x.sourceMember)||!actor.userId().equals(x.sourceUser)
                ||!actor.id().equals(membership(x.source,x.sourceUser)))throw hidden();
        requireOwner(x.source,x.owner);
        if(stateAt(x,Instant.now())==Status.WAITING_ACCEPTANCE)return;
        if(stateAt(x,Instant.now())!=Status.SOURCE_REVIEW||requireTransferable(source(x.source,x.binding)).version!=x.version)
            throw new BizException(409,"账户状态或交接申请已变化，请重新发起");
        jdbc.update("UPDATE workspace_cross_team_handoff SET status='WAITING_ACCEPTANCE',source_confirmed_at=? WHERE id=?",ts(Instant.now()),x.id);
        event(x.source,actor.userId(),x.id,"CROSS_SOURCE_CONFIRM");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void accept(UUID id,String recipient) {
        var actor=access.require(MemberRole.OWNER);var x=locked(id,actor.tenantId(),false);
        requireOwner(x.target,actor.userId());
        entitlements.requirePaid(new TenantId(x.target));
        var dest=jdbc.queryForList("""
                SELECT m.user_id FROM tenant_member m JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                WHERE m.tenant_id=? AND m.membership_id=? AND m.status='ACTIVE' AND m.member_role IN ('OWNER','ADMIN','MEMBER','OPERATOR')
                """,String.class,x.target,recipient).stream().findFirst().orElseThrow(()->new BizException(409,"请选择当前团队内可操作的成员"));
        var now=Instant.now();
        var state=stateAt(x,now);
        if(state==Status.PROTECTED) {
            if(Objects.equals(recipient,x.recipient)&&Objects.equals(dest,x.recipientUser))return;
            jdbc.update("UPDATE workspace_cross_team_handoff SET recipient_id=?,recipient_user_id=?,target_owner_id=?,recipient_assigned_at=? WHERE id=?",
                    recipient,dest,actor.userId(),ts(now),x.id);
            event(x.target,actor.userId(),x.id,"CROSS_CHANGE_RECIPIENT");
            return;
        }
        if(state!=Status.WAITING_ACCEPTANCE)throw new BizException(409,"交接未获原团队确认、已撤回或已过期");
        requireOwner(x.source,x.owner);
        if(x.sourceMember!=null&&!x.sourceMember.equals(membership(x.source,x.sourceUser)))
            throw new BizException(409,"原账户责任人的权限已变化，请原团队重新发起");
        int capacity=entitlements.adAccountLimit(new TenantId(x.target));
        if(jdbc.queryForObject("""
                SELECT COUNT(*) FROM ad_account_binding WHERE tenant_id=? AND status IN
                ('ACTIVE','REVIEW_REQUIRED','MEMBER_SUSPENDED','RELEASING','HANDOFF_PENDING')
                """,Integer.class,x.target)>=capacity)
            throw new BizException(409,"接收团队没有可用广告账户名额，原绑定未变更");
        var old=requireTransferable(source(x.source,x.binding));
        if(old.version!=x.version||!Objects.equals(old.user,x.sourceUser))
            throw new BizException(409,"原账户绑定已变化，请原团队重新发起");
        var ready=now.plus(Duration.ofHours(24));
        jdbc.update("""
                UPDATE ad_account_binding SET status='HANDOFF_PENDING',handoff_membership_id=NULL,reusable_at=?,
                    requires_grant_after=?,usage_ended_at=COALESCE(usage_ended_at,?),binding_version=binding_version+1,updated_at=?
                WHERE tenant_id=? AND id=?
                """,ts(ready),ts(now),ts(now),ts(now),x.source,x.binding);
        jdbc.update("UPDATE oauth_account SET status='UNBOUND' WHERE tenant_id=? AND id=? AND status<>'DELETED'",x.source,x.binding);
        jdbc.update("""
                UPDATE workspace_cross_team_handoff SET status='PROTECTED',target_owner_id=?,recipient_id=?,recipient_user_id=?,
                    accepted_at=?,reusable_at=?,recipient_assigned_at=? WHERE id=?
                """,actor.userId(),recipient,dest,ts(now),ts(ready),ts(now),x.id);
        event(x.source,x.owner,x.id,"CROSS_RELEASE_SCOPE");
        event(x.target,actor.userId(),x.id,"CROSS_ACCEPT");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void cancel(UUID id) {
        var actor=access.require(MemberRole.OWNER);
        var first=find(id);
        if(!actor.tenantId().equals(first.source)&&(!actor.tenantId().equals(first.target)||first.confirmedAt==null))throw hidden();
        lockTeamRows(first.source,first.target,false);
        lockReal(first.real);
        var x=find(id);
        requireOwner(actor.tenantId(),actor.userId());
        if(x.status==Status.CANCELLED)return;
        if(x.status==Status.COMPLETED)throw new BizException(409,"交接已经完成，不能撤回");
        if(x.status==Status.PROTECTED) {
            // The earlier unlink remains effective; restoring local access requires fresh authorization.
            jdbc.update("""
                    UPDATE ad_account_binding SET status='RELEASING',binding_version=binding_version+1,updated_at=?
                    WHERE tenant_id=? AND id=? AND status='HANDOFF_PENDING' AND handoff_membership_id IS NULL
                    """,ts(Instant.now()),x.source,x.binding);
        }
        finish(x.id,Status.CANCELLED);
        event(actor.tenantId(),actor.userId(),x.id,"CROSS_CANCEL");
    }

    Transfer active(String real) {
        return jdbc.query("SELECT * FROM workspace_cross_team_handoff WHERE active_account_id=?", (r,i)->map(r),real)
                .stream().findFirst().orElse(null);
    }
    boolean reservedSource(String real,String tenant,String binding) {
        var x=active(real);
        return x!=null&&x.status==Status.PROTECTED&&x.source.equals(tenant)&&x.binding.equals(binding);
    }
    Transfer authorized(String tenant,String binding,String actor) {
        var x=jdbc.query("""
                SELECT * FROM workspace_cross_team_handoff WHERE target_tenant_id=? AND source_binding_id=? AND status='PROTECTED'
                """,(r,i)->map(r),tenant,binding).stream().findFirst().orElseThrow(CrossTeamAccountHandoff::hidden);
        if(!Objects.equals(x.recipientUser,actor)||x.recipient==null||!x.recipient.equals(membership(tenant,actor)))throw hidden();
        if(x.readyAt==null||Instant.now().isBefore(x.readyAt))throw new BizException(1211,"广告账户仍在24小时保护期，到期后才能发起授权");
        return x;
    }
    boolean matchedGrant(Transfer x,String actor,String grant,String session) {
        if(x==null||x.status!=Status.PROTECTED||!Objects.equals(actor,x.recipientUser)||grant==null||x.readyAt==null
                ||Instant.now().isBefore(x.readyAt)
                ||!Objects.equals(x.recipient,membership(x.target,actor)))return false;
        var cutoff=x.assignedAt!=null&&x.assignedAt.isAfter(x.readyAt)?x.assignedAt:x.readyAt;
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM oauth_authorization_session s JOIN oauth_grant g ON g.id=s.grant_id AND g.tenant_id=s.tenant_id
                WHERE s.tenant_id=? AND s.user_id=? AND s.grant_id=? AND s.handoff_binding_id=? AND s.status='SELECTING'
                    AND s.created_at>=? AND s.expires_at>? AND g.created_at>=? AND g.platform='QIANCHUAN' AND g.status='ACTIVE'
                """+(session==null?"":" AND s.id=?"),Integer.class,
                session==null?new Object[]{x.target,actor,grant,x.binding,ts(cutoff),ts(Instant.now()),ts(cutoff)}
                    :new Object[]{x.target,actor,grant,x.binding,ts(cutoff),ts(Instant.now()),ts(cutoff),session})==1;
    }
    void complete(Transfer x,String tenant,String actor,String id) {
        if(jdbc.update("""
                UPDATE workspace_cross_team_handoff SET status='COMPLETED',target_binding_id=?,active_account_id=NULL,completed_at=?
                WHERE id=? AND target_tenant_id=? AND status='PROTECTED' AND recipient_user_id=?
                """,id,ts(Instant.now()),x.id,tenant,actor)!=1)throw new BizException(409,"交接已变化，请重新核对");
        event(tenant,actor,x.id,"CROSS_COMPLETE");
    }
    String latestBinding(String real) {
        return jdbc.queryForList("""
                SELECT id FROM ad_account_binding WHERE real_account_id=? AND usage_started_at IS NOT NULL
                ORDER BY usage_started_at DESC,id DESC LIMIT 1
                """,String.class,real).stream().findFirst().orElse(null);
    }
    String latestTenant(String real) {
        return jdbc.queryForList("""
                SELECT tenant_id FROM ad_account_binding WHERE real_account_id=? AND usage_started_at IS NOT NULL
                ORDER BY usage_started_at DESC,id DESC LIMIT 1
                """,String.class,real).stream().findFirst().orElse(null);
    }

    private Transfer locked(UUID id,String tenant,boolean sourceSide) {
        var x=find(id);
        if(!tenant.equals(sourceSide?x.source:x.target))throw hidden();
        lockTeams(x.source,x.target);
        lockReal(x.real);
        var current=find(id);
        if(!sourceSide&&current.confirmedAt==null)throw hidden();
        return current;
    }
    private Transfer find(UUID id) {
        return jdbc.query("SELECT * FROM workspace_cross_team_handoff WHERE id=?",(r,i)->map(r),id.toString())
                .stream().findFirst().orElseThrow(CrossTeamAccountHandoff::hidden);
    }
    private static Transfer map(ResultSet r)throws SQLException {
        return new Transfer(r.getString("id"),r.getString("real_account_id"),r.getString("source_tenant_id"),
                r.getString("source_binding_id"),r.getLong("source_binding_version"),r.getString("source_owner_id"),
                r.getString("source_member_id"),r.getString("source_user_id"),r.getString("target_tenant_id"),
                r.getString("recipient_id"),r.getString("recipient_user_id"),Status.valueOf(r.getString("status")),
                time(r,"expires_at"),time(r,"source_confirmed_at"),time(r,"reusable_at"),time(r,"recipient_assigned_at"));
    }
    private Source source(String tenant,String id) {
        return jdbc.query("""
                SELECT b.id,b.tenant_id,b.real_account_id,b.bound_user_id,r.advertiser_id,b.status,b.binding_version,b.usage_ended_at
                FROM ad_account_binding b JOIN real_ad_account r ON r.id=b.real_account_id
                WHERE b.tenant_id=? AND b.id=? AND r.platform='QIANCHUAN'
                """,(r,i)->new Source(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6),
                r.getLong(7),time(r,"usage_ended_at")),tenant,id).stream().findFirst().orElseThrow(CrossTeamAccountHandoff::hidden);
    }
    private Source requireTransferable(Source old) {
        var claim=jdbc.queryForList("SELECT binding_id FROM ad_account_claim WHERE real_account_id=?",String.class,old.real)
                .stream().findFirst().orElse(null);
        if(!((List.of("ACTIVE","MEMBER_SUSPENDED","RELEASING").contains(old.status)&&old.id.equals(claim))
                ||("RELEASED".equals(old.status)&&claim==null&&old.endedAt!=null&&old.id.equals(latestBinding(old.real)))))
            throw new BizException(409,"当前广告账户不可交接，请核对最新的绑定和授权");
        return old;
    }
    private void lockTeams(String from,String target) {
        lockTeamRows(from,target,true);
    }
    private void lockTeamRows(String from,String target,boolean requireActive) {
        for(var id:List.of(from,target).stream().sorted().toList()) {
            if(jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=?"+(requireActive?" AND status='ACTIVE'":"")+" FOR UPDATE",String.class,id).isEmpty()
                    ||(requireActive&&!teams.isTeam(id)))throw new BizException(409,"只能在两个正常的团队之间发起交接");
        }
    }
    private void requireOwner(String tenant,String user) {
        if(!teams.owns(tenant,user)||membership(tenant,user)==null)throw new BizException(409,"团队所有者已变化，请重新核对交接");
    }
    private String membership(String tenant,String user) {
        if(user==null)return null;
        return jdbc.queryForList("""
                SELECT m.membership_id FROM tenant_member m JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                JOIN sys_tenant t ON t.id=m.tenant_id AND t.status='ACTIVE'
                WHERE m.tenant_id=? AND m.user_id=? AND m.status='ACTIVE' AND m.membership_id IS NOT NULL
                  AND m.member_role IN ('OWNER','ADMIN','MEMBER','OPERATOR')
                """,String.class,tenant,user).stream().findFirst().orElse(null);
    }
    private void lockReal(String real){jdbc.queryForList("SELECT id FROM real_ad_account WHERE id=? FOR UPDATE",String.class,real);}
    private void event(String tenant,String actor,String id,String label){
        jdbc.update("INSERT INTO workspace_team_event(id,tenant_id,actor_user_id,target_id,event_type) VALUES(?,?,?,?,?)",
                UUID.randomUUID().toString(),tenant,actor,id,label);
    }
    private void finish(String id,Status end) {
        jdbc.update("UPDATE workspace_cross_team_handoff SET status=?,active_account_id=NULL WHERE id=?",end.name(),id);
    }
    private static Status stateAt(Transfer x,Instant now) {
        return (x.status==Status.SOURCE_REVIEW||x.status==Status.WAITING_ACCEPTANCE)&&!now.isBefore(x.expires)?Status.EXPIRED:x.status;
    }
    private static BizException hidden(){return new BizException(404,"交接记录不存在或不属于当前团队");}
    private static Timestamp ts(Instant t){return Timestamp.from(t);}
    private static Instant time(ResultSet r,String name)throws SQLException{var t=r.getTimestamp(name);return t==null?null:t.toInstant();}
}
