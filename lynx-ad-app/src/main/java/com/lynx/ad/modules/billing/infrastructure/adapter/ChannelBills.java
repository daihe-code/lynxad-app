package com.lynx.ad.modules.billing.infrastructure.adapter;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.modules.billing.application.FinancialReconciliation;
import com.lynx.ad.modules.billing.application.FinancialReconciliation.Kind;
import com.lynx.ad.modules.billing.application.FinancialReconciliation.Line;
import com.lynx.ad.modules.billing.application.FinancialReconciliation.Statement;
import com.lynx.ad.modules.billing.domain.model.PayChannel;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Authenticated pull only. Never feeds a payment callback or a refund command. */
@Component
public class ChannelBills {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final Charset GB18030 = Charset.forName("GB18030");
    private final WechatPaymentAdapter wechat;
    private final AlipayPaymentAdapter alipay;
    private final LynxAdProperties.Payment payment;
    private final boolean completeWechatScope;

    public ChannelBills(WechatPaymentAdapter wechat, AlipayPaymentAdapter alipay, LynxAdProperties props,
                        @Value("${lynx.ad.billing.reconciliation.complete-wechat-scope:false}") boolean completeWechatScope) {
        this.wechat=wechat;this.alipay=alipay;this.payment=props.getPayment();this.completeWechatScope=completeWechatScope;
    }

    public record Download(Statement statement,String sha256) {}
    public enum FailureReason { BILL_NOT_READY, CHANNEL_ACCESS, CHANNEL_UNAVAILABLE, DOWNLOAD_FAILED, INVALID_STATEMENT, CHECK_FAILED }
    public static final class BillFailure extends IOException {
        private final FailureReason reason;
        private BillFailure(FailureReason reason) { super(reason.name()); this.reason=reason; }
        public FailureReason reason() { return reason; }
    }

    public Download load(PayChannel channel, LocalDate day) throws IOException {
        byte[] data = switch (channel) {
            case WECHAT -> wechat.downloadTradeBill(day);
            case ALIPAY -> alipay.downloadTradeBill(day);
            default -> throw invalid();
        };
        var wx = payment.getWechat();
        List<Line> lines;
        try {
            lines = channel == PayChannel.WECHAT
                    ? wechatLines(decode(data, false), wx.getAppId(), wx.getMchId(), day)
                    : alipayLines(decode(zipDetail(data), true));
        } catch(IOException | IllegalArgumentException failure) { throw invalid(); }
        // Ali trade files are not assumed to completely represent our local paid_at interval.
        var statement = new Statement(channel,day,"AUTO_" + channel.name() + "_TRADE_BILL",
                channel == PayChannel.WECHAT && completeWechatScope, List.copyOf(lines));
        return new Download(statement,digest("SHA-256",data));
    }

    private static List<Line> wechatLines(String csv,String app,String mch,LocalDate day) throws IOException {
        var rows = new Rows(csv);
        var header = header(rows,"商户订单号","交易状态");
        header.require("交易时间"); header.require("商户号"); header.require("公众账号ID","应用ID");
        header.require("微信订单号","微信支付订单号"); header.require("订单金额","订单总金额");
        header.require("退款状态"); header.require("微信退款单号"); header.require("商户退款单号");
        header.require("申请退款金额");
        var lines = new ArrayList<Line>();
        int actual = 0;
        for (var row = rows.next(); row != null; row = rows.next()) {
            if (row.getFirst().equals("总交易单数")) {
                var summary = rows.next();
                if (summary == null || summary.size() != row.size()
                        || !Integer.toString(actual).equals(summary.getFirst()) || rows.next() != null) throw invalid();
                return lines;
            }
            if (++actual > FinancialReconciliation.CHANNEL_ROW_LIMIT) throw invalid();
            header.check(row);
            var id = header.get(row,"商户订单号");
            if (!id.matches("[0-9a-f]{32}") || !mch.equals(header.get(row,"商户号"))
                    || !app.equals(header.get(row,"公众账号ID","应用ID"))) continue;
            var trade = header.get(row,"微信订单号","微信支付订单号");
            if (!"CNY".equals(header.get(row,"货币种类"))) throw invalid();
            switch(header.get(row,"交易状态")) {
                case "SUCCESS" -> {
                    if (!header.get(row,"交易时间").startsWith(day + " ")) throw invalid();
                    lines.add(new Line(Kind.CAPTURE,id,trade,null,null,fen(header.get(row,"订单金额","订单总金额"),false)));
                }
                case "REFUND" -> {
                    var refundId = header.get(row,"商户退款单号");
                    var reference = header.get(row,"微信退款单号");
                    var status = header.get(row,"退款状态");
                    if (Set.of("CLOSED","FAIL","FAILED","退款关闭","退款失败").contains(status)) continue;
                    boolean pending = !Set.of("SUCCESS","退款成功").contains(status);
                    if (pending && !Set.of("PROCESSING","CHANGE","ABNORMAL","NOTSURE","退款处理中","转入代发","退款异常").contains(status))
                        throw invalid();
                    lines.add(new Line(Kind.REFUND,id,trade,refundId,reference,
                            fen(header.get(row,"申请退款金额"),false),pending));
                }
                default -> throw invalid();
            }
        }
        throw invalid(); // Missing trailer: never interpret an incomplete file as an empty/complete bill.
    }

