package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.admin.application.AdminAuthService;
import com.lynx.ad.modules.admin.infrastructure.AdminAccountStore;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Customer support and decisions only; has no payment, generation, or wallet write ports. */
@Service
public class OrderSupportCases {
    public enum Kind { ORDER_HELP, REFUND_REVIEW, SAME_SPEC_REDO, EXTEND_VALIDITY, POINT_CORRECTION }
    public enum Status { OPEN, IN_REVIEW, NEED_INFO, PENDING_APPROVAL, CLOSED }
    public enum Action { ACCEPT, REQUEST_INFO, PROPOSE_COMPENSATION, APPROVE, REJECT, CLOSE_NO_ACTION, REFER_REFUND }
    public enum Outcome { NO_ACTION, REFUND_REVIEW_NEEDED, COMPENSATION_APPROVED, COMPENSATION_REJECTED }
    public record Submission(UUID requestId,Kind kind,String taskKey,String message) {}
    public record Reply(long version,String message) {}
    public record Step(long version,Action action,String publicNote,String internalBasis) {}
    public record Ticket(String id,String orderId,Kind kind,String taskKey,Status status,Outcome outcome,long version,
                         Instant createdAt,Instant updatedAt) {}
    public record PublicEvent(long version,String side,String action,String note,Instant at) {}
    public record InternalEvent(long version,String actorId,String side,String action,String publicNote,String internalNote,Instant at) {}
    public record CustomerView(Ticket ticket,List<PublicEvent> events) {}
    public record DeskRow(Ticket ticket,String tenantId) {}
    public record DeskView(DeskRow item,List<InternalEvent> events,List<Action> actions) {}
    public record DeskPage(List<DeskRow> items,long total) {}
    private record Case(Ticket view,String tenant,String requestBy,String firstMessage,String proposer) {}
    private final JdbcTemplate jdbc;
    private final WorkspaceAccess access;
    private final AdminAuthService auth;
    private final AdminAccountStore admins;

    public OrderSupportCases(JdbcTemplate jdbc,WorkspaceAccess access,AdminAuthService auth,AdminAccountStore admins){
        this.jdbc=jdbc;this.access=access;this.auth=auth;this.admins=admins;
    }

