package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** This execution port needs an independently verifiable remaining amount, not just a paid-trade query. */
@Component
public class ApprovedRefundChannel {
    public record Payment(PayChannel channel,String id,String trade,int total) {}
    public record Request(Payment payment,String id,int amount) {}
    private final JdbcTemplate jdbc;
    private final LynxAdProperties config;
    public ApprovedRefundChannel(JdbcTemplate jdbc,LynxAdProperties config) { this.jdbc=jdbc;this.config=config; }

    public boolean enabled(PayChannel channel) {
        // Existing live adapters query the original payment and individual refunds, not a proven
        // transaction-level remaining amount for approved partial refunds. Never guess or use the exception gateway.
        return channel==PayChannel.MOCK && config.getPayment().isMock();
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public int remaining(Payment p) {
        require(p);
        validateCapture(p,false);
        return available(p);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public OriginalRefund.Result query(Request r) {
        require(r.payment);
        return find(r);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public OriginalRefund.Result submit(Request r) {
        require(r.payment);
        validateCapture(r.payment,true);
        var previous=find(r);
        if (previous.status()!=OriginalRefund.Status.NOT_FOUND) return previous;
        if (r.amount<=0 || available(r.payment)<r.amount) return new OriginalRefund.Result(OriginalRefund.Status.REVIEW,null);
        jdbc.update("""
                INSERT INTO billing_mock_refund_provider(refund_id,payment_id,trade_no,original_fen,amount_fen) VALUES(?,?,?,?,?)
                """,r.id,r.payment.id,r.payment.trade,r.payment.total,r.amount);
        return new OriginalRefund.Result(OriginalRefund.Status.SUCCEEDED,r.id);
    }

    private OriginalRefund.Result find(Request r) {
        return jdbc.query("SELECT * FROM billing_mock_refund_provider WHERE refund_id=?",(rs,i)->{
            boolean match=r.payment.id.equals(rs.getString("payment_id"))&&r.payment.trade.equals(rs.getString("trade_no"))
                    &&r.payment.total==rs.getInt("original_fen")&&r.amount==rs.getInt("amount_fen");
            return new OriginalRefund.Result(match?OriginalRefund.Status.SUCCEEDED:OriginalRefund.Status.REVIEW,match?r.id:null);
        },r.id).stream().findFirst().orElse(new OriginalRefund.Result(OriginalRefund.Status.NOT_FOUND,null));
    }
    private void validateCapture(Payment p,boolean lock) {
        if (jdbc.queryForList("""
                SELECT id FROM billing_payment
                WHERE id=? AND channel='MOCK' AND status='SUCCEEDED' AND channel_trade_no=? AND amount_fen=?
                """+(lock?" FOR UPDATE":""),String.class,p.id,p.trade,p.total).isEmpty())
            throw new BizException(409,"模拟渠道无法核实原支付");
    }
    private int available(Payment p) {
        long spent=jdbc.queryForObject("SELECT COALESCE(SUM(amount_fen),0) FROM billing_mock_refund_provider WHERE payment_id=?",Long.class,p.id);
        return (int)Math.max(0,p.total-spent);
    }
    private void require(Payment p) {
        if (!enabled(p.channel)) throw new BizException(1610,"当前渠道无法独立核对可退余额，未发起退款");
    }
}
