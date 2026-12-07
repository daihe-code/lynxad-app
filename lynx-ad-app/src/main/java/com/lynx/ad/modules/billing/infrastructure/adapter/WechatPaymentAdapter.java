package com.lynx.ad.modules.billing.infrastructure.adapter;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import com.lynx.ad.modules.billing.domain.port.PaymentPort;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import com.lynx.ad.modules.billing.infrastructure.adapter.ChannelBills.FailureReason;
import com.wechat.pay.java.core.RSAAutoCertificateConfig;
import com.wechat.pay.java.core.exception.ServiceException;
import com.wechat.pay.java.core.http.DefaultHttpClientBuilder;
import com.wechat.pay.java.core.http.HttpHeaders;
import com.wechat.pay.java.core.notification.NotificationParser;
import com.wechat.pay.java.core.notification.RequestParam;
import com.wechat.pay.java.service.payments.model.Transaction;
import com.wechat.pay.java.service.payments.nativepay.NativePayService;
import com.wechat.pay.java.service.payments.nativepay.model.Amount;
import com.wechat.pay.java.service.payments.nativepay.model.PrepayRequest;
import com.wechat.pay.java.service.payments.nativepay.model.QueryOrderByOutTradeNoRequest;
import com.wechat.pay.java.service.payments.nativepay.model.CloseOrderRequest;
import com.wechat.pay.java.service.refund.RefundService;
import com.wechat.pay.java.service.refund.model.AmountReq;
import com.wechat.pay.java.service.refund.model.CreateRequest;
import com.wechat.pay.java.service.refund.model.QueryByOutRefundNoRequest;
import com.wechat.pay.java.service.refund.model.Refund;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import okhttp3.OkHttpClient;
import org.springframework.stereotype.Component;

@Component
public class WechatPaymentAdapter implements PaymentPort {

    private final LynxAdProperties properties;
    private final OkHttpClient billTransport = new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(Duration.ofSeconds(30)).build();
    private RSAAutoCertificateConfig config;

    public WechatPaymentAdapter(LynxAdProperties properties) {
        this.properties = properties;
    }

    @Override
    public PaymentCreateResult create(PaymentCreateCommand command) {
        return create(command,null);
    }

    public PaymentCreateResult create(PaymentCreateCommand command,Instant expiresAt) {
        var wx = properties.getPayment().getWechat();
        if (!properties.getPayment().isLiveConfigured() || wx.getNotifyUrl().isBlank() || wx.getSerialNo().isBlank()) {
            throw new BizException(1610, "支付通道未配置");
        }
        try {
            var request = new PrepayRequest();
            var amount = new Amount();
            amount.setTotal(command.amountFen());
            amount.setCurrency("CNY");
            request.setAmount(amount);
            request.setMchid(wx.getMchId());
            request.setAppid(wx.getAppId());
            request.setDescription(command.description());
            request.setOutTradeNo(command.paymentId());
            request.setNotifyUrl(command.notifyUrl());
            if(expiresAt!=null)request.setTimeExpire(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX")
                    .format(expiresAt.atOffset(java.time.ZoneOffset.ofHours(8))));
            var response = new NativePayService.Builder().config(config()).build().prepay(request);
            return new PaymentCreateResult(PayChannel.WECHAT,null,null,response.getCodeUrl());
        } catch (RuntimeException e) {
            throw new BizException(1610,"暂时无法创建微信支付，请稍后重试");
        }
    }

    @Override
    public PaymentNotify parseAndVerifyNotify(String rawBody, Map<String, String> headers) {
        if (!properties.getPayment().isLiveConfigured()) {
            throw new BizException(1606, "回调验签失败");
        }
        try {
            var wx = properties.getPayment().getWechat();
            var request = new RequestParam.Builder()
                    .serialNumber(header(headers,"Wechatpay-Serial")).nonce(header(headers,"Wechatpay-Nonce"))
                    .signature(header(headers,"Wechatpay-Signature")).timestamp(header(headers,"Wechatpay-Timestamp"))
                    .body(rawBody).build();
            var tx = new NotificationParser(config()).parse(request,Transaction.class);
            if (!wx.getMchId().equals(tx.getMchid()) || !wx.getAppId().equals(tx.getAppid()) || tx.getAmount() == null
                    || !"CNY".equals(tx.getAmount().getCurrency()) || tx.getOutTradeNo() == null || tx.getTransactionId() == null)
                throw new IllegalArgumentException();
            var success=Transaction.TradeStateEnum.SUCCESS.equals(tx.getTradeState());
            var paidAt=success?parsePaidAt(tx.getSuccessTime()):null;
            return new PaymentNotify(tx.getOutTradeNo(),success,tx.getTransactionId(),tx.getAmount().getTotal(),paidAt);
        } catch (RuntimeException e) {
            throw new BizException(1606,"支付回调校验失败");
        }
    }

