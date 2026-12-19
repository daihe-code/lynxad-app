package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.BillingOrder;
import com.lynx.ad.modules.billing.domain.model.OrderType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class CheckoutRules {
    public record Published(String version,String digest,String service,String refund,String points){}
    private final JdbcTemplate db;
    private final Published published;
    public CheckoutRules(JdbcTemplate db,@Value("${lynx.ad.billing.service-terms:}") String service,
                         @Value("${lynx.ad.billing.refund-terms:}") String refund,
                         @Value("${lynx.ad.billing.point-terms:}") String points,
                         @Value("${lynx.ad.billing.v41-rules-digest:}") String approved){
        this.db=db;
        String digest=PurchaseOffers.digest(String.join("\n",ContractCatalog.TERMS_VERSION,service,refund,points));
        published=!service.isBlank()&&!refund.isBlank()&&!points.isBlank()&&digest.equals(approved)
                ?new Published(ContractCatalog.TERMS_VERSION,digest,service,refund,points)
                :new Published(ContractCatalog.TERMS_VERSION,null,null,null,null);
    }
    public Published published(){return published;}
    String snapshot(BillingOrder order){
        if(order.type()==OrderType.POINT_RECHARGE){
            return db.query("""
                    SELECT sku,points,validity_months FROM workspace_point_order
                    WHERE tenant_id=? AND order_id=? AND terms_version=?
                    """,(r,i)->r.getString(1)+":"+r.getLong(2)+":"+r.getInt(3),
                    order.tenantId().value(),order.id(),ContractCatalog.TERMS_VERSION).stream().findFirst().orElse(null);
        }
        if(!order.planCode().contractSku())return null;
        return db.query("""
                SELECT sku_json,term,action,bonus_points,source_fingerprint FROM billing_contract_quote
                WHERE tenant_id=? AND id=? AND buyer_id IS NOT NULL
                """,(r,i)->String.join(":",r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5)),
                order.tenantId().value(),order.id()).stream().findFirst().orElse(null);
    }
    public record Evidence(String version,String rules,String quote){}
    Evidence evidence(BillingOrder order,String accepted){
        var snapshot=snapshot(order);
        if(snapshot==null){
            if(!PaymentCommandService.CASHIER_AGREEMENT.equals(accepted))throw new BizException(400,"请核对原订单协议");
            return new Evidence(accepted,null,null);
        }
        if(published.digest==null)throw new BizException(409,"新版付费协议尚未发布，暂不可付款");
        if(!(published.version+":"+published.digest).equals(accepted))throw new BizException(409,"适用规则已更新，请重新确认");
        String quote=PurchaseOffers.digest(order.tenantId().value()+":"+order.id()+":"+order.payableFen()+":"+snapshot);
        return new Evidence(published.version,published.digest,quote);
    }
}
