package com.lynx.ad.modules.billing.application;

import static java.math.BigDecimal.ZERO;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.lynx.ad.common.exception.BizException;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Reports actual lot and allocation records. Never initializes, sweeps or updates the wallet. */
@Service
public class PointBatchQuery {
    public enum Source { SUBSCRIPTION, RECHARGE, LEGACY, SWITCH_TAIL, CARRY }
    private static Source source(ResultSet row) throws SQLException {
        var key=row.getString("source_key");
        if(key.startsWith("contract-tail:"))return Source.SWITCH_TAIL;
        if(key.startsWith("contract-month:")&&key.contains(":carry:"))return Source.CARRY;
        return Source.valueOf(row.getString("source_type"));
    }
    public record Batch(String id,Source source,String issued,String available,String held,Instant expiresAt,boolean expired) {}
    public record WalletBatches(String available,String held,String debt,String heldWithoutBatch,List<Batch> batches) {}
    public record Split(String batchId,Source source,Instant expiresAt,String held,String charged,String expiredReturn,boolean repayment) {}
    public record TaskBatches(String taskId,String taskKey,String state,String held,String charged,String debt,
                              String heldWithoutBatch,String chargedWithoutBatch,boolean legacy,List<Split> batches,String quoted,String reserved,String released,
                              @JsonIgnore String rateVersion,@JsonIgnore List<GenerationCharges.SettledItem> items,
                              @JsonIgnore java.util.Map<String,Integer> requested) {}