    private static List<Line> alipayLines(String csv) throws IOException {
        var rows = new Rows(csv);
        var header = header(rows,"商户订单号","业务类型");
        header.require("支付宝交易号"); header.require("订单金额","交易金额");
        var lines = new ArrayList<Line>();
        int total = 0;
        for (var row=rows.next(); row!=null; row=rows.next()) {
            if (++total > FinancialReconciliation.CHANNEL_ROW_LIMIT) throw invalid();
            header.check(row);
            String id=header.get(row,"商户订单号");
            if(!id.matches("ali_[0-9a-f]{32}"))continue;
            String trade=header.get(row,"支付宝交易号");
            switch(header.get(row,"业务类型").toUpperCase(Locale.ROOT)){
                case "交易","交易收款","TRADE" -> {
                    var status=header.get(row,"交易状态");
                    if (!status.isEmpty() && !Set.of("TRADE_SUCCESS","TRADE_FINISHED","交易成功","交易完成","成功").contains(status))
                        throw invalid(); // Unexpected format/status is not a verified payment.
                    lines.add(new Line(Kind.CAPTURE,id,trade,null,null,fen(header.get(row,"订单金额","交易金额"),false)));
                }
                case "退款","交易退款","REFUND" -> {
                    var status=header.get(row,"退款状态");
                    if (Set.of("REFUND_CLOSED","退款关闭","退款失败").contains(status))continue;
                    boolean pending=!status.isEmpty()&&!Set.of("REFUND_SUCCESS","SUCCESS","退款成功","成功").contains(status);
                    if (pending && !Set.of("REFUND_PROCESSING","PROCESSING","退款中","退款处理中").contains(status))throw invalid();
                    String refund=header.get(row,"商户退款单号","退款请求号","退款批次号/请求号","退款批次号");
                    String amount=header.get(row,"退款金额");
                    if (amount.isEmpty()) {
                        amount=header.get(row,"订单金额","交易金额");
                        if (!amount.startsWith("-")) throw invalid(); // Original gross amount is not evidence of a partial refund.
                    }
                    // The original Alipay refund adapter uses the verified out_request_no as its provider reference.
                    lines.add(new Line(Kind.REFUND,id,trade,refund,refund,fen(amount,true),pending));
                }
                case "转账","收费","充值","提现","跨境结算" -> { /* Not a customer capture or refund. */ }
                default -> throw invalid();
            }
        }
        return lines;
    }

    private static BigDecimal fen(String value, boolean allowNegative) throws IOException {
        if (!value.matches("-?[0-9]{1,12}(?:\\.[0-9]{1,2})?")) throw invalid();
        var amount = new BigDecimal(value).movePointRight(2);
        if (allowNegative) amount=amount.abs();
        if (amount.signum()<=0)throw invalid();
        return amount;
    }

