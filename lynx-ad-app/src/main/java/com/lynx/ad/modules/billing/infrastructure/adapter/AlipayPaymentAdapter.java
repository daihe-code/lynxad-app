package com.lynx.ad.modules.billing.infrastructure.adapter;

import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConfig;
import com.alipay.api.AlipayRequest;
import com.alipay.api.AlipayResponse;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayTradeCloseModel;
import com.alipay.api.domain.AlipayDataBillSellQueryModel;
import com.alipay.api.domain.AlipayDataDataserviceBillDownloadurlQueryModel;
import com.alipay.api.domain.AlipayTradePagePayModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.AlipayTradeCloseRequest;
import com.alipay.api.request.AlipayDataBillSellQueryRequest;
import com.alipay.api.request.AlipayDataDataserviceBillDownloadurlQueryRequest;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.response.AlipayDataBillSellQueryResponse;
import com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.BillingPayment;
import com.lynx.ad.modules.billing.domain.port.OriginalRefund;
import com.lynx.ad.modules.billing.infrastructure.adapter.ChannelBills.FailureReason;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import jakarta.annotation.PostConstruct;
import javax.net.ssl.HttpsURLConnection;
import org.springframework.stereotype.Component;

@Component
public class AlipayPaymentAdapter {
    private static final String CHARSET = "UTF-8";
    private static final String SIGN_TYPE = "RSA2";
    private static final ObjectMapper REFUND_JSON = new ObjectMapper();
    private static final Duration CHECKOUT_DURATION = Duration.ofMinutes(30);
    private static final DateTimeFormatter ALIPAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private static final Set<String> GATEWAYS = Set.of(
            "openapi.alipay.com", "openapi.alipaydev.com", "openapi-sandbox.dl.alipaydev.com");

    public enum Status { NOT_FOUND, WAITING, PAID, CLOSED }

    public record Trade(String paymentId, Status status, String tradeNo, Integer amountFen, Instant paidAt) {
        public Trade(String paymentId, Status status, String tradeNo, Integer amountFen) {
            this(paymentId,status,tradeNo,amountFen,null);
        }
    }

    private final LynxAdProperties.Alipay config;
    private final boolean enabled;
    private AlipayClient client;

    public AlipayPaymentAdapter(LynxAdProperties properties) {
        this.config = properties.getPayment().getAlipay();
        this.enabled = properties.getPayment().isAlipay();
    }

    @PostConstruct
    void validateConfiguration() {
        if (!enabled) return;
        try {
            client();
            AlipaySignature.rsa256Sign("payment-configuration-check", key(config.getPrivateKey()), CHARSET);
        } catch (AlipayApiException ex) {
            throw new IllegalStateException("支付宝支付加签配置无效");
        }
    }

    public boolean expired(BillingPayment payment, Instant now) {
        return !now.isBefore(checkoutExpiresAt(payment));
    }

    public Instant checkoutExpiresAt(BillingPayment payment) {
        return payment.createdAt().plus(CHECKOUT_DURATION);
    }

    public String checkoutUrl(BillingPayment payment, String subject, boolean recharge) {
        return checkoutUrl(payment, subject, recharge, checkoutExpiresAt(payment));
    }

    public String checkoutUrl(BillingPayment payment, String subject, boolean recharge, Instant expiresAt) {
        return pagePay(payment, subject, recharge, expiresAt, false);
    }

    public String embeddedQrUrl(BillingPayment payment, String subject, boolean recharge, Instant expiresAt) {
        return pagePay(payment, subject, recharge, expiresAt, true);
    }

    private String pagePay(BillingPayment payment, String subject, boolean recharge, Instant expiresAt, boolean embedded) {
        // Page Pay must not outlive the accepted quote or the original payment attempt.
        Instant limit = checkoutExpiresAt(payment);
        if (expiresAt == null) throw new BizException(1610, "请先核对原订单的付款有效期");
        if (payment.amountFen() <= 0) throw new BizException(1603, "订单应付金额无效");
        var model = new AlipayTradePagePayModel();
        model.setOutTradeNo(payment.id());
        model.setTotalAmount(BigDecimal.valueOf(payment.amountFen(), 2).toPlainString());
        model.setSubject(subject);
        model.setProductCode("FAST_INSTANT_TRADE_PAY");
        model.setQrPayMode(embedded ? "4" : "2");
        if (embedded) model.setQrcodeWidth(200L);
        model.setTimeExpire(ALIPAY_TIME.format(expiresAt.isBefore(limit) ? expiresAt : limit));
        var request = new AlipayTradePagePayRequest();
        request.setBizModel(model);
        request.setNotifyUrl(config.getNotifyUrl());
        // Inside the modal only the parent checks payment status. Never load our result page inside the frame.
        if (!embedded) request.setReturnUrl(config.getReturnOrigin().replaceAll("/+$", "")
                + "/subscription/payment-result?order=" + payment.orderId()
                + "&kind=" + (recharge ? "recharge" : "package"));
        try {
            return client().pageExecute(request, "GET").getBody();
        } catch (AlipayApiException ex) {
            throw new BizException(1610, "暂时无法打开支付宝收银台，请稍后重试");
        }
    }