    private static Instant parsePaidAt(String value) {
        if(value==null||value.isBlank())return null;
        try { return OffsetDateTime.parse(value).toInstant(); }
        catch(DateTimeException ignored) { return null; }
    }

    public enum TradeState { PAID, OPEN, USER_PAYING, CLOSED, NOT_FOUND }
    public record Trade(TradeState state,String trade,Integer fen,Instant paidAt,Integer payerFen) {
        public Trade(TradeState state,String trade,Integer fen,Instant paidAt) { this(state,trade,fen,paidAt,fen); }
    }

    public Trade queryPayment(String payment) {
        requireWechat();
        try {
            var wx=properties.getPayment().getWechat();
            var request=new QueryOrderByOutTradeNoRequest();
            request.setMchid(wx.getMchId());
            request.setOutTradeNo(payment);
            var order=new NativePayService.Builder().config(config()).build().queryOrderByOutTradeNo(request);
            if(!payment.equals(order.getOutTradeNo())||!wx.getMchId().equals(order.getMchid())||!wx.getAppId().equals(order.getAppid()))
                throw new BizException(1609,"微信支付凭证与原单不一致");
            return switch(order.getTradeState()) {
                case SUCCESS -> {
                    if(order.getTransactionId()==null||order.getAmount()==null||!"CNY".equals(order.getAmount().getCurrency()))
                        throw new BizException(1609,"微信支付凭证不完整");
                    yield new Trade(TradeState.PAID,order.getTransactionId(),order.getAmount().getTotal(),parsePaidAt(order.getSuccessTime()),
                            order.getAmount().getPayerTotal());
                }
                case CLOSED,REVOKED,PAYERROR -> new Trade(TradeState.CLOSED,null,null,null);
                case NOTPAY -> new Trade(TradeState.OPEN,null,null,null);
                case USERPAYING -> new Trade(TradeState.USER_PAYING,null,null,null);
                default -> throw new BizException(1610,"微信支付原单需要人工核对");
            };
        } catch(ServiceException ex) {
            if("ORDER_NOT_EXIST".equals(ex.getErrorCode()))return new Trade(TradeState.NOT_FOUND,null,null,null);
            throw new BizException(1610,"微信支付原单暂无法核对");
        }
    }

    public boolean closeUnpaid(String payment) {
        requireWechat();
        var req=new CloseOrderRequest();
        req.setMchid(properties.getPayment().getWechat().getMchId());
        req.setOutTradeNo(payment);
        try {
            new NativePayService.Builder().config(config()).build().closeOrder(req);
            return true;
        } catch(ServiceException ex) {
            return false; // Caller queries the original attempt again before making any local change.
        }
    }

    public OriginalRefund.Result queryRefund(OriginalRefund.Request request) {
        requireWechat();
        var query=new QueryByOutRefundNoRequest();
        query.setOutRefundNo(request.refundId());
        try {return refundResult(request,new RefundService.Builder().config(config()).build().queryByOutRefundNo(query));}
        catch(ServiceException ex) {
            if(ex.getHttpStatusCode()==404&&"RESOURCE_NOT_EXISTS".equals(ex.getErrorCode()))
                return new OriginalRefund.Result(OriginalRefund.Status.NOT_FOUND,null);
            throw new BizException(1610,"微信退款结果暂无法核对");
        }
    }

    public OriginalRefund.Result submitRefund(OriginalRefund.Request request) {
        requireWechat();
        var create=new CreateRequest();
        create.setTransactionId(request.tradeNo());
        create.setOutRefundNo(request.refundId());
        create.setReason(request.originalFen()==request.amountFen()?"原订单退款":"原订单部分退款");
        var amount=new AmountReq();
        amount.setTotal((long)request.originalFen());
        amount.setRefund((long)request.amountFen());
        amount.setCurrency("CNY");
        create.setAmount(amount);
        return refundResult(request,new RefundService.Builder().config(config()).build().create(create));
    }

