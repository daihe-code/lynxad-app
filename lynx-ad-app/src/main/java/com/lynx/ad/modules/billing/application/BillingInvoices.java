package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.util.List;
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
    private Balance balance(String tenant,PaymentBillQuery.Row row){
        return db.queryForObject("""
            SELECT COALESCE(SUM(CASE WHEN status IN ('ISSUED','REVERSING','REVERSED','REVIEW') THEN amount_fen-reversed_fen ELSE 0 END),0),
                   COALESCE(SUM(CASE WHEN status IN ('PENDING','PROCESSING') THEN amount_fen ELSE 0 END),0),
                   COALESCE(SUM(reversed_fen),0),COUNT(CASE WHEN status='FAILED' THEN 1 END)
            FROM billing_invoice_request WHERE tenant_id=? AND order_id=?
            """,(rs,i)->calculate(row,rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4)>0),tenant,row.id());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(String search,int page){
        var tenant=access.require(MemberRole.OWNER).tenantId();
        var rows=bills.invoiceOrders(new TenantId(tenant),null,search,page);
        return new Page(profiles(tenant),rows.stream().limit(10).map(r->new Item(r,balance(tenant,r))).toList(),rows.size()>10,enabled(tenant));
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