    private record Position(BigDecimal grossAvailable,BigDecimal frozen,BigDecimal debt) {}
    private record Reservation(String key,String state,BigDecimal funded,BigDecimal charged,BigDecimal debt,boolean legacy,
                               BigDecimal quoted,String quote,String settlement) {}
    private final JdbcTemplate jdbc;
    private final com.fasterxml.jackson.databind.ObjectMapper json;
    public PointBatchQuery(JdbcTemplate jdbc,com.fasterxml.jackson.databind.ObjectMapper json){this.jdbc=jdbc;this.json=json;}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public WalletBatches wallet(String tenant) {
        var now=Instant.now();
        var position=jdbc.query("SELECT available,frozen,debt FROM point_wallet WHERE tenant_id=?",
                (rs,i)->new Position(rs.getBigDecimal(1),rs.getBigDecimal(2),rs.getBigDecimal(3)),tenant)
                .stream().findFirst().orElseThrow(()->new BizException(1901,"积分账户尚未初始化"));
        var batches=jdbc.query("""
                SELECT b.id,b.source_type,b.source_key,b.issued,b.available,b.expires_at,COALESCE(h.held,0) AS held
                FROM point_batch b LEFT JOIN (
                    SELECT a.batch_id,SUM(a.held) AS held FROM point_reservation r
                    JOIN point_batch_allocation a ON a.reservation_id=r.id
                    WHERE r.tenant_id=? AND r.status='HELD' GROUP BY a.batch_id
                ) h ON h.batch_id=b.id
                WHERE b.tenant_id=?
                ORDER BY CASE WHEN b.expires_at IS NULL THEN 1 ELSE 0 END,b.expires_at,b.id
                """,(rs,i)->{
            var expiry=time(rs,"expires_at");
            boolean expired=expiry!=null&&!now.isBefore(expiry);
            return new Batch(rs.getString("id"),source(rs),points(rs.getBigDecimal("issued")),
                    points(expired?ZERO:rs.getBigDecimal("available")),points(rs.getBigDecimal("held")),expiry,expired);
        },tenant,tenant);
        var held=batches.stream().map(b->new BigDecimal(b.held())).reduce(ZERO,BigDecimal::add);
        // Do not sweep expired batches just to display them. Match the wallet's logical available balance.
        var pendingExpiry=jdbc.queryForObject("SELECT COALESCE(SUM(available),0) FROM point_batch WHERE tenant_id=? AND expires_at<=?",
                BigDecimal.class,tenant,Timestamp.from(now));
        var net=position.grossAvailable.subtract(position.debt).subtract(pendingExpiry);
        return new WalletBatches(points(net),points(position.frozen),points(position.debt),points(position.frozen.subtract(held).max(ZERO)),batches);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public TaskBatches task(PointTaskReport.Scope scope,String id) {
        if(id==null||!id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))throw notFound();
        var args=new ArrayList<Object>(List.of(scope.tenant(),id));
        var actorCheck=scope.ownActor()==null?"":" AND r.actor_user_id=?";
        if(scope.ownActor()!=null)args.add(scope.ownActor());
        var reservation=jdbc.query("""
                SELECT r.task_key,r.status,COALESCE(r.funded_amount,r.amount) AS funded,r.settled,r.open_debt,r.lot_accounted,
                       r.amount,g.rates_json,g.settlement_json
                FROM point_reservation r JOIN workspace_generation_charge g ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
                WHERE r.tenant_id=? AND r.id=?
                """+actorCheck,(rs,i)->new Reservation(rs.getString(1),rs.getString(2),rs.getBigDecimal(3),
                    rs.getBigDecimal(4),rs.getBigDecimal(5),!rs.getBoolean(6),rs.getBigDecimal(7),rs.getString(8),rs.getString(9)),args.toArray()).stream().findFirst().orElseThrow(PointBatchQuery::notFound);
        boolean active="HELD".equals(reservation.state);
        var splits=jdbc.query("""
                SELECT b.id,b.source_type,b.source_key,b.expires_at,a.spend_order,a.held,a.charged,a.expired_return
                FROM point_reservation r JOIN point_batch_allocation a ON a.reservation_id=r.id
                JOIN point_batch b ON b.id=a.batch_id AND b.tenant_id=r.tenant_id
                WHERE r.tenant_id=? AND r.id=? AND ((r.status='HELD' AND a.held>0) OR a.charged>0 OR a.expired_return>0)
                """+actorCheck+" ORDER BY CASE WHEN a.spend_order=0 THEN 1 ELSE 0 END,a.spend_order,b.id",(rs,i)->new Split(
                    rs.getString("id"),source(rs),time(rs,"expires_at"),
                    points(active?rs.getBigDecimal("held"):ZERO),points(rs.getBigDecimal("charged")),points(rs.getBigDecimal("expired_return")),
                    rs.getInt("spend_order")==0),args.toArray());
        var held=splits.stream().map(s->new BigDecimal(s.held())).reduce(ZERO,BigDecimal::add);
        var charged=splits.stream().map(s->new BigDecimal(s.charged())).reduce(ZERO,BigDecimal::add);
        var activeHold=active?reservation.funded:ZERO;
        var absent=reservation.charged==null?null:reservation.charged.subtract(charged).subtract(reservation.debt).max(ZERO);
        String version=null;
        var requested=new java.util.LinkedHashMap<String,Integer>();
        List<GenerationCharges.SettledItem> items=List.of();
        try {
            if(reservation.quote!=null) {
                var quote=json.readTree(reservation.quote);
                version=quote.path("rateVersion").textValue();
                // Return only displayable service units, never the scope, internal budgets or rates.
                for(String unit:List.of("video","image","native_image_text","title",WorkspacePricing.VIDEO_SECOND,
                        WorkspacePricing.IMAGE_UNIT,WorkspacePricing.REMAKE_720P_SECOND,WorkspacePricing.REMAKE_1080P_SECOND,
                        MediaCost.FLEX,MediaCost.IMAGE_1K)) {
                    var quantity=quote.path("requested").path(unit);
                    if(quantity.isIntegralNumber()&&quantity.canConvertToInt()&&quantity.intValue()>0)
                        requested.put(unit,quantity.intValue());
                }
            }
            if(reservation.settlement!=null)items=List.of(json.readValue(reservation.settlement,GenerationCharges.SettledItem[].class));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // Historical orders without structured breakdown still have a valid wallet entry.
        }
        var released=active?ZERO:reservation.funded.subtract(reservation.charged==null?ZERO:reservation.charged).max(ZERO);
        return new TaskBatches(id,reservation.key,reservation.state,points(activeHold),points(reservation.charged),points(reservation.debt),
                points(activeHold.subtract(held).max(ZERO)),points(absent),reservation.legacy,splits,points(reservation.quoted),
                points(reservation.funded),points(released),version,items,requested);
    }

    private static BizException notFound(){return new BizException(404,"积分任务不存在或无权查看");}
    private static Instant time(ResultSet rs,String field)throws SQLException {var at=rs.getTimestamp(field);return at==null?null:at.toInstant();}
    private static String points(BigDecimal value){return value==null?null:value.stripTrailingZeros().toPlainString();}
}
