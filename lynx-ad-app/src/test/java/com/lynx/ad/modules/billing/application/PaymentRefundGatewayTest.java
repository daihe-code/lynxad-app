package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter;
import com.lynx.ad.modules.billing.infrastructure.adapter.WechatPaymentAdapter;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class PaymentRefundGatewayTest {
    final AlipayPaymentAdapter ali=mock(AlipayPaymentAdapter.class);
    final WechatPaymentAdapter wx=mock(WechatPaymentAdapter.class);
    final OriginalRefund.Request request=new OriginalRefund.Request("original-payment","channel-trade","original-refund",9900);
    final OriginalRefund.Result completed=new OriginalRefund.Result(OriginalRefund.Status.SUCCEEDED,"channel-refund");

    PaymentRefundGateway gateway(String mode,boolean live) {
        var config=new LynxAdProperties();
        config.getPayment().setMode(mode);
        return new PaymentRefundGateway(ali,wx,config,live);
    }

    @Test void realChannelsStayDisabledInMockModeEvenIfFlagIsPresent() {
        var test=gateway("mock",true);
        assertThrows(BizException.class,()->test.submit(PayChannel.ALIPAY,request));
        assertThrows(BizException.class,()->test.query(PayChannel.WECHAT,request));
        assertEquals(OriginalRefund.Status.SUCCEEDED,test.submit(PayChannel.MOCK,request).status());
        assertEquals(OriginalRefund.Status.SUCCEEDED,test.query(PayChannel.MOCK,request).status());
        verifyNoInteractions(ali,wx);
    }

    @Test void refundUsesTheOriginalChannelAndNeverSubmitsAnAmountMismatch() {
        var live=gateway("live",true);
        when(wx.queryPayment(request.paymentId())).thenReturn(
                new WechatPaymentAdapter.Trade(WechatPaymentAdapter.TradeState.PAID,request.tradeNo(),9800,Instant.now()),
                new WechatPaymentAdapter.Trade(WechatPaymentAdapter.TradeState.PAID,request.tradeNo(),9900,Instant.now()));
        when(wx.submitRefund(request)).thenReturn(completed);
        assertEquals(OriginalRefund.Status.REVIEW,live.submit(PayChannel.WECHAT,request).status());
        verify(wx,never()).submitRefund(any());
        assertEquals(completed,live.submit(PayChannel.WECHAT,request));
        verify(wx,times(1)).submitRefund(request);
        verifyNoInteractions(ali);
    }

    @Test void alipayMismatchedTradeCannotSubmitAndQueryUsesTheSameRefundNumber() {
        var live=gateway("alipay",true);
        when(ali.query(request.paymentId())).thenReturn(
                new AlipayPaymentAdapter.Trade(request.paymentId(),AlipayPaymentAdapter.Status.PAID,"wrong-trade",9900));
        assertEquals(OriginalRefund.Status.REVIEW,live.submit(PayChannel.ALIPAY,request).status());
        verify(ali,never()).submitRefund(any());
        when(ali.queryRefund(request)).thenReturn(completed);
        assertEquals(completed,live.query(PayChannel.ALIPAY,request));
        verifyNoInteractions(wx);
    }
}
