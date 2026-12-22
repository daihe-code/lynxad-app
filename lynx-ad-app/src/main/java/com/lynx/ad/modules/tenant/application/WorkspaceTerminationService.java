package com.lynx.ad.modules.tenant.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.security.JwtService;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.common.security.TenantContext;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Stop new team business without changing any existing media-platform plan or its authorization. */
@Service
public class WorkspaceTerminationService {
    private static final Duration DRAIN_WINDOW = Duration.ofHours(48);
    private static final Duration RECEIPT_WINDOW = Duration.ofDays(30);
    public static final String STOPPED = "团队服务已停止，未发送的任务已取消";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final JwtService jwt;
    private final LynxAdProperties config;
    private final TransactionTemplate tx;

    public WorkspaceTerminationService(JdbcTemplate jdbc,ObjectMapper json,JwtService jwt,
                                       LynxAdProperties config,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.json=json;this.jwt=jwt;this.config=config;
        tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private record Team(String id,String name,String status) {}
    private record Case(String id,String tenant,String owner,String name,int members,String status,Instant requested,
                        Instant deadline,Instant receiptUntil,Instant stopped,Instant reviewed) {}
    public record Work(int generation,int remake,int platformReceipts,int optimization,int held,int planned) {
        boolean pending() { return generation+remake+platformReceipts+optimization+held+planned>0; }
    }
    public record Equity(BigDecimal available,BigDecimal frozen,BigDecimal debt,String planCode,
                         Instant periodEnd,int pendingOrders,int latePayments,boolean paidPeriodRemaining) {
        boolean needsReview() {
            return available.signum()!=0||debt.signum()!=0||frozen.signum()!=0||paidPeriodRemaining||pendingOrders>0||latePayments>0;
        }
    }
    public record Preview(String tenantId,String teamName,int affectedMembers,Work inFlight,Equity equity,
                          Instant smsLoginUntil,boolean automaticallyPausesAds) {}
    public record Progress(String id,String tenantId,String teamName,int affectedMembers,String serviceStatus,
                           String taskStatus,String equityStatus,Work inFlight,Equity equity,Instant requestedAt,
                           Instant requestedReviewBy,Instant stoppedAt,boolean automaticallyPausesAds) {}
    public record Receipt(Progress progress,String receipt) {
        @Override public String toString() {return "TerminationReceipt[" + progress.id() + "]";}
    }

    public Preview preview(String tenant) {
        String owner=owner();
        Team team=team(tenant,false);
        verifyOwner(tenant,owner);
        if(!"ACTIVE".equals(team.status)||!recordedTeam(tenant,owner))
            throw new BizException(409,"当前服务不是可终止的自有团队");
        Instant now=Instant.now();
        return new Preview(tenant,team.name,memberCount(tenant),work(tenant),equity(tenant,now),
                TenantContext.require().recentSmsLoginUntil(now).orElse(null),false);
    }

    public Receipt confirm(String tenant,String name,Integer expectedMembers,boolean confirmed) {
        if(!confirmed||name==null||expectedMembers==null)throw new BizException(400,"请核对团队、受影响人数并确认终止");
        String owner=owner();
        Case request=tx.execute(status->{
            // Serialize a change of the owner's credentials with this irreversible confirmation.
            jdbc.queryForList("SELECT id FROM sys_user WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,owner);
            Team team=team(tenant,true);
            verifyOwner(tenant,owner);
            Case existing=byTenant(tenant);
            if(existing!=null) {
                if(!existing.owner.equals(owner))throw missing();
                return existing;
            }
            if(!"ACTIVE".equals(team.status)||!recordedTeam(tenant,owner))throw missing();
            if(count("SELECT COUNT(*) FROM billing_approved_refund WHERE tenant_id=? AND active_payment_id IS NOT NULL",tenant)>0)
                throw new BizException(409,"有原路退款正在核对，请先处理退款再终止团队");
            Instant now=Instant.now();
            var actor=TenantContext.require();
            if(!jwt.matchesCurrentSmsLogin(actor,now)||jdbc.queryForObject(
                    "SELECT COUNT(*) FROM workspace_session_revocation WHERE session_id=? AND expires_at>?",Integer.class,
                    actor.sessionId().orElse(""),ts(now))>0)throw new BizException(409,"请先使用短信验证码登录，再确认终止团队");
            int members=memberCount(tenant);
            if(!team.name.equals(name.trim())||members!=expectedMembers)
                throw new BizException(409,"团队名称或成员人数已变化，请重新核对后确认");
            String id=UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO workspace_termination(id,tenant_id,owner_user_id,confirmed_name,affected_members,status,requested_at,deadline_at,receipt_until)
                    VALUES(?,?,?,?,?,'TERMINATING',?,?,?)
                    """,id,tenant,owner,team.name,members,ts(now),ts(now.plus(DRAIN_WINDOW)),ts(now.plus(RECEIPT_WINDOW)));
            jdbc.update("UPDATE sys_tenant SET status='TERMINATING' WHERE id=? AND status='ACTIVE'",tenant);
            // Do not revoke provider tokens or release the global advertiser slot. Disable renewal, not prior contract facts.
            jdbc.update("UPDATE billing_subscription SET auto_renew=FALSE WHERE tenant_id=?",tenant);
            jdbc.update("UPDATE workspace_team_join_code SET status='REVOKED' WHERE tenant_id=? AND status IN ('CREATED','SENT')",tenant);
            jdbc.update("UPDATE workspace_owner_transfer SET status='CANCELLED',code_hash=NULL WHERE tenant_id=? AND status IN ('SENDING','CHALLENGE','PENDING')",tenant);
            // Existing applicants reconfirm the changed scope rather than wait on a stopped team.
            jdbc.update("""
                    UPDATE account_closure SET status='STALE',updated_at=?,code_hash=NULL,code_expires_at=NULL,send_nonce=NULL
                    WHERE status='PENDING_APPROVAL' AND id IN (SELECT request_id FROM account_closure_approval WHERE tenant_id=?)
                    """,ts(now),tenant);
            jdbc.update("INSERT INTO workspace_team_event(id,tenant_id,actor_user_id,target_id,event_type) VALUES(?,?,?,?,?)",
                    UUID.randomUUID().toString(),tenant,owner,id,"TERMINATE_TEAM");
            return byTenant(tenant);
        });
        return receipt(request);
    }

    public Receipt current(String tenant) {
        Case request=byTenant(tenant);
        if(request==null||!request.owner.equals(owner()))throw missing();
        return receipt(request);
    }

    public Progress progress(String id,String receipt) {
        return progress(caseWithReceipt(id,receipt));
    }

    public record AftercareOwner(TenantId tenant,UserId user) {}

    public AftercareOwner aftercareOwner(String id,String receipt,String phone) {
        Case c=caseWithReceipt(id,receipt);
        if(!"TERMINATED".equals(c.status)||count("SELECT COUNT(*) FROM sys_user WHERE id=? AND phone=? AND status='ACTIVE'",c.owner,phone)!=1)
            throw missing();
        verifyOwner(c.tenant,c.owner);
        return new AftercareOwner(new TenantId(c.tenant),new UserId(c.owner));
    }

    private Case caseWithReceipt(String id,String receipt) {
        if(id==null||!id.matches("[0-9a-f-]{36}")||receipt==null||!receipt.matches("[0-9a-f]{64}"))throw missing();
        Case request=jdbc.query("SELECT * FROM workspace_termination WHERE id=?",WorkspaceTerminationService::map,id)
                .stream().findFirst().orElseThrow(WorkspaceTerminationService::missing);
        if(!Instant.now().isBefore(request.receiptUntil)||!MessageDigest.isEqual(receipt.getBytes(StandardCharsets.US_ASCII),
                key(request).getBytes(StandardCharsets.US_ASCII)))throw missing();
        return request;
    }

    public List<Progress> reviewQueue() {
        admin();
        return jdbc.query("SELECT * FROM workspace_termination ORDER BY requested_at DESC,id LIMIT 100",
                WorkspaceTerminationService::map).stream().map(this::progress).toList();
    }

    public Progress recordReview(String tenant,String reference) {
        String operator=admin();
        if(reference==null||!reference.matches("[A-Za-z0-9_-]{3,80}"))throw new BizException(400,"请输入可核实的售后工单编号");
        return tx.execute(t->{
            team(tenant,true);
            Case request=byTenant(tenant);
            if(request==null)throw missing();
            if (request.reviewed!=null) return progress(request);
            if(!"TERMINATED".equals(request.status)||work(tenant).pending()||equity(tenant,Instant.now()).pendingOrders>0)
                throw new BizException(409,"仍有业务或支付待核对，不能结束权益处理");
            jdbc.update("UPDATE workspace_termination SET reviewed_at=?,review_reference=? WHERE id=?",
                    ts(Instant.now()),reference,request.id);
            jdbc.update("INSERT INTO workspace_team_event(id,tenant_id,actor_user_id,target_id,event_type) VALUES(?,?,?,?,?)",
                    UUID.randomUUID().toString(),tenant,operator,request.id,"TERMINATION_REVIEWED");
            return progress(byTenant(tenant));
        });
    }

    @Scheduled(fixedDelayString="${lynx.ad.team-termination.poll-ms:30000}")
    public void reconcile() {
        for(String tenant:jdbc.queryForList("""
                SELECT tenant_id FROM workspace_termination WHERE status='TERMINATING' ORDER BY requested_at LIMIT 100
                """,String.class)) {
            tx.executeWithoutResult(t->{
                Team team=team(tenant,true);
                Case active=byTenant(tenant);
                if(!"TERMINATING".equals(team.status)||active==null||!"TERMINATING".equals(active.status))return;
                Instant now=Instant.now();
                if(work(tenant).pending()&&now.isBefore(active.deadline))return;
                // At the deadline unresolved receipts remain separately visible and keep their original holds.
                jdbc.update("UPDATE sys_tenant SET status='TERMINATED' WHERE id=? AND status='TERMINATING'",tenant);
                jdbc.update("UPDATE workspace_termination SET status='TERMINATED',stopped_at=? WHERE id=?",ts(now),active.id);
            });
        }
    }

    private Progress progress(Case request) {
        Instant now=Instant.now();
        Work work=work(request.tenant);
        Equity equity=equity(request.tenant,now);
        String tasks=work.pending()?(now.isBefore(request.deadline)?"DRAINING":"REVIEW_REQUIRED"):"RECONCILED";
        String remaining=work.pending()?"AWAITING_TASKS":request.reviewed!=null?"REVIEWED"
                :equity.needsReview()?"REVIEW_REQUIRED":"NONE";
        return new Progress(request.id,request.tenant,request.name,request.members,request.status,tasks,remaining,work,equity,
                request.requested,request.deadline,request.stopped,false);
    }

    private Work work(String tenant) {
        int generation=0,materialReceipts=0;
        for(String state:jdbc.queryForList("SELECT state_json FROM delivery_creation WHERE tenant_id=? AND work_pending=1",String.class,tenant)) {
            try {
                var draft=json.readTree(state);
                var generationStatus=draft.path("generationStatus").asText();
                if(List.of("QUEUED","SUBMITTING","RUNNING","REVISING","UNCERTAIN","IMPORTING").contains(generationStatus))generation++;
                else materialReceipts++; // Includes published material writes, import recovery and legacy queued analysis.
            } catch(java.io.IOException e) {materialReceipts++;}
        }
        return new Work(generation,count("""
                SELECT COUNT(*) FROM creative_video_remake WHERE tenant_id=?
                AND phase IN ('CREATING','PLANNING','REVIEW','CONFIRMING','SENDING','GENERATING','NEEDS_ATTENTION')
                """,tenant),materialReceipts+count("""
                SELECT COUNT(*) FROM delivery_publish_attempt WHERE tenant_id=?
                AND (status IN ('WAITING_MEDIA','QUEUED','SENDING','UNCERTAIN') OR (status='CREATED' AND applied=0))
                """,tenant),count("""
                SELECT COUNT(*) FROM optimization_creative_job WHERE tenant_id=?
                AND status IN ('QUEUED','GENERATING','UNKNOWN','SETTLING','SYNCING','PUBLISHING','PLATFORM_REVIEW','TRIAL','REMOVING')
                """,tenant),count("SELECT COUNT(*) FROM point_reservation WHERE tenant_id=? AND status='HELD'",tenant),
                count("SELECT COUNT(*) FROM workspace_generation_admission WHERE tenant_id=?",tenant));
    }

    private Equity equity(String tenant,Instant now) {
        int orders=count("SELECT COUNT(*) FROM billing_order WHERE tenant_id=? AND status='PENDING_PAY'",tenant);
        int payments=count("SELECT COUNT(*) FROM workspace_termination_payment WHERE tenant_id=?",tenant);
        return jdbc.query("""
                SELECT w.available,w.frozen,w.debt,b.plan_code,b.period_end,b.paid_fen_this_period
                FROM sys_tenant t LEFT JOIN point_wallet w ON w.tenant_id=t.id
                LEFT JOIN billing_subscription b ON b.tenant_id=t.id WHERE t.id=?
                """,(r,i)->{
            Timestamp end=r.getTimestamp(5);
            return new Equity(zero(r.getBigDecimal(1)),zero(r.getBigDecimal(2)),zero(r.getBigDecimal(3)),r.getString(4),
                    end==null?null:end.toInstant(),orders,payments,end!=null&&now.isBefore(end.toInstant())&&r.getInt(6)>0);
        },tenant).stream().findFirst().orElseThrow(WorkspaceTerminationService::missing);
    }

    private Receipt receipt(Case request) {return new Receipt(progress(request),key(request));}
    private String key(Case request) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(config.getJwt().getSecret().getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("lynxad:team-termination:v1:"+request.id+":"+request.tenant+":"+request.owner)
                    .getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.GeneralSecurityException e) {throw new IllegalStateException(e);}
    }
    private int count(String query,Object... args) {return jdbc.queryForObject(query,Integer.class,args);}
    private int memberCount(String tenant) {return count("SELECT COUNT(*) FROM tenant_member WHERE tenant_id=? AND status IN ('ACTIVE','DISABLED')",tenant);}
    private boolean recordedTeam(String tenant,String owner) {
        return count("""
                SELECT COUNT(*) FROM sys_tenant t WHERE t.id=? AND (t.workspace_kind='TEAM'
                 OR EXISTS(SELECT 1 FROM tenant_member m WHERE m.tenant_id=t.id AND m.user_id<>? AND m.member_role<>'OWNER'))
                """,tenant,owner)>0;
    }
    private void verifyOwner(String tenant,String owner) {
        if(count("""
                SELECT COUNT(*) FROM tenant_member m JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                WHERE m.tenant_id=? AND m.user_id=? AND m.member_role='OWNER' AND m.status='ACTIVE'
                """,tenant,owner)!=1)throw missing();
    }
    private Team team(String tenant,boolean lock) {
        return jdbc.query("SELECT id,name,status FROM sys_tenant WHERE id=?"+(lock?" FOR UPDATE":""),
                (r,i)->new Team(r.getString(1),r.getString(2),r.getString(3)),tenant).stream().findFirst().orElseThrow(WorkspaceTerminationService::missing);
    }
    private Case byTenant(String tenant) {
        return jdbc.query("SELECT * FROM workspace_termination WHERE tenant_id=?",WorkspaceTerminationService::map,tenant)
                .stream().findFirst().orElse(null);
    }
    private static Case map(java.sql.ResultSet r,int i) throws java.sql.SQLException {
        Timestamp stopped=r.getTimestamp("stopped_at"),reviewed=r.getTimestamp("reviewed_at");
        return new Case(r.getString("id"),r.getString("tenant_id"),r.getString("owner_user_id"),r.getString("confirmed_name"),
                r.getInt("affected_members"),r.getString("status"),r.getTimestamp("requested_at").toInstant(),
                r.getTimestamp("deadline_at").toInstant(),r.getTimestamp("receipt_until").toInstant(),
                stopped==null?null:stopped.toInstant(),reviewed==null?null:reviewed.toInstant());
    }
    private static String owner() {
        var p=TenantContext.require();
        if(p.sysRole()!=SysRole.USER)throw missing();
        return p.userId().value();
    }
    private static String admin() {
        var p=TenantContext.require();
        if(p.sysRole()!=SysRole.ADMIN)throw missing();
        return p.userId().value();
    }
    private static BigDecimal zero(BigDecimal n) {return n==null?BigDecimal.ZERO:n;}
    private static Timestamp ts(Instant now) {return Timestamp.from(now);}
    private static BizException missing() {return new BizException(403,"团队终止申请或进度凭证不可用");}
}
