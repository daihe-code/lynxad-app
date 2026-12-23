package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The app owns charging; provider retries never create another customer reservation. */
@Service
public class GenerationCharges {
    @org.springframework.beans.factory.annotation.Autowired private WorkflowBudgets budgets;
    private final WorkspacePricing pricing;
    private final WorkspacePointOrders credits;
    private final WorkspaceFoundation foundation;
    private final PointWalletService wallet;
    private final AccountBindingRegistry bindings;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SubscriptionSupport subscriptions;

    public GenerationCharges(WorkspacePricing pricing, WorkspacePointOrders credits, WorkspaceFoundation foundation,
            PointWalletService wallet, AccountBindingRegistry bindings, JdbcTemplate jdbc, ObjectMapper json,
            SubscriptionSupport subscriptions) {
        this.pricing = pricing; this.credits = credits; this.foundation = foundation; this.wallet = wallet;
        this.bindings = bindings; this.jdbc = jdbc; this.json = json; this.subscriptions = subscriptions;
    }

    public record Quote(AccountBindingRegistry.ExecutionScope scope, Map<String,Integer> requested, Map<String,BigDecimal> rates,String rateVersion) {
        public Quote(AccountBindingRegistry.ExecutionScope scope,Map<String,Integer> requested,Map<String,BigDecimal> rates){
            this(scope,requested,rates,WorkspacePricing.RATE_VERSION);
        }
        public BigDecimal total() { return GenerationCharges.total(this, requested); }
    }

    public enum BalanceStatus { SUFFICIENT, LOW, EMPTY }
    public record Access(boolean enabled, BalanceStatus balanceStatus, BigDecimal availablePoints) {}
    public record SettledItem(String unit, int quantity, String unitPoints, String points) {}
    public record Receipt(BigDecimal points, Integer videoSeconds, String pointsPerSecond) {}

    /** Only settled usage or a released hold proves the amount. A quote is not a receipt. */
    public Receipt receipt(String tenant,String task) {
        return jdbc.query("""
                SELECT r.status,r.settled,g.settlement_json
                FROM point_reservation r LEFT JOIN workspace_generation_charge g
                  ON g.tenant_id=r.tenant_id AND g.task_key=r.task_key
                WHERE r.tenant_id=? AND r.task_key=? AND r.status IN ('SETTLED','RELEASED')
                """,(row,index)->{
            if("RELEASED".equals(row.getString("status")))return new Receipt(BigDecimal.ZERO,null,null);
            var points=row.getBigDecimal("settled");
            var detail=row.getString("settlement_json");
            if(detail!=null)try {
                var items=json.readValue(detail,SettledItem[].class);
                if(items!=null&&items.length==1&&WorkspacePricing.VIDEO_SECOND.equals(items[0].unit()))
                    return new Receipt(points,items[0].quantity(),items[0].unitPoints());
            }catch(java.io.IOException ignored){ /* Legacy receipts may only have the wallet total. */ }
            return new Receipt(points,null,null);
        },tenant,task).stream().findFirst().orElse(null);
    }
    public record UsageProbe(String unit,String assetId) {}
    public record MeasuredUsage(Map<String,Integer> verified,List<UsageProbe> missing) {}

    /** Reporting facts only; the original quote, wallet and settlement rules are unchanged. */
    public void describeTask(String tenant,String task,Instant submitted,java.util.Collection<String> types) {
        var names=(types==null?java.util.List.<String>of():types).stream().filter(java.util.Objects::nonNull)
                .filter(java.util.Set.of("VIDEO","IMAGE","CAROUSEL","TITLE")::contains)
                .distinct().sorted().collect(java.util.stream.Collectors.joining(","));
        jdbc.update("""
                UPDATE workspace_generation_charge SET report_submitted_at=COALESCE(report_submitted_at,?),
                     report_types=COALESCE(report_types,?) WHERE tenant_id=? AND task_key=?
                """,submitted==null?null:java.sql.Timestamp.from(submitted),names.isEmpty()?null:names,tenant,task);
    }

    public void describePartialDelivery(String tenant,String task) {
        jdbc.update("""
                UPDATE workspace_generation_charge SET report_outcome='PARTIAL' WHERE tenant_id=? AND task_key=?
                """,tenant,task);
    }

    public Access access(String tenant) {
        return access(tenant, null);
    }

