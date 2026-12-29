package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** An independent channel statement is evidence, never a payment callback or a recovery command. */
@Service
public class FinancialReconciliation {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Duration DELIVERY_GRACE = Duration.ofMinutes(30);
    private static final int ROW_LIMIT = 2000;
    public static final int CHANNEL_ROW_LIMIT = 20000;
    private static final BigDecimal MAX_FEN = BigDecimal.valueOf(Integer.MAX_VALUE);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public FinancialReconciliation(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public enum Kind { CAPTURE, REFUND }
    public enum Issue {
        CAPTURE_NOT_RECORDED, LOCAL_CAPTURE_NOT_IN_STATEMENT, PAYMENT_IDENTITY_MISMATCH,
        CAPTURE_AMOUNT_MISMATCH, ORDER_NOT_FOUND, ORDER_NOT_PAID, ORDER_AMOUNT_MISMATCH,
        REFUND_NOT_RECORDED, REFUND_NOT_CONFIRMED, REFUND_AMOUNT_MISMATCH, REFUND_REFERENCE_MISMATCH,
        REFUND_CHANNEL_UNCONFIRMED,
        REFUND_WITH_FULFILLMENT, FULFILLMENT_MISSING, POINTS_NOT_POSTED, POINT_AMOUNT_MISMATCH, POINT_BATCH_MISMATCH
    }
    public record Line(Kind kind, String paymentId, String originalTradeNo, String refundId, String refundReference,
                       BigDecimal amountFen, boolean refundPendingOnBill) {
        public Line(Kind kind, String paymentId, String originalTradeNo, String refundId, String refundReference, BigDecimal amountFen) {
            this(kind,paymentId,originalTradeNo,refundId,refundReference,amountFen,false);
        }
        String reference() { return kind == Kind.REFUND ? refundId : paymentId; }
        long fen() { return amountFen.longValueExact(); }
    }
    public record Statement(PayChannel channel, LocalDate day, String source, boolean completeCaptures, List<Line> lines) {}
    public record Difference(Kind kind, String reference, Issue issue, String tenantId, String orderId, String paymentId,
                             String evidence) {}
    public record Scan(int captures, int refunds, int limitedLegacyChecks, List<Difference> differences) {}

    private record Payment(String id, String tenant, String order, String channel, String status, String trade, long fen, Instant at) {}
    private record Receipt(String payment, String tenant, String order, boolean primary, String channel, String trade, long fen,
                           String status, Instant received, String refundId, String refundReference, Instant refundedAt) {}
    private record Order(String id, String tenant, String status, String type, long payable, String action, String quoteStatus,
                         Long bonus, String quotedSku, String contractStatus, int monthsGranted, Instant starts, Instant nextGrant,
                         boolean monthlyBatches, String pointsTenant) {}
    private record Credit(String type, BigDecimal amount, String batchType, BigDecimal issued) {}
    private record ApprovedCash(String payment,String tenant,String order,String channel,String trade,long fen,
                                String status,String reference,Instant refundedAt) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public Scan inspect(Statement statement) {
        return inspect(statement, ROW_LIMIT, false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public Scan inspectChannelStatement(Statement statement) {
        return inspect(statement, CHANNEL_ROW_LIMIT, true);
    }

    private Scan inspect(Statement statement, int rowLimit, boolean verifiedArtifact) {
        Instant now = Instant.now();
        validate(statement, now, rowLimit, verifiedArtifact);
        var scan = new Inspection(statement, now);
        for (Line line : statement.lines) {
            if (line.kind == Kind.CAPTURE) scan.capture(line);
            else scan.refund(line);
        }
        if (statement.completeCaptures) scan.checkUnlistedCaptures(rowLimit);
        return new Scan(scan.captures, scan.refunds, scan.limited, List.copyOf(scan.differences));
    }

    private void validate(Statement statement, Instant now, int rowLimit, boolean verifiedArtifact) {
        if (statement == null || statement.channel == null || statement.day == null) invalid("请选择渠道和账单日期");
        var today = now.atZone(ZONE).toLocalDate();
        if (statement.day.getYear() < 2000 || statement.day.isAfter(today)
                || (statement.completeCaptures && !statement.day.isBefore(today)))
            invalid("完整收款账单只能核对已结束的自然日");
        if (statement.source == null || statement.source.isBlank() || statement.source.length() > 100
                || statement.lines == null || statement.lines.size() > rowLimit
                || (!verifiedArtifact && statement.lines.isEmpty() && !statement.completeCaptures))
            invalid("请填写账单来源并提供流水明细，单次最多 " + rowLimit + " 条");
        var references = new HashSet<List<String>>();
        var trades = new HashSet<String>();
        for (Line line : statement.lines) {
            if (line == null || line.kind == null || !ref(line.paymentId, 36) || !ref(line.originalTradeNo, 64)
                    || line.amountFen == null || line.amountFen.signum() <= 0
                    || line.amountFen.compareTo(MAX_FEN) > 0 || line.amountFen.stripTrailingZeros().scale() > 0
                    || (line.kind == Kind.REFUND && (!ref(line.refundId, verifiedArtifact ? 64 : 36) || !ref(line.refundReference, 64)))
                    || (line.refundPendingOnBill && (!verifiedArtifact || line.kind != Kind.REFUND))
                    || (line.kind == Kind.CAPTURE && (line.refundId != null || line.refundReference != null)))
                invalid("流水缺少有效的支付单号、渠道流水号、退款编号或分金额");
            if (!references.add(List.of(line.kind.name(), line.reference()))
                    || (line.kind == Kind.CAPTURE && !trades.add(line.originalTradeNo)))
                invalid("同一份渠道账单有重复流水，请去重后再导入");
        }
    }

    private final class Inspection {
        final Statement statement;
        final Instant now;
        final List<Difference> differences = new ArrayList<>();
        final HashSet<String> captureIds = new HashSet<>();
        final HashSet<String> captureTrades = new HashSet<>();
        int captures, refunds, limited;

        Inspection(Statement statement, Instant now) { this.statement = statement; this.now = now; }

        void capture(Line line) {
            captures++;
            captureIds.add(line.paymentId);
            captureTrades.add(line.originalTradeNo);
            var r = receipt("payment_id", line.paymentId);
            var p = payment(line.paymentId);
            if (r == null && (p == null || !"SUCCEEDED".equals(p.status))) {
                // Also detect a mis-keyed known trade, without substituting a different payment ID.
                var byTrade = findReceiptByTrade(statement.channel, line.originalTradeNo);
                if (byTrade != null || (p != null && !statement.channel.name().equals(p.channel))) {
                    add(line, Issue.PAYMENT_IDENTITY_MISMATCH, byTrade, p, "本地渠道或支付单号与渠道账单不一致", null, null);
                } else {
                    add(line, Issue.CAPTURE_NOT_RECORDED, null, p, "渠道已收款，本地没有成功的收款记录", null, null);
                }
                return;
            }
            String channel = r == null ? p.channel : r.channel;
            String trade = r == null ? p.trade : r.trade;
            if (!statement.channel.name().equals(channel) || !line.originalTradeNo.equals(trade)
                    || !line.paymentId.equals(r == null ? p.id : r.payment)
                    || (r != null && !consistent(r, p))) {
                add(line, Issue.PAYMENT_IDENTITY_MISMATCH, r, p, "本地支付单、收款回执或渠道交易号不能对应", null, null);
                return;
            }
            long fen = r == null ? p.fen : r.fen;
            if (fen != line.fen()) {
                add(line, Issue.CAPTURE_AMOUNT_MISMATCH, r, p, "渠道收款金额与本地收款记录不一致", line.fen(), fen);
                return;
            }
            var order = order(r == null ? p.tenant : r.tenant, r == null ? p.order : r.order);
            if (order == null) {
                add(line, Issue.ORDER_NOT_FOUND, r, p, "没有找到同一工作空间的原订单", null, null);
                return;
            }
            if (order.payable != fen) {
                add(line, Issue.ORDER_AMOUNT_MISMATCH, r, p, "原订单应收与实收不一致", order.payable, fen);
                return;
            }
            if (r != null && (!r.primary || r.refundId != null)) return;
            if (!"PAID".equals(order.status)) {
                add(line, Issue.ORDER_NOT_PAID, r, p, "渠道已收款，原订单未记为已付款", null, null);
                return;
            }
            if ("POINT_RECHARGE".equals(order.type)) {
                BigDecimal expected = rechargePoints(order);
                if (expected == null || expected.signum() <= 0) {
                    add(line, Issue.FULFILLMENT_MISSING, r, p, "缺少原充值订单的积分快照", null, null);
                } else if (r == null || "FULFILLED".equals(r.status)) {
                    checkCredit(line, r, p, order, "recharge:" + order.id, expected, r == null ? null : "RECHARGE");
                } else if (overdue(r.received) || "REVIEW".equals(r.status)) {
                    add(line, Issue.FULFILLMENT_MISSING, r, p, "原充值订单已收款但未完成履约：" + order.id, null, null);
                }
                return;
            }
            if (order.action == null) {
                // The legacy subscription is mutable and carries no immutable per-order grant key.
                limited++;
                if (r != null && !"FULFILLED".equals(r.status) && overdue(r.received))
                    add(line, Issue.FULFILLMENT_MISSING, r, p, "原套餐收款超过宽限时间仍未履约", null, null);
                return;
            }
            if ("NEXT".equals(order.action)&&order.monthsGranted==0
                    && (("CANCEL_REQUESTED".equals(order.quoteStatus)&&"CANCEL_REQUESTED".equals(order.contractStatus))
                        ||("CREDITED".equals(order.quoteStatus)&&"CREDITED".equals(order.contractStatus))
                        ||("REFUNDED".equals(order.quoteStatus)&&"REFUNDED".equals(order.contractStatus))))return;
            if ("SCHEDULED".equals(order.quoteStatus) && !"UPGRADE".equals(order.action) && "SCHEDULED".equals(order.contractStatus)
                    && order.starts != null && !overdue(order.starts)) return;
            if (!"FULFILLED".equals(order.quoteStatus)) {
                Instant received = r == null ? p.at : r.received;
                if (overdue(received) || List.of("REVIEW_REQUIRED","BLOCKED_CAPACITY").contains(order.quoteStatus))
                    add(line, Issue.FULFILLMENT_MISSING, r, p, "原套餐订单尚未履约：" + order.quoteStatus, null, null);
                return;
            }
            if ("UPGRADE".equals(order.action)) {
                if (order.bonus != null && order.bonus > 0)
                    checkCredit(line, r, p, order, "contract-upgrade:" + order.id, BigDecimal.valueOf(order.bonus), null);
            } else if (order.contractStatus == null || order.starts == null) {
                add(line, Issue.FULFILLMENT_MISSING, r, p, "订单已标记履约但缺少对应合同", null, null);
            } else {
                var source = order.monthlyBatches ? "SUBSCRIPTION" : null;
                var first = monthlyPoints(order.quotedSku);
                if (first == null) {
                    add(line, Issue.FULFILLMENT_MISSING, r, p, "缺少可核对的首月套餐积分报价", null, null);
                } else if (order.monthsGranted > 0 || overdue(order.starts)) {
                    checkCredit(line, r, p, order, "contract-month:" + order.id + ":1", first, source);
                }
                // Later monthly amounts can legitimately change after a paid upgrade. Check the
                // original credit against its lot, not against today's SKU.
                for (int i = 2; i <= Math.min(12, order.monthsGranted); i++)
                    checkCredit(line, r, p, order, "contract-month:" + order.id + ":" + i, null, source);
                if ("ACTIVE".equals(order.contractStatus) && order.monthsGranted > 0 && overdue(order.nextGrant))
                    add(line, Issue.POINTS_NOT_POSTED, r, p, "本期积分超过发放宽限时间仍未入账", null, null);
            }
        }

        void refund(Line line) {
            refunds++;
            var approved=jdbc.query("""
                    SELECT payment_id,tenant_id,order_id,channel,trade_no,amount_fen,status,provider_reference,refunded_at
                    FROM billing_approved_refund WHERE refund_id=?
                    """,(rs,i)->new ApprovedCash(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                    rs.getString(5),rs.getLong(6),rs.getString(7),rs.getString(8),time(rs,"refunded_at")),
                    line.refundId).stream().findFirst().orElse(null);
            if(approved!=null) {
                var original=receipt("payment_id",approved.payment);
                var p=payment(approved.payment);
                if(original==null || !approved.tenant.equals(original.tenant) || !approved.order.equals(original.order)
                        || !approved.payment.equals(line.paymentId) || !approved.trade.equals(line.originalTradeNo)
                        || !statement.channel.name().equals(approved.channel) || !consistent(original,p)) {
                    add(line,Issue.PAYMENT_IDENTITY_MISMATCH,original,p,"审批退款与原支付单、渠道或交易号不一致",null,null);
                    return;
                }
                if(approved.fen!=line.fen())add(line,Issue.REFUND_AMOUNT_MISMATCH,original,p,"审批退款与渠道退款金额不一致",approved.fen,line.fen());
                if(line.refundPendingOnBill) {
                    // A known in-flight local refund is not a missing refund merely because the channel snapshot is not final.
                    if ("SUCCEEDED".equals(approved.status) && !line.refundReference.equals(approved.reference))
                        add(line,Issue.REFUND_REFERENCE_MISMATCH,original,p,"审批退款流水号与渠道账单不一致",null,null);
                    return;
                }
                if(!"SUCCEEDED".equals(approved.status)||approved.refundedAt==null)
                    add(line,Issue.REFUND_NOT_CONFIRMED,original,p,"渠道退款成功，本地审批退款还未确认",null,null);
                else if(!line.refundReference.equals(approved.reference))
                    add(line,Issue.REFUND_REFERENCE_MISMATCH,original,p,"审批退款流水号与渠道账单不一致",null,null);
                return; // A partial refund may legitimately coexist with billed months or spent points.
            }
            var r = receipt("refund_id", line.refundId);
            var p = payment(line.paymentId);
            if (r == null) {
                var original = receipt("payment_id", line.paymentId);
                // Do not link a refund just because a similarly named payment exists in another channel.
                if (original != null && (!statement.channel.name().equals(original.channel) || !line.originalTradeNo.equals(original.trade))) {
                    add(line, Issue.PAYMENT_IDENTITY_MISMATCH, original, p, "退款的原支付单或原渠道交易号不一致", null, null);
                } else if (line.refundPendingOnBill) {
                    add(line,Issue.REFUND_CHANNEL_UNCONFIRMED,original,p,"渠道已受理退款，本地无对应退款单，最终结果待核对",null,null);
                } else {
                    add(line, Issue.REFUND_NOT_RECORDED, original, p, "渠道退款成功，本地没有对应的退款单", null, null);
                    if (original != null && original.primary && consistent(original,p) && original.fen == line.fen())
                        checkRefundEntitlement(line,original,p);
                }
                return;
            }
            if (!line.paymentId.equals(r.payment) || !statement.channel.name().equals(r.channel)
                    || !line.originalTradeNo.equals(r.trade) || !consistent(r, p)) {
                add(line, Issue.PAYMENT_IDENTITY_MISMATCH, r, p, "退款号与原支付单、渠道或原交易号不一致", null, null);
                return;
            }
            if (r.fen != line.fen())
                add(line, Issue.REFUND_AMOUNT_MISMATCH, r, p, "渠道退款金额与本地原路退款金额不一致", r.fen, line.fen());
            if (line.refundPendingOnBill) {
                if ("REFUNDED".equals(r.status) && !line.refundReference.equals(r.refundReference))
                    add(line,Issue.REFUND_REFERENCE_MISMATCH,r,p,"本地退款流水号与渠道账单不一致",null,null);
                return;
            }
            if (!"REFUNDED".equals(r.status) || r.refundedAt == null)
                add(line, Issue.REFUND_NOT_CONFIRMED, r, p, "渠道退款成功，本地尚未确认退款完成：" + r.status, null, null);
            else if (!line.refundReference.equals(r.refundReference))
                add(line, Issue.REFUND_REFERENCE_MISMATCH, r, p, "本地退款流水号与渠道账单不一致", null, null);
            if (r.primary) checkRefundEntitlement(line,r,p);
            // Duplicate-payment refunds must not reverse the original order's entitlements.
        }

        private void checkRefundEntitlement(Line line, Receipt r, Payment p) {
            var order = order(r.tenant, r.order);
            if (order == null) {
                add(line, Issue.ORDER_NOT_FOUND, r, p, "没有找到退款对应的原订单", null, null);
            } else if ("FULFILLED".equals(order.quoteStatus) || "CREDITED".equals(order.quoteStatus)
                    || ("POINT_RECHARGE".equals(order.type) && credit(order, "recharge:" + order.id) != null)) {
                add(line, Issue.REFUND_WITH_FULFILLMENT, r, p, "原单退款与已履约记录同时存在，需核对权益", null, null);
            } else if (order.action == null && !"POINT_RECHARGE".equals(order.type)) {
                limited++;
            }
        }

        void checkUnlistedCaptures(int rowLimit) {
            var start = Timestamp.from(statement.day.atStartOfDay(ZONE).toInstant());
            var end = Timestamp.from(statement.day.plusDays(1).atStartOfDay(ZONE).toInstant());
            var local = jdbc.query("""
                    SELECT payment_id AS id,tenant_id,order_id,channel,status,trade_no AS channel_trade_no,amount_fen,paid_at AS completed_at
                    FROM billing_payment_receipt WHERE channel=? AND paid_at>=? AND paid_at<?
                    UNION ALL
                    SELECT p.id,p.tenant_id,p.order_id,p.channel,p.status,p.channel_trade_no,p.amount_fen,p.completed_at
                    FROM billing_payment p WHERE p.channel=? AND p.status='SUCCEEDED' AND p.completed_at>=? AND p.completed_at<?
                        AND NOT EXISTS(SELECT 1 FROM billing_payment_receipt r WHERE r.payment_id=p.id)
                    LIMIT ?
                    """, FinancialReconciliation.this::mapPayment, statement.channel.name(), start, end, statement.channel.name(), start, end, rowLimit + 1);
            if (local.size() > rowLimit) invalid("本地当日收款超出完整账单核对上限");
            for (var p : local) {
                if (!captureIds.contains(p.id) && !captureTrades.contains(p.trade)) {
                    var reference = new Line(Kind.CAPTURE, p.id, p.trade, null, null, BigDecimal.valueOf(p.fen));
                    add(reference, Issue.LOCAL_CAPTURE_NOT_IN_STATEMENT, null, p, "本地成功收款未出现在标记完整的渠道收款账单", p.fen, null);
                }
            }
            // Local refunded_at is when the worker saw the refund, not the provider's success date.
            // Do not infer a missing provider refund merely because it is absent from this calendar day.
        }

        private boolean overdue(Instant at) { return at != null && !at.plus(DELIVERY_GRACE).isAfter(now); }

        private void checkCredit(Line line, Receipt r, Payment p, Order order, String key, BigDecimal expected, String batchType) {
            var actual = credit(order, key);
            if (actual == null) {
                add(line, Issue.POINTS_NOT_POSTED, r, p, "缺少积分入账：" + key, expected, null);
            } else if (!"CREDIT".equals(actual.type) || actual.amount.signum() <= 0
                    || (expected != null && expected.compareTo(actual.amount) != 0)) {
                add(line, Issue.POINT_AMOUNT_MISMATCH, r, p, "积分入账与原单快照不符：" + key, expected, actual.amount);
            } else if ((batchType != null || actual.issued != null)
                    && ((batchType != null && !batchType.equals(actual.batchType)) || actual.issued == null
                    || actual.issued.compareTo(actual.amount) != 0)) {
                add(line, Issue.POINT_BATCH_MISMATCH, r, p, "积分批次与入账流水不符：" + key, actual.amount, actual.issued);
            }
        }

        private void add(Line line, Issue issue, Receipt r, Payment p, String detail, Number first, Number second) {
            var evidence = new LinkedHashMap<String,Object>();
            evidence.put("detail", detail);
            evidence.put("statementPaymentId", line.paymentId);
            evidence.put("statementAmountFen", issue == Issue.LOCAL_CAPTURE_NOT_IN_STATEMENT ? null : line.fen());
            evidence.put("originalTradeNo", line.originalTradeNo);
            evidence.put("refundReference", line.refundReference);
            if (r != null) {
                evidence.put("localStatus", r.status);
                evidence.put("localTradeNo", r.trade);
                evidence.put("localRefundReference", r.refundReference);
            } else if (p != null) {
                evidence.put("localStatus", p.status);
                evidence.put("localTradeNo", p.trade);
            }
            evidence.put("comparedAmount1", first);
            evidence.put("comparedAmount2", second);
            differences.add(new Difference(line.kind, line.reference(), issue, r == null ? p == null ? null : p.tenant : r.tenant,
                    r == null ? p == null ? null : p.order : r.order, r == null ? line.paymentId : r.payment, serialize(evidence)));
        }
    }

    private String serialize(Map<String,Object> values) {
        try { return json.writeValueAsString(values); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot serialize reconciliation evidence", e); }
    }
    private BigDecimal monthlyPoints(String sku) {
        if (sku == null) return null;
        try {
            var node = json.readTree(sku).path("monthlyPoints");
            return node.isIntegralNumber() && node.bigIntegerValue().signum() > 0 ? node.decimalValue() : null;
        } catch (JsonProcessingException e) { return null; }
    }
    private boolean consistent(Receipt r, Payment p) {
        return p != null && "SUCCEEDED".equals(p.status) && r.tenant.equals(p.tenant) && r.order.equals(p.order)
                && r.channel.equals(p.channel) && Objects.equals(r.trade, p.trade) && r.fen == p.fen;
    }
    private Payment payment(String id) {
        return jdbc.query("SELECT * FROM billing_payment WHERE id=?", this::mapPayment, id).stream().findFirst().orElse(null);
    }
    private Payment mapPayment(ResultSet r, int i) throws SQLException {
        return new Payment(r.getString("id"), r.getString("tenant_id"), r.getString("order_id"), r.getString("channel"),
                r.getString("status"), r.getString("channel_trade_no"), r.getLong("amount_fen"), time(r, "completed_at"));
    }
    private Receipt receipt(String field, String id) {
        return jdbc.query("SELECT * FROM billing_payment_receipt WHERE " + field + "=?", this::mapReceipt, id).stream().findFirst().orElse(null);
    }
    private Receipt findReceiptByTrade(PayChannel channel, String trade) {
        return jdbc.query("SELECT * FROM billing_payment_receipt WHERE channel=? AND trade_no=?", this::mapReceipt,
                channel.name(), trade).stream().findFirst().orElse(null);
    }
    private Receipt mapReceipt(ResultSet r, int i) throws SQLException {
        return new Receipt(r.getString("payment_id"), r.getString("tenant_id"), r.getString("order_id"),
                r.getString("primary_order_id") != null, r.getString("channel"), r.getString("trade_no"), r.getLong("amount_fen"),
                r.getString("status"), time(r, "received_at"), r.getString("refund_id"), r.getString("refund_reference"), time(r, "refunded_at"));
    }
    private Order order(String tenant, String id) {
        return jdbc.query("""
                SELECT o.id,o.tenant_id,o.status,o.type,o.payable_fen,q.action,q.status AS quote_status,q.bonus_points,
                       q.sku_json,c.status AS contract_status,c.months_granted,c.starts_at,c.next_grant_at,c.monthly_point_batches,
                       COALESCE(q.fulfilled_team_id,o.tenant_id) AS points_tenant
                FROM billing_order o
                LEFT JOIN billing_contract_quote q ON q.id=o.id AND q.tenant_id=o.tenant_id
                LEFT JOIN billing_contract c ON c.id=o.id AND c.tenant_id=COALESCE(q.fulfilled_team_id,o.tenant_id)
                WHERE o.tenant_id=? AND o.id=?
                """, (r,i) -> new Order(id,tenant,r.getString("status"),r.getString("type"),r.getLong("payable_fen"),r.getString("action"),
                r.getString("quote_status"),r.getObject("bonus_points",Long.class),r.getString("sku_json"),r.getString("contract_status"),
                r.getInt("months_granted"),time(r,"starts_at"),time(r,"next_grant_at"),r.getBoolean("monthly_point_batches"),r.getString("points_tenant")),
                tenant,id).stream().findFirst().orElse(null);
    }
    private Credit credit(Order order, String key) {
        return jdbc.query("""
                SELECT l.event_type,l.amount,b.source_type,b.issued FROM point_ledger l
                LEFT JOIN point_batch b ON b.tenant_id=l.tenant_id AND b.source_key=l.event_key
                WHERE l.tenant_id=? AND l.event_key=?
                """, (r,i) -> new Credit(r.getString(1),r.getBigDecimal(2),r.getString(3),r.getBigDecimal(4)),
                order.pointsTenant,key).stream().findFirst().orElse(null);
    }
    private BigDecimal rechargePoints(Order order) {
        return jdbc.query("SELECT points FROM workspace_point_order WHERE tenant_id=? AND order_id=?",
                (r,i) -> r.getBigDecimal(1),order.tenant,order.id).stream().findFirst().orElse(null);
    }
    private static boolean ref(String v, int max) { return v != null && v.length() <= max && v.matches("[A-Za-z0-9_.:-]+"); }
    private static Instant time(ResultSet r, String field) throws SQLException {
        var timestamp = r.getTimestamp(field);
        return timestamp == null ? null : timestamp.toInstant();
    }
    private static void invalid(String message) { throw new BizException(1001, message); }
}