    public Trade notification(Map<String, String> fields) {
        String paymentId = fields.get("out_trade_no");
        if (!SIGN_TYPE.equals(fields.get("sign_type"))
                || paymentId == null || !paymentId.matches("ali_[a-f0-9]{32}")
                || config.getAppId().isBlank() || !config.getAppId().equals(fields.get("app_id"))
                || config.getSellerId().isBlank() || !config.getSellerId().equals(fields.get("seller_id"))) {
            throw invalidNotification();
        }
        try {
            var params = new HashMap<>(fields);
            boolean verified = config.isCertificateMode()
                    ? AlipaySignature.rsaCertCheckV1(params, config.getAlipayCertPath(), CHARSET, SIGN_TYPE)
                    : AlipaySignature.rsaCheckV1(params, key(config.getPublicKey()), CHARSET, SIGN_TYPE);
            if (!verified) throw invalidNotification();
            return trade(paymentId, fields.get("trade_status"), fields.get("trade_no"), fields.get("total_amount"),
                    parsePaidAt(fields.get("gmt_payment")));
        } catch (AlipayApiException | IllegalArgumentException | ArithmeticException ex) {
            throw invalidNotification();
        }
    }

    private static Instant parsePaidAt(String value) {
        if(value==null||value.isBlank())return null;
        try { return Instant.from(ALIPAY_TIME.parse(value)); }
        catch(java.time.DateTimeException ignored) { return null; }
    }

    public Trade query(String paymentId) {
        var model = new AlipayTradeQueryModel();
        model.setOutTradeNo(paymentId);
        var request = new AlipayTradeQueryRequest();
        request.setBizModel(model);
        var response = execute(request);
        if ("ACQ.TRADE_NOT_EXIST".equals(response.getSubCode())) {
            return new Trade(paymentId, Status.NOT_FOUND, null, null);
        }
        if (!response.isSuccess() || !paymentId.equals(response.getOutTradeNo())) {
            throw new BizException(1610, "暂时无法核对支付宝订单，请稍后重试");
        }
        try {
            var paidAt=response.getSendPayDate();
            return trade(paymentId, response.getTradeStatus(), response.getTradeNo(), response.getTotalAmount(),
                    paidAt==null?null:paidAt.toInstant());
        } catch (IllegalArgumentException | ArithmeticException ex) {
            throw new BizException(1610, "支付宝订单状态暂无法核对");
        }
    }

    public boolean refundBalanceConfigured() {
        return enabled && !config.getAppId().isBlank() && !config.getSellerId().isBlank() && !config.getPrivateKey().isBlank()
                && (config.isCertificateMode()
                    ? !config.getAppCertPath().isBlank()&&!config.getAlipayCertPath().isBlank()&&!config.getRootCertPath().isBlank()
                    : !config.getPublicKey().isBlank());
    }

    /** The seller's order record supplies the independent aggregate. The trade query is not a refund balance. */
    public int remainingForApprovedRefund(String paymentId,String trade,int total,Instant createdAt) {
        if(!refundBalanceConfigured()||createdAt==null||total<=0)throw refundBalanceUnavailable();
        var order=new AlipayTradeQueryModel();
        order.setOutTradeNo(paymentId);
        order.setTradeNo(trade);
        var orderQuery=new AlipayTradeQueryRequest();
        orderQuery.setBizModel(order);
        var capture=execute(orderQuery);
        verifyApprovedCapture(capture,paymentId,trade,total);
        var sell=new AlipayDataBillSellQueryModel();
        sell.setMerchantOrderNo(paymentId);
        sell.setAlipayOrderNo(trade);
        // This filter addresses the order's creation time, not the dates of its partial refunds.
        sell.setStartTime(ALIPAY_TIME.format(createdAt.minus(Duration.ofDays(1))));
        sell.setEndTime(ALIPAY_TIME.format(createdAt.plus(Duration.ofDays(2))));
        sell.setPageNo("1");
        sell.setPageSize("1000");
        var query=new AlipayDataBillSellQueryRequest();
        query.setBizModel(sell);
        return remainingFromSell(execute(query),paymentId,trade,total);
    }

