package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.WechatRefundBalance;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Live calls run outside the database transaction. Local records may veto, never establish the channel balance. */
@Component
public class ApprovedRefundChannel {
    public record Payment(PayChannel channel,String id,String trade,int total) {}
    public record Request(Payment payment,String id,int amount) {
        OriginalRefund.Request original() {return new OriginalRefund.Request(payment.id,payment.trade,id,amount,payment.total);}
    }
    private final JdbcTemplate jdbc;
    private final LynxAdProperties config;
    private final ApprovedRefundSimulator simulator;
    private final WechatPaymentAdapter wechat;
    private final WechatRefundBalance wxBalance;
    private final AlipayPaymentAdapter alipay;
    private final String wxMerchant, aliSeller;

    public ApprovedRefundChannel(JdbcTemplate jdbc,LynxAdProperties config,ApprovedRefundSimulator simulator,
                                 WechatPaymentAdapter wechat,WechatRefundBalance wxBalance,AlipayPaymentAdapter alipay,
                                 @Value("${lynx.ad.billing.approved-refund-wechat-mch-id:}") String wxMerchant,
                                 @Value("${lynx.ad.billing.approved-refund-alipay-seller-id:}") String aliSeller) {
        this.jdbc=jdbc;this.config=config;this.simulator=simulator;this.wechat=wechat;this.wxBalance=wxBalance;
        this.alipay=alipay;this.wxMerchant=wxMerchant;this.aliSeller=aliSeller;
    }

    public boolean enabled(PayChannel channel) {
        return switch(channel) {
            case MOCK -> config.getPayment().isMock();
            case WECHAT -> !wxMerchant.isBlank() && wxMerchant.equals(config.getPayment().getWechat().getMchId()) && wxBalance.configured();
            case ALIPAY -> !aliSeller.isBlank() && aliSeller.equals(config.getPayment().getAlipay().getSellerId()) && alipay.refundBalanceConfigured();
        };
    }

    public int remaining(Payment p) {
        require(p);
        if(p.channel==PayChannel.MOCK)return simulator.remaining(p);
        int remote=switch(p.channel) {
            case WECHAT -> wxBalance.remaining(p.id,p.trade,p.total);
            case ALIPAY -> {
                var created=jdbc.queryForObject("SELECT created_at FROM billing_payment WHERE id=? AND channel='ALIPAY'",
                        java.sql.Timestamp.class,p.id);
                yield alipay.remainingForApprovedRefund(p.id,p.trade,p.total,created==null?null:created.toInstant());
            }
            default -> throw new IllegalStateException("Unexpected refund channel");
        };
        // If the channel is ahead (unrecorded/offline refund) or behind (lag), our local approval and
        // point lot no longer match the channel. Reconcile first rather than just lowering the amount.
        long accounted=jdbc.queryForObject("""
                SELECT COALESCE(SUM(amount_fen),0) FROM billing_approved_refund
                WHERE payment_id=? AND status='SUCCEEDED'
                """,Long.class,p.id);
        if(remote<0||remote>p.total||p.total-(long)remote!=accounted)
            throw new BizException(1610,"渠道与本地已退金额不一致，须先核对原单");
        return remote;
    }

    public OriginalRefund.Result query(Request r) {
        require(r.payment);
        return switch(r.payment.channel) {
            case MOCK -> simulator.query(r);
            case WECHAT -> wechat.queryRefund(r.original());
            case ALIPAY -> alipay.queryApprovedRefund(r.original());
        };
    }

    /** Caller has just queried the same refund number, rechecked the original payment, and verified its channel balance. */
    public OriginalRefund.Result submit(Request r) {
        require(r.payment);
        return switch(r.payment.channel) {
            case MOCK -> simulator.submit(r);
            case WECHAT -> wechat.submitRefund(r.original());
            case ALIPAY -> alipay.submitRefund(r.original());
        };
    }
    private void require(Payment p) {
        if(!enabled(p.channel))throw new BizException(1610,"当前渠道未开启独立余额核验，未发起退款");
    }
}