    public Access access(String tenant, BigDecimal required) {
        if (!pricing.isEnabled()) return new Access(false, null, null);
        var sub = subscriptions.effective(new TenantId(tenant), Instant.now());
        if (sub.isEmpty()) return new Access(false, null, null);
        credits.ensureCurrentGrant(tenant);
        BigDecimal available = wallet.balance(tenant).available();
        BigDecimal threshold = BigDecimal.valueOf(pricing.points(sub.get().planCode().name()))
                .movePointLeft(1).max(pricing.rate("video"));
        BalanceStatus status = available.signum() <= 0 ? BalanceStatus.EMPTY
                : available.compareTo(threshold) <= 0 ? BalanceStatus.LOW : BalanceStatus.SUFFICIENT;
        if (status == BalanceStatus.EMPTY) wallet.reportShortfall(tenant, null);
        return new Access(true, status, available);
    }

    public void requireAccess(String tenant) {
        if (subscriptions.effective(new TenantId(tenant), Instant.now()).isEmpty())
            throw new BizException(1904, "智能生成素材需先开通套餐");
        if (!pricing.isEnabled()) throw new BizException(1904, "智能生成暂不可用");
    }

    /** Admission requires a positive balance, not funding for the whole quote. */
    public void requirePlanningAccess(String tenant,String binding,String actor) {
        validatePlanningScope(tenant,binding,actor);
        credits.ensureCurrentGrant(tenant);
        var available=wallet.balance(tenant).available();
        if(available.signum()<=0)
            throw new BizException(1903,"可用积分不足");
    }

    public void validatePlanningScope(String tenant,String binding,String actor) {
        requireAccess(tenant);
        bindings.validatePaid(bindings.executionScope(tenant,binding,actor));
    }

    @Transactional
    public void admitPlanning(String tenant,String admission,String binding,String actor) {
        validatePlanningScope(tenant,binding,actor);
        credits.ensureCurrentGrant(tenant);
        wallet.admitDelivery(tenant,admission);
    }

    public void releasePlanningAdmission(String tenant,String admission) {
        wallet.releasePlannedAdmission(tenant,admission);
    }

    public boolean releaseUnsubmittedAdmission(String tenant,String admission) {
        return wallet.releaseUnsubmittedAdmission(tenant,admission);
    }

    @Transactional
    public boolean hold(String tenant,String task,String binding,String fallbackActor,Map<String,Integer> requested) {
        return registerCurrentActor(tenant,task,binding,fallbackActor,requested);
    }

    /** Register an immutable quote; no funds move until delivery is verified. */
    @Transactional
    public boolean beginDelivery(String tenant,String task,String binding,String fallbackActor,Map<String,Integer> requested) {
        return registerCurrentActor(tenant,task,binding,fallbackActor,requested);
    }

    private boolean registerCurrentActor(String tenant,String task,String binding,String fallbackActor,
                                         Map<String,Integer> requested) {
        String actor = TenantContext.tenantId().filter(t -> t.value().equals(tenant))
                .map(t -> TenantContext.userId().value()).orElse(fallbackActor);
        return register(tenant,task,binding,actor,requested,null);
    }

    @Transactional
    public boolean holdPlanned(String tenant,String task,String binding,String planningActor,Map<String,Integer> requested) {
        return register(tenant,task,binding,planningActor,requested,null);
    }

    @Transactional
    public boolean holdAdmittedPlanned(String tenant,String task,String binding,String planningActor,
                                       Map<String,Integer> requested,String admission) {
        return register(tenant,task,binding,planningActor,requested,java.util.Objects.requireNonNull(admission));
    }