    static void verifyApprovedCapture(AlipayTradeQueryResponse capture,String id,String trade,int total) {
        if(!signedBody(capture,"alipay_trade_query_response")||!capture.isSuccess()||!"TRADE_SUCCESS".equals(capture.getTradeStatus())
                ||!id.equals(capture.getOutTradeNo())||!trade.equals(capture.getTradeNo())
                ||fen(capture.getTotalAmount())!=total||fen(capture.getBuyerPayAmount())!=total
                ||(capture.getTransCurrency()!=null&&!"CNY".equals(capture.getTransCurrency())))throw refundBalanceUnavailable();
    }

    static int remainingFromSell(AlipayDataBillSellQueryResponse sell,String id,String trade,int total) {
        if(!signedBody(sell,"alipay_data_bill_sell_query_response")||!sell.isSuccess()||!"1".equals(sell.getPageNo())
                ||!"1".equals(sell.getTotalSize())||sell.getDetailList()==null||sell.getDetailList().size()!=1)
            throw refundBalanceUnavailable();
        var line=sell.getDetailList().getFirst();
        if(line==null||!id.equals(line.getMerchantOrderNo())||!trade.equals(line.getAlipayOrderNo())
                ||fen(line.getTotalAmount())!=total||line.getGmtPay()==null||line.getGmtPay().isBlank()
                ||(line.getNetMdiscount()!=null&&!line.getNetMdiscount().isBlank()&&fen(line.getNetMdiscount())!=0))
            throw refundBalanceUnavailable();
        // An omitted amount is not proof that nothing was refunded, even if our own ledger is empty.
        int refunded=fen(line.getRefundAmount());
        if(refunded>total||(refunded==0&&line.getGmtRefund()!=null&&!line.getGmtRefund().isBlank()))throw refundBalanceUnavailable();
        return total-refunded;
    }

    private static int fen(String value) {
        if(value==null||!value.matches("[0-9]{1,10}(\\.[0-9]{1,2})?"))throw refundBalanceUnavailable();
        try { return new BigDecimal(value).movePointRight(2).intValueExact(); }
        catch(ArithmeticException ex){throw refundBalanceUnavailable();}
    }

    private static boolean signedBody(AlipayResponse response,String envelope) {
        if(response==null||response.getBody()==null)return false;
        try {
            // The SDK verifies the signature with the configured platform key/cert. It may skip an
            // unsigned business error; this additional check never lets such an error drive a retry.
            var raw=REFUND_JSON.readTree(response.getBody());
            return raw.path(envelope).isObject()&&raw.path("sign").isTextual()&&!raw.path("sign").asText().isBlank();
        } catch(com.fasterxml.jackson.core.JsonProcessingException e){return false;}
    }
    private static BizException refundBalanceUnavailable(){return new BizException(1610,"支付宝渠道可退余额无法独立核对");}

    public boolean close(String paymentId) {
        var model = new AlipayTradeCloseModel();
        model.setOutTradeNo(paymentId);
        var request = new AlipayTradeCloseRequest();
        request.setBizModel(model);
        var response = execute(request);
        return response.isSuccess() && paymentId.equals(response.getOutTradeNo());
    }

    public OriginalRefund.Result queryRefund(OriginalRefund.Request refund) {
        return queryRefund(refund,false);
    }

    public OriginalRefund.Result queryApprovedRefund(OriginalRefund.Request refund) {
        return queryRefund(refund,true);
    }

    private OriginalRefund.Result queryRefund(OriginalRefund.Request refund,boolean strict) {
        var model=new com.alipay.api.domain.AlipayTradeFastpayRefundQueryModel();
        model.setOutTradeNo(refund.paymentId());
        model.setOutRequestNo(refund.refundId());
        var req=new com.alipay.api.request.AlipayTradeFastpayRefundQueryRequest();
        req.setBizModel(model);
        var response=execute(req);
        return refundResult(refund,response,strict);
    }

