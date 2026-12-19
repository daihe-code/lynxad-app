package com.lynx.ad.modules.agentops.infrastructure;

import static com.lynx.ad.modules.agentops.application.OptimizationInboxNotice.LEGACY_MANUAL_HOLD;

import com.fasterxml.jackson.databind.*;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.agentops.application.OptimizationCollectionError;
import com.lynx.ad.modules.agentops.application.OptimizationPolicy;
import com.lynx.ad.modules.agentops.application.OptimizationRules;
import com.lynx.ad.modules.delivery.domain.model.AdPlan;
import com.lynx.ad.modules.delivery.infrastructure.persistence.PlanTransferStore;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class OptimizationStore {
    public static final String AUTHORIZATION_HOLD = "AUTHORIZATION_REQUIRED";
    public static final String WRITE_HOLD = "WRITE_REVIEW_REQUIRED";
    public static final String SERVICE_HOLD = "SERVICE_EXPIRED";
    public static final String REVISION_HOLD = "REVISION_REQUIRED";
    public static final String TERMINAL_HOLD = "PLAN_ENDED";
    public static final String TRANSFER_REVIEW_HOLD = "TRANSFER_REVIEW";
    public static final String TRANSFER_INACTIVE_HOLD = "TRANSFER_INACTIVE";
    private static final String MANUAL_WRITE_REFRESH = "计划已发起手动操作，等待最新投放数据后重新判断";

    public static boolean lifecycleHold(String reason) {
        return AUTHORIZATION_HOLD.equals(reason) || WRITE_HOLD.equals(reason) || SERVICE_HOLD.equals(reason)
            || REVISION_HOLD.equals(reason) || TERMINAL_HOLD.equals(reason) || transferHold(reason);
    }
    public static boolean transferHold(String reason) { return TRANSFER_REVIEW_HOLD.equals(reason) || TRANSFER_INACTIVE_HOLD.equals(reason); }
    // Keep the intent and the transfer blocker independent of the ability to gather read-only facts.
    private static final String SCHEDULED = """
        (hold_reason IS NULL OR hold_reason NOT IN ('AUTHORIZATION_REQUIRED','SERVICE_EXPIRED','REVISION_REQUIRED','PLAN_ENDED','TRANSFER_INACTIVE'))
        AND (enabled=TRUE OR config_json LIKE '%"rules":{%')
        """;

    /** Synchronous and part of the same transaction that marks the new delivery variant active. */
    @org.springframework.context.event.EventListener
    public void stageTransferredRules(PlanTransferStore.ModeTransferred transfer) {
        tx.executeWithoutResult(status -> {
            String tenant=transfer.tenant().value();
            jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? FOR UPDATE",tenant);
            var states=jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=? AND plan_id IN (?,?) ORDER BY plan_id FOR UPDATE",
                    this::row,tenant,transfer.source(),transfer.target());
            var source=states.stream().filter(s->transfer.source().equals(s.plan())).findFirst().orElse(null);
            var target=states.stream().filter(s->transfer.target().equals(s.plan())).findFirst().orElse(null);
            var rules=source==null?null:source.policy().rules();
            if(rules==null && target!=null)rules=target.policy().rules();
            var now=Timestamp.from(Instant.now());
            if(source!=null)freezeTransferredState(source,TRANSFER_INACTIVE_HOLD,now);
            if(target==null) {
                // A legacy policy with no merchant rules must never carry its automatic permissions to a new plan.
                if(rules==null)return;
                boolean enabled=source.enabled();
                jdbc.update("""
                        INSERT INTO optimization_policy(tenant_id,plan_id,policy_version,enabled,config_json,next_check_at,hold_reason,pending_rules_json)
                        VALUES(?,?,1,?,?,?,?,?)
                        """,tenant,transfer.target(),enabled,encode(rules.policy(enabled)),now,TRANSFER_REVIEW_HOLD,encode(rules));
            } else {
                freezeTransferredState(target,TRANSFER_REVIEW_HOLD,now);
                boolean enabled=rules!=null && target.enabled() && (source==null || source.enabled());
                var policy=rules==null?OptimizationPolicy.defaults():rules.policy(enabled);
                jdbc.update("UPDATE optimization_policy SET enabled=?,config_json=?,pending_rules_json=? WHERE tenant_id=? AND plan_id=?",
                        enabled,encode(policy),rules==null?null:encode(rules),tenant,target.plan());
            }
            if(rules!=null && automationStore!=null)automationStore.ruleTransferStaged(transfer,target==null?1:target.version()+1,rules,now.toInstant());
        });
    }

    private void freezeTransferredState(State state,String hold,Timestamp now) {
        invalidateUnsent(state,now,"投放方式已变更，原授权待核对",true);
        if(ruleMetrics!=null)ruleMetrics.reset(state.tenant(),state.plan());
        jdbc.update("""
                UPDATE optimization_policy SET hold_reason=?,policy_version=policy_version+1,next_check_at=?,
                    baseline_json=NULL,result_json=NULL,last_success_at=NULL,last_error=NULL,auto_paused_reason=NULL,auto_paused_at=NULL
                WHERE tenant_id=? AND plan_id=?
                """,hold,now,state.tenant(),state.plan());
    }

    public record State(String tenant,String plan,long version,boolean enabled,OptimizationPolicy policy,Instant lastCheck,Instant lastSuccess,String error,JsonNode result,
            String holdReason,JsonNode baseline,Instant lastAction,String autoPausedReason,Instant autoPausedAt,OptimizationRules pendingRules) {
        public State {
            if(result instanceof com.fasterxml.jackson.databind.node.ObjectNode && result.path("recommendations").isArray()){
                var copy=(com.fasterxml.jackson.databind.node.ObjectNode)result.deepCopy();var visible=copy.putArray("recommendations");
                for(var item:result.path("recommendations"))if(!"PRODUCT_ADD".equals(item.path("action").path("kind").asText()) && !"PRODUCT_ADD_REVIEW".equals(item.path("type").asText()))visible.add(item.deepCopy());
                result=copy;
            }
        }
        public State(String tenant,String plan,long version,boolean enabled,OptimizationPolicy policy,Instant lastCheck,Instant lastSuccess,String error,JsonNode result,
                String holdReason,JsonNode baseline,Instant lastAction,String autoPausedReason,Instant autoPausedAt) {
            this(tenant,plan,version,enabled,policy,lastCheck,lastSuccess,error,result,holdReason,baseline,lastAction,autoPausedReason,autoPausedAt,null);
        }
        public State(String tenant,String plan,long version,boolean enabled,OptimizationPolicy policy,Instant lastCheck,Instant lastSuccess,String error,JsonNode result){this(tenant,plan,version,enabled,policy,lastCheck,lastSuccess,error,result,null,null,null,null,null);}
        public boolean waitingForManualRefresh(){return policy.rules()!=null && LEGACY_MANUAL_HOLD.equals(holdReason);}
        public boolean basicOnly(){return policy.rules()!=null && (!enabled || TRANSFER_REVIEW_HOLD.equals(holdReason));}
        public String visibleHoldReason(){return waitingForManualRefresh()?null:holdReason;}
    }
    public record Pending(String id,long version,String payload,Instant created) {}
    public record DeliveryChange(String type,Instant at) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private OptimizationAutomationStore automationStore;
    private OptimizationRuleMetricsStore ruleMetrics;
    @org.springframework.beans.factory.annotation.Autowired public void ruleMetrics(OptimizationRuleMetricsStore value){ruleMetrics=value;}
    @org.springframework.beans.factory.annotation.Autowired public void automationStore(OptimizationAutomationStore value){automationStore=value;}
    public OptimizationStore(JdbcTemplate jdbc,ObjectMapper json,PlatformTransactionManager manager) {this.jdbc=jdbc;this.json=json;tx=new TransactionTemplate(manager);}
    private String encode(Object value) {try{return json.writeValueAsString(value);}catch(Exception ex){throw new IllegalStateException("Invalid monitoring payload",ex);}}
    private Instant time(ResultSet row,String field) throws SQLException {var v=row.getTimestamp(field);return v==null?null:v.toInstant();}
    private State row(ResultSet r,int n) throws SQLException {
        try {return new State(r.getString("tenant_id"),r.getString("plan_id"),r.getLong("policy_version"),r.getBoolean("enabled"),
            json.readValue(r.getString("config_json"),OptimizationPolicy.class),time(r,"last_check_at"),time(r,"last_success_at"),OptimizationCollectionError.publicMessage(r.getString("last_error")),
            r.getString("result_json")==null?null:json.readTree(r.getString("result_json")),r.getString("hold_reason"),
            r.getString("baseline_json")==null?null:json.readTree(r.getString("baseline_json")),time(r,"last_action_at"),r.getString("auto_paused_reason"),time(r,"auto_paused_at"),
            r.getString("pending_rules_json")==null?null:json.readValue(r.getString("pending_rules_json"),OptimizationRules.class));}
        catch(SQLException ex){throw ex;}catch(Exception ex){throw new IllegalStateException("Invalid saved monitoring state",ex);}
    }
    public Optional<State> get(TenantId tenant,PlanId id) {return jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=? AND plan_id=?",this::row,tenant.value(),id.value()).stream().findFirst();}
    public Optional<DeliveryChange> deliveryChange(String tenant,String plan,Instant after) {
        return jdbc.query("""
            SELECT action_type,snapshot_ts FROM agent_action
            WHERE tenant_id=? AND ad_plan_id=? AND result='DONE' AND action_type IN ('MANUAL_ENABLE','MANUAL_DISABLE')
              AND snapshot_ts>?
            ORDER BY snapshot_ts DESC LIMIT 1
            """,(r,n)->new DeliveryChange(r.getString("action_type"),time(r,"snapshot_ts")),tenant,plan,Timestamp.from(after))
            .stream().findFirst();
    }
    // A verified system pause is a delivery boundary, not a manual action.
    public static boolean predatesVerifiedPause(State state,Instant checkedAt) {
        return state.autoPausedAt()!=null && !checkedAt.isAfter(state.autoPausedAt());
    }
    public boolean deliveryChangedSinceReport(State state) {
        if(state.policy().rules()==null || state.result()==null)return false;
        String checked=state.result().path("plan_checked_at").asText(state.result().path("observed_at").asText());
        if(checked.isBlank())return false;
        var checkedAt=OffsetDateTime.parse(checked).toInstant();
        return predatesVerifiedPause(state,checkedAt) || deliveryChange(state.tenant(),state.plan(),checkedAt).isPresent();
    }
    public List<State> forTenant(TenantId tenant){return jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=?",this::row,tenant.value());}
    public List<State> forPlans(TenantId tenant,List<String> ids){
        if(ids.isEmpty())return List.of();
        var args=new ArrayList<Object>();args.add(tenant.value());args.addAll(ids);
        return jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=? AND plan_id IN ("+String.join(",",Collections.nCopies(ids.size(),"?"))+")",this::row,args.toArray());
    }
    public List<State> due(Instant now) {return jdbc.query("SELECT * FROM optimization_policy WHERE "+SCHEDULED+" AND next_check_at<=? AND (lease_until IS NULL OR lease_until<?) ORDER BY next_check_at LIMIT 50",this::row,Timestamp.from(now),Timestamp.from(now));}
    public List<OptimizationPolicy.Economics> economics(AdPlan plan) {
        return jdbc.query("SELECT * FROM product_economics_profile WHERE tenant_id=? AND account_id=? AND aweme_id=?",
            (r,n)->new OptimizationPolicy.Economics(r.getString("product_id"),r.getBigDecimal("contribution_margin_rate"),r.getBigDecimal("refund_reserve_rate"),r.getBoolean("verified")),
            plan.tenantId().value(),plan.accountId().value(),plan.awemeId().value());
    }
    public void save(AdPlan plan,OptimizationPolicy policy) {
        save(plan,policy,get(plan.tenantId(),plan.id()).map(State::version).orElse(0L));
    }
    public void save(AdPlan plan,OptimizationPolicy policy,long expectedVersion) {
        save(plan,policy,expectedVersion,null);
    }
    public void save(AdPlan plan,OptimizationPolicy policy,long expectedVersion,String operator) {
        save(plan,policy,expectedVersion,null,null,operator);
    }
    public void applyCheckedRules(AdPlan plan,OptimizationRules rules,long version,JsonNode report,JsonNode facts,String operator) {
        save(plan,rules.policy(true),version,report,facts,operator);
    }

    public void confirmTransferredRules(AdPlan plan,State state,OptimizationRules rules,String operator,JsonNode verification) {
        save(plan,rules.policy(state.enabled()),state.version(),null,null,operator,true,verification);
    }

    public void pauseTransferredRules(AdPlan plan,State state,String operator) {
        pauseConfiguredRules(plan,state,operator);
    }

    /** A local stop only: retain independent blockers and staged values, and never contact the provider. */
    public void pauseConfiguredRules(AdPlan plan,State state,String operator) {
        tx.executeWithoutResult(status -> {
            boolean transfer=TRANSFER_REVIEW_HOLD.equals(state.holdReason());
            save(plan,state.policy().rules().policy(false),state.version(),null,null,operator,transfer,null);
            jdbc.update("UPDATE optimization_policy SET hold_reason=?,pending_rules_json=? WHERE tenant_id=? AND plan_id=?",
                    state.holdReason(),state.pendingRules()==null?null:encode(state.pendingRules()),state.tenant(),state.plan());
        });
    }

    public void pauseOrEditPausedRules(AdPlan plan,State state,OptimizationRules rules,String operator) {
        tx.executeWithoutResult(status -> {
            save(plan,rules.policy(false),state.version(),operator);
            if(state.enabled() && state.pendingRules()!=null)
                jdbc.update("UPDATE optimization_policy SET pending_rules_json=? WHERE tenant_id=? AND plan_id=?",
                    encode(state.pendingRules()),state.tenant(),state.plan());
        });
    }

    public void discardPendingRules(AdPlan plan,State state,String operator) {
        tx.executeWithoutResult(status -> {
            lockTenant(plan);
            var current=getLocked(state);
            if(current==null || current.version()!=state.version() || current.pendingRules()==null)
                throw new BizException(1804,"待生效修改已变化，请刷新详情");
            var now=Timestamp.from(Instant.now());
            invalidateUnsent(current,now,"待生效修改已放弃，原建议已失效",true);
            // Never clear a user's pause, a revoked grant, or a service/transfer restriction here.
            jdbc.update("""
                UPDATE optimization_policy SET pending_rules_json=NULL,policy_version=policy_version+1
                WHERE tenant_id=? AND plan_id=?
                """,current.tenant(),current.plan());
            if(automationStore!=null)automationStore.pendingRulesDiscarded(plan,current,operator,now.toInstant());
        });
    }

    public void deferRules(AdPlan plan,State state,OptimizationRules rules,String hold,String operator) {
        tx.executeWithoutResult(status -> {
            lockTenant(plan);
            var current=getLocked(state);
            if(current==null || current.version()!=state.version())throw new BizException(1804,"盯盘规则状态已变化，请刷新详情");
            var now=Timestamp.from(Instant.now());
            invalidateUnsent(current,now);
            if(hold!=null && ruleMetrics!=null)ruleMetrics.reset(current.tenant(),current.plan());
            jdbc.update("""
                UPDATE optimization_policy SET pending_rules_json=?, hold_reason=?, policy_version=policy_version+1
                WHERE tenant_id=? AND plan_id=?
                """,encode(rules),hold==null?current.holdReason():hold,current.tenant(),current.plan());
            if(automationStore!=null) {
                automationStore.ruleDeferred(plan,current,rules,operator,now.toInstant());
                if(scopedHold(hold) && !hold.equals(current.holdReason()))
                    automationStore.ruleSuspended(plan,current.version()+1,hold,now.toInstant());
            }
        });
    }

    public void suspend(AdPlan plan,State state,String hold) {
        tx.executeWithoutResult(status -> {
            if(scopedHold(hold))lockTenant(plan);
            var current=getLocked(state);
            if(current==null || current.version()!=state.version() || (!current.enabled() && !TERMINAL_HOLD.equals(hold)) || hold.equals(current.holdReason()))return;
            var now=Timestamp.from(Instant.now());
            invalidateUnsent(current,now);
            jdbc.update("""
                UPDATE optimization_policy SET hold_reason=?,policy_version=policy_version+1
                WHERE tenant_id=? AND plan_id=?
                """,hold,state.tenant(),state.plan());
            if(ruleMetrics!=null)ruleMetrics.reset(state.tenant(),state.plan());
            if(automationStore!=null)automationStore.ruleSuspended(plan,state.version()+1,hold,now.toInstant());
        });
    }

    private void lockTenant(AdPlan plan) {
        if(jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? FOR UPDATE",plan.tenantId().value()).isEmpty())
            throw new BizException(1802,"租户不存在");
    }

    private boolean scopedHold(String hold) {
        return AUTHORIZATION_HOLD.equals(hold) || SERVICE_HOLD.equals(hold);
    }

    private State getLocked(State state) {
        return jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=? AND plan_id=? FOR UPDATE",
            this::row,state.tenant(),state.plan()).stream().findFirst().orElse(null);
    }

    private void invalidateUnsent(State state,Timestamp now) {
        invalidateUnsent(state,now,"盯盘规则已暂停核对",false);
    }

    private void invalidateUnsent(State state,Timestamp now,String reason,boolean keepTrackingReviews) {
        if(automationStore!=null)automationStore.expireAdvice(state,reason+"，原建议已失效",now,keepTrackingReviews);
        jdbc.update("UPDATE optimization_outbox SET status='CANCELLED',updated_at=? WHERE tenant_id=? AND plan_id=? AND status='PENDING'",now,state.tenant(),state.plan());
        jdbc.update("UPDATE optimization_event SET status='SKIPPED',error_message=?,finished_at=? WHERE tenant_id=? AND plan_id=? AND status='READY'",reason,now,state.tenant(),state.plan());
    }

    /** Called with the account write lease held, before a manual plan operation. */
    public void invalidateForManualWrite(TenantId tenant,List<String> plans) {
        tx.executeWithoutResult(status -> {
            var now=Timestamp.from(Instant.now());
            for(String id:plans.stream().distinct().sorted().toList()) {
                var state=jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=? AND plan_id=? FOR UPDATE",
                    this::row,tenant.value(),id).stream().findFirst().orElse(null);
                if(state==null || !state.enabled() || (state.holdReason()!=null && !state.waitingForManualRefresh()))continue;
                invalidateUnsent(state,now,MANUAL_WRITE_REFRESH,true);
                jdbc.update("""
                    UPDATE optimization_policy SET policy_version=policy_version+1, next_check_at=?, last_success_at=NULL,
                        baseline_json=CASE WHEN ? THEN NULL ELSE baseline_json END
                    WHERE tenant_id=? AND plan_id=?
                    """,now,state.policy().rules()==null,state.tenant(),state.plan());
                if(ruleMetrics!=null && state.policy().rules()!=null)ruleMetrics.reset(state.tenant(),state.plan());
            }
        });
    }

    public void resumeRules(AdPlan plan,State paused,JsonNode report,JsonNode facts,String operator) {
        var policy=paused.policy();
        var resumed=new OptimizationPolicy(true,policy.mode(),policy.dailySpendLimit(),policy.maxLoss(),
            policy.minSpend(),policy.minOrders(),policy.persistenceWindows(),policy.conversionDelayMinutes(),
            policy.economics(),policy.automation(),policy.tactics(),policy.creativeGeneration(),policy.rules());
        save(plan,resumed,paused.version(),report,facts,operator);
    }
    private void save(AdPlan plan,OptimizationPolicy policy,long expectedVersion,JsonNode resumeReport,JsonNode resumeFacts,String operator) {
        save(plan,policy,expectedVersion,resumeReport,resumeFacts,operator,false,null);
    }
    private void save(AdPlan plan,OptimizationPolicy policy,long expectedVersion,JsonNode resumeReport,JsonNode resumeFacts,String operator,boolean transferReview,JsonNode verification) {
        tx.executeWithoutResult(s->{
            // A tenant row serializes first inserts and cross-plan shared economics changes.
            lockTenant(plan);
            var previous=jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=? AND plan_id=? FOR UPDATE",
                this::row,plan.tenantId().value(),plan.id().value()).stream().findFirst();
            long version=previous.map(State::version).orElse(0L);
            if(version!=expectedVersion)throw new BizException(1804,"盯盘设置已被更新，请重新加载设置后保存");
            String previousHold=previous.map(State::holdReason).orElse(null);
            if(transferReview ? !TRANSFER_REVIEW_HOLD.equals(previousHold) : transferHold(previousHold))
                throw new BizException(1804,"投放方式已变更，请在新计划确认盯盘规则");
            if(policy.rules()==null && previous.filter(state->state.policy().rules()!=null).isPresent())
                throw new BizException(1803,"请通过盯盘规则入口修改该计划");
            if(policy.enabled() && resumeReport==null
                && previous.filter(state->!state.enabled() && state.policy().rules()!=null).isPresent())
                throw new BizException(1803,"请先核对当天消耗，再确认恢复盯盘优化");
            var now=Timestamp.from(Instant.now());
            var prior=previous.orElse(null);
            boolean pausing=policy.rules()!=null && prior!=null && prior.enabled() && !policy.enabled();
            int expired=policy.rules()!=null && prior!=null && automationStore!=null
                ?automationStore.expireAdvice(prior,pausing?"盯盘优化已暂停，原建议已失效":"盯盘规则已更新，原建议已失效",now):0;
            for(var e:policy.economics()) {
                int changed=jdbc.update("UPDATE product_economics_profile SET contribution_margin_rate=?,refund_reserve_rate=?,verified=?,updated_at=? WHERE tenant_id=? AND account_id=? AND aweme_id=? AND product_id=?",
                    e.contributionMarginRate(),e.refundReserveRate(),e.verified(),now,plan.tenantId().value(),plan.accountId().value(),plan.awemeId().value(),e.productId());
                if(changed==0)jdbc.update("INSERT INTO product_economics_profile VALUES(?,?,?,?,?,?,?,?)",plan.tenantId().value(),plan.accountId().value(),plan.awemeId().value(),e.productId(),e.contributionMarginRate(),e.refundReserveRate(),e.verified(),now);
            }
            // Economics are shared across mode variants. Invalidate old advice and unsent revisions.
            if(policy.rules()!=null){
                jdbc.update("UPDATE optimization_policy SET policy_version=policy_version+1,result_json=NULL,last_error=NULL,next_check_at=? WHERE tenant_id=? AND plan_id=?",now,plan.tenantId().value(),plan.id().value());
                jdbc.update("UPDATE optimization_outbox SET status='CANCELLED',updated_at=? WHERE tenant_id=? AND plan_id=? AND status='PENDING'",now,plan.tenantId().value(),plan.id().value());
                jdbc.update("UPDATE optimization_event SET status='SKIPPED',error_message='盯盘规则已更新',finished_at=? WHERE tenant_id=? AND plan_id=? AND status='READY'",now,plan.tenantId().value(),plan.id().value());
            }else{
                jdbc.update("UPDATE optimization_policy SET policy_version=policy_version+1,result_json=NULL,last_error=NULL,next_check_at=? WHERE tenant_id=?",now,plan.tenantId().value());
                jdbc.update("UPDATE optimization_outbox SET status='CANCELLED',updated_at=? WHERE tenant_id=? AND status='PENDING'",now,plan.tenantId().value());
                jdbc.update("UPDATE optimization_event SET status='SKIPPED',error_message='盯盘设置或利润资料已更新',finished_at=? WHERE tenant_id=? AND status='READY'",now,plan.tenantId().value());
            }
            jdbc.update("UPDATE optimization_policy SET baseline_json=NULL,auto_paused_reason=NULL,auto_paused_at=NULL WHERE tenant_id=? AND plan_id=?",plan.tenantId().value(),plan.id().value());
            if(policy.rules()!=null || !"AUTO_LIMITED".equals(policy.mode())) {
                // A local edit while paused is not proof that a separate access/review block was resolved.
                String remainingHold=!transferReview && !policy.enabled() && policy.rules()!=null && lifecycleHold(previousHold)
                        ?previousHold:null;
                jdbc.update("UPDATE optimization_policy SET hold_reason=?,pending_rules_json=NULL WHERE tenant_id=? AND plan_id=?",
                        remainingHold,plan.tenantId().value(),plan.id().value());
            }
            int changed=jdbc.update("UPDATE optimization_policy SET enabled=?,config_json=?,next_check_at=? WHERE tenant_id=? AND plan_id=?",policy.enabled(),encode(policy.withEconomics(List.of())),now,plan.tenantId().value(),plan.id().value());
            if(changed==0)jdbc.update("INSERT INTO optimization_policy(tenant_id,plan_id,policy_version,enabled,config_json,next_check_at) VALUES(?,?,1,?,?,?)",plan.tenantId().value(),plan.id().value(),policy.enabled(),encode(policy.withEconomics(List.of())),now);
            if(ruleMetrics!=null)ruleMetrics.reset(plan.tenantId().value(),plan.id().value());
            if(policy.rules()!=null && automationStore!=null){
                OptimizationAutomationStore.PauseSnapshot snapshot=null;
                if(pausing){
                    String tenant=plan.tenantId().value(), id=plan.id().value();
                    var report=prior.result();
                    snapshot=new OptimizationAutomationStore.PauseSnapshot(
                        ruleMetrics==null?0:ruleMetrics.seconds(tenant,id,false),
                        automationStore.ruleSummary(tenant,id,false),
                        report==null?null:report.get("daily_spend"),
                        report==null?null:report.path("fetched_at").asText(report.path("observed_at").asText(null)));
                }
                if(verification==null)automationStore.ruleChanged(plan,policy,prior,snapshot,expired,resumeReport,operator,now.toInstant());
                else automationStore.ruleTransferConfirmed(plan,prior,policy,verification,operator,now.toInstant());
                if(resumeReport!=null){
                    jdbc.update("""
                        UPDATE optimization_policy SET result_json=?,last_check_at=?,last_success_at=?,baseline_json=?
                        WHERE tenant_id=? AND plan_id=?
                        """,encode(resumeReport),now,now,encode(resumeFacts),plan.tenantId().value(),plan.id().value());
                    automationStore.recordAdvice(get(plan.tenantId(),plan.id()).orElseThrow(),resumeReport);
                }
            }
        });
    }
    public boolean claim(State state,String owner,Instant now) {
        return jdbc.update("UPDATE optimization_policy SET lease_owner=?,lease_until=?,last_check_at=? WHERE tenant_id=? AND plan_id=? AND policy_version=? AND "+SCHEDULED+" AND (lease_until IS NULL OR lease_until<?)",
            owner,Timestamp.from(now.plusSeconds(180)),Timestamp.from(now),state.tenant(),state.plan(),state.version(),Timestamp.from(now))==1;
    }
    public Optional<Pending> pending(State s) {
        return jdbc.query("SELECT * FROM optimization_outbox WHERE tenant_id=? AND plan_id=? AND status='PENDING' ORDER BY created_at LIMIT 1",
            (r,n)->new Pending(r.getString("id"),r.getLong("policy_version"),r.getString("payload_json"),time(r,"created_at")),s.tenant(),s.plan()).stream().findFirst();
    }
    public Pending enqueue(State state,String owner,Map<String,Object> payload) {
        return tx.execute(s->{
            assertLease(state,owner);String id=(String)payload.get("request_id");var now=Instant.now();String body=encode(payload);
            jdbc.update("INSERT INTO optimization_outbox VALUES(?,?,?,?,?,'PENDING',0,?,?)",id,state.tenant(),state.plan(),state.version(),body,Timestamp.from(now),Timestamp.from(now));
            return new Pending(id,state.version(),body,now);
        });
    }
    private State assertLease(State s,String owner) {
        var rows=jdbc.query("SELECT * FROM optimization_policy WHERE tenant_id=? AND plan_id=? AND lease_owner=? AND policy_version=? AND lease_until>? FOR UPDATE",this::row,s.tenant(),s.plan(),owner,s.version(),Timestamp.from(Instant.now()));
        if(rows.isEmpty())throw new BizException(1803,"盯盘设置或采集租约已变化，等待下轮采集");
        return rows.getFirst();
    }
    public void complete(State state,String owner,Pending pending,JsonNode result) {
        tx.executeWithoutResult(s->{
            var locked=assertLease(state,owner);var now=Timestamp.from(Instant.now());
            if(state.basicOnly()!=result.path("basic_only").asBoolean() || state.basicOnly() &&
                    (result.path("effective_monitoring").asBoolean() || !result.path("recommendations").isEmpty()))
                throw new BizException(1803,"本轮仅可记录基础巡检，不执行经营规则");
            var prior=locked.result();
            if(state.policy().rules()!=null && result.hasNonNull("plan_checked_at")) {
                var checkedAt=Instant.parse(result.path("plan_checked_at").asText());
                // Compare under the lease lock: the caller's snapshot can predate another completed check.
                if(predatesVerifiedPause(locked,checkedAt)
                        || (prior!=null && prior.hasNonNull("plan_checked_at")
                            && !checkedAt.isAfter(Instant.parse(prior.path("plan_checked_at").asText())))) {
                    discard(state,pending.id());
                    return;
                }
                if(deliveryChange(state.tenant(),state.plan(),checkedAt).isPresent())
                    throw new BizException(1803,"投放状态已变化，等待最新检查");
            }
            if(jdbc.update("UPDATE optimization_outbox SET status='SENT',updated_at=? WHERE id=? AND tenant_id=? AND plan_id=? AND policy_version=? AND status='PENDING'",
                    now,pending.id(),state.tenant(),state.plan(),state.version())!=1)return;
            jdbc.update("UPDATE optimization_policy SET result_json=?,last_success_at=?,last_error=NULL WHERE tenant_id=? AND plan_id=? AND lease_owner=?",encode(result),now,state.tenant(),state.plan(),owner);
            if(automationStore!=null && state.policy().rules()!=null && result.hasNonNull("plan_checked_at"))
                automationStore.recordPatrol(state,result);
            if(state.basicOnly())return;
            var checkedState=state;
            if(state.waitingForManualRefresh() && state.pendingRules()==null && result.hasNonNull("plan_checked_at")
                && Set.of("DELIVERING","PAUSED").contains(result.path("plan_status").asText()) && !result.path("execution_pending").asBoolean()) {
                invalidateUnsent(state,now,MANUAL_WRITE_REFRESH,true);
                jdbc.update("UPDATE optimization_policy SET hold_reason=NULL,policy_version=policy_version+1,next_check_at=? WHERE tenant_id=? AND plan_id=?",
                    Timestamp.from(now.toInstant().plusSeconds(60)),state.tenant(),state.plan());
                checkedState=getLocked(state);
            }
            boolean restarted=result.hasNonNull("optimization_restarted_at")
                && (prior==null || !result.path("optimization_restarted_at").equals(prior.path("optimization_restarted_at")));
            if(state.policy().rules()!=null && (restarted || "PAUSED".equals(result.path("plan_status").asText()))) {
                if(ruleMetrics!=null)ruleMetrics.reset(state.tenant(),state.plan());
                if(automationStore!=null)automationStore.expireDeliveryAdvice(state);
            }
            if(ruleMetrics!=null)ruleMetrics.observed(checkedState,result);
            if(automationStore!=null)automationStore.recordAdvice(checkedState,result);
        });
    }
    public void discard(State s,String id) {jdbc.update("UPDATE optimization_outbox SET status='CANCELLED',updated_at=? WHERE id=? AND tenant_id=? AND plan_id=? AND status='PENDING'",Timestamp.from(Instant.now()),id,s.tenant(),s.plan());}
    public void disableMissing(State state,String owner) {
        tx.executeWithoutResult(s->{
            if(jdbc.update("UPDATE optimization_policy SET enabled=FALSE WHERE tenant_id=? AND plan_id=? AND lease_owner=? AND policy_version=?",state.tenant(),state.plan(),owner,state.version())==1)
                jdbc.update("UPDATE optimization_outbox SET status='CANCELLED',updated_at=? WHERE tenant_id=? AND plan_id=? AND status='PENDING'",Timestamp.from(Instant.now()),state.tenant(),state.plan());
        });
    }
    public void release(State s,String owner,String error) {
        tx.executeWithoutResult(txStatus->{
            var now=Instant.now();String safe=error==null?null:error.substring(0,Math.min(500,error.length()));
            jdbc.update("UPDATE optimization_policy SET lease_owner=NULL,lease_until=NULL,next_check_at=CASE WHEN policy_version=? THEN ? ELSE next_check_at END,last_error=CASE WHEN policy_version=? THEN ? ELSE last_error END WHERE tenant_id=? AND plan_id=? AND lease_owner=?",
                s.version(),Timestamp.from(now.plusSeconds(s.basicOnly()?300:s.policy().rules()!=null?60:error==null || s.error()!=null?300:60)),s.version(),safe,s.tenant(),s.plan(),owner);
            if(error!=null)jdbc.update("UPDATE optimization_outbox SET attempts=attempts+1,updated_at=? WHERE tenant_id=? AND plan_id=? AND status='PENDING'",Timestamp.from(now),s.tenant(),s.plan());
        });
    }
    public void prune() {jdbc.update("DELETE FROM optimization_outbox WHERE status<>'PENDING' AND updated_at<?",Timestamp.from(Instant.now().minus(Duration.ofDays(7))));}
}