    private boolean register(String tenant,String task,String binding,String actor,Map<String,Integer> requested,
                             String admission) {
        foundation.ensure(tenant);
        requireAccess(tenant);
        var scope = bindings.executionScope(tenant,binding,actor);
        bindings.validatePaid(scope);
        var previous = quote(tenant,task);
        if (previous != null) {
            if (!previous.scope().equals(scope) || !previous.requested().equals(requested))
                throw new BizException(1902,"生成任务的计费信息已变化");
            return true;
        }
        var rates = new TreeMap<String,BigDecimal>();
        requested.forEach((type,count) -> {
            if (count <= 0) throw new IllegalArgumentException("Generation quantity must be positive");
            rates.put(type,pricing.rate(type));
        });
        // Addition/revision jobs have no storyboard yet. Lock the non-HappyWan fallback
        // too, but never bill the ceiling itself or add it to the measured video cost.
        if(requested.containsKey(MediaCost.FLEX))
            rates.put(WorkspacePricing.VIDEO_SECOND,pricing.rate(WorkspacePricing.VIDEO_SECOND));
        var quote = new Quote(scope,new TreeMap<>(requested),rates);
        BigDecimal value = quote.total();
        credits.ensureCurrentGrant(tenant);
        wallet.registerDelivery(tenant,task,binding,scope.actorUserId(),value,admission);
        if(task.startsWith("optimization:")) {
            if(budgets==null)throw new BizException(1904,"请先确认盯盘自动积分预算");
            budgets.attach(tenant,task,WorkflowBudgets.Flow.MONITORING,value);
        }
        try { jdbc.update("INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json) VALUES(?,?,?)",tenant,task,json.writeValueAsString(quote)); }
        catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
        return true;
    }

    public void validate(String tenant,String task) {
        requireAccess(tenant);
        var q = task == null ? null : quote(tenant,task);
        if (q == null || wallet.reservation(tenant,task).filter(r -> "HELD".equals(r.status())).isEmpty())
            throw new BizException(1903, "生成任务缺少有效计费记录，请重新提交");
        bindings.validatePaid(q.scope());
    }

    /** Discount only the checkpointed part, using the previously confirmed rates. */
    public Quote remakeContinuationQuote(String tenant, String original, int totalSeconds, int remainingSeconds, int remainingImages) {
        var prior = quote(tenant, original);
        if (prior == null) throw new BizException(1903, "找不到原复刻任务的积分报价");
        requireRemakeReleased(tenant, original);
        return remainingRemake(prior, totalSeconds, remainingSeconds, remainingImages);
    }

    public void requireRemakeReleased(String tenant, String chargeKey) {
        if (wallet.reservation(tenant, chargeKey).filter(r -> "RELEASED".equals(r.status())).isEmpty())
            throw new BizException(1903, "上一笔复刻尚未结束或已结算，不能重复续跑");
    }

    static Quote remainingRemake(Quote prior, int totalSeconds, int remainingSeconds, int remainingImages) {
        var requested = new TreeMap<String,Integer>();
        var kind = List.of(WorkspacePricing.REMAKE_720P_SECOND, WorkspacePricing.REMAKE_1080P_SECOND).stream()
                .filter(key -> prior.requested().containsKey(key)).toList();
        if (kind.size() != 1 || prior.requested().get(kind.getFirst()) != totalSeconds
                || remainingSeconds <= 0 || remainingSeconds >= totalSeconds || remainingImages < 0
                || prior.requested().keySet().stream().anyMatch(key -> !key.equals(kind.getFirst()) && !key.equals(WorkspacePricing.IMAGE_UNIT)))
            throw new BizException(1902, "原积分报价与已审核时长不一致");
        requested.put(kind.getFirst(), remainingSeconds);
        int originalImages = prior.requested().getOrDefault(WorkspacePricing.IMAGE_UNIT, 0);
        if (originalImages > 0 && (remainingImages >= originalImages || remainingImages == 0))
            throw new BizException(1902, "续跑分镜数量与原报价不一致");
        if (originalImages > 0) requested.put(WorkspacePricing.IMAGE_UNIT, remainingImages);
        var rates = new TreeMap<String,BigDecimal>();
        requested.keySet().forEach(key -> rates.put(key, prior.rates().get(key)));
        if (rates.values().stream().anyMatch(rate -> rate == null || rate.signum() < 0))
            throw new BizException(1902, "原积分报价缺少有效单价");
        return new Quote(prior.scope(), requested, rates,prior.rateVersion());
    }

