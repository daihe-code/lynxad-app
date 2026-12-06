package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.domain.Ids.TenantId;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Customer projection only: no original payment reference, evidence, operators or internal review notes. */
@Service
public class OrderReconciliationProgress {
    private final JdbcTemplate jdbc;
    public OrderReconciliationProgress(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public enum Category { PAYMENT, REFUND, FULFILLMENT, POINTS }
    public enum Status { OPEN, REVIEWED }
    public record Ticket(String id,Category category,Status status,Instant openedAt,Instant reviewedAt) {}

    @Transactional(readOnly=true)
    public List<Ticket> list(TenantId tenant,String order) {
        return jdbc.query("""
                SELECT c.id,c.kind,c.issue,c.status,c.first_seen_at,c.reviewed_at
                FROM billing_recon_case c JOIN billing_order o ON o.id=c.order_id AND o.tenant_id=c.tenant_id
                WHERE o.tenant_id=? AND o.id=?
                ORDER BY CASE WHEN c.status='OPEN' THEN 0 ELSE 1 END,c.last_seen_at DESC,c.id
                LIMIT 50
                """,(r,i)->{
                    var reviewed=r.getTimestamp("reviewed_at");
                    return new Ticket(r.getString("id"),category(r.getString("kind"),r.getString("issue")),
                            Status.valueOf(r.getString("status")),r.getTimestamp("first_seen_at").toInstant(),
                            reviewed==null?null:reviewed.toInstant());
                },tenant.value(),order);
    }

    private static Category category(String kind,String issue) {
        if(issue.startsWith("POINT"))return Category.POINTS;
        if("REFUND".equals(kind))return Category.REFUND;
        if("FULFILLMENT_MISSING".equals(issue))return Category.FULFILLMENT;
        return Category.PAYMENT;
    }
}
