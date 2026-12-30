package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.BillingOrder;
import com.lynx.ad.modules.billing.domain.model.OrderType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class CheckoutRules {
    public record Published(String version,String digest,String service,String refund,String points){}
    private record Snapshot(String value, String version){}
    private final JdbcTemplate db;
    private final Published published;
    private final Published v43Personal;
    private final Published v42Personal;
    private final Published previous;
    private final Published personal;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    public CheckoutRules(JdbcTemplate db, Environment config){
        this.db=db;
        // v4.4 uses the same two texts as v4.3, without the separate points document.
        published=load(config, ContractCatalog.TERMS_VERSION, "personal-", "personal-rules-digest", false);
        v43Personal=load(config, ContractCatalog.V43_PERSONAL_TERMS, "personal-", "v43-personal-rules-digest", true);
        v42Personal=load(config, ContractCatalog.V42_PERSONAL_TERMS, "v42-personal-", "v42-personal-rules-digest", true);
        previous=load(config, ContractCatalog.PREVIOUS_TERMS_VERSION, "", "v41-rules-digest", true);
        personal=load(config, ContractCatalog.PERSONAL_TERMS, "legacy-personal-", "legacy-personal-rules-digest", true);
    }

    private static Published load(Environment config,String version,String prefix,String digestKey,boolean separatePoints){
        String root="lynx.ad.billing.";
        String service=config.getProperty(root+prefix+"service-terms","");
        String refund=config.getProperty(root+prefix+"refund-terms","");
        String points=separatePoints ? config.getProperty(root+prefix+"point-terms","") : null;
        String body=String.join("\n",version,service,refund);
        String digest=PurchaseOffers.digest(separatePoints ? body+"\n"+points : body);
        return !service.isBlank()&&!refund.isBlank()&&(!separatePoints||!points.isBlank())&&digest.equals(config.getProperty(root+digestKey))
                ?new Published(version,digest,service,refund,points)
                :new Published(version,null,null,null,null);
    }

    public Published published(){return published;}

    private static String contractVersion(String sku){
        try {
            return JSON.readTree(sku).path("termsVersion").asText();
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException malformed){
            throw new BizException(409,"订单协议版本无法确认，请联系客服");
        }
    }

    private Published applicable(Snapshot snapshot){
        if(snapshot==null)return new Published(PaymentCommandService.CASHIER_AGREEMENT,null,null,null,null);
        if(published.version.equals(snapshot.version))return published;
        if(v43Personal.version.equals(snapshot.version))return v43Personal;
        if(v42Personal.version.equals(snapshot.version))return v42Personal;
        if(personal.version.equals(snapshot.version))return personal;
        if(previous.version.equals(snapshot.version))return previous;
        throw new BizException(409,"订单协议版本无法确认，请联系客服");
    }

    Published forOrder(BillingOrder order){return applicable(snapshot(order));}
    boolean requiresAgreement(BillingOrder order){return snapshot(order)!=null;}
    private Snapshot snapshot(BillingOrder order){
        if(order.type()==OrderType.POINT_RECHARGE){
            return db.query("""
                    SELECT sku,points,validity_months,terms_version FROM workspace_point_order
                    WHERE tenant_id=? AND order_id=? AND terms_version IS NOT NULL
                    """,(r,i)->new Snapshot(r.getString(1)+":"+r.getLong(2)+":"+r.getInt(3),r.getString(4)),
                    order.tenantId().value(),order.id()).stream().findFirst().orElse(null);
        }
        if(!order.planCode().contractSku())return null;
        return db.query("""
                SELECT sku_json,term,action,bonus_points,source_fingerprint FROM billing_contract_quote
                WHERE tenant_id=? AND id=? AND buyer_id IS NOT NULL
                """,(r,i)->{
                    String value=String.join(":",r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5));
                    if("SWITCH".equals(r.getString(3)))value+=":"+db.queryForObject("""
                            SELECT s.conversion_json,q.retention_json FROM billing_plan_switch s
                            JOIN billing_contract_quote q ON s.quote_id=q.id AND s.tenant_id=q.tenant_id
                            WHERE s.tenant_id=? AND s.quote_id=?
                            """,(row,n)->row.getString(1)+":"+row.getString(2),order.tenantId().value(),order.id());
                    return new Snapshot(value,contractVersion(r.getString(1)));
                },
                order.tenantId().value(),order.id()).stream().findFirst().orElse(null);
    }
    public record Evidence(String version,String rules,String quote){}
    Evidence evidence(BillingOrder order,String accepted){
        var snapshot=snapshot(order);
        if(snapshot==null){
            if(!PaymentCommandService.CASHIER_AGREEMENT.equals(accepted))throw new BizException(400,"请核对原订单协议");
            return new Evidence(accepted,null,null);
        }
        var terms=applicable(snapshot);
        if(terms.digest==null)throw new BizException(409,"新版付费协议尚未发布，暂不可付款");
        if(!(terms.version+":"+terms.digest).equals(accepted))throw new BizException(409,"适用规则已更新，请重新确认");
        String quote=PurchaseOffers.digest(order.tenantId().value()+":"+order.id()+":"+order.payableFen()+":"+snapshot.value);
        return new Evidence(terms.version,terms.digest,quote);
    }
}