    @Transactional(readOnly=true)
    public List<Ticket> customerList(UUID order) {
        var owner=owner();
        orderStatus(owner.tenantId(),order.toString(),false);
        return jdbc.query("""
                SELECT * FROM billing_support_case WHERE tenant_id=? AND order_id=?
                ORDER BY CASE WHEN status='CLOSED' THEN 1 ELSE 0 END,updated_at DESC,id LIMIT 50
                """,(r,i)->map(r).view,owner.tenantId(),order.toString());
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public CustomerView customerGet(UUID order,UUID id) {
        return publicView(customerCase(owner(),order,id,false));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public CustomerView submit(UUID order,Submission form) {
        if(form==null||form.requestId==null||form.kind==null)throw invalid("请选择售后类型");
        String message=note(form.message,true);
        String task=task(form.taskKey);
        if(requiresTask(form.kind)&&task==null)throw invalid("请填写原生成任务编号");
        if(!requiresTask(form.kind)&&task!=null)throw invalid("该类型按原订单处理，不需要任务编号");
        var owner=lockedOwner();
        String tenant=owner.tenantId(),original=order.toString();
        var orderStatus=orderStatus(tenant,original,true);
        if(isCompensation(form.kind)&&!"PAID".equals(orderStatus))throw invalid("该类售后须关联已确认付款的原订单");
        if(task!=null)verifyTask(tenant,task);
        var prior=jdbc.query("SELECT * FROM billing_support_case WHERE tenant_id=? AND request_id=?",
                (r,i)->map(r),tenant,form.requestId.toString()).stream().findFirst().orElse(null);
        if(prior!=null) {
            if(!original.equals(prior.view.orderId)||!owner.userId().equals(prior.requestBy)||prior.view.kind!=form.kind
                    ||!Objects.equals(prior.view.taskKey,task)||!prior.firstMessage.equals(message))
                throw new BizException(409,"提交编号已使用，请重新打开申请");
            return publicView(prior);
        }
        var key=digest(tenant,original,form.kind.name(),Objects.toString(task,""));
        var active=jdbc.query("SELECT * FROM billing_support_case WHERE tenant_id=? AND order_id=? AND active_key=?",
                (r,i)->map(r),tenant,original,key).stream().findFirst().orElse(null);
        if(active!=null)throw new BizException(409,"此订单已有同类待处理工单，请查看原工单");
        String id=UUID.randomUUID().toString();
        var now=Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO billing_support_case(id,tenant_id,order_id,submitted_by,request_id,first_message,kind,
                    task_key,active_key,status,version,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,'OPEN',1,?,?)
                """,id,tenant,original,owner.userId(),form.requestId.toString(),message,form.kind.name(),task,key,now,now);
        event(id,1,owner.userId(),"CUSTOMER","SUBMIT",message,null,now);
        return publicView(required(id,false));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public CustomerView reply(UUID order,UUID id,Reply form) {
        if(form==null)throw invalid("请填写补充说明");
        var owner=lockedOwner();
        var item=customerCase(owner,order,id,true);
        checkVersion(item,form.version);
        if(item.view.status!=Status.NEED_INFO)throw new BizException(409,"当前工单无需补充资料，请刷新");
        var now=Timestamp.from(Instant.now());
        jdbc.update("UPDATE billing_support_case SET status='IN_REVIEW',version=version+1,updated_at=? WHERE id=?",now,item.view.id);
        event(item.view.id,item.view.version+1,owner.userId(),"CUSTOMER","REPLY",note(form.message,true),null,now);
        return publicView(required(item.view.id,false));
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public DeskPage deskList(Status status,UUID order,int page) {
        auth.require();
        if(page<1||page>100000)throw invalid("分页参数无效");
        var sql=new StringBuilder(" FROM billing_support_case WHERE 1=1");
        var params=new ArrayList<Object>();
        if(status!=null){sql.append(" AND status=?");params.add(status.name());}
        if(order!=null){sql.append(" AND order_id=?");params.add(order.toString());}
        long total=jdbc.queryForObject("SELECT COUNT(*)"+sql,Long.class,params.toArray());
        params.add((page-1)*20L);
        var items=jdbc.query("SELECT *"+sql+" ORDER BY updated_at DESC,id LIMIT 20 OFFSET ?",
                (r,i)->row(map(r)),params.toArray());
        return new DeskPage(items,total);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public DeskView deskGet(UUID id) {
        var admin=auth.require();
        return deskView(required(id.toString(),false),admin.id());
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public DeskView advance(UUID id,Step form) {
        if(form==null||form.action==null)throw invalid("请选择处理动作");
        var admin=auth.require();
        var item=required(id.toString(),true);
        checkVersion(item,form.version);
        if(!actions(item,admin.id()).contains(form.action))throw new BizException(409,"此状态不可执行该操作，补偿须由另一位管理员复核");
        var next=Status.IN_REVIEW;
        Outcome outcome=null;
        String proposer=item.proposer,approvedKey=null;
        String publicNote=note(form.publicNote,true);
        String internal=note(form.internalBasis,form.action==Action.PROPOSE_COMPENSATION||form.action==Action.APPROVE||form.action==Action.REJECT);
        switch(form.action) {
            case ACCEPT -> { }
            case REQUEST_INFO -> next=Status.NEED_INFO;
            case PROPOSE_COMPENSATION -> {
                verifyCompensation(item);
                proposer=admin.id();
                next=Status.PENDING_APPROVAL;
            }
            case APPROVE -> {
                verifyCompensation(item);
                approvedKey=digest(item.tenant,item.view.taskKey==null?"ORDER":"TASK",
                        Objects.requireNonNullElse(item.view.taskKey,item.view.orderId));
                next=Status.CLOSED;
                outcome=Outcome.COMPENSATION_APPROVED;
            }
            case REJECT -> {next=Status.CLOSED;outcome=Outcome.COMPENSATION_REJECTED;}
            case CLOSE_NO_ACTION -> {next=Status.CLOSED;outcome=Outcome.NO_ACTION;}
            case REFER_REFUND -> {next=Status.CLOSED;outcome=Outcome.REFUND_REVIEW_NEEDED;}
        }
        var now=Timestamp.from(Instant.now());
        try {
            jdbc.update("""
                    UPDATE billing_support_case SET status=?,outcome=?,proposed_by=?,approved_key=?,
                        active_key=CASE WHEN ?='CLOSED' THEN NULL ELSE active_key END,version=version+1,updated_at=? WHERE id=?
                    """,next.name(),outcome==null?null:outcome.name(),proposer,approvedKey,next.name(),now,item.view.id);
        } catch(DuplicateKeyException failure) {
            throw new BizException(409,"该原订单或任务已有通过的补偿审批，请核对原工单，不重复审批");
        }
        event(item.view.id,item.view.version+1,admin.id(),"SUPPORT",form.action.name(),publicNote,internal,now);
        admins.audit(admin,"ORDER_SUPPORT_ACTION","SUCCESS",null,item.tenant,"售后工单 "+item.view.id+" · "+form.action.name());
        return deskView(required(item.view.id,false),admin.id());
    }

    private static List<Action> actions(Case item,String admin) {
        return switch(item.view.status) {
            case OPEN -> List.of(Action.ACCEPT);
            case IN_REVIEW -> isCompensation(item.view.kind)
                    ? List.of(Action.REQUEST_INFO,Action.PROPOSE_COMPENSATION,Action.CLOSE_NO_ACTION)
                    : List.of(Action.REQUEST_INFO,Action.REFER_REFUND,Action.CLOSE_NO_ACTION);
            case PENDING_APPROVAL -> item.proposer==null||item.proposer.equals(admin)?List.of():List.of(Action.APPROVE,Action.REJECT);
            default -> List.of();
        };
    }
    private void verifyCompensation(Case item){
        if(jdbc.queryForObject("""
                SELECT COUNT(*) FROM billing_order o
                JOIN billing_payment_receipt r ON r.tenant_id=o.tenant_id AND r.order_id=o.id AND r.primary_order_id=o.id
                JOIN billing_payment p ON p.tenant_id=o.tenant_id AND p.order_id=o.id AND p.id=r.payment_id
                WHERE o.tenant_id=? AND o.id=? AND o.status='PAID'
                  AND p.status='SUCCEEDED' AND p.amount_fen=o.payable_fen AND p.channel=r.channel AND p.channel_trade_no=r.trade_no
                  AND r.amount_fen=o.payable_fen AND r.refund_id IS NULL AND r.refunded_at IS NULL AND r.status IN ('RECORDED','FULFILLED')
                  AND NOT EXISTS(SELECT 1 FROM billing_approved_refund f WHERE f.payment_id=r.payment_id AND f.tenant_id=o.tenant_id)
                """,Integer.class,item.tenant,item.view.orderId)!=1)
            throw new BizException(409,"原付款无法核实或已有退款，请先在原订单核对");
        if(item.view.taskKey!=null)verifyTask(item.tenant,item.view.taskKey);
        // Internal reason must record the incident/contract basis; no compensation is issued here.
    }
    private void verifyTask(String tenant,String task){
        if(jdbc.queryForObject("SELECT COUNT(*) FROM workspace_generation_charge WHERE tenant_id=? AND task_key=?",
                Integer.class,tenant,task)!=1)throw invalid("找不到当前工作空间内的原生成任务");
    }
    private WorkspaceAccess.Membership owner(){
        var actor=access.current();
        if(actor.role()!=MemberRole.OWNER)throw new BizException(403,"订单售后由当前工作空间所有者管理");
        return actor;
    }
    private WorkspaceAccess.Membership lockedOwner(){
        var first=owner();
        if(jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,first.tenantId()).isEmpty()
                ||!first.equals(owner()))throw new BizException(403,"工作空间权限已变化");
        return first;
    }
    private String orderStatus(String tenant,String order,boolean lock) {
        return jdbc.queryForList("SELECT status FROM billing_order WHERE id=? AND tenant_id=?"+(lock?" FOR UPDATE":""),
                String.class,order,tenant).stream().findFirst().orElseThrow(OrderSupportCases::missing);
    }
    private Case customerCase(WorkspaceAccess.Membership owner,UUID order,UUID id,boolean locked){
        return jdbc.query("SELECT * FROM billing_support_case WHERE id=? AND tenant_id=? AND order_id=?"+(locked?" FOR UPDATE":""),
                (r,i)->map(r),id.toString(),owner.tenantId(),order.toString()).stream().findFirst().orElseThrow(OrderSupportCases::missing);
    }
    private Case required(String id,boolean locked){
        return jdbc.query("SELECT * FROM billing_support_case WHERE id=?"+(locked?" FOR UPDATE":""),
                (r,i)->map(r),id).stream().findFirst().orElseThrow(OrderSupportCases::missing);
    }
    private CustomerView publicView(Case item){
        var events=jdbc.query("""
                SELECT case_version,audience_actor,action,public_note,happened_at FROM billing_support_event
                WHERE case_id=? ORDER BY case_version
                """,(r,i)->new PublicEvent(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getTimestamp(5).toInstant()),item.view.id);
        return new CustomerView(item.view,events);
    }
    private DeskView deskView(Case item,String admin){
        var events=jdbc.query("""
                SELECT case_version,actor_id,audience_actor,action,public_note,internal_note,happened_at FROM billing_support_event
                WHERE case_id=? ORDER BY case_version
                """,(r,i)->new InternalEvent(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),
                r.getString(5),r.getString(6),r.getTimestamp(7).toInstant()),item.view.id);
        return new DeskView(row(item),events,actions(item,admin));
    }
    private static DeskRow row(Case item){return new DeskRow(item.view,item.tenant);}
    private void event(String id,long version,String actor,String side,String action,String publicNote,String internal,Timestamp at){
        jdbc.update("""
                INSERT INTO billing_support_event(id,case_id,case_version,actor_id,audience_actor,action,public_note,internal_note,happened_at)
                VALUES(?,?,?,?,?,?,?,?,?)
                """,UUID.randomUUID().toString(),id,version,actor,side,action,publicNote,internal,at);
    }
    private static Case map(ResultSet r)throws SQLException {
        var outcome=r.getString("outcome");
        return new Case(new Ticket(r.getString("id"),r.getString("order_id"),Kind.valueOf(r.getString("kind")),r.getString("task_key"),
                Status.valueOf(r.getString("status")),outcome==null?null:Outcome.valueOf(outcome),r.getLong("version"),
                r.getTimestamp("created_at").toInstant(),r.getTimestamp("updated_at").toInstant()),
                r.getString("tenant_id"),r.getString("submitted_by"),r.getString("first_message"),r.getString("proposed_by"));
    }
    private static void checkVersion(Case item,long version) {
        if(item.view.version!=version)throw new BizException(409,"售后工单已更新，请刷新再处理");
    }
    private static String note(String value,boolean required){
        if(value==null||value.isBlank()){if(required)throw invalid("请填写说明");return null;}
        var text=value.strip();
        if(text.length()<(required?2:1)||text.length()>1000||text.codePoints().anyMatch(c->Character.isISOControl(c)&&c!='\n'&&c!='\r'&&c!='\t'))
            throw invalid("说明需为 2–1000 字，不包含异常控制字符");
        return text;
    }
    private static String task(String value){
        if(value==null||value.isBlank())return null;
        String clean=value.strip();
        if(!clean.matches("[A-Za-z0-9:_./-]{1,128}"))throw invalid("原生成任务编号格式无效");
        return clean;
    }
    private static boolean requiresTask(Kind kind){return kind==Kind.SAME_SPEC_REDO||kind==Kind.POINT_CORRECTION;}
    private static boolean isCompensation(Kind kind){return requiresTask(kind)||kind==Kind.EXTEND_VALIDITY;}
    private static String digest(String... parts){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join(String.valueOf((char)0),parts).getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static BizException invalid(String msg){return new BizException(1001,msg);}
    private static BizException missing(){return new BizException(404,"原订单或售后工单不存在");}
}
