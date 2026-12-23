package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Quotes are server-owned. Prices are amounts per million tokens in the currency of the locked FX rate. */
@Component
public class SupplierTariff {
    record Text(String version,String provider,String model,String fxVersion,BigDecimal cnyPerUnit,
                BigDecimal input,BigDecimal output,BigDecimal cached,int cap) {}
    record Line(String requestId,String component,long quantity,BigDecimal cnyPerUnit) {}
    private final Text text;
    private final WorkspacePricing pricing;
    public SupplierTariff(ObjectMapper json,WorkspacePricing pricing,@Value("${RECOMMENDATION_TARIFF:}") String config) {
        this.pricing=pricing;
        if(config.isBlank()){text=null;return;}
        try {
            text=json.readValue(config,Text.class);
            if(List.of(text.version,text.provider,text.model,text.fxVersion).stream().anyMatch(s->s.isBlank()||s.length()>80)
                    || text.cap<=0 || text.cnyPerUnit.signum()<=0 || text.input.signum()<0
                    || text.output.signum()<0 || text.cached.signum()<0) throw new IllegalArgumentException();
        } catch(Exception invalid){throw new IllegalArgumentException("Invalid recommendation tariff");}
    }
    Text text(){return text;}
    private static String version(String contract,Object tariff){
        try {
            // A grant for prepaid execution cannot authorize debt. Require fresh workflow consent.
            byte[] data=("postpaid-debt-v1:"+contract+":"+tariff).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    String textVersion(){return !pricing.isEnabled()||text==null?"":version("cny-004-v4.1",text);}
    String mediaVersion(){return pricing.isEnabled()?version(WorkspacePricing.RATE_VERSION,new TreeMap<>(pricing.getGenerationPoints())):"";}

    // One line per delivered component, including combined prices. Never add child components to a package.
    static long points(Collection<Line> lines,long cap) {
        Map<List<String>,Line> unique=new HashMap<>();
        for (var line:lines) {
            if (line.quantity<0 || line.cnyPerUnit.signum()<0 || line.requestId.isBlank() || line.component.isBlank())
                throw new IllegalArgumentException();
            var previous=unique.putIfAbsent(List.of(line.requestId,line.component),line);
            if(previous!=null && !previous.equals(line)) throw new IllegalArgumentException("Conflicting receipt");
        }
        BigDecimal total=unique.values().stream().map(l->l.cnyPerUnit.multiply(BigDecimal.valueOf(l.quantity)))
                .reduce(BigDecimal.ZERO,BigDecimal::add);
        return WorkspacePricing.costPoints(total.min(BigDecimal.valueOf(cap).multiply(new BigDecimal("0.004"))));
    }
    private static long count(JsonNode n) {
        if(!n.isIntegralNumber() || !n.canConvertToLong() || n.longValue()<0)throw new IllegalArgumentException();
        return n.longValue();
    }
    static List<Line> components(Text t,JsonNode usage) {
        String id=usage.path("requestId").textValue();
        if(!t.provider.equals(usage.path("provider").textValue()) || !t.model.equals(usage.path("model").textValue())
                || id==null || !id.matches("[A-Za-z0-9_.:-]{1,160}")) throw new IllegalArgumentException();
        long prompt=count(usage.path("inputTokens")),output=count(usage.path("outputTokens"));
        long cached=usage.path("cachedTokens").isNull() && t.input.compareTo(t.cached)==0 ? 0 : count(usage.path("cachedTokens"));
        if (cached>prompt) throw new IllegalArgumentException();
        var rate=t.cnyPerUnit.movePointLeft(6);
        return List.of(new Line(id,"input",prompt-cached,t.input.multiply(rate)),
                new Line(id,"cached",cached,t.cached.multiply(rate)),new Line(id,"output",output,t.output.multiply(rate)));
    }
}
