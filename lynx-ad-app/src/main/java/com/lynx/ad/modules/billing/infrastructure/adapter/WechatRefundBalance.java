package com.lynx.ad.modules.billing.infrastructure.adapter;

import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.exception.BizException;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** V3 verifies the capture; the separately signed V2 order-level query enumerates all refunds. */
@Component
public class WechatRefundBalance {
    static final URI ENDPOINT=URI.create("https://api.mch.weixin.qq.com/pay/refundquery");
    private static final int PAGE=10, MAX_REFUNDS=50, MAX_XML=128*1024;
    private final LynxAdProperties properties;
    private final WechatPaymentAdapter payments;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WechatRefundBalance(LynxAdProperties properties,WechatPaymentAdapter payments) {
        this.properties=properties;this.payments=payments;
    }

    public boolean configured() {
        var payment=properties.getPayment();
        var wx=payment.getWechat();
        return payment.isLive()&&payment.isLiveConfigured()&&!wx.getSerialNo().isBlank()
                &&wx.getApiV2Key()!=null&&wx.getApiV2Key().matches("[A-Za-z0-9]{32}");
    }

    public int remaining(String paymentId,String trade,int total) {
        if(!configured()||!safeId(paymentId)||!safeId(trade)||total<=0)throw unavailable();
        var original=payments.queryPayment(paymentId);
        if(original.state()!=WechatPaymentAdapter.TradeState.PAID||!trade.equals(original.trade())
                ||original.fen()==null||original.fen()!=total||original.payerFen()==null||original.payerFen()!=total)
            throw unavailable();
        var wx=properties.getPayment().getWechat();
        return readPages(wx.getAppId(),wx.getMchId(),wx.getApiV2Key(),paymentId,trade,total,this::remotePage);
    }

    static int readPages(String app,String merchant,String key,String payment,String trade,int original,
                         Function<Map<String,String>,Map<String,String>> remote) {
        var seen=new HashSet<String>();
        long committed=0;
        int expected=-1;
        for(int offset=0;offset<MAX_REFUNDS;) {
            var request=new TreeMap<String,String>(Map.of("appid",app,"mch_id",merchant,"transaction_id",trade,
                    "offset",Integer.toString(offset),"nonce_str",UUID.randomUUID().toString().replace("-",""),"sign_type","HMAC-SHA256"));
            request.put("sign",sign(request,key));
            var r=remote.apply(request);
            if(r==null||!"SUCCESS".equals(r.get("return_code"))||!app.equals(r.get("appid"))||!merchant.equals(r.get("mch_id"))
                    ||!authentic(r,key))throw unavailable();
            if(!"SUCCESS".equals(r.get("result_code"))) {
                // Only signed, definitive absence, and only after V3 authenticated this exact paid trade.
                if(offset==0&&"FAIL".equals(r.get("result_code"))&&"REFUNDNOTEXIST".equals(r.get("err_code"))
                        &&(r.get("transaction_id")==null||trade.equals(r.get("transaction_id")))
                        &&(r.get("out_trade_no")==null||payment.equals(r.get("out_trade_no"))))return original;
                throw unavailable();
            }
            if(!trade.equals(r.get("transaction_id"))||!payment.equals(r.get("out_trade_no"))
                    ||number(r.get("total_fee"))!=original||number(r.get("cash_fee"))!=original
                    ||!"CNY".equals(r.getOrDefault("fee_type","CNY"))
                    ||(r.containsKey("settlement_total_fee")&&number(r.get("settlement_total_fee"))!=original))throw unavailable();
            int listed=number(r.get("total_refund_count")), size=number(r.get("refund_count"));
            if(listed>MAX_REFUNDS||(expected!=-1&&listed!=expected)||size!=Math.min(PAGE,listed-offset)||size<0)
                throw unavailable();
            expected=listed;
            // Don't accept hidden or ambiguous extra rows outside the provider's claimed page size.
            for(String name:r.keySet())if(name.startsWith("out_refund_no_")&&number(name.substring("out_refund_no_".length()))>=size)
                throw unavailable();
            for(int i=0;i<size;i++) {
                var id=r.get("out_refund_no_"+i);
                if(!safeId(id)||!seen.add(id))throw unavailable();
                int amount=number(r.get("refund_fee_"+i));
                if(amount<=0||amount>original)throw unavailable();
                switch(r.getOrDefault("refund_status_"+i,"")) {
                    case "SUCCESS","PROCESSING" -> committed+=amount;
                    case "REFUNDCLOSE" -> { /* confirmed closed, no debit */ }
                    default -> throw unavailable(); // abnormal, missing or unknown state
                }
            }
            if(committed>original)throw unavailable();
            offset+=size;
            if(offset==expected)return original-(int)committed;
            if(size==0)throw unavailable();
        }
        throw unavailable();
    }

