package com.lynx.ad.modules.identity.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.billing.application.EntitlementQueryService;
import com.lynx.ad.modules.identity.domain.model.OauthAccount;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Business responsibility is independent of OAuth token validity and authorization path. */
@Service
public class AccountBindingRegistry {
    private static final String OCCUPIED = "'ACTIVE','REVIEW_REQUIRED','MEMBER_SUSPENDED','RELEASING','HANDOFF_PENDING'";
    private static final Duration PROTECTION = Duration.ofHours(24);
    private final JdbcTemplate jdbc;
    private final EntitlementQueryService entitlements;
    private final WorkspaceFoundation foundation;
    private final String database;
    private CrossTeamAccountHandoff crossTeam;
    @org.springframework.beans.factory.annotation.Autowired
    public void crossTeam(CrossTeamAccountHandoff value){crossTeam=value;}
    public AccountBindingRegistry(JdbcTemplate jdbc,EntitlementQueryService entitlements,WorkspaceFoundation foundation) {
        this.jdbc=jdbc;this.entitlements=entitlements;this.foundation=foundation;
        try(var c=Objects.requireNonNull(jdbc.getDataSource()).getConnection()) { database=c.getMetaData().getDatabaseProductName(); }
        catch(java.sql.SQLException ex) { throw new IllegalStateException(ex); }
    }
    public record Binding(String id,String tenantId,String realAccountId,String boundUserId,String clientSpaceId,String status,long version) {}
    public record Transition(Instant reusableAt,String recipientMembershipId,Instant grantAfter) {}
    public record ExecutionScope(String tenantId,String bindingId,long bindingVersion,String actorUserId,String membershipId,long permissionVersion) {}
    public Optional<Binding> find(String tenant,String account) {
        return jdbc.query("SELECT * FROM ad_account_binding WHERE tenant_id=? AND id=?",(r,i)->new Binding(r.getString("id"),r.getString("tenant_id"),r.getString("real_account_id"),r.getString("bound_user_id"),r.getString("client_space_id"),r.getString("status"),r.getLong("binding_version")),tenant,account).stream().findFirst();
    }
    private String realId(String platform,String advertiser) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest((platform+":advertiser:"+advertiser).getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    @Transactional
    public String synchronize(OauthAccount account) {
        String tenant=account.tenantId().value(),id=account.id().value();
        foundation.ensure(tenant); // Serializes tenant quota and initialization in this transaction.
        String real=realId(account.platform().name(),account.advertiserId().value());
        String insert="INSERT INTO real_ad_account(id,platform,id_namespace,advertiser_id) VALUES(?,?,'advertiser',?)";
        if(database.contains("PostgreSQL")) insert+=" ON CONFLICT DO NOTHING";
        else if(database.contains("MySQL")) insert=insert.replace("INSERT INTO","INSERT IGNORE INTO");
        else insert="MERGE INTO real_ad_account(id,platform,id_namespace,advertiser_id) KEY(id) VALUES(?,?,'advertiser',?)";
        jdbc.update(insert,real,account.platform().name(),account.advertiserId().value());
        jdbc.queryForList("SELECT id FROM real_ad_account WHERE id=? FOR UPDATE",String.class,real);
        var existing=find(tenant,id);
        if(existing.isPresent()&&!existing.get().realAccountId().equals(real)) throw new BizException(1206,"广告账户标识不能变更");
        if(existing.isPresent()&&"REVIEW_REQUIRED".equals(existing.get().status())) throw new BizException(1206,"账户绑定需要核验，请联系管理员");
        String responsible=existing.map(Binding::boundUserId).orElseGet(()->account.authorizedByUserId().orElseGet(()-> {
            var owners=jdbc.queryForList("SELECT user_id FROM tenant_member WHERE tenant_id=? AND member_role='OWNER' AND status='ACTIVE'",String.class,tenant);
            return owners.size()==1?owners.getFirst():null;
        }));
        boolean release=List.of("UNBOUND","DELETED").contains(account.status());
        var cross=crossTeam==null?null:crossTeam.active(real);
        boolean crossProtected=cross!=null&&cross.status()==CrossTeamAccountHandoff.Status.PROTECTED;
        boolean takingCross=false;
        if (release && existing.isPresent()) {
            if (TenantContext.tenantId().isPresent() && !Objects.equals(responsible,TenantContext.userId().value()))
                throw new BizException(403,"仅账户绑定责任人可操作");
            beginRelease(existing.get());
            return responsible;
        }
        if(!release) {
            if(responsible==null) throw new BizException(1206,"请先核验广告账户责任人");
            requireMember(tenant,responsible);
            if(TenantContext.tenantId().isPresent()) {
                if(!tenant.equals(TenantContext.requireTenantId().value())||!responsible.equals(TenantContext.userId().value()))
                    throw new BizException(403,"仅账户绑定责任人可操作");
            }
            if(account.authorizedByUserId().isPresent()&&!responsible.equals(account.authorizedByUserId().get()))
                throw new BizException(403,"重新授权不能变更账户责任人");
            if(crossProtected) {
                takingCross=existing.isEmpty()&&cross.target().equals(tenant)
                        &&crossTeam.matchedGrant(cross,responsible,account.grantId(),null)
                        &&find(cross.source(),cross.binding()).filter(b->"RELEASED".equals(b.status())).isPresent();
                if(!takingCross)throw new BizException(1211,"请由指定接手人通过跨团队交接入口重新授权");
            }
            var claim=jdbc.queryForList("SELECT binding_id FROM ad_account_claim WHERE real_account_id=?",String.class,real);
            if(!claim.isEmpty()&&!claim.getFirst().equals(id)) throw new BizException(1206,"该广告账户已有有效绑定，请先完成账户移交");
            if (existing.filter(b -> List.of("RELEASING","HANDOFF_PENDING").contains(b.status()) ||
                    "RELEASED".equals(b.status()) && transition(b).reusableAt()!=null).isPresent())
                throw new BizException(1211,"请通过本人千川重新授权完成新绑定");
            boolean suspended=existing.filter(b->"MEMBER_SUSPENDED".equals(b.status())).isPresent();
            boolean needsFreshGrant=suspended || existing.filter(b->"RELEASED".equals(b.status())).isPresent()
                    && jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE id=? AND tenant_id=? AND requires_grant_after IS NOT NULL",
                    Integer.class,id,tenant)>0;
            if (needsFreshGrant && (account.grantId() == null || jdbc.queryForObject("""
                    SELECT COUNT(*) FROM oauth_authorization_session s JOIN ad_account_binding b ON b.id=?
                    WHERE b.tenant_id=? AND s.tenant_id=b.tenant_id AND s.user_id=? AND s.grant_id=?
                      AND s.status='SELECTING' AND s.created_at>b.requires_grant_after
                    """,Integer.class,id,tenant,responsible,account.grantId()) == 0))
                throw new BizException(1211,"请由广告账户责任人重新发起授权");
            boolean renewingCurrentClaim=existing.filter(b->List.of("ACTIVE","MEMBER_SUSPENDED").contains(b.status())).isPresent()
                    &&jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim WHERE real_account_id=? AND binding_id=? AND tenant_id=? AND bound_user_id=?",
                            Integer.class,real,id,tenant,responsible)==1;
            String historicalConflict="SELECT COUNT(*) FROM ad_account_binding WHERE real_account_id=? AND tenant_id<>?";
            if(renewingCurrentClaim) historicalConflict+=" AND status<>'RELEASED'";
            if(jdbc.queryForObject(historicalConflict,Integer.class,real,tenant)>0
                    && !(takingCross&&jdbc.queryForObject("""
                        SELECT COUNT(*) FROM ad_account_binding WHERE real_account_id=? AND tenant_id<>? AND status<>'RELEASED'
                        """,Integer.class,real,tenant)==0)
                    && !((crossTeam==null||tenant.equals(crossTeam.latestTenant(real)))
                         &&releasedForeignBindingVerified(real,tenant,responsible,account.grantId())))
                throw new BizException(1206,"该广告账户存在其他工作空间的绑定记录，请先完成账户移交核验");
            boolean additional=!renewingCurrentClaim;
            int count=occupied(tenant);
            if(additional&&count>=entitlements.adAccountLimit(account.tenantId())) throw new BizException(1206,"当前工作空间的广告账户容量不足");
        } else if(existing.isPresent()&&TenantContext.tenantId().isPresent()&&!Objects.equals(responsible,TenantContext.userId().value())) {
            throw new BizException(403,"仅账户绑定责任人可操作");
        }
        String status=release?"RELEASED":"ACTIVE";
        if(existing.isEmpty()) jdbc.update("""
                INSERT INTO ad_account_binding(id,tenant_id,real_account_id,bound_user_id,client_space_id,status,usage_started_at)
                VALUES(?,?,?,?,?,?,?)
                """,id,tenant,real,responsible,tenant,status,release?null:Timestamp.from(Instant.now()));
        else if(!status.equals(existing.get().status())) jdbc.update("UPDATE ad_account_binding SET status=?,binding_version=binding_version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND tenant_id=?",status,id,tenant);
        if(release) jdbc.update("DELETE FROM ad_account_claim WHERE real_account_id=? AND binding_id=? AND tenant_id=?",real,id,tenant);
        else jdbc.update("INSERT INTO ad_account_claim(real_account_id,binding_id,tenant_id,bound_user_id) SELECT ?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM ad_account_claim WHERE real_account_id=?)",real,id,tenant,responsible,real);
        if(account.grantId()!=null) jdbc.update("INSERT INTO account_grant_path(binding_id,grant_id) SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM account_grant_path WHERE binding_id=? AND grant_id=?)",id,account.grantId(),id,account.grantId());
        if(takingCross)crossTeam.complete(cross,tenant,responsible,id);
        return responsible;
    }
    private ExecutionScope requireMember(String tenant,String user) {
        return jdbc.query("SELECT m.membership_id,m.permission_version,m.member_role FROM tenant_member m JOIN sys_tenant t ON t.id=m.tenant_id JOIN sys_user u ON u.id=m.user_id WHERE m.tenant_id=? AND m.user_id=? AND m.status='ACTIVE' AND t.status='ACTIVE' AND u.status='ACTIVE'",(r,i)-> {
            if(!List.of("OWNER","ADMIN","MEMBER","OPERATOR").contains(r.getString("member_role"))) throw new BizException(403,"当前成员没有账户执行权限");
            return new ExecutionScope(tenant,null,0,user,r.getString("membership_id"),r.getLong("permission_version"));
        },tenant,user).stream().findFirst().orElseThrow(()->new BizException(403,"工作空间成员身份已失效"));
    }
    /** Local rule changes may revoke authorization even when the provider cannot be reached. */
    public void requireRuleOperator(String tenant,String account,String actor) {
        var binding=find(tenant,account).orElseThrow(()->new BizException(403,"账户绑定不可用"));
        if(actor==null||!Objects.equals(actor,binding.boundUserId()))throw new BizException(403,"仅账户绑定责任人可操作");
        requireMember(tenant,actor);
    }

    public ExecutionScope executionScope(String tenant,String account,String actor) {
        Binding b=find(tenant,account).filter(v->"ACTIVE".equals(v.status())).orElseThrow(()->new BizException(403,"账户绑定不可用"));
        if(actor==null)actor=b.boundUserId(); // Scheduled tasks execute under the binding responsibility, never a tenant owner bypass.
        if(!Objects.equals(actor,b.boundUserId())) throw new BizException(403,"仅账户绑定责任人可操作");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim WHERE real_account_id=? AND binding_id=? AND tenant_id=? AND bound_user_id=?",Integer.class,b.realAccountId(),account,tenant,actor)!=1) throw new BizException(403,"账户绑定已变化");
        var member=requireMember(tenant,actor);
        return new ExecutionScope(tenant,account,b.version(),actor,member.membershipId(),member.permissionVersion());
    }
    public void validate(ExecutionScope scope) {
        var current=executionScope(scope.tenantId(),scope.bindingId(),scope.actorUserId());
        if(!current.equals(scope)) throw new BizException(403,"任务授权已变化，请重新确认");
    }
    public void validatePaid(ExecutionScope scope) {
        validate(scope);
        if(entitlements.adAccountLimit(new com.lynx.ad.common.domain.Ids.TenantId(scope.tenantId()))<=0)
            throw new BizException(1904,"工作空间服务已到期，请先续订");
    }
    @Transactional
    public void release(String tenant,String account) {
        foundation.ensure(tenant);
        Binding b=find(tenant,account).orElseThrow(()->new BizException(1201,"账户绑定不存在"));
        beginRelease(b);
    }

    private void beginRelease(Binding b) {
        lockReal(b.realAccountId());
        if (List.of("RELEASING","RELEASED","HANDOFF_PENDING").contains(b.status())) return;
        Instant now=Instant.now();
        jdbc.update("""
                UPDATE ad_account_binding SET status='RELEASING',reusable_at=?,requires_grant_after=?,
                 usage_ended_at=COALESCE(usage_ended_at,?),binding_version=binding_version+1,updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND tenant_id=?
                """,Timestamp.from(now.plus(PROTECTION)),Timestamp.from(now),Timestamp.from(now),b.id(),b.tenantId());
    }

    @Transactional
    public Transition requestHandoff(String tenant,String account,String actor,String recipientMembershipId) {
        foundation.ensure(tenant);
        var member=requireMember(tenant,actor);
        var old=find(tenant,account).orElseThrow(()->new BizException(404,"广告账户不存在"));
        lockReal(old.realAccountId());
        if(crossTeam!=null&&crossTeam.reservedSource(old.realAccountId(),tenant,account))
            throw new BizException(409,"该账户正在跨团队交接，请先处理交接申请");
        boolean isOwner=jdbc.queryForObject("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND user_id=? AND member_role='OWNER' AND status='ACTIVE'",Integer.class,tenant,member.actorUserId())==1;
        boolean formerInactive=jdbc.queryForObject("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND user_id=? AND status='ACTIVE'",Integer.class,tenant,old.boundUserId())==0;
        if (!Objects.equals(old.boundUserId(),actor) && !(isOwner && ("MEMBER_SUSPENDED".equals(old.status()) || List.of("RELEASING","HANDOFF_PENDING").contains(old.status()) && formerInactive)))
            throw new BizException(403,"仅绑定本人可发起交接；团队所有者可交接已停服账户");
        boolean pending="HANDOFF_PENDING".equals(old.status());
        if (pending && Objects.equals(transition(old).recipientMembershipId(),recipientMembershipId)) return transition(old);
        if (!List.of("ACTIVE","MEMBER_SUSPENDED","RELEASING","HANDOFF_PENDING").contains(old.status()) || !"QIANCHUAN".equals(jdbc.queryForObject("SELECT platform FROM real_ad_account WHERE id=?",String.class,old.realAccountId())))
            throw new BizException(1211,"当前广告账户不可交接");
        var destination=jdbc.query("SELECT user_id FROM tenant_member WHERE tenant_id=? AND membership_id=? AND status='ACTIVE'",
                (r,i)->r.getString(1),tenant,recipientMembershipId).stream().findFirst().orElseThrow(()->new BizException(404,"接收人不在当前团队"));
        if (destination.equals(old.boundUserId())) throw new BizException(1001,"请选择其他团队成员接手");
        requireMember(tenant,destination);
        if (!hasClaim(old)) throw new BizException(1211,"广告账户占位需核验");
        Instant now=Instant.now();
        jdbc.update("""
                UPDATE ad_account_binding SET status='HANDOFF_PENDING',handoff_membership_id=?,reusable_at=?,requires_grant_after=?,
                  usage_ended_at=COALESCE(usage_ended_at,?),
                  binding_version=binding_version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND tenant_id=?
                """,recipientMembershipId,Timestamp.from(pending||"RELEASING".equals(old.status())?transition(old).reusableAt():now.plus(PROTECTION)),
                Timestamp.from(now),Timestamp.from(now),account,tenant);
        jdbc.update("UPDATE oauth_account SET status='UNBOUND' WHERE tenant_id=? AND id=?",tenant,account);
        jdbc.update("INSERT INTO workspace_team_event(id,tenant_id,actor_user_id,target_id,event_type) VALUES(?,?,?,?,?)",UUID.randomUUID().toString(),tenant,actor,account,"ACCOUNT_HANDOFF");
        return transition(old);
    }

    public String handoffAdvertiser(String tenant,String account,String actor) {
        var member=requireMember(tenant,actor);
        var local=find(tenant,account);
        if(local.isEmpty()&&crossTeam!=null) {
            var transfer=crossTeam.authorized(tenant,account,actor);
            var source=find(transfer.source(),transfer.binding()).filter(b->"HANDOFF_PENDING".equals(b.status()))
                    .orElseThrow(()->new BizException(409,"原绑定已变化，请核对交接"));
            if(hasUnresolvedWrites(source))throw new BizException(1211,"已有投放请求结果待核对，请核实后再接手");
            return jdbc.queryForObject("SELECT advertiser_id FROM real_ad_account WHERE id=?",String.class,transfer.real());
        }
        var old=local.filter(b->"HANDOFF_PENDING".equals(b.status())).orElseThrow(()->new BizException(404,"没有可接手的账户"));
        Transition state=transition(old);
        if (state.recipientMembershipId()==null || !state.recipientMembershipId().equals(member.membershipId())) throw new BizException(403,"仅指定接收人可授权接手");
        if (state.reusableAt().isAfter(Instant.now())) throw new BizException(1211,"广告账户仍在24小时保护期，请到期后重新授权");
        if (hasUnresolvedWrites(old)) throw new BizException(1211,"已有投放请求结果待核对，请核实后再接手");
        return jdbc.queryForObject("SELECT advertiser_id FROM real_ad_account WHERE id=?",String.class,old.realAccountId());
    }

    /** Called only inside the provider bind transaction with a session whose candidate list contains the advertiser. */
    @Transactional
    public String prepareLiveBinding(String tenant,String advertiser,String actor,String grant,String session) {
        foundation.ensure(tenant);
        var member=requireMember(tenant,actor);
        var real=realId("QIANCHUAN",advertiser);
        lockReal(real);
        var current=jdbc.queryForList("SELECT id FROM oauth_account WHERE tenant_id=? AND platform='QIANCHUAN' AND advertiser_id=? AND binding_slot='CURRENT'",String.class,tenant,advertiser);
        var cross=crossTeam==null?null:crossTeam.active(real);
        if(cross!=null&&cross.status()==CrossTeamAccountHandoff.Status.PROTECTED) {
            if(!cross.target().equals(tenant)||!crossTeam.matchedGrant(cross,actor,grant,session))
                throw new BizException(1211,"请由指定接手人通过跨团队交接入口重新授权");
            var old=find(cross.source(),cross.binding()).filter(b->"HANDOFF_PENDING".equals(b.status()))
                    .orElseThrow(()->new BizException(409,"原绑定已变化，请核对交接"));
            if(hasUnresolvedWrites(old))throw new BizException(1211,"已有投放请求结果待核对，请核实后再接手");
            if(!current.isEmpty()) {
                var prior=find(tenant,current.getFirst()).filter(b->"RELEASED".equals(b.status()))
                        .orElseThrow(()->new BizException(409,"接收团队已有未释放的绑定，请先核对"));
                archiveOauthSlot(prior);
            }
            finishRelease(old);
            archiveOauthSlot(old);
            return null;
        }
        if(crossTeam!=null) {
            // A session opened for a foreign handoff must never fall back to a normal bind after revocation.
            var requested=jdbc.queryForList("SELECT handoff_binding_id FROM oauth_authorization_session WHERE id=? AND tenant_id=? AND user_id=? AND handoff_binding_id IS NOT NULL",
                    String.class,session,tenant,actor).stream().findFirst().orElse(null);
            if(requested!=null&&find(tenant,requested).isEmpty())throw new BizException(1211,"交接已撤回或已失效，请重新核对");
        }
        if (current.isEmpty()) {
            // Reclaim only a matured, explicitly released foreign claim. An assigned handoff cannot
            // be taken by another team, and outstanding platform writes retain the old claim.
            if(crossTeam!=null) {
                if(jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE real_account_id=? AND tenant_id<>?",
                        Integer.class,real,tenant)>0 && !tenant.equals(crossTeam.latestTenant(real)))
                    throw new BizException(1211,"该账户属于其他团队的绑定历史，请先完成跨团队交接");
            } else if(grant!=null)
                jdbc.query("SELECT tenant_id,binding_id FROM ad_account_claim WHERE real_account_id=? AND tenant_id<>? FOR UPDATE",
                        (r,i)->find(r.getString(1),r.getString(2)).orElseThrow(),real,tenant).stream().findFirst()
                    .filter(b->"RELEASING".equals(b.status())).ifPresent(b->{
                        var release=transition(b);
                        if(release.reusableAt()!=null&&!release.reusableAt().isAfter(Instant.now())&&release.grantAfter()!=null
                                &&freshGrant(tenant,actor,grant,session,release.grantAfter())&&!hasUnresolvedWrites(b))finishRelease(b);
                    });
            return null;
        }
        var old=find(tenant,current.getFirst()).orElseThrow(()->new BizException(1211,"广告账户绑定需核验"));
        Transition state=transition(old);
        if (!List.of("RELEASING","HANDOFF_PENDING","RELEASED").contains(old.status()) || state.reusableAt()==null) return old.id();
        if ("HANDOFF_PENDING".equals(old.status()) ? state.recipientMembershipId()==null || !state.recipientMembershipId().equals(member.membershipId()) : !actor.equals(old.boundUserId()))
            throw new BizException(403,"仅指定接收人或原绑定本人可重新授权");
        if (state.reusableAt().isAfter(Instant.now())) throw new BizException(1211,"广告账户仍在24小时保护期，请到期后重新授权");
        if (hasUnresolvedWrites(old)) throw new BizException(1211,"已有投放请求结果待核对，请核实后再接手");
        if (grant==null || jdbc.queryForObject("""
                SELECT COUNT(*) FROM oauth_authorization_session s JOIN oauth_grant g ON g.id=s.grant_id
                WHERE s.id=? AND s.tenant_id=? AND s.user_id=? AND s.grant_id=? AND s.status='SELECTING'
                  AND s.created_at>? AND g.status='ACTIVE' AND g.tenant_id=s.tenant_id AND g.created_at>? AND g.platform='QIANCHUAN'
                """,Integer.class,session,tenant,actor,grant,Timestamp.from(state.grantAfter()),Timestamp.from(state.grantAfter()))!=1)
            throw new BizException(1211,"请接收人使用自己的千川账号重新授权");
        finishRelease(old);
        jdbc.update("UPDATE oauth_account SET binding_slot=id,status=CASE WHEN status='DELETED' THEN 'DELETED' ELSE 'UNBOUND' END WHERE tenant_id=? AND id=?",tenant,old.id());
        if ("HANDOFF_PENDING".equals(old.status()))
            jdbc.update("INSERT INTO workspace_team_event(id,tenant_id,actor_user_id,target_id,event_type) VALUES(?,?,?,?,?)",UUID.randomUUID().toString(),tenant,actor,old.id(),"ACCEPT_HANDOFF");
        return null; // A new row gives the new grant its own binding ID; old plans retain the old ID.
    }

    private boolean releasedForeignBindingVerified(String real,String tenant,String actor,String grant) {
        if(grant==null)return false;
        var cutoff=jdbc.query("""
                SELECT status,reusable_at,requires_grant_after,usage_ended_at FROM ad_account_binding
                WHERE real_account_id=? AND tenant_id<>?
                """,(r,i)->{
                    var reusable=r.getTimestamp(2);var after=r.getTimestamp(3);var end=r.getTimestamp(4);
                    return "RELEASED".equals(r.getString(1))&&reusable!=null&&!reusable.toInstant().isAfter(Instant.now())
                            &&after!=null&&end!=null?after.toInstant():Instant.MAX;
                },real,tenant).stream().max(Comparator.naturalOrder()).orElse(Instant.MAX);
        return !Instant.MAX.equals(cutoff)&&freshGrant(tenant,actor,grant,null,cutoff);
    }

    private boolean freshGrant(String tenant,String actor,String grant,String session,Instant after) {
        if(grant==null)return false;
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM oauth_authorization_session s JOIN oauth_grant g ON g.id=s.grant_id
                WHERE s.tenant_id=? AND s.user_id=? AND s.grant_id=? AND s.status='SELECTING'
                  AND s.created_at>? AND g.tenant_id=s.tenant_id AND g.status='ACTIVE' AND g.created_at>? AND g.platform='QIANCHUAN'
                """+(session==null?"":" AND s.id=?"),Integer.class,
                session==null?new Object[]{tenant,actor,grant,Timestamp.from(after),Timestamp.from(after)}:
                        new Object[]{tenant,actor,grant,Timestamp.from(after),Timestamp.from(after),session})>0;
    }

    @Transactional
    public int releaseAndCount(String tenant) {
        foundation.ensure(tenant);
        for (String id:jdbc.queryForList("SELECT id FROM ad_account_binding WHERE tenant_id=? AND status='RELEASING' AND reusable_at<=CURRENT_TIMESTAMP ORDER BY real_account_id",String.class,tenant)) {
            var old=find(tenant,id).orElseThrow();
            lockReal(old.realAccountId());
            if (!hasUnresolvedWrites(old)) finishRelease(old);
        }
        return occupied(tenant);
    }

    private int occupied(String tenant) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE tenant_id=? AND status IN ("+OCCUPIED+")",Integer.class,tenant);
    }
    private void lockReal(String real) { jdbc.queryForList("SELECT id FROM real_ad_account WHERE id=? FOR UPDATE",String.class,real); }
    private boolean hasClaim(Binding b) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ad_account_claim WHERE real_account_id=? AND binding_id=? AND tenant_id=?",Integer.class,b.realAccountId(),b.id(),b.tenantId())==1;
    }
    private Transition transition(Binding b) {
        return jdbc.queryForObject("SELECT reusable_at,handoff_membership_id,requires_grant_after FROM ad_account_binding WHERE tenant_id=? AND id=?",
                (r,i)->new Transition(r.getTimestamp(1)==null?null:r.getTimestamp(1).toInstant(),r.getString(2),r.getTimestamp(3)==null?null:r.getTimestamp(3).toInstant()),b.tenantId(),b.id());
    }
    private void finishRelease(Binding b) {
        jdbc.update("DELETE FROM ad_account_claim WHERE real_account_id=? AND binding_id=? AND tenant_id=?",b.realAccountId(),b.id(),b.tenantId());
        jdbc.update("UPDATE ad_account_binding SET status='RELEASED',handoff_membership_id=NULL,binding_version=binding_version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND tenant_id=? AND status<>'RELEASED'",b.id(),b.tenantId());
    }
    private void archiveOauthSlot(Binding b) {
        jdbc.update("""
                UPDATE oauth_account SET binding_slot=id,status=CASE WHEN status='DELETED' THEN 'DELETED' ELSE 'UNBOUND' END
                WHERE tenant_id=? AND id=? AND binding_slot='CURRENT'
                """,b.tenantId(),b.id());
    }

    private boolean hasUnresolvedWrites(Binding b) {
        // A legacy attempt with no trustworthy binding scope is kept pending rather than guessed away.
        var scopes=jdbc.queryForList("""
                SELECT w.scope_json FROM delivery_publish_attempt p LEFT JOIN workspace_publish_scope w
                  ON w.tenant_id=p.tenant_id AND w.request_key=p.request_key
                WHERE p.tenant_id=? AND p.status IN ('SENDING','UNCERTAIN')
                """,String.class,b.tenantId());
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        for (String scope:scopes) {
            try {
                if (scope==null) return true;
                String binding=json.readTree(scope).path("bindingId").asText("");
                if (binding.isBlank() || b.id().equals(binding)) return true;
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) { return true; }
        }
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM delivery_transfer_attempt a LEFT JOIN ad_plan p ON p.tenant_id=a.tenant_id AND p.id=a.source_plan_id
                WHERE a.tenant_id=? AND a.status IN ('RUNNING','UNCERTAIN') AND (p.oauth_account_id IS NULL OR p.oauth_account_id=?)
                """,Integer.class,b.tenantId(),b.id())>0
            || jdbc.queryForObject("""
                SELECT COUNT(*) FROM delivery_plan_settings_edit a LEFT JOIN ad_plan p ON p.tenant_id=a.tenant_id AND p.id=a.plan_id
                WHERE a.tenant_id=? AND a.status IN ('SENDING','UNCERTAIN') AND (p.oauth_account_id IS NULL OR p.oauth_account_id=?)
                """,Integer.class,b.tenantId(),b.id())>0;
    }
}