    static OriginalRefund.Result refundResult(OriginalRefund.Request refund,AlipayTradeFastpayRefundQueryResponse response,boolean strict) {
        if(strict&&!signedBody(response,"alipay_trade_fastpay_refund_query_response"))
            throw new BizException(1610,"支付宝退款查单结果没有可核实的签名");
        if("ACQ.REFUND_NOT_EXIST".equals(response.getSubCode())||!strict&&"ACQ.TRADE_NOT_EXIST".equals(response.getSubCode()))
            return new OriginalRefund.Result(OriginalRefund.Status.NOT_FOUND,null);
        if(strict&&"ACQ.TRADE_NOT_EXIST".equals(response.getSubCode()))
            return new OriginalRefund.Result(OriginalRefund.Status.REVIEW,null);
        if(!response.isSuccess())throw new BizException(1610,"支付宝退款结果暂无法核对");
        if(!refund.paymentId().equals(response.getOutTradeNo())||!refund.tradeNo().equals(response.getTradeNo())
                ||!refund.refundId().equals(response.getOutRequestNo()))
            return new OriginalRefund.Result(OriginalRefund.Status.REVIEW,null);
        if("REFUND_SUCCESS".equals(response.getRefundStatus())) {
            if(strict&&fen(response.getTotalAmount())!=refund.originalFen()
                    ||response.getRefundAmount()==null||new BigDecimal(response.getRefundAmount()).movePointRight(2)
                    .compareTo(BigDecimal.valueOf(refund.amountFen()))!=0)
                return new OriginalRefund.Result(OriginalRefund.Status.REVIEW,null);
            return new OriginalRefund.Result(OriginalRefund.Status.SUCCEEDED,refund.refundId());
        }
        return new OriginalRefund.Result(OriginalRefund.Status.PROCESSING,null);
    }

    public OriginalRefund.Result submitRefund(OriginalRefund.Request refund) {
        var model=new com.alipay.api.domain.AlipayTradeRefundModel();
        model.setTradeNo(refund.tradeNo());
        model.setOutRequestNo(refund.refundId());
        model.setRefundAmount(BigDecimal.valueOf(refund.amountFen(),2).toPlainString());
        model.setRefundReason(refund.originalFen()==refund.amountFen()?"原订单退款":"原订单部分退款");
        var req=new com.alipay.api.request.AlipayTradeRefundRequest();
        req.setBizModel(model);
        var response=execute(req);
        if(!response.isSuccess()) throw new BizException(1610,"支付宝退款申请结果暂未确认");
        // A successful acceptance is not used to conclude the case. Verify by the original request number.
        return new OriginalRefund.Result(OriginalRefund.Status.PROCESSING,null);
    }

    private <T extends AlipayResponse> T execute(AlipayRequest<T> request) {
        try {
            return config.isCertificateMode() ? client().certificateExecute(request) : client().execute(request);
        } catch (AlipayApiException ex) {
            throw new BizException(1610, "暂时无法连接支付宝，请稍后重试");
        }
    }

    byte[] downloadTradeBill(LocalDate day) throws IOException {
        if (config.getAppId().isBlank() || config.getSellerId().isBlank() || config.getPrivateKey().isBlank()
                || (config.isCertificateMode()
                    ? config.getAppCertPath().isBlank() || config.getAlipayCertPath().isBlank() || config.getRootCertPath().isBlank()
                    : config.getPublicKey().isBlank()))
            throw ChannelBills.failed(FailureReason.CHANNEL_ACCESS);
        var model = new AlipayDataDataserviceBillDownloadurlQueryModel();
        model.setBillType("trade");
        model.setBillDate(day.toString());
        // Ask for an HTTPS URL even if the merchant's default bill links use HTTP.
        model.setSecure("true");
        var request = new AlipayDataDataserviceBillDownloadurlQueryRequest();
        request.setBizModel(model);
        com.alipay.api.response.AlipayDataDataserviceBillDownloadurlQueryResponse response;
        try { response = execute(request); }
        catch(RuntimeException failure) { throw ChannelBills.failed(FailureReason.CHANNEL_UNAVAILABLE); }
        if (!signedBody(response,"alipay_data_dataservice_bill_downloadurl_query_response"))
            throw ChannelBills.failed(FailureReason.CHANNEL_UNAVAILABLE);
        if (!response.isSuccess()) {
            if ("BILL_NOT_EXIST".equals(response.getSubCode()) || "ACQ.BILL_NOT_EXIST".equals(response.getSubCode()))
                throw ChannelBills.failed(FailureReason.BILL_NOT_READY);
            if ("40006".equals(response.getCode()) || "INSUFFICIENT_ISV_PERMISSIONS".equals(response.getSubCode()))
                throw ChannelBills.failed(FailureReason.CHANNEL_ACCESS);
            throw ChannelBills.failed(FailureReason.CHANNEL_UNAVAILABLE);
        }
        var link=response.getBillDownloadUrl();
        // Some responses still spell the link as HTTP. Try TLS with the same signed host/path/token, never plaintext.
        if(link!=null&&link.startsWith("http://"))link="https://"+link.substring(7);
        var uri = ChannelBills.downloadUri(link, Set.of("dwbillcenter.alipay.com","download.alipay.com"));
        if (!"/downloadBillFile.resource".equalsIgnoreCase(uri.getPath())) throw ChannelBills.invalid();
        var connection = (HttpsURLConnection)uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        try {
            if (connection.getResponseCode() != 200) throw ChannelBills.unavailable();
            try (var body = connection.getInputStream()) { return ChannelBills.read(body); }
        } catch(ChannelBills.BillFailure failure) { throw failure; }
        catch(IOException failure) { throw ChannelBills.unavailable(); }
        finally { connection.disconnect(); }
    }

