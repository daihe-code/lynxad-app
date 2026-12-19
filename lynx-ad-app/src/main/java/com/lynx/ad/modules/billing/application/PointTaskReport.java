package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.lynx.ad.common.exception.BizException;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Read-only task view. One row is one real generation reservation, not a ledger event. */
@Service
public class PointTaskReport {
    private static final ZoneId BEIJING=ZoneId.of("Asia/Shanghai");
    private static final BigDecimal ZERO=BigDecimal.ZERO;
    public static final String UNBOUND="UNBOUND";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public PointTaskReport(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}

    public enum Type { VIDEO, IMAGE, CAROUSEL, TITLE, REMAKE, RECOMMENDATION, MONITOR, IMAGE_UNCLASSIFIED, OTHER }
    public enum Status { RUNNING, REVIEW, COMPLETED, PARTIAL, RELEASED, TIMEOUT_RELEASED, REFUNDED }
    public enum Basis { POSTED, SUBMITTED, UNKNOWN }
    public record Filter(String binding,String actor,Type type,Status status,LocalDate from,LocalDate to,boolean serviceMonth) {
        public Filter(String binding,String actor,Type type,Status status,LocalDate from,LocalDate to){
            this(binding,actor,type,status,from,to,false);
        }
        public Filter {
            if(binding!=null&&(binding.isBlank()||binding.length()>36)||actor!=null&&(actor.isBlank()||actor.length()>36))
                throw new BizException(1001,"广告账户或使用人无效");
            if(from!=null&&to!=null&&from.isAfter(to))throw new BizException(1001,"开始日期不能晚于结束日期");
            if(from!=null&&to!=null&&to.toEpochDay()-from.toEpochDay()>365)throw new BizException(1001,"单次最多查询366天");
            if(invalid(from)||invalid(to))throw new BizException(1001,"日期超出可查询范围");
        }
        private static boolean invalid(LocalDate date){return date!=null&&(date.getYear()<2000||date.getYear()>9998);}
    }
    /** A null actor scope means team owner; non-owners always have a fixed actor supplied by the controller. */
    public record Scope(String tenant,String ownActor) {}
    public record Choice(String id,String label,String suffix) {}
    public record Row(String id,String taskKey,String name,String bindingId,String account,String advertiserId,String actorId,String actor,
                      Set<Type> types,Status status,Basis basis,Instant reportAt,Instant submittedAt,Instant postedAt,
                      String used,String held,String returned) {}
    public record Totals(long count,String used,String held,String returned) {}
    public record Page(List<Row> items,Totals totals,List<Choice> accounts,List<Choice> actors,boolean ownOnly,int page,int pageSize) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(Scope scope,Filter filter,int page,int pageSize){
        if(page<1||page>100000||pageSize<1||pageSize>100)throw new BizException(1001,"分页参数不正确");
        var acc=new TotalsAccumulator();
        var rows=new ArrayList<Row>();
        long offset=(long)(page-1)*pageSize;
        scan(scope,filter,row->{
            long index=acc.count;acc.add(row);
            if(index>=offset&&rows.size()<pageSize)rows.add(row);
        });
        return new Page(rows,acc.result(),choices(scope,true),choices(scope,false),scope.ownActor!=null,page,pageSize);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<Row> export(Scope scope,Filter filter) {
        var rows=new ArrayList<Row>();
        scan(scope,filter,rows::add);
        return rows;
    }

    private static final class TotalsAccumulator {
        long count;
        BigDecimal used=ZERO,held=ZERO,returned=ZERO;
        void add(Row row){count++;used=used.add(new BigDecimal(row.used));held=held.add(new BigDecimal(row.held));returned=returned.add(new BigDecimal(row.returned));}
        Totals result(){return new Totals(count,points(used),points(held),points(returned));}
    }