    private Map<String,String> remotePage(Map<String,String> fields) {
        try {
            var body=new StringBuilder("<xml>");
            fields.forEach((k,v)->body.append('<').append(k).append('>').append(xml(v)).append("</").append(k).append('>'));
            var req=HttpRequest.newBuilder(ENDPOINT).timeout(Duration.ofSeconds(6)).header("Content-Type","text/xml; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body.append("</xml>").toString())).build();
            var answer=http.send(req,HttpResponse.BodyHandlers.ofByteArray());
            if(answer.statusCode()!=200)throw unavailable();
            return parse(answer.body());
        } catch(InterruptedException e) { Thread.currentThread().interrupt();throw unavailable(); }
        catch(java.io.IOException e) { throw unavailable(); }
    }

    static Map<String,String> parse(byte[] xml) {
        if(xml.length==0||xml.length>MAX_XML)throw unavailable();
        try {
            var f=DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            f.setExpandEntityReferences(false);
            var root=f.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getDocumentElement();
            if(!"xml".equals(root.getTagName())||root.hasAttributes())throw unavailable();
            var fields=new TreeMap<String,String>();
            for(Node n=root.getFirstChild();n!=null;n=n.getNextSibling()) {
                if(!(n instanceof Element entry)) {
                    if(n.getNodeType()!=Node.TEXT_NODE||!n.getTextContent().isBlank())throw unavailable();
                    continue;
                }
                if(entry.hasAttributes()||entry.getElementsByTagName("*").getLength()!=0
                        ||fields.putIfAbsent(entry.getTagName(),entry.getTextContent())!=null)throw unavailable();
            }
            return fields;
        } catch(javax.xml.parsers.ParserConfigurationException|org.xml.sax.SAXException|java.io.IOException e) { throw unavailable(); }
    }
    static String sign(Map<String,String> fields,String key) {
        try {
            var b=new StringBuilder();
            new TreeMap<>(fields).forEach((k,v)->{ if(!"sign".equals(k)&&v!=null&&!v.isEmpty())b.append(k).append('=').append(v).append('&'); });
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().withUpperCase().formatHex(mac.doFinal(b.append("key=").append(key).toString().getBytes(StandardCharsets.UTF_8)));
        } catch(GeneralSecurityException e) { throw unavailable(); }
    }
    private static boolean authentic(Map<String,String> page,String key) {
        var signature=page.get("sign");
        return signature!=null&&signature.matches("[A-Fa-f0-9]{64}")
                &&MessageDigest.isEqual(HexFormat.of().parseHex(signature),HexFormat.of().parseHex(sign(page,key)));
    }
    private static int number(String value) {
        try { if(value!=null&&value.matches("[0-9]{1,10}"))return Integer.parseInt(value); }
        catch(NumberFormatException ignored) { }
        throw unavailable();
    }
    private static String xml(String s) { return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;"); }
    private static boolean safeId(String v) { return v!=null&&v.matches("[A-Za-z0-9_.*|@-]{1,64}"); }
    private static BizException unavailable() { return new BizException(1610,"微信渠道退款清单无法独立核对"); }
}