    @Transactional
    public void beginRemakeContinuation(String tenant, String original, String continuation, String binding, String actor,
            int totalSeconds, int remainingSeconds, int remainingImages, BigDecimal acceptedPoints) {
        foundation.ensure(tenant);
        requireAccess(tenant);
        var scope = bindings.executionScope(tenant, binding, actor);
        bindings.validatePaid(scope);
        var remaining = remakeContinuationQuote(tenant, original, totalSeconds, remainingSeconds, remainingImages);
        if (!scope.equals(remaining.scope()) || remaining.total().compareTo(acceptedPoints) != 0)
            throw new BizException(1902, "续跑授权或积分已变化，请重新确认");
        var previous = quote(tenant, continuation);
        if (previous != null) {
            if (!previous.equals(remaining)) throw new BizException(1902, "续跑积分报价不一致");
            validate(tenant, continuation);
            return;
        }
        credits.ensureCurrentGrant(tenant);
        var record = wallet.registerDelivery(tenant, continuation, binding, actor, remaining.total(), null);
        if (!"HELD".equals(record.status())) throw new BizException(1903, "续跑计费记录已失效");
        try {
            jdbc.update("INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json) VALUES(?,?,?)",
                    tenant, continuation, json.writeValueAsString(remaining));
        } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
    }

    @Transactional
    public void finish(String tenant,String task,Map<String,Integer> delivered) {
        finish(tenant,task,delivered,false);
    }

    /** Only for measured Muse video delivered by the opt-in ordinary-generation contract. */
    @Transactional
    public void finishActualVideo(String tenant,String task,Map<String,Integer> delivered) {
        finish(tenant,task,delivered,true);
    }

    /** All facts are bound to the original delivered assets. An unknown unit is not a zero or a quote. */
    @Transactional
    public void finishMeasured(String tenant,String task,MeasuredUsage usage) {
        var q=quote(tenant,task);
        if(q==null)return;
        if(usage.missing().isEmpty()) {
            settle(tenant,task,q,usage.verified(),true);
            return;
        }
        if(wallet.lockWalletAndReservation(tenant,task).filter(r->"HELD".equals(r.status())).isEmpty())return;
        try {
            jdbc.update("""
                    UPDATE workspace_generation_charge SET usage_pending_json=?,usage_retry_at=?
                    WHERE tenant_id=? AND task_key=? AND usage_pending_json IS NULL
                    """,json.writeValueAsString(usage),java.sql.Timestamp.from(Instant.now()),tenant,task);
        } catch(java.io.IOException ex) { throw new IllegalStateException(ex); }
    }

    @Transactional
    public void resolveUsage(String tenant,String task,String original,MeasuredUsage usage,Instant retryAt) {
        if(wallet.lockWalletAndReservation(tenant,task).filter(r->"HELD".equals(r.status())).isEmpty())return;
        var current=jdbc.queryForList("SELECT usage_pending_json FROM workspace_generation_charge WHERE tenant_id=? AND task_key=? AND usage_pending_json IS NOT NULL FOR UPDATE",
                String.class,tenant,task).stream().findFirst().orElse("");
        if(!original.equals(current))return;
        if(usage.missing().isEmpty()) {
            settle(tenant,task,quote(tenant,task),usage.verified(),true);
            return;
        }
        try {
            jdbc.update("UPDATE workspace_generation_charge SET usage_pending_json=?,usage_retry_at=? WHERE tenant_id=? AND task_key=?",
                    json.writeValueAsString(usage),java.sql.Timestamp.from(retryAt),tenant,task);
        } catch(java.io.IOException ex) { throw new IllegalStateException(ex); }
    }

    private void finish(String tenant,String task,Map<String,Integer> delivered,boolean billActualVideo) {
        if (task == null) return;
        var quote = quote(tenant,task);
        if (quote == null) return;
        settle(tenant,task,quote,delivered,billActualVideo);
    }

    /** Kept for older callers; a quote alone is never a successful measurement. */
    @Deprecated
    @Transactional
    public void finishAll(String tenant,String task) {
        if (task == null) return;
        finishMeasured(tenant,task,new MeasuredUsage(Map.of(),List.of(new UsageProbe("unverified",null))));
    }