    private OriginalRefund.Result refundResult(OriginalRefund.Request r,Refund result) {
        if(!r.refundId().equals(result.getOutRefundNo())||!r.paymentId().equals(result.getOutTradeNo())
                ||!r.tradeNo().equals(result.getTransactionId())||result.getAmount()==null
                ||!Objects.equals((long)r.amountFen(),result.getAmount().getRefund())
                ||!Objects.equals((long)r.originalFen(),result.getAmount().getTotal()))
            return new OriginalRefund.Result(OriginalRefund.Status.REVIEW,null);
        var status=switch(result.getStatus()) {
            case SUCCESS -> result.getChannel()==com.wechat.pay.java.service.refund.model.Channel.ORIGINAL
                    ?OriginalRefund.Status.SUCCEEDED:OriginalRefund.Status.REVIEW;
            case PROCESSING -> OriginalRefund.Status.PROCESSING;
            default -> OriginalRefund.Status.REVIEW;
        };
        return new OriginalRefund.Result(status,result.getRefundId());
    }

    private void requireWechat() {
        if(!properties.getPayment().isLiveConfigured())throw new BizException(1610,"当前未配置原微信支付商户");
    }

    byte[] downloadTradeBill(LocalDate day) throws IOException {
        if(!properties.getPayment().isLiveConfigured() || properties.getPayment().getWechat().getSerialNo().isBlank())
            throw ChannelBills.failed(FailureReason.CHANNEL_ACCESS);
        com.wechat.pay.java.core.http.HttpClient http;
        TradeBillLink metadata;
        try {
            http = new DefaultHttpClientBuilder().config(config()).okHttpClient(billTransport).build();
            var headers = new HttpHeaders();
            headers.addHeader("Accept", "application/json");
            metadata = http.get(headers, "https://api.mch.weixin.qq.com/v3/bill/tradebill?bill_date=" + day + "&bill_type=ALL",
                    TradeBillLink.class).getServiceResponse();
        } catch(ServiceException ex) {
            if("STATEMENT_CREATING".equals(ex.getErrorCode()) || "NO_STATEMENT_EXIST".equals(ex.getErrorCode()))
                throw ChannelBills.failed(FailureReason.BILL_NOT_READY);
            if(ex.getHttpStatusCode()==401 || ex.getHttpStatusCode()==403)throw ChannelBills.failed(FailureReason.CHANNEL_ACCESS);
            throw ChannelBills.failed(FailureReason.CHANNEL_UNAVAILABLE);
        } catch(RuntimeException ex) { throw ChannelBills.failed(FailureReason.CHANNEL_UNAVAILABLE); }
        if (metadata == null || !"SHA1".equalsIgnoreCase(metadata.hash_type) || metadata.hash_value == null
                || !metadata.hash_value.matches("(?i)[0-9a-f]{40}")) throw ChannelBills.invalid();
        var uri = ChannelBills.downloadUri(metadata.download_url, Set.of("api.mch.weixin.qq.com","api2.mch.weixin.qq.com"));
        if (!"/v3/billdownload/file".equals(uri.getPath())) throw ChannelBills.invalid();
        try (var body = http.download(uri.toASCIIString())) {
            byte[] data = ChannelBills.read(body);
            if (!ChannelBills.digest("SHA-1",data).equalsIgnoreCase(metadata.hash_value)) throw ChannelBills.invalid();
            return data;
        } catch(ChannelBills.BillFailure failure) { throw failure; }
        catch(IOException | RuntimeException failure) { throw ChannelBills.unavailable(); }
    }

    // SDK JSON uses the provider's field names for this signed response.
    private static final class TradeBillLink {
        String download_url;
        String hash_type;
        String hash_value;
    }

    private synchronized RSAAutoCertificateConfig config() {
        if (config == null) {
            var wx = properties.getPayment().getWechat();
            config = new RSAAutoCertificateConfig.Builder().merchantId(wx.getMchId()).merchantSerialNumber(wx.getSerialNo())
                    .privateKey(wx.getPrivateKeyPem()).apiV3Key(wx.getApiV3Key()).build();
        }
        return config;
    }

    private static String header(Map<String,String> headers,String name) {
        return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue)
                .findFirst().orElseThrow();
    }

    @Override
    public boolean verifyMockComplete(String paymentId, String mockNonce) {
        return false;
    }

    public PayChannel channel() {
        return PayChannel.WECHAT;
    }
}
