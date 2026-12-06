package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.ApprovedRefundChannel.Payment;
import com.lynx.ad.modules.billing.application.ApprovedRefundChannel.Request;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Test-mode provider transactions are separate from the application's refund state machine. */
@Component
public class ApprovedRefundSimulator {
    private final JdbcTemplate jdbc;
    public ApprovedRefundSimulator(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public int remaining(Payment p) {
        validateCapture(p,false);
        return available(p);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public OriginalRefund.Result query(Request r) {
        return find(r);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public OriginalRefund.Result submit(Request r) {
        validateCapture(r.payment(),true);
        var previous=find(r);
        if (previous.status()!=OriginalRefund.Status.NOT_FOUND) return previous;
        if (r.amount()<=0 || available(r.payment())<r.amount()) return new OriginalRefund.Result(OriginalRefund.Status.REVIEW,null);
        jdbc.update("""
                INSERT INTO billing_mock_refund_provider(refund_id,payment_id,trade_no,original_fen,amount_fen) VALUES(?,?,?,?,?)
                """,r.id(),r.payment().id(),r.payment().trade(),r.payment().total(),r.amount());
        return new OriginalRefund.Result(OriginalRefund.Status.SUCCEEDED,r.id());
    }

    private OriginalRefund.Result find(Request r) {
        return jdbc.query("SELECT * FROM billing_mock_refund_provider WHERE refund_id=?",(rs,i)->{
            boolean match=r.payment().id().equals(rs.getString("payment_id"))&&r.payment().trade().equals(rs.getString("trade_no"))
                    &&r.payment().total()==rs.getInt("original_fen")&&r.amount()==rs.getInt("amount_fen");
            return new OriginalRefund.Result(match?OriginalRefund.Status.SUCCEEDED:OriginalRefund.Status.REVIEW,match?r.id():null);
        },r.id()).stream().findFirst().orElse(new OriginalRefund.Result(OriginalRefund.Status.NOT_FOUND,null));
    }
    private void validateCapture(Payment p,boolean lock) {
        if (jdbc.queryForList("""
                SELECT id FROM billing_payment
                WHERE id=? AND channel='MOCK' AND status='SUCCEEDED' AND channel_trade_no=? AND amount_fen=?
                """+(lock?" FOR UPDATE":""),String.class,p.id(),p.trade(),p.total()).isEmpty())
            throw new BizException(409,"模拟渠道无法核实原支付");
    }
    private int available(Payment p) {
        long spent=jdbc.queryForObject("SELECT COALESCE(SUM(amount_fen),0) FROM billing_mock_refund_provider WHERE payment_id=?",Long.class,p.id());
        return (int)Math.max(0,p.total()-spent);
    }
}