    public record Summary(Instant snapshotAt,String scope,Instant from,Instant earliestExpiry,String used,String held){}
    private Instant periodStart(String tenant,Instant at){
        return jdbc.query("""
            SELECT starts_at,anchor_day,term FROM billing_contract WHERE tenant_id=? AND status='ACTIVE'
              AND starts_at<=? AND ends_at>? ORDER BY starts_at DESC LIMIT 1
            """,(r,i)->{
            var start=r.getTimestamp(1).toInstant();
            int anchor=r.getInt(2);
            int months=ContractCatalog.Term.valueOf(r.getString(3)).months;
            return ContractCatalog.monthBoundary(start,anchor,ContractCatalog.monthIndex(start,anchor,months,at));
        },tenant,Timestamp.from(at),Timestamp.from(at)).stream().findFirst()
            .orElseGet(()->at.atZone(BEIJING).toLocalDate().withDayOfMonth(1).atStartOfDay(BEIJING).toInstant());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Summary summary(Scope scope){
        Instant now=Instant.now(),start=periodStart(scope.tenant,now);
        var acc=new TotalsAccumulator();
        scan(scope,new Filter(null,null,null,null,null,null,false),acc::add,start,now);
        Timestamp expiry=jdbc.queryForObject("SELECT MIN(expires_at) FROM point_batch WHERE tenant_id=? AND available>0 AND expires_at>?",
                Timestamp.class,scope.tenant,Timestamp.from(now));
        return new Summary(now,scope.ownActor==null?"TENANT":"SELF",start,expiry==null?null:expiry.toInstant(),points(acc.used),points(acc.held));
    }
    private void scan(Scope scope,Filter filter,Consumer<Row> accept){
        Instant start=filter.serviceMonth?periodStart(scope.tenant,Instant.now()):null;
        scan(scope,filter,accept,start,null);
    }

    private void scan(Scope scope,Filter filter,Consumer<Row> accept,Instant start,Instant snapshot){
        if(scope.ownActor!=null&&filter.actor!=null&&!scope.ownActor.equals(filter.actor))throw new BizException(403,"只能查看本人积分明细");
        var args=new ArrayList<Object>();args.add(scope.tenant);
        var sql=new StringBuilder("""
                WITH picked AS (
                  SELECT r.*,COALESCE(r.funded_amount,r.amount) AS funded,
                         SUBSTRING(r.task_key,1,GREATEST(POSITION(':' IN r.task_key)-1,0)) AS tag,
                         SUBSTRING(r.task_key,POSITION(':' IN r.task_key)+1,36) AS target_id,
                         g.report_submitted_at,g.report_types,g.report_outcome,g.rates_json,g.settlement_json
                  FROM point_reservation r JOIN workspace_generation_charge g ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
                  WHERE r.tenant_id=?
                """);
        var actor=scope.ownActor==null?filter.actor:scope.ownActor;
        if(actor!=null){sql.append(" AND r.actor_user_id=?");args.add(actor);}
        if(UNBOUND.equals(filter.binding))sql.append(" AND r.binding_id IS NULL");
        else if(filter.binding!=null){sql.append(" AND r.binding_id=?");args.add(filter.binding);}
        sql.append("""
                ), ledger AS (
                  SELECT r.id,MIN(CASE WHEN l.event_type='SETTLE' THEN l.created_at END) AS posted_at,
                    SUM(CASE WHEN l.event_type='SETTLE' THEN l.amount ELSE 0 END) AS paid_points,
                    SUM(CASE WHEN l.event_type='SETTLE' THEN GREATEST(COALESCE(l.available_change,r.funded-l.amount),0)
                             ELSE GREATEST(COALESCE(l.available_change,l.amount),0) END) AS returned_points
                  FROM picked r JOIN point_ledger l ON l.tenant_id=r.tenant_id AND l.reservation_id=r.id
                  WHERE l.event_type IN ('SETTLE','RELEASE','REFUND') GROUP BY r.id
                ), linked AS (
                  SELECT r.*,l.posted_at,COALESCE(r.settled,l.paid_points,0) AS used_points,COALESCE(l.returned_points,0) AS returned_points,
                    CASE WHEN r.report_submitted_at IS NOT NULL THEN r.report_submitted_at
                         WHEN r.tag='planned' THEN NULL
                         WHEN r.tag='optimization' THEN COALESCE(j.created_at,r.created_at)
                         WHEN r.tag='remake' THEN COALESCE(v.created_at,r.created_at)
                         ELSE r.created_at END AS submitted_at,
                    COALESCE(v.product_name,p.name) AS task_name, v.phase AS remake_phase,
                    j.status AS optimization_status,j.body_json AS optimization_json,
                    CASE WHEN r.status='HELD' THEN c.state_json ELSE NULL END AS creation_json,
                    a.account_name,a.advertiser_id, NULLIF(TRIM(up.nickname),'') AS nickname,RIGHT(u.phone,4) AS phone_suffix
                  FROM picked r LEFT JOIN ledger l ON l.id=r.id
                  LEFT JOIN creative_video_remake v ON v.tenant_id=r.tenant_id AND v.id=r.target_id
                    AND r.tag IN ('remake','remake-continuation','remake-reference-repair')
                  LEFT JOIN optimization_creative_job j ON j.tenant_id=r.tenant_id AND j.id=r.target_id AND r.tag='optimization'
                  LEFT JOIN delivery_creation c ON c.tenant_id=r.tenant_id AND c.plan_id=r.target_id
                    AND r.tag IN ('initial','planned','addition','retry','regenerate','title')
                  LEFT JOIN ad_plan p ON p.tenant_id=r.tenant_id AND p.id=COALESCE(j.plan_id,c.plan_id,
                    CASE WHEN r.tag IN ('initial','planned','addition','retry','regenerate','title') THEN r.target_id END)
                  LEFT JOIN oauth_account a ON a.tenant_id=r.tenant_id AND a.id=r.binding_id
                  LEFT JOIN tenant_member m ON m.tenant_id=r.tenant_id AND m.user_id=r.actor_user_id
                  LEFT JOIN sys_user u ON u.id=m.user_id AND u.status<>'DELETED'
                  LEFT JOIN user_profile up ON up.user_id=u.id
                ), inspected AS (
                  SELECT linked.*,CASE WHEN status IN ('SETTLED','REFUNDED') THEN posted_at ELSE submitted_at END AS report_at
                  FROM linked
                ) SELECT * FROM inspected WHERE 1=1
                """);
        if(start!=null){sql.append(" AND report_at>=?");args.add(Timestamp.from(start));}
        if(snapshot!=null){sql.append(" AND report_at<=?");args.add(Timestamp.from(snapshot));}
        if(filter.from!=null){sql.append(" AND report_at>=?");args.add(midnight(filter.from));}
        if(filter.to!=null){sql.append(" AND report_at<?");args.add(midnight(filter.to.plusDays(1)));}
        sql.append(" ORDER BY CASE WHEN report_at IS NULL THEN 1 ELSE 0 END,report_at DESC,id DESC");
        jdbc.query(connection->{
            var ps=connection.prepareStatement(sql.toString());ps.setFetchSize(256);
            for(int i=0;i<args.size();i++)ps.setObject(i+1,args.get(i));
            return ps;
        },rs->{
            var row=row(rs);
            if((filter.type==null||row.types.contains(filter.type))&&(filter.status==null||filter.status==row.status))accept.accept(row);
        });
    }

    private Row row(ResultSet rs) throws SQLException {
        String id=rs.getString("id"),key=rs.getString("task_key"),tag=rs.getString("tag");
        String recordedTypes=rs.getString("report_types"),state=rs.getString("status");
        var types=EnumSet.noneOf(Type.class);
        if(recordedTypes!=null)for(String value:recordedTypes.split(","))addType(types,value);
        if("recommendation".equals(tag))types.add(Type.RECOMMENDATION);
        if("monitor".equals(tag))types.add(Type.MONITOR);
        if(tag.startsWith("remake"))types.add(Type.REMAKE);
        var creation=parse(rs.getString("creation_json"));
        var title=creation.path("titleGeneration");
        boolean titleNeedsReview="title".equals(tag)&&key.equals("title:"+rs.getString("target_id")+":"+title.path("requestId").asText())
                &&"PROCESSING".equals(title.path("status").asText());
        if(!key.equals(creation.path("generationChargeKey").asText()))creation=MissingNode.getInstance();
        var optimization=parse(rs.getString("optimization_json"));
        if(types.isEmpty()&&"optimization".equals(tag))addType(types,optimization.path("strategy").path("target").asText());
        if(types.isEmpty())for(var count:creation.path("generationCounts"))addType(types,count.path("type").asText());
        if(types.isEmpty()){
            var units=parse(rs.getString("rates_json")).path("requested");
            if(units.has("video")||units.has("video_second"))types.add(Type.VIDEO);
            if(units.has("image"))types.add(Type.IMAGE);
            if(units.has("native_image_text"))types.add(Type.CAROUSEL);
            if(units.has("title"))types.add(Type.TITLE);
            if(units.has("remake_720p_second")||units.has("remake_1080p_second"))types.add(Type.REMAKE);
            if(units.has("image_unit"))types.add(Type.IMAGE_UNCLASSIFIED);
        }
        if(types.isEmpty())types.add(Type.OTHER);
        var status=switch(state) {
            case "SETTLED" -> "PARTIAL".equals(rs.getString("report_outcome"))?Status.PARTIAL:Status.COMPLETED;
            case "REFUNDED" -> Status.REFUNDED;
            case "RELEASED" -> rs.getTimestamp("settlement_timed_out_at")==null?Status.RELEASED:Status.TIMEOUT_RELEASED;
            default -> rs.getTimestamp("reconciliation_started_at")!=null||"NEEDS_ATTENTION".equals(rs.getString("remake_phase"))
                    ||"UNKNOWN".equals(rs.getString("optimization_status"))||titleNeedsReview
                    ||Set.of("UNCERTAIN","TITLE_RECHECK").contains(creation.path("generationStatus").asText())?Status.REVIEW:Status.RUNNING;
        };
        var at=time(rs,"report_at");var submitted=time(rs,"submitted_at");var posted=time(rs,"posted_at");
        var basis=at==null?Basis.UNKNOWN:Set.of("SETTLED","REFUNDED").contains(state)?Basis.POSTED:Basis.SUBMITTED;
        var name=rs.getString("task_name");
        if(name==null||name.isBlank())name=switch(tag) {
            case "optimization" -> "盯盘追加素材";
            case "remake","remake-continuation","remake-reference-repair" -> "爆款复刻";
            case "title" -> "重新生成标题";
            default -> "智能生成素材";
        };
        return new Row(id,key,name,rs.getString("binding_id"),rs.getString("account_name"),rs.getString("advertiser_id"),
                rs.getString("actor_user_id"),actorLabel(rs.getString("nickname"),rs.getString("phone_suffix")),
                types,status,basis,at,submitted,posted,points(rs.getBigDecimal("used_points")),
                points("HELD".equals(state)?rs.getBigDecimal("funded"):ZERO),points(rs.getBigDecimal("returned_points")));
    }

    private List<Choice> choices(Scope scope,boolean account){
        var sql=account?"""
                SELECT DISTINCT r.binding_id AS choice_id,a.account_name AS label,a.advertiser_id AS suffix
                FROM point_reservation r JOIN workspace_generation_charge g ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
                LEFT JOIN oauth_account a ON a.tenant_id=r.tenant_id AND a.id=r.binding_id WHERE r.tenant_id=?
                """:"""
                SELECT DISTINCT r.actor_user_id AS choice_id,NULLIF(TRIM(p.nickname),'') AS label,RIGHT(u.phone,4) AS suffix
                FROM point_reservation r JOIN workspace_generation_charge g ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
                LEFT JOIN tenant_member m ON m.tenant_id=r.tenant_id AND m.user_id=r.actor_user_id
                LEFT JOIN sys_user u ON u.id=m.user_id AND u.status<>'DELETED'
                LEFT JOIN user_profile p ON p.user_id=u.id WHERE r.tenant_id=? AND r.actor_user_id IS NOT NULL
                """;
        Object[] args=scope.ownActor==null?new Object[]{scope.tenant}:new Object[]{scope.tenant,scope.ownActor};
        if(scope.ownActor!=null)sql+=" AND r.actor_user_id=?";
        return jdbc.query(sql+" ORDER BY label,choice_id",(rs,i)->{
            var id=rs.getString("choice_id");var label=rs.getString("label");var suffix=rs.getString("suffix");
            if(!account)label=actorLabel(label,suffix);
            else if(label==null||label.isBlank())label=id==null?"未关联广告账户":"历史广告账户";
            return new Choice(id==null?UNBOUND:id,label,suffix);
        },args);
    }
    private static void addType(Set<Type> types,String value){
        var key=value.toUpperCase(Locale.ROOT);
        if("PRODUCT_CARD".equals(key))key="IMAGE";
        if(Set.of("IMAGE_TEXT","NATIVE_IMAGE_TEXT").contains(key))key="CAROUSEL";
        try{types.add(Type.valueOf(key));}catch(IllegalArgumentException ignored){/* No reliable type evidence. */}
    }
    private static String actorLabel(String nickname,String suffix){return nickname!=null?nickname:suffix==null?"未记录":"尾号 "+suffix;}
    private JsonNode parse(String raw){
        if(raw==null)return MissingNode.getInstance();
        try{return Objects.requireNonNullElse(json.readTree(raw),MissingNode.getInstance());}
        catch(java.io.IOException ignored){return MissingNode.getInstance();} // Old incomplete metadata does not invalidate the original charge.
    }
    private static String points(BigDecimal value){return value.stripTrailingZeros().toPlainString();}
    private static Instant time(ResultSet rs,String field)throws SQLException{var v=rs.getTimestamp(field);return v==null?null:v.toInstant();}
    private static Timestamp midnight(LocalDate day){return Timestamp.from(day.atStartOfDay(BEIJING).toInstant());}
}
