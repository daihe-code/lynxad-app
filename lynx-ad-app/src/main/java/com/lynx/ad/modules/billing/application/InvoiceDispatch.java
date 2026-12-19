package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InvoiceDispatch implements BillingInvoices.Channel {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final WorkspaceAccess access;
    private final PaymentBillQuery bills;
    private final SettlementTransport transport;
    private final String fileHost;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("invoice-reconciliation").factory());
    private final AtomicBoolean running=new AtomicBoolean();

    @jakarta.annotation.PreDestroy
    void shutdown() { worker.shutdown(); }

    public InvoiceDispatch(JdbcTemplate db, PlatformTransactionManager manager, WorkspaceAccess access,
            PaymentBillQuery bills, ObjectMapper mapper, @Value("${INVOICE_GATEWAY_URL:}") String url,
            @Value("${INVOICE_GATEWAY_MERCHANT:}") String merchant,@Value("${INVOICE_GATEWAY_SECRET:}") String key,
            @Value("${INVOICE_FILE_HOST:}") String fileHost) {
        this.db=db;
        tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.access=access;
        this.bills=bills;
        transport=new SettlementTransport(mapper,url,merchant,key);
        this.fileHost=fileHost;
    }
    public boolean acceptsOrdinaryInvoice(String tenantId) { return transport.ready() && fileHost.matches("(?i)[a-z0-9.-]+"); }

    record Target(String tenant,String order,String id) {}
    record Command(String operationId,String operation,String invoiceId,String orderId,long amountFen,
                   String originalRef,String kind,String title,String taxNo,String email) {}
    record Job(Target target,Command command,boolean lookup) {}
    record Result(String status,String reference,String number) {}
    public record Entry(String id,String operation,long amountFen,String status,String documentNo,Instant createdAt,String invoiceId,String originalNo) {}

    @Scheduled(fixedDelayString="${lynx.ad.billing.invoice-poll-ms:30000}",initialDelay=30000)
    public void scan() {
        if (!transport.ready() || !running.compareAndSet(false,true)) return;
        worker.execute(()->{
            try { reconcile(); }
            finally { running.set(false); }
        });
    }
    private void reconcile() {
        var due=db.query("""
                SELECT tenant_id,order_id,id FROM billing_invoice_request
                WHERE status IN ('PENDING','PROCESSING','ISSUED','REVERSING')
                  AND (reconcile_at IS NULL OR reconcile_at<=CURRENT_TIMESTAMP)
                ORDER BY COALESCE(reconcile_at,requested_at),id LIMIT 10
                """,(r,i)->new Target(r.getString(1),r.getString(2),r.getString(3)));
        for (var target:due) {
            try {
                var job=tx.execute(s->prepare(target));
                if (job==null) continue;
                var result=submit(job);
                tx.executeWithoutResult(s->complete(job,result));
            } catch (RuntimeException unknown) {
                org.slf4j.LoggerFactory.getLogger(InvoiceDispatch.class).warn("Invoice {} awaiting reconciliation ({})",
                        target.id,unknown.getClass().getSimpleName());
            }
        }
    }

    private void lockOrder(Target t) {
        db.queryForObject("SELECT id FROM billing_order WHERE tenant_id=? AND id=? FOR UPDATE",String.class,t.tenant,t.order);
    }
    private void state(Target t,String status,long delay) {
        db.update("UPDATE billing_invoice_request SET status=?,reconcile_at=? WHERE tenant_id=? AND id=?",
                status,delay==0?null:Timestamp.from(Instant.now().plusSeconds(delay)),t.tenant,t.id);
    }
    Job prepare(Target t) {
        lockOrder(t);
        if (db.update("""
                UPDATE billing_invoice_request SET reconcile_at=? WHERE tenant_id=? AND order_id=? AND id=?
                 AND status IN ('PENDING','PROCESSING','ISSUED','REVERSING')
                 AND (reconcile_at IS NULL OR reconcile_at<=CURRENT_TIMESTAMP)
                """,Timestamp.from(Instant.now().plusSeconds(90)),t.tenant,t.order,t.id)!=1) return null;
        var row=db.queryForMap("SELECT * FROM billing_invoice_request WHERE tenant_id=? AND id=?",t.tenant,t.id);
        String status=(String)row.get("status");
        String op=Set.of("PENDING","PROCESSING").contains(status)?"ISSUE":"REVERSE";
        boolean lookup=Set.of("PROCESSING","REVERSING").contains(status);
        String ref=null;
        if ("REVERSE".equals(op)) {
            ref=db.queryForObject("SELECT channel_ref FROM billing_invoice_operation WHERE tenant_id=? AND invoice_id=? AND operation='ISSUE' AND status='SUCCESS'",
                    String.class,t.tenant,t.id);
        }
        if (lookup) {
            var cmd=db.queryForMap("SELECT id,amount_fen FROM billing_invoice_operation WHERE tenant_id=? AND invoice_id=? AND operation=? AND status IN ('SENT','ACTION_REQUIRED')",
                    t.tenant,t.id,op);
            return new Job(t,new Command((String)cmd.get("id"),op,t.id,t.order,((Number)cmd.get("amount_fen")).longValue(),ref,null,null,null,null),true);
        }
        var cash=bills.invoiceOrders(new TenantId(t.tenant),t.order,null,1).stream().findFirst().orElseThrow();
        long net=cash.paidFen()-cash.refundedFen();
        var other=db.queryForMap("""
                SELECT COALESCE(SUM(CASE WHEN status IN ('ISSUED','REVERSING','REVIEW') THEN amount_fen-reversed_fen ELSE 0 END),0) AS issued,
                       COUNT(CASE WHEN status IN ('REVERSING','REVIEW') THEN 1 END) AS busy
                  FROM billing_invoice_request WHERE tenant_id=? AND order_id=?
                """,t.tenant,t.order);
        long issued=((Number)other.get("issued")).longValue();
        long amount=((Number)row.get("amount_fen")).longValue();
        if ("REVERSE".equals(op)) {
            if (issued<=net || ((Number)other.get("busy")).longValue()>0) {
                state(t,"ISSUED",300);
                return null;
            }
            amount=Math.min(issued-net,amount-((Number)row.get("reversed_fen")).longValue());
        } else if (issued+amount>net-cash.refundPendingFen()) {
            state(t,"FAILED",0);
            return null;
        }
        String id=UUID.randomUUID().toString();
        db.update("""
                INSERT INTO billing_invoice_operation(id,tenant_id,invoice_id,operation,amount_fen,status,created_at,updated_at)
                VALUES(?,?,?,?,?,'SENT',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """,id,t.tenant,t.id,op,amount);
        state(t,"ISSUE".equals(op)?"PROCESSING":"REVERSING",90);
        return new Job(t,new Command(id,op,t.id,t.order,amount,ref,(String)row.get("kind"),
                (String)row.get("title"),(String)row.get("tax_no"),(String)row.get("email")),false);
    }

    Result submit(Job job) {
        var c=job.command;
        var result=job.lookup?transport.post("/invoices/status",Map.of("operationId",c.operationId))
                :transport.post("/invoices/submit",c);
        if (!c.operationId.equals(result.path("operationId").textValue()) || !c.operation.equals(result.path("operation").textValue())
                || !result.path("amountFen").isIntegralNumber() || !result.path("amountFen").canConvertToLong()
                || result.path("amountFen").longValue()!=c.amountFen) throw new IllegalStateException();
        return new Result(result.path("status").asText(),result.path("reference").textValue(),result.path("number").textValue());
    }
    void complete(Job job,Result result) {
        var c=job.command;
        var t=job.target;
        lockOrder(t);
        boolean success="SUCCESS".equals(result.status);
        if (!Set.of("SUCCESS","FAILED","ACTION_REQUIRED").contains(result.status)) return;
        String ref=success?BillingInvoices.field(result.reference,128,"渠道流水"):null;
        String number=success?BillingInvoices.field(result.number,64,"票据号码"):null;
        if (db.update("""
                UPDATE billing_invoice_operation SET status=?,channel_ref=?,document_no=?,updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND tenant_id=? AND invoice_id=? AND status IN ('SENT','ACTION_REQUIRED')
                """,result.status,ref,number,c.operationId,t.tenant,t.id)!=1) return;
        if ("ACTION_REQUIRED".equals(result.status)) return;
        if ("ISSUE".equals(c.operation)) {
            state(t,success?"ISSUED":"FAILED",0);
        } else if (success) {
            if (db.update("""
                    UPDATE billing_invoice_request SET status=CASE WHEN reversed_fen+?=amount_fen THEN 'REVERSED' ELSE 'ISSUED' END,
                        reversed_fen=reversed_fen+?,reconcile_at=NULL
                    WHERE tenant_id=? AND id=? AND status='REVERSING' AND reversed_fen+?<=amount_fen
                    """,c.amountFen,c.amountFen,t.tenant,t.id,c.amountFen)!=1) throw new IllegalStateException();
        } else {
            // Preserve the outstanding issued amount. Never blindly create another reversal.
            state(t,"REVIEW",0);
        }
    }

    public List<Entry> history(String order) {
        var actor=access.require(MemberRole.OWNER);
        return db.query("""
                SELECT o.id,o.operation,o.amount_fen,o.status,o.document_no,o.created_at,o.invoice_id,original.document_no
                  FROM billing_invoice_operation o JOIN billing_invoice_request i ON i.tenant_id=o.tenant_id AND i.id=o.invoice_id
                  LEFT JOIN billing_invoice_operation original ON original.tenant_id=o.tenant_id AND original.invoice_id=o.invoice_id
                       AND original.operation='ISSUE' AND original.status='SUCCESS' AND o.operation='REVERSE'
                 WHERE i.tenant_id=? AND i.order_id=? ORDER BY o.created_at DESC,o.id
                """,(r,i)->new Entry(r.getString(1),r.getString(2),r.getLong(3),r.getString(4),r.getString(5),r.getTimestamp(6).toInstant(),r.getString(7),r.getString(8)),
                actor.tenantId(),order);
    }
    record Mail(String id,String reference,String email) {}
    Mail claimMail(String id,String email) {
        var actor=access.require(MemberRole.OWNER);
        var row=db.query("""
                SELECT o.channel_ref,i.email FROM billing_invoice_operation o
                  JOIN billing_invoice_request i ON i.tenant_id=o.tenant_id AND i.id=o.invoice_id
                 WHERE o.tenant_id=? AND o.id=? AND o.status='SUCCESS' FOR UPDATE
                """,(r,i)->new Mail(UUID.randomUUID().toString(),r.getString(1),r.getString(2)),actor.tenantId(),id)
                .stream().findFirst().orElseThrow(()->new BizException(404,"票据不可用"));
        if(email==null || !row.email.equals(email.trim()))throw new BizException(400,"请输入申请时确认的原收票邮箱");
        if(db.queryForObject("""
                SELECT COUNT(*) FROM billing_invoice_audit WHERE tenant_id=? AND subject_id=? AND operation='RESEND'
                 AND occurred_at>=?
                """,Integer.class,actor.tenantId(),id,Timestamp.from(Instant.now().minusSeconds(300)))>0)
            throw new BizException(429,"五分钟内已申请过重发，请稍后检查邮箱");
        if(!actor.equals(access.require(MemberRole.OWNER)))throw new BizException(403,"权限已变化");
        db.update("INSERT INTO billing_invoice_audit(id,tenant_id,actor_id,subject_id,operation,occurred_at) VALUES(?,?,?,?,'RESEND',CURRENT_TIMESTAMP)",
                row.id,actor.tenantId(),actor.userId(),id);
        return row;
    }
    public void resend(String id,String email) {
        if(!transport.ready())throw new BizException(409,"开票渠道暂不可用");
        var mail=tx.execute(s->claimMail(id,email));
        try {
            var result=transport.post("/invoices/resend",mail);
            if(!mail.id.equals(result.path("id").textValue()) || !mail.reference.equals(result.path("reference").textValue()))
                throw new IllegalStateException();
            if("FAILED".equals(result.path("status").textValue()))throw new BizException(409,"发送失败，发票状态不变，请稍后重试");
            if(!"ACCEPTED".equals(result.path("status").textValue()))throw new IllegalStateException();
        } catch (IllegalStateException e) {
            throw new BizException(409,"重发结果待核实，请检查原收票邮箱，勿重复提交");
        }
    }

    public String download(String id) {
        var actor=access.require(MemberRole.OWNER);
        var refs=db.queryForList("SELECT channel_ref FROM billing_invoice_operation WHERE id=? AND tenant_id=? AND status='SUCCESS'",
                String.class,id,actor.tenantId());
        if (refs.size()!=1) throw new BizException(404,"票据不可用");
        try {
            var reply=transport.post("/invoices/download",Map.of("reference",refs.get(0)));
            var uri=java.net.URI.create(reply.path("url").asText());
            long expires=reply.path("expires").asLong()-Instant.now().getEpochSecond();
            if (!refs.get(0).equals(reply.path("reference").textValue()) || expires<=0 || expires>300
                    || !"https".equals(uri.getScheme()) || !fileHost.equalsIgnoreCase(uri.getHost())
                    || uri.getUserInfo()!=null || uri.getPort()!=-1) throw new IllegalStateException();
            if (!actor.equals(access.require(MemberRole.OWNER))) throw new BizException(403,"权限已变化");
            db.update("INSERT INTO billing_invoice_audit(id,tenant_id,actor_id,subject_id,operation,occurred_at) VALUES(?,?,?,?,'DOWNLOAD',CURRENT_TIMESTAMP)",
                    UUID.randomUUID().toString(),actor.tenantId(),actor.userId(),id);
            return uri.toASCIIString();
        } catch (IllegalStateException|IllegalArgumentException e) {
            throw new BizException(409,"暂时无法获取票据，请稍后重试");
        }
    }
}
