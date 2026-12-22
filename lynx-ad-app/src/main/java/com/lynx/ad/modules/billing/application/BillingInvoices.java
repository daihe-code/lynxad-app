package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BillingInvoices {
    private final WorkspaceAccess access;
    private final JdbcTemplate db;
    private final PaymentBillQuery bills;
    // A real adapter must consume the durable PENDING queue. No adapter = no submissions.
    public interface Channel { boolean acceptsOrdinaryInvoice(String tenantId); }
    private final ObjectProvider<Channel> channels;
    public BillingInvoices(WorkspaceAccess access,JdbcTemplate db,PaymentBillQuery bills,ObjectProvider<Channel> channels){
        this.access=access;this.db=db;this.bills=bills;this.channels=channels;
    }
    public record Profile(String id,String kind,String title,String taxNo,String email,boolean preferred,int revision){}
    public record Application(String orderId,String profileId,int revision,long amountFen,UUID key){}
    public record Balance(long issuedFen,long pendingFen,long availableFen,String status){}
    public record Item(PaymentBillQuery.Row order,Balance invoice){}
    public record Page(List<Profile> profiles,List<Item> items,boolean more,boolean enabled){}
    public record ApplicationRow(String id,String orderId,String title,String kind,long amountFen,long reversedFen,
                                 String status,Instant requestedAt,String documentId){}
    public record Applications(List<ApplicationRow> items,long count,int page){}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Applications applications(String status,LocalDate from,LocalDate to,String search,int page){
        String tenant=access.require(MemberRole.OWNER).tenantId();
        if(page<1 || page>100000)throw new BizException(1001,"分页参数不正确");
        var filter=new PaymentBillQuery.Filter(null,null,from,to,search);
        var zone=ZoneId.of("Asia/Shanghai");
        var args=new ArrayList<Object>();
        args.add(tenant);
        var where=new StringBuilder(" FROM billing_invoice_request i WHERE i.tenant_id=?");
        if(status!=null&&!status.isBlank()){
            if(!List.of("PENDING","PROCESSING","ISSUED","FAILED","REVERSING","REVERSED","REVIEW").contains(status))
                throw new BizException(1001,"开票状态不正确");
            where.append(" AND i.status=?");
            args.add(status);
        }
        if(from!=null){
            where.append(" AND i.requested_at>=?");
            args.add(java.sql.Timestamp.from(from.atStartOfDay(zone).toInstant()));
        }
        if(to!=null){
            where.append(" AND i.requested_at<?");
            args.add(java.sql.Timestamp.from(to.plusDays(1).atStartOfDay(zone).toInstant()));
        }
        if(filter.search()!=null&&!filter.search().isBlank()){
            where.append(" AND (LOWER(i.order_id) LIKE ? ESCAPE '!' OR LOWER(i.title) LIKE ? ESCAPE '!')");
            var like="%"+filter.search().toLowerCase(java.util.Locale.ROOT)
                    .replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            args.add(like);
            args.add(like);
        }
        long count=db.queryForObject("SELECT COUNT(*)"+where,Long.class,args.toArray());
        args.add((page-1)*10);
        var rows=db.query("""
            SELECT i.id,i.order_id,i.title,i.kind,i.amount_fen,i.reversed_fen,i.status,i.requested_at,
              (SELECT MAX(op.id) FROM billing_invoice_operation op WHERE op.tenant_id=i.tenant_id
               AND op.invoice_id=i.id AND op.operation='ISSUE' AND op.status='SUCCESS') AS document_id
            """+where+" ORDER BY i.requested_at DESC,i.id DESC LIMIT 10 OFFSET ?",
            (r,n)->new ApplicationRow(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5),
                r.getLong(6),r.getString(7),r.getTimestamp(8).toInstant(),r.getString(9)),args.toArray());
        return new Applications(rows,count,page);
    }
    private boolean enabled(String tenant) {
        var channel=channels.getIfAvailable();
        return channel!=null && channel.acceptsOrdinaryInvoice(tenant);
    }
    private WorkspaceAccess.Membership lockOwner(){
        var owner=access.require(MemberRole.OWNER);
        if(db.queryForList("SELECT id FROM sys_tenant WHERE id=? AND status='ACTIVE' FOR UPDATE",String.class,owner.tenantId()).isEmpty())
            throw new BizException(403,"当前服务不可用");
        return access.require(MemberRole.OWNER);
    }
    private List<Profile> profiles(String tenant){
        return db.query("""
            SELECT * FROM billing_invoice_profile WHERE tenant_id=? AND deleted_at IS NULL
            ORDER BY CASE WHEN default_for IS NULL THEN 1 ELSE 0 END,updated_at DESC
            """,(rs,i)->new Profile(rs.getString("id"),rs.getString("kind"),rs.getString("title"),rs.getString("tax_no"),
                    rs.getString("email"),rs.getString("default_for")!=null,rs.getInt("revision")),tenant);
    }
    private void audit(WorkspaceAccess.Membership owner,String id,String action){
        db.update("INSERT INTO billing_invoice_audit(id,tenant_id,actor_id,subject_id,operation,occurred_at) VALUES(?,?,?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID().toString(),owner.tenantId(),owner.userId(),id,action);
    }
    static String field(String input,int max,String label){
        if(input==null||input.isBlank()||input.length()>max||input.chars().anyMatch(Character::isISOControl))
            throw new BizException(1001,label+"不正确");
        return input.strip();
    }
    @Transactional
    public String save(Profile input){
        var owner=lockOwner();
        String tenant=owner.tenantId();
        String title=field(input.title,160,"发票抬头"),email=field(input.email,254,"收票邮箱");
        if(!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))throw new BizException(1001,"请输入正确的收票邮箱");
        boolean company="COMPANY".equals(input.kind);
        if(!company&&!"PERSONAL".equals(input.kind))throw new BizException(1001,"请选择抬头类型");
        String tax=company?field(input.taxNo,32,"税号").toUpperCase(java.util.Locale.ROOT):"";
        if(company&&!tax.matches("[A-Z0-9]{15,20}"))throw new BizException(1001,"请输入正确的单位税号");
        String id=input.id==null?UUID.randomUUID().toString():input.id;
        boolean preferred=input.preferred||profiles(tenant).isEmpty();
        if(preferred)db.update("UPDATE billing_invoice_profile SET default_for=NULL,revision=revision+1 WHERE default_for=? AND tenant_id=? AND id<>?",tenant,tenant,id);
        if(input.id==null){
            db.update("""
                INSERT INTO billing_invoice_profile(id,tenant_id,kind,title,tax_no,email,default_for,revision,updated_by,updated_at)
                VALUES(?,?,?,?,?,?,?,1,?,CURRENT_TIMESTAMP)
                """,id,tenant,input.kind,title,tax,email,preferred?tenant:null,owner.userId());
        }else if(db.update("""
                UPDATE billing_invoice_profile SET kind=?,title=?,tax_no=?,email=?,default_for=?,revision=revision+1,updated_by=?,updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND tenant_id=? AND revision=? AND deleted_at IS NULL
                """,input.kind,title,tax,email,preferred?tenant:null,owner.userId(),id,tenant,input.revision)!=1)throw changed();
        audit(owner,id,input.id==null?"CREATE":"EDIT");
        return id;
    }
    private static BizException changed(){return new BizException(409,"开票资料或可开金额已更新，请刷新后确认");}
    @Transactional
    public void remove(String id,int revision){
        var owner=lockOwner();
        if(db.update("""
            UPDATE billing_invoice_profile SET deleted_at=CURRENT_TIMESTAMP,default_for=NULL,revision=revision+1,updated_by=?,updated_at=CURRENT_TIMESTAMP
            WHERE tenant_id=? AND id=? AND revision=? AND deleted_at IS NULL
            """,owner.userId(),owner.tenantId(),id,revision)!=1)throw changed();
        audit(owner,id,"REMOVE");
    }

    static Balance calculate(PaymentBillQuery.Row row,long issued,long pending,long reversed,boolean failed){
        long cash=row.paidFen()-row.refundedFen();
        long available=Math.max(0,cash-row.refundPendingFen()-issued-pending);
        String status=issued>cash?"发票调整中":pending>0?"开票中":reversed>0?(issued>0?"部分红冲":"全额红冲"):
                issued>0?"已开票":failed?"开票失败":"未申请";
        return new Balance(issued,pending,available,status);
    }
    // Share the same paid-order boundary and calculation across both financial tabs.
    static Map<String,Balance> balances(JdbcTemplate db,String tenant,List<PaymentBillQuery.Row> rows){
        var paid=new HashMap<String,PaymentBillQuery.Row>();
        for(var row:rows)if(row.paidFen()!=null)paid.put(row.id(),row);
        if(paid.isEmpty())return Map.of();
        var result=new HashMap<String,Balance>();
        var ids=String.join(",",Collections.nCopies(paid.size(),"?"));
        var args=new ArrayList<Object>();
        args.add(tenant);
        args.addAll(paid.keySet());
        db.query("""
            SELECT o.id,
                   COALESCE(SUM(CASE WHEN i.status IN ('ISSUED','REVERSING','REVERSED','REVIEW') THEN i.amount_fen-i.reversed_fen ELSE 0 END),0),
                   COALESCE(SUM(CASE WHEN i.status IN ('PENDING','PROCESSING') THEN i.amount_fen ELSE 0 END),0),
                   COALESCE(SUM(i.reversed_fen),0),COUNT(CASE WHEN i.status='FAILED' THEN 1 END)
            FROM billing_order o LEFT JOIN billing_invoice_request i ON i.tenant_id=o.tenant_id AND i.order_id=o.id
            WHERE o.tenant_id=? AND o.status='PAID' AND o.id IN (%s)
            GROUP BY o.id
            """.formatted(ids),rs->{
                String id=rs.getString(1);
                result.put(id,calculate(paid.get(id),rs.getLong(2),rs.getLong(3),rs.getLong(4),rs.getLong(5)>0));
            },args.toArray());
        return result;
    }
    private Balance balance(String tenant,PaymentBillQuery.Row row){
        var value=balances(db,tenant,List.of(row)).get(row.id());
        if(value==null)throw changed();
        return value;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(String search,int page){
        var tenant=access.require(MemberRole.OWNER).tenantId();
        var rows=bills.invoiceOrders(new TenantId(tenant),null,search,page);
        var pageRows=rows.stream().limit(10).toList();
        var values=balances(db,tenant,pageRows);
        return new Page(profiles(tenant),pageRows.stream().map(r->new Item(r,values.get(r.id()))).toList(),rows.size()>10,enabled(tenant));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public String apply(Application input){
        var owner=lockOwner();
        String tenant=owner.tenantId();
        if(input.key==null||input.amountFen<=0)throw changed();
        if(db.queryForList("SELECT id FROM billing_order WHERE tenant_id=? AND id=? AND status='PAID' FOR UPDATE",
                String.class,tenant,input.orderId).isEmpty())throw changed();
        var existing=db.query("""
            SELECT * FROM billing_invoice_request WHERE tenant_id=? AND request_key=?
            """,(rs,i)->{
                if(!rs.getString("order_id").equals(input.orderId)||!rs.getString("profile_id").equals(input.profileId)
                        ||rs.getInt("profile_revision")!=input.revision||rs.getLong("amount_fen")!=input.amountFen
                        ||!owner.userId().equals(rs.getString("actor_id")))throw changed();
                return rs.getString("id");
            },tenant,input.key.toString());
        if(!existing.isEmpty())return existing.get(0);
        if(!enabled(tenant))throw new BizException(409,"开票渠道暂未开放");
        var profile=profiles(tenant).stream().filter(p->p.id.equals(input.profileId)&&p.revision==input.revision).findFirst().orElseThrow(BillingInvoices::changed);
        var row=bills.invoiceOrders(new TenantId(tenant),input.orderId,null,1).stream().findFirst().orElseThrow(BillingInvoices::changed);
        var available=balance(tenant,row);
        if(available.pendingFen>0||input.amountFen!=available.availableFen)throw changed();
        var id=UUID.randomUUID().toString();
        db.update("""
            INSERT INTO billing_invoice_request(id,tenant_id,order_id,actor_id,request_key,profile_id,profile_revision,kind,title,tax_no,email,amount_fen,status,requested_at)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP)
            """,id,tenant,row.id(),owner.userId(),input.key.toString(),profile.id,profile.revision,profile.kind,profile.title,profile.taxNo,profile.email,input.amountFen);
        audit(owner,id,"APPLY");
        return id;
    }
}
