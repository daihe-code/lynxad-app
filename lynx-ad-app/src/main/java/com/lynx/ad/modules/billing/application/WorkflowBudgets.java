package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class WorkflowBudgets {
    public enum Flow { RECOMMENDATION, MONITORING }
    public record Budget(Flow workflow,String month,long revision,long limitPoints,long held,long spent,
                         String tariff,String scope,boolean enabled,Integer perTaskCap) {}
    public record Change(String month,long revision,long limitPoints,String tariff,boolean confirmed) {}
    private final JdbcTemplate db;
    private final WorkspaceAccess access;
    private final SupplierTariff prices;
    public WorkflowBudgets(JdbcTemplate db,WorkspaceAccess access,SupplierTariff prices) {
        this.db=db;
        this.access=access;
        this.prices=prices;
    }
    private static String month() { return YearMonth.now(ZoneId.of("Asia/Shanghai")).toString(); }
    private void lock(String tenant) {
        if(db.queryForList("SELECT id FROM sys_tenant WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,tenant).isEmpty())
            throw new BizException(403,"当前服务不可用");
    }
    public List<Budget> list() {
        var actor=access.require(MemberRole.OWNER);
        return Arrays.stream(Flow.values()).map(f->read(actor.tenantId(),f)).toList();
    }
    private record Grant(long revision,String user,String month,long limit,String tariff,String member,long version) {}
    Budget read(String tenant,Flow flow) { return read(tenant,flow,false); }
    private Budget read(String tenant,Flow flow,boolean locked) {
        String current=month();
        var last=db.query("""
                SELECT revision,owner_id,month_key,limit_points,tariff,membership_id,permission_version FROM point_workflow_consent
                WHERE tenant_id=? AND workflow=? ORDER BY revision DESC LIMIT 1
                """+(locked?" FOR UPDATE":""),(r,i)->new Grant(r.getLong(1),r.getString(2),r.getString(3),r.getLong(4),r.getString(5),r.getString(6),r.getLong(7)),tenant,flow.name())
                .stream().findFirst().orElse(new Grant(0,"","",0,"","",0));
        boolean monitoring=flow==Flow.MONITORING;
        String tariff=monitoring?prices.mediaVersion():prices.textVersion();
        String scope=monitoring?"盯盘 · 自动生成素材":"选品 · 智能组合推荐";
        Integer perTaskCap=monitoring||prices.text()==null?null:prices.text().cap();
        long cap=current.equals(last.month) && tariff.equals(last.tariff) && last.limit>0 && !db.queryForList("""
                SELECT m.user_id FROM tenant_member m JOIN sys_user u ON u.id=m.user_id
                WHERE m.tenant_id=? AND m.user_id=? AND m.member_role='OWNER' AND m.status='ACTIVE' AND u.status='ACTIVE'
                  AND m.membership_id=? AND m.permission_version=?
                """+(locked?" FOR UPDATE":""),String.class,tenant,last.user,last.member,last.version).isEmpty() ? last.limit:0;
        // MySQL may already have a snapshot from before the wallet lock. Use current reads for admission.
        String source="""
                 FROM point_workflow_task a JOIN point_reservation r ON r.tenant_id=a.tenant_id AND r.task_key=a.task_key
                 WHERE a.tenant_id=? AND a.workflow=? AND a.month_key=? AND r.status IN ('HELD','SETTLED')
                """;
        if (locked) {
            var rows=db.query("SELECT r.status,r.amount,r.settled"+source+" FOR UPDATE",
                    (r,i)->"HELD".equals(r.getString(1))?r.getLong(2):-r.getLong(3),tenant,flow.name(),current);
            long held=0,spent=0;
            for(long value:rows)if(value>0)held+=value;else spent-=value;
            return new Budget(flow,current,last.revision,cap,held,spent,tariff,scope,!tariff.isBlank(),perTaskCap);
        }
        return db.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN r.status='HELD' THEN r.amount ELSE 0 END),0),
                       COALESCE(SUM(CASE WHEN r.status='SETTLED' THEN r.settled ELSE 0 END),0)
                """+source,(r,i)->new Budget(flow,current,last.revision,cap,r.getLong(1),r.getLong(2),tariff,scope,!tariff.isBlank(),perTaskCap),
                tenant,flow.name(),current);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Budget change(Flow flow,Change change) {
        var actor=access.require(MemberRole.OWNER);
        lock(actor.tenantId());
        if(!actor.equals(access.require(MemberRole.OWNER)))throw new BizException(403,"当前身份已变化");
        var b=read(actor.tenantId(),flow);
        if(!change.confirmed || change.limitPoints<0 || change.limitPoints>1000000000L
                || (change.limitPoints>0 && (!b.enabled || change.limitPoints<b.spent+b.held)))
            throw new BizException(400,"请确认预算，且上限不能低于本月已扣和待结算预算的合计");
        if(change.revision!=b.revision || !b.month.equals(change.month) || !b.tariff.equals(change.tariff))
            throw new BizException(409,"预算周期或费率已变化，请刷新后确认");
        db.update("""
                INSERT INTO point_workflow_consent(tenant_id,workflow,revision,owner_id,month_key,limit_points,tariff,membership_id,permission_version,confirmed_at)
                VALUES(?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
                """,actor.tenantId(),flow.name(),b.revision+1,actor.userId(),b.month,change.limitPoints,b.tariff,actor.id(),actor.version());
        return read(actor.tenantId(),flow);
    }
    /** Limits concurrent authorizations, not wallet funds. Only recommendations can use a partial cap. */
    @Transactional(propagation=Propagation.MANDATORY)
    public BigDecimal attach(String tenant,String task,Flow flow,BigDecimal cap) {
        lock(tenant);
        var b=read(tenant,flow,true);
        var remaining=BigDecimal.valueOf(b.limitPoints-b.spent-b.held);
        if(flow==Flow.RECOMMENDATION)cap=cap.min(remaining);
        if (!b.enabled || b.limitPoints==0 || cap.signum()<=0 || cap.compareTo(remaining)>0)
            throw new BizException(1903,"本月自动积分预算未授权或不足，请联系所有者确认");
        db.update("INSERT INTO point_workflow_task(tenant_id,task_key,workflow,month_key,revision) VALUES(?,?,?,?,?)",
                tenant,task,flow.name(),b.month,b.revision);
        return cap;
    }
}
