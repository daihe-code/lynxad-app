package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.admin.application.AdminAuthService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Read-only worksheet: never creates a payable quote, termination, or refund. */
@Service
public class AnnualContractBreakdown {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AdminAuthService auth;
    public AnnualContractBreakdown(JdbcTemplate jdbc,ObjectMapper json,AdminAuthService auth){this.jdbc=jdbc;this.json=json;this.auth=auth;}

    public record Line(String orderId,String paymentId,String channel,String sku,Instant paidAt,Instant startsAt,
                       int paidFen,long serviceFen,int estimatedUnperformedFen) {}
    public record Breakdown(String contractId,Instant cutoffAt,List<Line> lines,Integer estimatedUnperformedFen,String reason) {}
    private record Contract(String id,String tenant,String sku,int annualBps,int anchor,Instant start,Instant end,String status,long version,int total) {}
    private record Charge(String order,String tenant,String team,String action,String source,String sku,int amount,int payable,String orderStatus,
                          Instant created,Instant start,Instant end) {}
    private record Payment(String id,String channel,Instant paid) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Breakdown inspect(UUID selected){
        auth.require();
        var input=jdbc.query("SELECT id,term,action,source_fingerprint FROM billing_contract_quote WHERE id=?",
                (r,i)->new String[]{r.getString(1),r.getString(2),r.getString(3),r.getString(4)},selected.toString()).stream()
                .findFirst().orElse(null);
        if(input==null||!"YEAR".equals(input[1]))return unavailable(null,"只能核对有原始合同快照的年付订单");
        String id=input[0];
        if("UPGRADE".equals(input[2])){
            var source=input[3].split(":",-1);
            if(source.length!=3||!"contract".equals(source[0]))return unavailable(null,"未确认升级款对应的原合同");
            id=source[1];
        }
        var c=jdbc.query("""
                SELECT id,tenant_id,sku_json,annual_bps,anchor_day,starts_at,ends_at,status,version,paid_fen
                FROM billing_contract WHERE id=? AND term='YEAR'
                """,(r,i)->new Contract(r.getString(1),r.getString(2),r.getString(3),r.getInt(4),r.getInt(5),
                time(r,6),time(r,7),r.getString(8),r.getLong(9),r.getInt(10)),id).stream().findFirst().orElse(null);
        var now=Instant.now();
        if(c==null||c.start==null||c.end==null||c.anchor<1||c.anchor>31||c.annualBps<=0||c.annualBps>10_000
                ||!"ACTIVE".equals(c.status)||now.isBefore(c.start)||!now.isBefore(c.end)
                ||!c.end.equals(ContractCatalog.monthBoundary(c.start,c.anchor,12)))
            return unavailable(id,"原合同不在可核实的年付服务期内");
        int started=ContractCatalog.monthIndex(c.start,c.anchor,12,now)+1;
        var cutoff=ContractCatalog.monthBoundary(c.start,c.anchor,started);
        var base=charges("q.id=?",id);
        var upgrades=charges("q.tenant_id=? AND q.action='UPGRADE' AND q.source_fingerprint LIKE ?",c.tenant,"contract:"+id+":%");
        if(base.size()!=1||c.version!=upgrades.size()+1L
                ||!selected.toString().equals(id)&&upgrades.stream().noneMatch(u->selected.toString().equals(u.order)))
            return unavailable(id,"历史升级链或合同版本不完整，不能估算");
        var original=base.getFirst();
        var old=sku(original.sku);
        var originalPayment=payment(original);
        if(!Set.of("START","NEXT").contains(original.action)||!c.tenant.equals(Objects.requireNonNullElse(original.team,original.tenant))
                ||old==null||old.yearFen()!=original.amount||originalPayment==null||originalPayment.paid.isAfter(now))
            return unavailable(id,"原始年费、服务归属或支付凭证未核实");
        var lines=new ArrayList<Line>();
        lines.add(line(original,originalPayment,old,c.start,(long)started*ContractCatalog.annualUnit(old)));
        var bySource=new HashMap<String,Charge>();
        for(var u:upgrades)if(bySource.put(u.source,u)!=null)return unavailable(id,"同一合同版本存在多笔升级记录");
        long total=original.amount;
        for(int version=1;version<c.version;version++){
            var next=bySource.get("contract:"+id+":"+version);
            if(next==null||next.start==null||next.end==null||next.created==null||next.created.isBefore(c.start)||!next.created.isBefore(c.end))
                return unavailable(id,"升级记录缺少原服务月或时间");
            int month=ContractCatalog.monthIndex(c.start,c.anchor,12,next.created);
            var start=ContractCatalog.monthBoundary(c.start,c.anchor,month);
            var end=ContractCatalog.monthBoundary(c.start,c.anchor,month+1);
            var newer=sku(next.sku);
            var paid=payment(next);
            if(newer==null||!ContractCatalog.canUpgrade(old,newer)||paid==null||paid.paid.isBefore(next.created)
                    ||!paid.paid.isBefore(end)||paid.paid.isAfter(now)||!start.equals(next.start)||!end.equals(next.end))
                return unavailable(id,"升级档位、实收或服务月口径无法核实");
            ContractCatalog.Upgrade locked;
            try{locked=ContractCatalog.upgrade(old,newer,ContractCatalog.Term.YEAR,c.annualBps,start,end,next.created,11-month);}
            catch(BizException|ArithmeticException malformed){return unavailable(id,"历史补差无法按原方案复算");}
            if(locked.amountFen()!=next.amount)return unavailable(id,"复算补差与原单实收不一致");
            long duration=Duration.between(start,end).getSeconds();
            long occupied=Duration.between(next.created,end).getSeconds()+Math.max(0,started-month-1)*duration;
            long used=BigDecimal.valueOf(newer.monthFen()-old.monthFen()).multiply(BigDecimal.valueOf(occupied))
                    .divide(BigDecimal.valueOf(duration),0,RoundingMode.CEILING).longValueExact();
            if(ContractCatalog.VERSION.equals(newer.version())) {
                long future=(long)(12-started)*(ContractCatalog.annualUnit(newer)-ContractCatalog.annualUnit(old));
                used=next.amount-future;
                if(used<0||used>next.amount)return unavailable(id,"实付分摊与历史补款不一致");
            }
            lines.add(line(next,paid,newer,next.created,used));
            total+=next.amount;
            old=newer;
        }
        if(total!=c.total||!Objects.equals(old,sku(c.sku)))return unavailable(id,"原始收款合计或最终权益与当前合同不一致");
        // This local estimate intentionally cannot be used to execute a refund.
        return new Breakdown(id,cutoff,List.copyOf(lines),lines.stream().mapToInt(Line::estimatedUnperformedFen).sum(),null);
    }