    private static byte[] zipDetail(byte[] data) throws IOException {
        // The expected Alipay artifact is a ZIP containing business details and a separate summary.
        // Read every member with one shared expanded-byte budget, including ignored members.
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data),GB18030)) {
            byte[] detail = null;
            int remaining=MAX_BYTES, entries=0;
            for (var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry()){
                if (++entries>16)throw invalid();
                var bytes=zip.readNBytes(remaining+1);
                if(bytes.length>remaining)throw invalid();
                remaining-=bytes.length;
                var name=entry.getName().toLowerCase(Locale.ROOT);
                if (!entry.isDirectory() && (name.endsWith("业务明细.csv") || name.endsWith("交易明细.csv"))) {
                    if(detail!=null)throw invalid();
                    detail=bytes;
                }
                zip.closeEntry();
            }
            if(detail==null||detail.length==0)throw invalid();
            return detail;
        }
    }

    private static String decode(byte[] bytes, boolean allowLegacy) throws IOException {
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException badUtf8) {
            if (!allowLegacy) throw badUtf8;
            return GB18030.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }

    static URI downloadUri(String url,Set<String> hosts) throws IOException {
        if (url == null || url.isBlank()) throw invalid();
        URI uri;
        try { uri=URI.create(url); } catch(IllegalArgumentException failure) { throw invalid(); }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))
                || uri.getUserInfo()!=null || uri.getFragment()!=null || (uri.getPort()!=-1&&uri.getPort()!=443))
            throw invalid();
        return uri;
    }

    static byte[] read(InputStream input) throws IOException {
        if (input == null) throw unavailable();
        byte[] data=input.readNBytes(MAX_BYTES+1);
        if (data.length==0||data.length>MAX_BYTES)throw invalid();
        return data;
    }

    static String digest(String algorithm,byte[] input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(input)); }
        catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static BillFailure failed(FailureReason reason) { return new BillFailure(reason); }
    static BillFailure invalid() { return failed(FailureReason.INVALID_STATEMENT); }
    static BillFailure unavailable() { return failed(FailureReason.DOWNLOAD_FAILED); }

    private static Header header(Rows rows,String first,String second) throws IOException {
        var raw=rows.next();
        if (raw==null)throw invalid();
        var indexes=new HashMap<String,Integer>();
        for(int i=0;i<raw.size();i++){
            var name=raw.get(i).replace("（元）","").replace("(元)","").replaceAll("\\s+","");
            if(!name.isEmpty()&&indexes.put(name,i)!=null)throw invalid();
        }
        var header=new Header(indexes,raw.size());
        header.require(first);header.require(second);
        return header;
    }

    private record Header(Map<String,Integer> columns,int size){
        void require(String... names) throws IOException {
            for(var name:names)if(columns.containsKey(name))return;
            throw invalid();
        }
        void check(List<String> row) throws IOException { if(row.size()!=size)throw invalid(); }
        String get(List<String> row,String... names){
            for(var name:names){
                var column=columns.get(name);
                if(column!=null&&!row.get(column).isEmpty())return row.get(column);
            }
            return "";
        }
    }

    private static final class Rows {
        private final String csv;
        private int cursor;
        Rows(String csv) { this.csv=csv; if(csv.startsWith("\uFEFF"))cursor=1; }
        List<String> next() throws IOException {
            while(cursor<csv.length()){
                char first=csv.charAt(cursor);
                if(first=='#'){while(cursor<csv.length()&&csv.charAt(cursor++)!='\n'){} continue;}
                if(first=='\r'||first=='\n'){cursor++;continue;}
                var row=new ArrayList<String>();
                do {
                    if(row.size()>=120)throw invalid();
                    var cell=new StringBuilder();
                    if(cursor<csv.length()&&csv.charAt(cursor)=='"'){
                        cursor++;
                        boolean closed=false;
                        while(cursor<csv.length()){
                            char c=csv.charAt(cursor++);
                            if(c=='"'){
                                if(cursor>=csv.length()||csv.charAt(cursor)!='"'){closed=true;break;}
                                cursor++;
                            }
                            cell.append(c);
                            if(cell.length()>16384)throw invalid();
                        }
                        if(!closed)throw invalid();
                        while(cursor<csv.length()&&(csv.charAt(cursor)==' '||csv.charAt(cursor)=='\t'))cursor++;
                    }else{
                        while(cursor<csv.length()&&",\n\r".indexOf(csv.charAt(cursor))<0){
                            cell.append(csv.charAt(cursor++));
                            if(cell.length()>16384)throw invalid();
                        }
                    }
                    String value=cell.toString().strip();
                    row.add(value.startsWith("\u0060")?value.substring(1).strip():value);
                    if(cursor==csv.length())return row;
                    char end=csv.charAt(cursor++);
                    if(end=='\n'||end=='\r')return row;
                    if(end!=',')throw invalid();
                }while(true);
            }
            return null;
        }
    }
}
