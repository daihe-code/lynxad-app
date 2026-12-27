package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentBillQuery {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final int EXPORT_LIMIT=10000;
    private final JdbcTemplate jdbc;
    public PaymentBillQuery(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public enum Project { SUBSCRIPTION, PURCHASE, RENEWAL, UPGRADE, POINT_RECHARGE }
    public enum Status { PAID, PENDING_PAY, CANCEL_PENDING, CLOSED, REFUND_PENDING, PARTIAL_REFUND, REFUNDED, PAID_UNVERIFIED }
    public record Filter(Project project,Status status,LocalDate from,LocalDate to,String search) {
        public Filter {
            if(from!=null&&to!=null&&from.isAfter(to))throw new BizException(1001,"开始日期不能晚于结束日期");
            if(from!=null&&to!=null&&to.isAfter(from.plusDays(365)))throw new BizException(1001,"单次最多查询366天");
            if(invalidDate(from)||invalidDate(to))throw new BizException(1001,"日期超出可查询范围");
            search=search==null?null:search.trim();
            if(search!=null&&search.length()>100)throw new BizException(1001,"搜索词不能超过 100 字");
        }
        private static boolean invalidDate(LocalDate day){return day!=null&&(day.getYear()<2000||day.getYear()>9998);}
    }
    public record Row(String id,String title,Project project,Status status,String method,Instant at,boolean paymentTime,
                      long dueFen,Long paidFen,long refundedFen,long refundPendingFen) {}
    public record Totals(long count,long paidFen,long refundedFen,long refundPendingFen,long netFen) {}
    public record Page(List<Row> items,Totals totals,int page,int pageSize,Map<String,BillingInvoices.Balance> invoices) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(TenantId tenant,Filter filter,int page,int size) {
        if(page<1||page>100000||size<1||size>100)throw new BizException(1001,"分页参数不正确");
        var query=query(tenant,filter);
        var totals=jdbc.queryForObject(query.sql+"""
                SELECT COUNT(*),COALESCE(SUM(paid_fen),0),COALESCE(SUM(refunded_fen),0),COALESCE(SUM(refund_pending_fen),0)
                FROM filtered
                """,(rs,index)->new Totals(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4),rs.getLong(2)-rs.getLong(3)),query.arguments);
        var rows=read(query,size,(long)(page-1)*size);
        return new Page(rows,totals,page,size,BillingInvoices.balances(jdbc,tenant.value(),rows));
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<Row> export(TenantId tenant,Filter filter) {
        var rows=read(query(tenant,filter),EXPORT_LIMIT+1,0);
        if(rows.size()>EXPORT_LIMIT)throw new BizException(1001,"符合条件的账单超过 10000 笔，请缩小日期范围后再导出");
        return rows;
    }

    List<Row> invoiceOrders(TenantId tenant,String orderId,String search,int page) {
        if(page<1 || page>100000)throw new BizException(1001,"分页参数不正确");
        var q=query(tenant,new Filter(null,null,null,null,search));
        String sql=q.sql+" , invoice_cash AS (SELECT * FROM filtered WHERE order_status='PAID' AND paid_fen>0";
        var arguments=new ArrayList<>(Arrays.asList(q.arguments));
        if(orderId!=null) { sql+=" AND id=?"; arguments.add(orderId); }
        return read(new Query(sql+") ",arguments.toArray()),11,(page-1L)*10,"invoice_cash");
    }

    private record Query(String sql,Object[] arguments) {}
    private Query query(TenantId tenant,Filter filter) {
        var sql=new StringBuilder("""
                WITH receipts AS (
                    SELECT order_id,SUM(amount_fen) AS receipts_fen,
                           SUM(CASE WHEN status='REFUNDED' THEN amount_fen ELSE 0 END) AS refunded_fen,
                           SUM(CASE WHEN status IN ('REFUND_QUEUED','REFUND_PROCESSING','REFUND_REVIEW') THEN amount_fen ELSE 0 END) AS refund_pending_fen,
                           MIN(CASE WHEN primary_order_id=order_id THEN channel END) AS primary_channel,
                           MIN(CASE WHEN primary_order_id=order_id THEN paid_at END) AS primary_paid_at,
                           MIN(paid_at) AS first_paid_at,MIN(channel) AS receipt_channel
                    FROM billing_payment_receipt WHERE tenant_id=? GROUP BY order_id
                ), approved_refunds AS (
                    SELECT order_id,SUM(CASE WHEN status='SUCCEEDED' THEN amount_fen ELSE 0 END) AS refunded_fen,
                           SUM(CASE WHEN status<>'SUCCEEDED' THEN amount_fen ELSE 0 END) AS pending_fen
                    FROM billing_approved_refund WHERE tenant_id=? GROUP BY order_id
                ), legacy_channels AS (
                    SELECT order_id,MIN(channel) AS channel FROM billing_payment
                    WHERE tenant_id=? AND status='SUCCEEDED' GROUP BY order_id
                ), cash AS (
                    SELECT o.id,o.status AS order_status,o.cancellation_requested_at,o.payable_fen AS due_fen,
                           CASE WHEN o.type='POINT_RECHARGE' THEN 'POINT_RECHARGE' WHEN o.type='UPGRADE' THEN 'UPGRADE'
                                WHEN q.action='NEXT' THEN 'RENEWAL' ELSE 'PURCHASE' END AS project,
                           CASE WHEN o.type='POINT_RECHARGE' THEN '工作空间积分充值'
                                WHEN o.type='UPGRADE' THEN CONCAT(COALESCE(p.name,o.plan_code),' · 升级补差')
                                WHEN q.action='SWITCH' THEN CONCAT(COALESCE(p.name,o.plan_code),' · 套餐变更')
                                ELSE COALESCE(p.name,o.plan_code) END AS title,
                           o.discount_label AS note,CASE WHEN q.action='SWITCH' AND o.payable_fen=0 THEN 'CREDIT'
                                ELSE COALESCE(r.primary_channel,l.channel,r.receipt_channel) END AS method,
                           COALESCE(r.primary_paid_at,o.paid_at,r.first_paid_at,o.created_at) AS bill_at,
                           CASE WHEN COALESCE(r.primary_paid_at,o.paid_at,r.first_paid_at) IS NULL THEN 0 ELSE 1 END AS payment_time,
                           -- Legacy paid orders predate receipt capture. Keep their recorded original once,
                           -- but don't add it again when the verified primary receipt is now present.
                           COALESCE(r.receipts_fen,0)+CASE WHEN o.status='PAID' AND o.paid_at IS NOT NULL
                               AND r.primary_paid_at IS NULL THEN o.payable_fen ELSE 0 END AS gross_fen,
                           COALESCE(r.refunded_fen,0)+COALESCE(x.refunded_fen,0) AS refunded_fen,
                           COALESCE(r.refund_pending_fen,0)+COALESCE(x.pending_fen,0) AS refund_pending_fen
                    FROM billing_order o
                    LEFT JOIN receipts r ON r.order_id=o.id
                    LEFT JOIN approved_refunds x ON x.order_id=o.id
                    LEFT JOIN legacy_channels l ON l.order_id=o.id
                    LEFT JOIN billing_plan p ON p.code=o.plan_code
                    LEFT JOIN billing_contract_quote q ON q.id=o.id AND q.tenant_id=o.tenant_id
                    WHERE o.tenant_id=? AND (o.payable_fen>0 OR r.receipts_fen>0 OR (q.action='SWITCH' AND o.payable_fen=0))
                ), normalized AS (
                    SELECT cash.*,CASE WHEN gross_fen>0 OR (method='CREDIT' AND order_status='PAID') THEN gross_fen ELSE NULL END AS paid_fen,
                           CASE WHEN refund_pending_fen>0 THEN 'REFUND_PENDING'
                                WHEN refunded_fen>0 AND refunded_fen=gross_fen THEN 'REFUNDED'
                                WHEN refunded_fen>0 THEN 'PARTIAL_REFUND'
                                WHEN gross_fen>0 OR (method='CREDIT' AND order_status='PAID') THEN 'PAID'
                                WHEN order_status='PENDING_PAY' AND cancellation_requested_at IS NOT NULL THEN 'CANCEL_PENDING'
                                WHEN order_status='PAID' THEN 'PAID_UNVERIFIED' ELSE order_status END AS status
                    FROM cash
                ), filtered AS (SELECT * FROM normalized WHERE 1=1
                """);
        var args=new ArrayList<Object>(List.of(tenant.value(),tenant.value(),tenant.value(),tenant.value()));
        // Older clients use SUBSCRIPTION for the combined purchase and renewal history.
        if(filter.project()==Project.SUBSCRIPTION)sql.append(" AND project IN ('PURCHASE','RENEWAL')");
        else if(filter.project()!=null){sql.append(" AND project=?");args.add(filter.project().name());}
        if(filter.status()!=null){sql.append(" AND status=?");args.add(filter.status().name());}
        if(filter.from()!=null){sql.append(" AND bill_at>=?");args.add(start(filter.from()));}
        if(filter.to()!=null){sql.append(" AND bill_at<?");args.add(start(filter.to().plusDays(1)));}
        if(filter.search()!=null&&!filter.search().isBlank()) {
            sql.append(" AND (LOWER(id) LIKE ? ESCAPE '!' OR LOWER(title) LIKE ? ESCAPE '!' OR LOWER(note) LIKE ? ESCAPE '!')");
            String like="%"+filter.search().toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            args.add(like);args.add(like);args.add(like);
        }
        return new Query(sql.append(") ").toString(),args.toArray());
    }
    private List<Row> read(Query query,int limit,long offset) {
        return read(query,limit,offset,"filtered");
    }
    private List<Row> read(Query query,int limit,long offset,String source) {
        var args=new ArrayList<>(Arrays.asList(query.arguments));
        args.add(limit);args.add(offset);
        return jdbc.query(query.sql+"SELECT * FROM "+source+" ORDER BY bill_at DESC,id DESC LIMIT ? OFFSET ?",(rs,index)->{
            long paid=rs.getLong("paid_fen");
            Long knownPaid=rs.wasNull()?null:paid;
            return new Row(rs.getString("id"),rs.getString("title"),Project.valueOf(rs.getString("project")),
                    Status.valueOf(rs.getString("status")),rs.getString("method"),rs.getTimestamp("bill_at").toInstant(),
                    rs.getInt("payment_time")==1,rs.getLong("due_fen"),knownPaid,rs.getLong("refunded_fen"),rs.getLong("refund_pending_fen"));
        },args.toArray());
    }
    private static Timestamp start(LocalDate day){return Timestamp.from(day.atStartOfDay(ZONE).toInstant());}
}