    private void settle(String tenant,String task,Quote quote,Map<String,Integer> delivered,boolean billActualVideo) {
        if (quote.total().signum() == 0) return;
        if (wallet.lockWalletAndReservation(tenant,task).filter(r -> "HELD".equals(r.status())).isEmpty()) return;
        var limits=new TreeMap<>(quote.requested());
        var rates=new TreeMap<>(quote.rates());
        var flexible=limits.remove(MediaCost.FLEX);
        if(flexible!=null) {
            int max=rates.get(MediaCost.FLEX).multiply(BigDecimal.valueOf(flexible)).intValueExact();
            int seconds=Math.clamp(delivered.getOrDefault(WorkspacePricing.VIDEO_SECOND,0),0,flexible);
            limits.put(WorkspacePricing.VIDEO_SECOND,seconds);
            limits.put(MediaCost.HAPPY,max-rates.get(WorkspacePricing.VIDEO_SECOND).multiply(BigDecimal.valueOf(seconds)).intValueExact());
            rates.put(MediaCost.HAPPY,BigDecimal.ONE);
        }
        List<SettledItem> items = limits.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> {
                    int quantity = Math.clamp(delivered.getOrDefault(entry.getKey(), 0), 0,
                            quote.rateVersion()==null&&billActualVideo&&measuredUnit(entry.getKey()) ? Integer.MAX_VALUE : entry.getValue());
                    BigDecimal rate = rates.get(entry.getKey());
                    return new SettledItem(entry.getKey(), quantity, rate.toPlainString(),
                            rate.multiply(BigDecimal.valueOf(quantity)).toPlainString());
                }).filter(item -> item.quantity() > 0).toList();
        if (items.isEmpty()) {
            // A generic generation failure must not discard already-recorded delivery with unresolved usage.
            if(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM workspace_generation_charge WHERE tenant_id=? AND task_key=? AND usage_pending_json IS NOT NULL
                    """,Integer.class,tenant,task)>0)return;
            wallet.release(tenant, task);
            return;
        }
        var actual = items.stream().map(item -> new BigDecimal(item.points())).reduce(BigDecimal.ZERO,BigDecimal::add);
        var result = quote.rateVersion()==null&&billActualVideo&&actual.compareTo(quote.total())>0 ? wallet.settleActualVideo(tenant,task,actual)
                : wallet.settle(tenant,task,actual);
        if (!"SETTLED".equals(result.status())) return;
        try {
            jdbc.update("UPDATE workspace_generation_charge SET settlement_json=?,usage_pending_json=NULL,usage_retry_at=NULL WHERE tenant_id=? AND task_key=?",
                    json.writeValueAsString(items), tenant, task);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static boolean measuredUnit(String unit) {
        return java.util.Set.of(WorkspacePricing.VIDEO_SECOND,WorkspacePricing.IMAGE_UNIT,
                WorkspacePricing.REMAKE_720P_SECOND,WorkspacePricing.REMAKE_1080P_SECOND).contains(unit);
    }

    /** Read-only proof for late image receipts. Never re-open or increase an existing settlement. */
    public boolean settledImagePlan(String tenant,String task,String binding,String actor,int imageUnits) {
        if (binding==null || actor==null || imageUnits<=0) return false;
        var original=quote(tenant,task);
        return original!=null && original.requested().getOrDefault(WorkspacePricing.IMAGE_UNIT,0)>=imageUnits
                && Integer.valueOf(1).equals(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM workspace_generation_charge g
                    JOIN point_reservation r ON r.tenant_id=g.tenant_id AND r.task_key=g.task_key
                    WHERE g.tenant_id=? AND g.task_key=? AND r.binding_id=? AND r.actor_user_id=?
                    AND r.status='SETTLED' AND g.settlement_json IS NOT NULL AND g.usage_pending_json IS NULL
                    """,Integer.class,tenant,task,binding,actor));
    }

    public Quote quote(String tenant,String task) {
        return jdbc.query("SELECT rates_json FROM workspace_generation_charge WHERE tenant_id=? AND task_key=?",(r,i) -> {
            try { return json.readValue(r.getString(1),Quote.class); }
            catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
        },tenant,task).stream().findFirst().orElse(null);
    }

    private static BigDecimal total(Quote quote,Map<String,Integer> counts) {
        return quote.requested().entrySet().stream().map(e -> quote.rates().get(e.getKey()).multiply(
                BigDecimal.valueOf(Math.clamp(counts.getOrDefault(e.getKey(),0),0,e.getValue()))))
                .reduce(BigDecimal.ZERO,BigDecimal::add);
    }

    public static String kind(String type) {
        return switch (type) {
            case "VIDEO","video" -> "video";
            case "IMAGE","product_card" -> "image";
            case "CAROUSEL","image_text" -> "native_image_text";
            case "title" -> "title";
            default -> throw new IllegalArgumentException("Unsupported generation type");
        };
    }
}