    private List<Charge> charges(String where,Object... args){
        return jdbc.query("""
                SELECT q.id,q.tenant_id,q.fulfilled_team_id,q.action,q.source_fingerprint,q.sku_json,q.amount_fen,o.payable_fen,
                    o.status,q.created_at,q.coverage_start,q.coverage_end
                FROM billing_contract_quote q JOIN billing_order o ON o.id=q.id AND o.tenant_id=q.tenant_id
                WHERE q.term='YEAR' AND q.status='FULFILLED' AND
                """+where,(r,i)->new Charge(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                r.getString(6),r.getInt(7),r.getInt(8),r.getString(9),time(r,10),time(r,11),time(r,12)),args);
    }
    private Payment payment(Charge x){
        if(x.amount<=0||x.amount!=x.payable||!"PAID".equals(x.orderStatus))return null;
        var rows=jdbc.query("""
                SELECT p.id,p.channel,r.paid_at FROM billing_payment_receipt r JOIN billing_payment p
                  ON p.id=r.payment_id AND p.tenant_id=r.tenant_id AND p.order_id=r.order_id
                WHERE r.tenant_id=? AND r.order_id=? AND r.primary_order_id=r.order_id AND r.amount_fen=?
                  AND p.amount_fen=r.amount_fen AND p.status='SUCCEEDED' AND p.channel=r.channel
                  AND r.trade_no=p.channel_trade_no AND r.paid_at IS NOT NULL AND r.status IN ('RECORDED','FULFILLED')
                  AND r.refund_id IS NULL AND r.refunded_at IS NULL
                  AND NOT EXISTS(SELECT 1 FROM billing_approved_refund f WHERE f.tenant_id=r.tenant_id AND f.payment_id=r.payment_id)
                """,(r,i)->new Payment(r.getString(1),r.getString(2),time(r,3)),x.tenant,x.order,x.amount);
        return rows.size()==1?rows.getFirst():null;
    }
    private ContractCatalog.Sku sku(String value){
        try{
            var sku=json.readValue(value,ContractCatalog.Sku.class);
            return sku!=null&&sku.code()!=null&&sku.series()!=null&&sku.monthFen()>0?sku:null;
        }
        catch(java.io.IOException|IllegalArgumentException invalid){return null;}
    }
    private static Line line(Charge x,Payment p,ContractCatalog.Sku sku,Instant start,long used){
        return new Line(x.order,p.id,p.channel,sku.code().name(),p.paid,start,x.amount,used,(int)Math.max(0,x.amount-used));
    }
    private static Breakdown unavailable(String id,String reason){return new Breakdown(id,null,List.of(),null,reason);}
    private static Instant time(ResultSet r,int col)throws SQLException{var value=r.getTimestamp(col);return value==null?null:value.toInstant();}
}
