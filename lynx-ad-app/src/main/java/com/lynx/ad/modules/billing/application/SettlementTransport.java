package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Private billing bridge. No public unauthenticated callbacks, redirects, or automatic command retries. */
final class SettlementTransport {
    private final ObjectMapper mapper;
    private final String base, merchant, key;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    SettlementTransport(ObjectMapper mapper,String base,String merchant,String key) {
        this.mapper=mapper;
        this.base=base.replaceAll("/+$","");
        this.merchant=merchant;
        this.key=key;
    }
    boolean ready() {
        try {
            var uri=URI.create(base);
            return "https".equals(uri.getScheme()) && uri.getHost()!=null && uri.getUserInfo()==null
                    && uri.getQuery()==null && uri.getFragment()==null && merchant.matches("[A-Za-z0-9_-]{1,80}")
                    && key.strip().length()>=32;
        } catch (IllegalArgumentException ignored) { return false; }
    }
    private byte[] mac(String prefix,byte[] data) throws Exception {
        var mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        mac.update(prefix.getBytes(StandardCharsets.UTF_8));
        return mac.doFinal(data);
    }
    JsonNode post(String path,Object payload) {
        if (!ready()) throw new IllegalStateException("Billing bridge disabled");
        try {
            String nonce=UUID.randomUUID().toString();
            String time=Long.toString(java.time.Instant.now().getEpochSecond());
            String scope=merchant+"\n"+path+"\n"+time+"\n"+nonce+"\n";
            var body=mapper.writeValueAsBytes(payload);
            var req=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(12))
                    .header("Content-Type","application/json").header("X-Merchant",merchant)
                    .header("X-Timestamp",time).header("X-Nonce",nonce)
                    .header("X-Signature",HexFormat.of().formatHex(mac("request\n"+scope,body)))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var res=http.send(req,HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode()!=200 || !res.headers().firstValue("Content-Type").orElse("").split(";")[0].trim().equalsIgnoreCase("application/json")
                    || res.body().length>262144 || !MessageDigest.isEqual(mac("response\n"+scope,res.body()),
                    HexFormat.of().parseHex(res.headers().firstValue("X-Signature").orElse(""))))
                throw new IllegalStateException();
            return mapper.readTree(res.body());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("Billing receipt unavailable");
        }
    }
}
