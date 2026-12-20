package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class RecommendationMeter {
    private final WorkflowBudgets budgets;
    private final SupplierTariff prices;
    private final PointWalletService wallet;
    private final GenerationCharges charges;
    private final AccountBindingRegistry bindings;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public RecommendationMeter(WorkflowBudgets budgets,SupplierTariff prices,PointWalletService wallet,GenerationCharges charges,
            AccountBindingRegistry bindings,JdbcTemplate db,ObjectMapper json) {
        this.budgets=budgets;this.prices=prices;this.wallet=wallet;this.charges=charges;
        this.bindings=bindings;this.db=db;this.json=json;
    }
    public record Route(String task,String provider,String model) {}
    private String encode(Object value) {
        try {return json.writeValueAsString(value);}
        catch(Exception e){throw new IllegalStateException("Invalid usage format");}
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Route begin(String tenant,String account) {
        String actor=TenantContext.userId().value();
        var tariff=prices.text();
        if(tariff==null) throw new BizException(1903,"智能推荐计量尚未配置");
        var available=charges.requirePlanningAccess(tenant,account,actor);
        var scope=bindings.executionScope(tenant,account,actor);
        String task="recommendation:"+UUID.randomUUID();
        var cap=BigDecimal.valueOf(tariff.cap()).min(available.setScale(0,java.math.RoundingMode.CEILING));
        var amount=budgets.attach(tenant,task,WorkflowBudgets.Flow.RECOMMENDATION,cap);
        wallet.registerDelivery(tenant,task,account,actor,amount,null);
        var quote=new GenerationCharges.Quote(scope,Map.of("recommendation",1),Map.of("recommendation",amount),prices.textVersion());
        db.update("""
                INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json,report_submitted_at,report_types)
                VALUES(?,?,?,CURRENT_TIMESTAMP,'recommendation')
                """,tenant,task,encode(quote));
        db.update("""
                INSERT INTO point_supplier_usage(tenant_id,task_key,tariff_json,status,updated_at)
                VALUES(?,?,?,'HELD',CURRENT_TIMESTAMP)
                """,tenant,task,encode(tariff));
        return new Route(task,tariff.provider(),tariff.model());
    }

    @Transactional
    public void finish(String tenant,Route route,JsonNode meter,boolean delivered) {
        var r=wallet.lockWalletAndReservation(tenant,route.task).orElseThrow();
        if(!"HELD".equals(r.status()))return;
        if(!delivered) {
            wallet.release(tenant,route.task);
            mark(tenant,route.task,"UNDELIVERED",null,null);
            return;
        }
        List<SupplierTariff.Line> lines;
        SupplierTariff.Text t;
        String key;
        try {
            if(meter==null || !route.task.equals(meter.path("task").textValue())) throw new IllegalArgumentException();
            t=json.readValue(db.queryForObject("SELECT tariff_json FROM point_supplier_usage WHERE tenant_id=? AND task_key=?",
                    String.class,tenant,route.task),SupplierTariff.Text.class);
            lines=SupplierTariff.components(t,meter.path("usage"));
            key=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (t.provider()+"\n"+lines.get(0).requestId()).getBytes(StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException|java.io.IOException|java.security.NoSuchAlgorithmException invalid) {
            mark(tenant,route.task,"REVIEW",null,null);
            return;
        }
        if(db.queryForObject("SELECT COUNT(*) FROM point_supplier_usage WHERE provider_request=?",Integer.class,key)>0) {
            wallet.release(tenant,route.task);
            mark(tenant,route.task,"DUPLICATE",null,null);
            return;
        }
        long points=SupplierTariff.points(lines,Math.min(t.cap(),r.amount().longValueExact()));
        var result=wallet.settleRecommendation(tenant,route.task,BigDecimal.valueOf(points));
        boolean settled="SETTLED".equals(result.status());
        mark(tenant,route.task,settled?"SETTLED":"LATE",key,encode(lines));
        if(settled) {
            String charged=result.settled().stripTrailingZeros().toPlainString();
            db.update("UPDATE workspace_generation_charge SET settlement_json=? WHERE tenant_id=? AND task_key=?",
                    encode(List.of(new GenerationCharges.SettledItem("recommendation",1,charged,charged))),tenant,route.task);
        }
    }
    private void mark(String tenant,String task,String status,String key,String receipt) {
        db.update("""
                UPDATE point_supplier_usage SET status=?,provider_request=?,receipt_json=?,updated_at=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND task_key=?
                """,status,key,receipt,tenant,task);
    }
}
