package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PaymentRefundGateway {
    private final AlipayPaymentAdapter alipay;
    private final WechatPaymentAdapter wechat;
    private final LynxAdProperties config;
    private final boolean live;
    private final ConcurrentHashMap<String,OriginalRefund.Request> mockRefunds=new ConcurrentHashMap<>();

    public PaymentRefundGateway(AlipayPaymentAdapter alipay,WechatPaymentAdapter wechat,LynxAdProperties config,
                                @Value("${lynx.ad.billing.live-exception-refunds:false}") boolean live) {
        this.alipay=alipay;this.wechat=wechat;this.config=config;this.live=live;
    }
    public boolean enabled(PayChannel channel) {
        return channel==PayChannel.MOCK?config.getPayment().isMock():live&&!config.getPayment().isMock();
    }
    public OriginalRefund.Result query(PayChannel channel,OriginalRefund.Request r) {
        requireEnabled(channel);
        return switch(channel) {
            case MOCK -> mockRefunds.containsKey(r.refundId())?mockResult(r):
                    new OriginalRefund.Result(OriginalRefund.Status.NOT_FOUND,null);
            case WECHAT -> wechat.queryRefund(r);
            case ALIPAY -> alipay.queryRefund(r);
        };
    }
    public OriginalRefund.Result submit(PayChannel channel,OriginalRefund.Request r) {
        requireEnabled(channel);
        switch(channel) {
            case MOCK -> {
                mockRefunds.putIfAbsent(r.refundId(),r);
                return mockResult(r);
            }
            case WECHAT -> {
                var trade=wechat.queryPayment(r.paymentId());
                if(trade.state()!=WechatPaymentAdapter.TradeState.PAID||!r.tradeNo().equals(trade.trade())
                        ||!Objects.equals(r.amountFen(),trade.fen()))return review();
                return wechat.submitRefund(r);
            }
            case ALIPAY -> {
                var trade=alipay.query(r.paymentId());
                if(trade.status()!=AlipayPaymentAdapter.Status.PAID||!r.tradeNo().equals(trade.tradeNo())
                        ||!Objects.equals(r.amountFen(),trade.amountFen()))return review();
                return alipay.submitRefund(r);
            }
        }
        return review();
    }
    private OriginalRefund.Result mockResult(OriginalRefund.Request r) {
        return r.equals(mockRefunds.get(r.refundId()))?new OriginalRefund.Result(OriginalRefund.Status.SUCCEEDED,r.refundId()):review();
    }
    private OriginalRefund.Result review(){return new OriginalRefund.Result(OriginalRefund.Status.REVIEW,null);}
    private void requireEnabled(PayChannel channel) {
        if(!enabled(channel))throw new BizException(1610,"原支付渠道的退款暂未启用");
    }
}