    private synchronized AlipayClient client() throws AlipayApiException {
        if (client != null) return client;
        var gateway = httpsUrl(config.getGateway());
        var origin = httpsUrl(config.getReturnOrigin());
        httpsUrl(config.getNotifyUrl());
        if (!GATEWAYS.contains(gateway.getHost()) || !"/gateway.do".equals(gateway.getPath())
                || origin.getQuery() != null || !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))
                || config.getAppId().isBlank() || config.getSellerId().isBlank() || config.getPrivateKey().isBlank()) {
            throw new BizException(1610, "支付宝支付通道尚未配置完成");
        }
        var settings = new AlipayConfig();
        settings.setServerUrl(gateway.toString());
        settings.setAppId(config.getAppId());
        settings.setPrivateKey(key(config.getPrivateKey()));
        settings.setCharset(CHARSET);
        settings.setFormat("json");
        settings.setSignType(SIGN_TYPE);
        settings.setConnectTimeout(3000);
        settings.setReadTimeout(5000);
        if (config.isCertificateMode()) {
            if (config.getAppCertPath().isBlank() || config.getAlipayCertPath().isBlank()
                    || config.getRootCertPath().isBlank()) {
                throw new BizException(1610, "支付宝支付证书尚未配置完成");
            }
            settings.setAppCertPath(config.getAppCertPath());
            settings.setAlipayPublicCertPath(config.getAlipayCertPath());
            settings.setRootCertPath(config.getRootCertPath());
        } else {
            if (config.getPublicKey().isBlank()) throw new BizException(1610, "支付宝公钥尚未配置");
            settings.setAlipayPublicKey(key(config.getPublicKey()));
        }
        client = new DefaultAlipayClient(settings);
        return client;
    }

    private static Trade trade(String paymentId, String rawStatus, String tradeNo, String amount, Instant paidAt) {
        if (rawStatus == null) throw new IllegalArgumentException("Missing trade status");
        Status status = switch (rawStatus) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> Status.PAID;
            case "WAIT_BUYER_PAY" -> Status.WAITING;
            case "TRADE_CLOSED" -> Status.CLOSED;
            default -> throw new IllegalArgumentException("Unknown trade status");
        };
        if (status != Status.PAID) return new Trade(paymentId, status, tradeNo, null);
        if (tradeNo == null || tradeNo.isBlank() || amount == null) {
            throw new IllegalArgumentException("Missing settlement data");
        }
        return new Trade(paymentId, status, tradeNo, new BigDecimal(amount).movePointRight(2).intValueExact(),paidAt);
    }

    private static URI httpsUrl(String value) {
        try {
            URI uri = URI.create(value);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getFragment() == null) return uri;
        } catch (IllegalArgumentException ignored) {
            // Configuration errors should not expose secrets or local file paths.
        }
        throw new BizException(1610, "支付宝支付地址尚未配置完成");
    }

    private static String key(String value) {
        return value.replace("\\n", "\n").replaceAll("-----[A-Z ]+-----|\\s+", "");
    }

    private static BizException invalidNotification() {
        return new BizException(1606, "支付宝支付通知未通过校验");
    }
}
