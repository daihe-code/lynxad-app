package com.lynx.ad.modules.agentops.infrastructure;

import com.fasterxml.jackson.databind.*;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.agentops.application.OptimizationInboxNotice;
import com.lynx.ad.modules.agentops.application.OptimizationPolicy;
import com.lynx.ad.modules.delivery.domain.model.AdPlan;
import com.lynx.ad.modules.delivery.domain.port.AdPlanRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable recommendation journal and account-wide write serialization. No network calls in transactions. */
@Repository
public class OptimizationAutomationStore {
    public record Event(String id,String tenant,String planId,String accountId,String planName,long version,String kind,String title,String evidence,
            JsonNode proposal,JsonNode report,String status,String error,JsonNode actual,Instant createdAt,Instant dispatchedAt,Instant finishedAt){}
    public record Page(List<Event> records,long total,int pageNum,int pageSize){}
    public record AccountLimit(String accountId,BigDecimal budgetLimit){}
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final TransactionTemplate tx;private final AdPlanRepository plans;
    public OptimizationAutomationStore(JdbcTemplate jdbc,ObjectMapper json,PlatformTransactionManager manager,AdPlanRepository plans){this.jdbc=jdbc;this.json=json;this.tx=new TransactionTemplate(manager);this.plans=plans;}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException("Invalid execution record",e);}}
    private JsonNode node(String value){try{return value==null?null:json.readTree(value);}catch(Exception e){throw new IllegalStateException("Invalid execution JSON",e);}}
    private Instant time(ResultSet r,String name)throws SQLException{var value=r.getTimestamp(name);return value==null?null:value.toInstant();}
    private Event row(ResultSet r,int ignored)throws SQLException{return new Event(r.getString("id"),r.getString("tenant_id"),r.getString("plan_id"),r.getString("account_id"),r.getString("plan_name"),r.getLong("policy_version"),r.getString("kind"),r.getString("title"),r.getString("evidence"),node(r.getString("proposal_json")),node(r.getString("report_json")),r.getString("status"),r.getString("error_message"),node(r.getString("actual_json")),time(r,"created_at"),time(r,"dispatched_at"),time(r,"finished_at"));}
    public Optional<Event> event(String tenant,String id){return jdbc.query("SELECT * FROM optimization_event WHERE tenant_id=? AND id=?",this::row,tenant,id).stream().findFirst();}
    public List<Event> pending(){return jdbc.query("SELECT * FROM optimization_event WHERE status IN ('READY','EXECUTING','VERIFY_PENDING') ORDER BY created_at LIMIT 30",this::row);}
    public boolean unresolved(String tenant,String account){return jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE tenant_id=? AND account_id=? AND status IN ('EXECUTING','VERIFY_PENDING','UNKNOWN') AND (kind IS NULL OR kind<>'MATERIAL_GENERATE')",Integer.class,tenant,account)>0;}
    public void recordAdvice(OptimizationStore.State state,JsonNode report){
        if(state.policy().rules()!=null && report instanceof com.fasterxml.jackson.databind.node.ObjectNode source){
            var snapshot=source.deepCopy();
            snapshot.set("rules",json.valueToTree(state.policy().rules()));
            report=snapshot;
        }
        var plan=plans.findById(new TenantId(state.tenant()),new PlanId(state.plan())).orElseThrow(()->new BizException(1405,"计划不存在"));
        if(state.policy().rules()!=null && report.path("rule_version").asText().equals("merchant-rules-v2")){recordMerchantAdvice(state,report,plan);return;}
        for(var item:report.path("recommendations")){
            var proposal=item.path("action");if(proposal.isMissingNode() || proposal.isNull())proposal=null;
            String window="DAILY_LIMIT".equals(proposal==null?null:proposal.path("cause").asText()) || "NEXT_DAY".equals(proposal==null?null:proposal.path("cause").asText())?report.path("observed_at").asText().substring(0,10):report.path("window_end").asText();
            String fingerprint=hash(encode(List.of(state.tenant(),state.plan(),state.version(),item.path("type").asText(),proposal==null?"":proposal.toString(),window,report.path("rule_version").asText())));
            if(jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE tenant_id=? AND fingerprint=?",Integer.class,state.tenant(),fingerprint)>0)continue;
            String id=UUID.randomUUID().toString(),kind=proposal==null?null:proposal.path("kind").asText();
            if(kind==null && state.policy().rules()!=null)kind="RULE_"+item.path("type").asText();
            boolean automatic=state.enabled() && "AUTO_LIMITED".equals(state.policy().mode()) && state.holdReason()==null && item.path("execution_allowed").asBoolean(false) && proposal!=null;
            String status=automatic?"READY":"RECOMMENDED",title=item.path("title").asText(),evidence=item.path("evidence").asText();
            jdbc.update("INSERT INTO optimization_event(id,tenant_id,plan_id,account_id,plan_name,fingerprint,policy_version,kind,title,evidence,proposal_json,report_json,status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",id,state.tenant(),state.plan(),plan.accountId().value(),plan.name().text(),fingerprint,state.version(),kind,title,evidence,proposal==null?null:encode(proposal),encode(report),status,Timestamp.from(Instant.now()));
            adviceNotice(id,state,plan,item,automatic,true);
        }
    }
    private void adviceNotice(String eventId,OptimizationStore.State state,AdPlan plan,JsonNode item,boolean automatic,boolean includeEvidence){
        var action=item.path("action");
        // A queued automatic pause is neither a request for confirmation nor a verified outcome.
        if(automatic && "PAUSE".equals(action.path("kind").asText()))return;
        String type=item.path("type").asText(),summary=item.path("title").asText();
        String title=switch(type){
            case "ROI_PROTECTION" -> "净成交 ROI 低于预期";
            case "RUNAWAY_RISK" -> "跑飞拦截待确认";
            case "E4-02" -> "净成交ROI走弱且低于要求".equals(summary) ? "净成交 ROI 低于预期" : "净成交 ROI 走弱";
            case "DELIVERY_OBSERVING" -> "盯盘观察提醒";
            default -> automatic?"自动调控建议已进入执行检查":"新的盯盘建议";
        };
        String evidence=item.path("evidence").asText();
        boolean detail=includeEvidence || "RUNAWAY_RISK".equals(type) || "ROI_PROTECTION".equals(type) || "E4-02".equals(type);
        // One advice notice per event. Preserve biz_id as the plan link, use the event UUID for exact status lookup.
        insertNotice(eventId,state.tenant(),state.plan(),"OPTIMIZATION_ADVICE",title,
                plan.name().text()+"："+summary+(detail && !evidence.isBlank()?"。"+evidence:""));
    }
    private void recordMerchantAdvice(OptimizationStore.State state,JsonNode report,com.lynx.ad.modules.delivery.domain.model.AdPlan plan){
        var active=new HashSet<String>();var now=Timestamp.from(Instant.now());
        for(var item:report.path("recommendations")){
            String type=item.path("type").asText(),object=item.path("object_id").asText(plan.qcPlanId().map(v->v.value()).orElse(state.plan()));
            String family=type.startsWith("E4-")||type.equals("ROI_PROTECTION")?"EFFECT":type.startsWith("GROWTH")?"GROWTH":type;
            String scope=state.version()+":"+family+":"+item.path("object_type").asText("PLAN")+":"+object;active.add(scope);
            var open=jdbc.query("SELECT * FROM optimization_event WHERE tenant_id=? AND plan_id=? AND scope_key=? AND (status IN ('RECOMMENDED','READY','EXECUTING','VERIFY_PENDING','UNKNOWN') OR (status='SUCCEEDED' AND EXISTS (SELECT 1 FROM optimization_review r WHERE r.tenant_id=optimization_event.tenant_id AND r.event_id=optimization_event.id AND r.status IN ('TRACKING','OBSERVING','WAITING_DATA')))) ORDER BY created_at DESC LIMIT 1",this::row,state.tenant(),state.plan(),scope);
            if(!open.isEmpty()){
                var existing=open.getFirst();if(existing.status().equals("RECOMMENDED"))jdbc.update("UPDATE optimization_event SET title=?,evidence=?,report_json=?,proposal_json=?,updated_at=? WHERE tenant_id=? AND id=? AND status='RECOMMENDED'",item.path("title").asText(),item.path("evidence").asText(),encode(report),item.hasNonNull("action")?encode(item.path("action")):null,now,state.tenant(),existing.id());
                continue;
            }
            String kind=item.hasNonNull("action")?item.path("action").path("kind").asText()
                : "DELIVERY_NO_ACTIVITY".equals(family) ? "RULE_NO_DELIVERY" : "RULE_"+family;
            String id=UUID.randomUUID().toString();
            boolean auto=item.path("execution_allowed").asBoolean()&&state.enabled()&&state.holdReason()==null
                && "PAUSE".equals(kind) && state.policy().rules().automaticPause(item.path("action").path("cause").asText());
            jdbc.update("INSERT INTO optimization_event(id,tenant_id,plan_id,account_id,plan_name,fingerprint,policy_version,kind,title,evidence,proposal_json,report_json,status,created_at,scope_key,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",id,state.tenant(),state.plan(),plan.accountId().value(),plan.name().text(),id,state.version(),kind,item.path("title").asText(),item.path("evidence").asText(),item.hasNonNull("action")?encode(item.path("action")):null,encode(report),auto?"READY":"RECOMMENDED",now,scope,now);
            boolean watching="RULE_DELIVERY_OBSERVING".equals(kind);
            boolean deliveryNotice=watching || "RULE_NO_DELIVERY".equals(kind) || "RULE_DELIVERY_BLOCKED".equals(kind)
                || "RULE_BUDGET_CONSTRAINT".equals(kind);
            adviceNotice(id,state,plan,item,auto,deliveryNotice);
        }
        // Missing/stale business evidence cannot close a previously observed business issue.
        for(var existing:jdbc.query("SELECT * FROM optimization_event WHERE tenant_id=? AND plan_id=? AND policy_version=? AND status='RECOMMENDED' AND scope_key IS NOT NULL",this::row,state.tenant(),state.plan(),state.version())){
            var keys=jdbc.queryForList("SELECT scope_key FROM optimization_event WHERE tenant_id=? AND id=?",String.class,state.tenant(),existing.id());
            if(keys.isEmpty()||active.contains(keys.getFirst()))continue;
            boolean superseded="RULE_NO_DELIVERY".equals(existing.kind()) && report.path("delivery_observation").isObject()
                && !existing.report().path("delivery_observation").isObject();
            if(!superseded && !resolvedMerchantAdvice(existing.kind(),keys.getFirst(),report))continue;
            jdbc.update("UPDATE optimization_event SET status='RESOLVED',finished_at=?,updated_at=?,error_message='最新可靠证据已不再支持原建议；未执行操作' WHERE tenant_id=? AND id=? AND status='RECOMMENDED'",now,now,state.tenant(),existing.id());
        }
    }

    private static boolean resolvedMerchantAdvice(String kind,String scope,JsonNode report) {
        var observation=report.path("delivery_observation");
        boolean hasVolume=observation.isObject()?observation.path("had_volume").asBoolean()
            :"ACTIVE".equals(report.path("delivery_check").path("activity").asText());
        return switch(Objects.toString(kind,"")) {
            case "RULE_DELIVERY_OBSERVING" -> hasVolume || "NO_DELIVERY".equals(report.path("state").asText());
            case "RULE_NO_DELIVERY" -> hasVolume;
            case "RULE_DELIVERY_BLOCKED" -> {
                String object=scope.split(":",3)[2];
                if(object.startsWith("PLAN:"))yield "DELIVERING".equals(report.path("plan_status").asText());
                boolean cleared=false;
                for(var verified:report.path("diagnostic_context").path("verified_deliverable"))
                    if(object.equals(verified.asText())){cleared=true;break;}
                yield cleared;
            }
            case "RULE_BUDGET_CONSTRAINT" -> "DELIVERING".equals(report.path("plan_status").asText()) && report.hasNonNull("platform_status");
            default -> report.path("complete").asBoolean()
                && (!(scope.contains(":EFFECT:") || scope.contains(":GROWTH:")) || report.path("diagnostics_ready").asBoolean());
        };
    }
    private static final String RULES_ENABLED_TITLE = "盯盘优化已开启";
    private static final String VERIFIED_ACTION = "status='SUCCEEDED' AND finished_at IS NOT NULL AND kind IN ('PAUSE','ENABLE','BUDGET','ROI','BOOST','MATERIAL_FOLLOW','MATERIAL_ADD','MATERIAL_REMOVE','PRODUCT_REMOVE')";
    private static final String FINDING = "(kind IS NULL OR kind NOT IN ('RULES_CHANGE','PATROL','EXTERNAL','RULE_SPEND_REMINDER','RULE_GROWTH_REVIEW','RULE_DELIVERY_OBSERVING'))";
    public record Revision(long number,Instant savedAt,Instant effectiveAt) {}
    public record Revisions(Revision active,Revision pending) {}

    // Only configuration saves identify a revision. A pause or a lease change is not a new configuration.
    public Revisions revisions(String tenant,String plan,long version,boolean pending) {
        var changes=jdbc.query("""
            SELECT policy_version,created_at,report_json FROM optimization_event
            WHERE tenant_id=? AND plan_id=? AND policy_version<=? AND kind='RULES_CHANGE'
            ORDER BY policy_version DESC,created_at DESC
            """,(rs,n)->new Object[]{rs.getLong(1),rs.getTimestamp(2).toInstant(),node(rs.getString(3))},tenant,plan,version);
        Revision draft=null;
        Instant activated=null;
        for(var row:changes){
            JsonNode report=(JsonNode)row[2];
            if(report==null || !report.hasNonNull("rules"))continue;
            String activity=report.path("activity").asText();
            var at=(Instant)row[1];
            if(activity.equals("EDIT_PENDING")){
                if(pending && draft==null)draft=new Revision((long)row[0],at,null);
                continue;
            }
            if(activity.equals("RESUME") && activated==null)activated=at;
            if(activity.equals("RESUME") && report.hasNonNull("activated_revision"))
                return new Revisions(new Revision(report.path("activated_revision").asLong(),
                    Instant.parse(report.path("saved_at").asText()),at),draft);
            if(!Set.of("ENABLE","EDIT","TRANSFER_REVIEW_REQUIRED","TRANSFER_REVIEW_CONFIRMED").contains(activity))continue;
            if(activated==null && report.path("enabled").asBoolean())activated=at;
            return new Revisions(new Revision((long)row[0],at,activated),draft);
        }
        return new Revisions(null,draft);
    }

    void ruleChanged(AdPlan p,OptimizationPolicy policy,OptimizationStore.State previous,PauseSnapshot snapshot,
                     int expired,JsonNode resumeReport,String operator,Instant at){
        long version=previous==null?1:previous.version()+1;
        boolean previouslyEnabled=previous!=null && previous.enabled();
        boolean resumed=resumeReport!=null && previous!=null && previous.policy().rules()!=null
            && (!previous.enabled() || OptimizationStore.lifecycleHold(previous.holdReason()));
        String activity=resumed?"RESUME":snapshot!=null?"PAUSE":previous==null || previous.policy().rules()==null?"ENABLE":"EDIT";
        var report=json.createObjectNode().put("rule_version","merchant-rules-v1").put("activity",activity)
            .put("operator",operator).put("enabled",policy.enabled());
        report.set("rules",json.valueToTree(policy.rules()));
        if(resumed && previous.pendingRules()!=null){
            var staged=revisions(p.tenantId().value(),p.id().value(),previous.version(),true).pending();
            if(staged!=null)report.put("activated_revision",staged.number()).put("saved_at",staged.savedAt().toString());
            report.set("previous_rules",json.valueToTree(previous.policy().rules()));
        }
        if("EDIT".equals(activity))report.set("previous_rules",json.valueToTree(previous.policy().rules()));
        if(snapshot!=null){
            report.set("pause_snapshot",json.valueToTree(snapshot));
            int pending=jdbc.queryForObject("""
                SELECT COUNT(*) FROM optimization_event WHERE tenant_id=? AND plan_id=?
                  AND status IN ('EXECUTING','VERIFY_PENDING','UNKNOWN')
                """,Integer.class,p.tenantId().value(),p.id().value());
            report.put("pending_count",pending);
        }
        if(resumed){
            String checkedAt=resumeReport.path("plan_checked_at").asText();
            if(!checkedAt.isBlank()){
                var check=json.createObjectNode().put("activity","RESUME_CHECK").put("operator","小灵");
                check.set("rules",report.get("rules"));
                for(String key:List.of("daily_spend","daily_committed_addition","fetched_at","plan_status","resume_outcome"))
                    check.set(key,resumeReport.get(key));
                ruleEntry(p,version,"恢复前核对","已核对当日消耗和广告投放状态。",check,Instant.parse(checkedAt));
            }
            report.set("resume_outcome",resumeReport.get("resume_outcome"));
            lastRulePause(p.tenantId().value(),p.id().value(),previous.version())
                .ifPresent(pause->report.put("paused_at",pause.pausedAt().toString()));
        }
        String title=resumed?"盯盘优化已恢复":policy.enabled()?("ENABLE".equals(activity)?RULES_ENABLED_TITLE:"盯盘规则已更新"):(previouslyEnabled?"盯盘优化已暂停":"盯盘规则已保存");
        String body=policy.enabled()?"净成交ROI要求不低于 "+policy.rules().roiFloor().stripTrailingZeros().toPlainString()+"；当天消耗 ¥"+policy.rules().spendReminder().stripTrailingZeros().toPlainString()+" 时提醒，达到 ¥"+policy.rules().spendProtection().stripTrailingZeros().toPlainString()+" 时"+(policy.rules().protectionAction().equals("AUTO_PAUSE")?"按授权自动暂停本计划。":"提醒你确认暂停。")
                :previouslyEnabled?"盯盘优化已暂停，已提交操作继续核对。":"规则已保存，盯盘优化仍为暂停状态。";
        if(policy.enabled())body+="跑飞拦截：最近 "+policy.rules().runawayMinutes()+" 分钟消耗达到 ¥"
            +policy.rules().runawaySpend().stripTrailingZeros().toPlainString()+" 且净成交ROI低于目标时，"
            +(policy.rules().automaticPause("RUNAWAY")?"核实后自动暂停本计划。":"提醒你确认暂停。");
        ruleEntry(p,version,title,body,report,at);
        if(expired>0){
            var invalidated=json.createObjectNode().put("activity","ADVICE_EXPIRED").put("operator","系统").put("expired_count",expired);
            ruleEntry(p,version,"旧建议失效",expired+(snapshot!=null?" 项未执行建议因暂停盯盘优化而失效。":" 项未执行建议因规则更新而失效。"),invalidated,at.plus(1,java.time.temporal.ChronoUnit.MICROS));
        }
        if(policy.enabled()||previouslyEnabled)notice(p.tenantId().value(),p.id().value(),"OPTIMIZATION_RULES",title,p.name().text()+"："+body);
    }
    void pendingRulesDiscarded(AdPlan plan,OptimizationStore.State prior,String operator,Instant at) {
        var report=json.createObjectNode().put("activity","DISCARD_PENDING").put("operator",operator);
        report.set("rules",json.valueToTree(prior.pendingRules()));
        ruleEntry(plan,prior.version()+1,"已放弃待生效修改","原有暂停和执行限制保持不变。",report,at);
    }

    void ruleDeferred(AdPlan plan,OptimizationStore.State prior,com.lynx.ad.modules.agentops.application.OptimizationRules rules,String operator,Instant at) {
        var report=json.createObjectNode().put("activity","EDIT_PENDING").put("operator",operator);
        report.set("rules",json.valueToTree(rules));
        report.set("previous_rules",json.valueToTree(prior.policy().rules()));
        ruleEntry(plan,prior.version()+1,"已保存待生效规则","完成核对后可确认生效。",report,at);
    }

    void ruleTransferConfirmed(AdPlan plan,OptimizationStore.State previous,OptimizationPolicy policy,JsonNode verification,String operator,Instant at) {
        var report=json.createObjectNode().put("activity","TRANSFER_REVIEW_CONFIRMED").put("operator",operator).put("enabled",policy.enabled());
        report.set("rules",json.valueToTree(policy.rules()));
        report.set("previous_rules",json.valueToTree(previous.policy().rules()));
        report.set("verification",verification);
        String title="转投规则已核对";
        String body=policy.enabled()?"已核对新投放方式、计划状态和当天消耗。规则已确认，广告投放状态未改变。"
                :"规则已核对并保存，盯盘仍保持暂停，广告投放状态未改变。";
        ruleEntry(plan,previous.version()+1,title,body,report,at);
        notice(plan.tenantId().value(),plan.id().value(),"OPTIMIZATION_RULES",title,plan.name().text()+"："+body);
    }

    public record TransferReview(Instant changedAt,String sourceMode,String targetMode,long version) {}
    void ruleTransferStaged(com.lynx.ad.modules.delivery.infrastructure.persistence.PlanTransferStore.ModeTransferred transfer,
            long version,com.lynx.ad.modules.agentops.application.OptimizationRules rules,Instant at) {
        var target=plans.findById(transfer.tenant(),new PlanId(transfer.target())).orElse(null);
        if(target==null)return;
        var sourceMode=plans.findById(transfer.tenant(),new PlanId(transfer.source())).map(p->p.setting().bidType().name()).orElse(null);
        var report=json.createObjectNode().put("activity","TRANSFER_REVIEW_REQUIRED")
            .put("source_mode",sourceMode).put("target_mode",target.setting().bidType().name());
        report.set("rules",json.valueToTree(rules));
        ruleEntry(target,version,"投放方式已变更","旧自动执行授权已冻结，经营规则须重新核对，广告投放状态不由此操作改变。",report,at);
    }
    public TransferReview transferReview(String tenant,String plan) {
        return jdbc.query("""
            SELECT created_at,policy_version,report_json FROM optimization_event
            WHERE tenant_id=? AND plan_id=? AND kind='RULES_CHANGE' AND title='投放方式已变更'
            ORDER BY created_at DESC LIMIT 1
            """,(r,n)->{
                var report=node(r.getString("report_json"));
                return new TransferReview(time(r,"created_at"),report.path("source_mode").asText(null),
                    report.path("target_mode").asText(null),r.getLong("policy_version"));
            },tenant,plan).stream().findFirst().orElse(null);
    }

    /** Summarize consecutive checks, not every scheduler invocation. Called under the observation lease. */
    void recordPatrol(OptimizationStore.State state,JsonNode result) {
        String status=result.path("plan_status").asText();
        if(status.isBlank() || "UNKNOWN".equals(status))return;
        var at=Instant.parse(result.path("plan_checked_at").asText());
        var checks=com.lynx.ad.modules.agentops.application.OptimizationPatrol.checks(result,null,state.basicOnly(),state.policy().rules());
        var signature=hash(encode(List.of(status,result.path("platform_status").asText(),state.basicOnly(),result.path("delivery_pause_source").asText(),
            checks.stream().map(c->List.of(c.code(),c.status(),c.result())).toList())));
        var report=json.createObjectNode().put("activity","PATROL").put("signature",signature)
            .put("checked_at",at.toString()).put("basic_only",state.basicOnly()).put("plan_status",status);
        // Keep only evidence for this interval, never the full diagnostic payload or today's live view.
        report.put("check_count",1);
        report.set("rules",json.valueToTree(state.policy().rules()));
        for(String field:List.of("platform_status","delivery_pause_source","source_as_of","fetched_at","effective_monitoring"))
            if(result.hasNonNull(field))report.set(field,result.get(field));
        if(result.path("complete").asBoolean() && result.hasNonNull("daily_spend") && result.hasNonNull("fetched_at")) {
            report.put("complete",true).put("daily_spend",result.get("daily_spend").asText())
                .put("first_daily_spend",result.get("daily_spend").asText());
            if(result.hasNonNull("daily_net_revenue"))report.put("daily_net_revenue",result.get("daily_net_revenue").asText());
        }
        if(result.path("diagnostics_ready").asBoolean() && result.hasNonNull("actual_net_roi"))
            report.put("actual_net_roi",result.get("actual_net_roi").asText());
        var patrol=report.putArray("patrol");
        checks.forEach(check->patrol.addObject().put("code",check.code()).put("scope",check.scope()).put("status",check.status())
            .put("result",check.result()).put("lastSuccessAt",Objects.toString(check.lastSuccessAt(),null))
            .put("dataAsOf",Objects.toString(check.dataAsOf(),null)).put("fetchedAt",Objects.toString(check.fetchedAt(),null)));
        var prior=jdbc.query("""
            SELECT * FROM optimization_event WHERE tenant_id=? AND plan_id=? AND scope_key='PATROL' AND kind='PATROL'
            ORDER BY created_at DESC,id DESC LIMIT 1
            """,this::row,state.tenant(),state.plan()).stream().findFirst().orElse(null);
        if(prior!=null && !at.isAfter(prior.finishedAt()))return;
        var zone=ZoneId.of("Asia/Shanghai");
        if(prior!=null && state.error()==null && prior.version()==state.version() && signature.equals(prior.report().path("signature").asText())
                && prior.report().path("check_count").asInt()>0
                && prior.createdAt().atZone(zone).toLocalDate().equals(at.atZone(zone).toLocalDate())
                && prior.report().path("effective_monitoring").equals(report.path("effective_monitoring"))
                && prior.report().hasNonNull("daily_net_revenue")==report.hasNonNull("daily_net_revenue")
                && at.isBefore(prior.createdAt().plus(java.time.Duration.ofHours(1))) && at.isBefore(prior.finishedAt().plusSeconds(900))) {
            report.put("check_count",prior.report().path("check_count").asInt()+1);
            if(prior.report().hasNonNull("first_daily_spend"))report.set("first_daily_spend",prior.report().get("first_daily_spend"));
            jdbc.update("UPDATE optimization_event SET report_json=?,finished_at=? WHERE tenant_id=? AND id=?",
                encode(report),Timestamp.from(at),state.tenant(),prior.id());
            return;
        }
        var plan=plans.findById(new TenantId(state.tenant()),new PlanId(state.plan())).orElseThrow(()->new BizException(1405,"计划不存在"));
        var id=UUID.randomUUID().toString();var ts=Timestamp.from(at);
        jdbc.update("INSERT INTO optimization_event(id,tenant_id,plan_id,account_id,plan_name,fingerprint,policy_version,kind,title,evidence,report_json,status,created_at,finished_at,scope_key) VALUES(?,?,?,?,?,?,?,?,?,?,?,'SUCCEEDED',?,?,'PATROL')",
            id,state.tenant(),state.plan(),plan.accountId().value(),plan.name().text(),id,state.version(),"PATROL","巡检摘要",
            state.basicOnly()?"已回读计划状态；经营规则未运行。":"已回读计划状态；各项覆盖范围及数据限制见检查明细。",encode(report),ts,ts);
    }

    void ruleSuspended(AdPlan plan,long version,String reason,Instant at) {
        String body=switch(reason) {
            case OptimizationStore.AUTHORIZATION_HOLD -> "广告账户授权不可用，恢复后请重新核对盯盘规则。";
            case OptimizationStore.WRITE_HOLD -> "平台拒绝写入，可读数据继续检查并提醒。恢复写权限后请重新核对自动保护。";
            case OptimizationStore.SERVICE_HOLD -> "盯盘服务已到期，续订后请重新核对盯盘规则。";
            default -> "广告计划已结束，历史记录仍可查看。";
        };
        var report=json.createObjectNode().put("activity","SUSPENDED").put("operator","系统").put("reason",reason);
        ruleEntry(plan,version,OptimizationStore.WRITE_HOLD.equals(reason)?"自动执行已暂停":"盯盘优化已停止",body,report,at);
        boolean accountIssue=OptimizationStore.AUTHORIZATION_HOLD.equals(reason);
        if(!accountIssue && !OptimizationStore.SERVICE_HOLD.equals(reason))return;
        String tenant=plan.tenantId().value();
        String scope=accountIssue?plan.accountId().value():tenant;
        String date=at.atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
        String noticeId=UUID.nameUUIDFromBytes(encode(List.of("optimization-suspension",tenant,scope,reason,date))
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        // The caller holds the tenant row lock across plans, so repeated detections share one inbox item.
        if(!jdbc.queryForList("SELECT id FROM notification WHERE id=?",noticeId).isEmpty())return;
        String type=accountIssue?"OPTIMIZATION_ACCOUNT_HOLD":"OPTIMIZATION_SERVICE_HOLD";
        String title=accountIssue?"盯盘优化受限：广告账户授权":"盯盘优化受限：服务到期";
        jdbc.update("INSERT INTO notification(id,tenant_id,channel,title,body,biz_type,biz_id,sent_at) VALUES(?,?,'INBOX',?,?,?,?,?)",
            noticeId,tenant,title,body,type,accountIssue?plan.id().value():null,Timestamp.from(at));
    }

    private void ruleEntry(AdPlan p,long version,String title,String evidence,JsonNode report,Instant at){
        String id=UUID.randomUUID().toString();
        var timestamp=Timestamp.from(at);
        jdbc.update("INSERT INTO optimization_event(id,tenant_id,plan_id,account_id,plan_name,fingerprint,policy_version,kind,title,evidence,report_json,status,created_at,finished_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,'SUCCEEDED',?,?)",
            id,p.tenantId().value(),p.id().value(),p.accountId().value(),p.name().text(),id,version,"RULES_CHANGE",title,evidence,encode(report),timestamp,timestamp);
    }
    public record RuleSummary(long found,long completed,long protectedCount){}
    public record PauseSnapshot(long effectiveSeconds,RuleSummary summary,JsonNode dailySpend,String dataAt){}
    public record PausedRules(Instant pausedAt,PauseSnapshot snapshot){}
    public Optional<PausedRules> lastRulePause(String tenant,String plan,long version){
        return jdbc.query("""
            SELECT created_at,report_json FROM optimization_event
            WHERE tenant_id=? AND plan_id=? AND policy_version<=? AND kind='RULES_CHANGE'
              AND title IN ('盯盘优化已暂停','盯盘优化已关闭')
            ORDER BY policy_version DESC LIMIT 1
            """,(r,n)->{
                var report=node(r.getString("report_json"));
                var snapshot=report==null?null:report.get("pause_snapshot");
                return new PausedRules(time(r,"created_at"),snapshot==null?null:json.convertValue(snapshot,PauseSnapshot.class));
            },tenant,plan,version).stream().findFirst();
    }
    public RuleSummary ruleSummary(String tenant,String plan,boolean today){
        String found=FINDING;
        String done=VERIFIED_ACTION;
        var args=new ArrayList<Object>();
        if(today){
            var midnight=Timestamp.from(LocalDate.now(ZoneId.of("Asia/Shanghai")).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant());
            found+=" AND created_at>=?";done+=" AND finished_at>=?";
            args.addAll(List.of(midnight,midnight,midnight));
        }
        String sql="SELECT COALESCE(SUM(CASE WHEN "+found+" THEN 1 ELSE 0 END),0) AS found,"
            +" COALESCE(SUM(CASE WHEN "+done+" THEN 1 ELSE 0 END),0) AS completed,"
            +" COALESCE(SUM(CASE WHEN "+done+" AND kind='PAUSE' THEN 1 ELSE 0 END),0) AS protected_count"
            +" FROM optimization_event WHERE tenant_id=? AND plan_id=? AND (kind IS NULL OR kind<>'PATROL')";
        args.addAll(List.of(tenant,plan));
        return jdbc.queryForObject(sql,(r,n)->new RuleSummary(r.getLong("found"),r.getLong("completed"),r.getLong("protected_count")),args.toArray());
    }
    public List<Event> rulePending(String tenant,String plan){return jdbc.query("SELECT * FROM optimization_event WHERE tenant_id=? AND plan_id=? AND status IN ('EXECUTING','VERIFY_PENDING','UNKNOWN') ORDER BY created_at DESC LIMIT 20",this::row,tenant,plan);}
    public List<Event> recentVerifiedActions(String tenant,String plan,boolean today,Instant until){
        String sql="SELECT * FROM optimization_event WHERE tenant_id=? AND plan_id=? AND "+VERIFIED_ACTION+" AND finished_at<=?";
        var args=new ArrayList<Object>(List.of(tenant,plan,Timestamp.from(until==null?Instant.now():until)));
        if(today){sql+=" AND finished_at>=?";args.add(Timestamp.from(LocalDate.now(ZoneId.of("Asia/Shanghai")).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant()));}
        return jdbc.query(sql+" ORDER BY finished_at DESC,id DESC LIMIT 3",this::row,args.toArray());
    }
    public List<Event> ruleActions(String tenant,String plan,long version){return jdbc.query("SELECT * FROM optimization_event WHERE tenant_id=? AND plan_id=? AND policy_version=? AND status IN ('RECOMMENDED','READY') ORDER BY created_at DESC LIMIT 30",this::row,tenant,plan,version);}
    public void expireDeliveryAdvice(OptimizationStore.State state) {
        expireAdvice(state,"广告投放状态已变化，原建议已失效",Timestamp.from(Instant.now()));
    }
    int expireAdvice(OptimizationStore.State state,String reason,Timestamp now) {
        return expireAdvice(state,reason,now,false);
    }
    int expireAdvice(OptimizationStore.State state,String reason,Timestamp now,boolean keepTrackingReviews) {
        jdbc.update("""
            UPDATE optimization_confirmation SET status='NOT_SENT'
            WHERE tenant_id=? AND plan_id=? AND status='RESERVED' AND event_id IN (
                SELECT id FROM optimization_event WHERE tenant_id=? AND plan_id=? AND policy_version=? AND status='READY'
            )
            """,state.tenant(),state.plan(),state.tenant(),state.plan(),state.version());
        return jdbc.update("""
            UPDATE optimization_event SET status='RESOLVED',error_message=?,finished_at=?,updated_at=?
            WHERE tenant_id=? AND plan_id=? AND policy_version=? AND status IN ('RECOMMENDED','READY')
              AND NOT EXISTS (
                SELECT 1 FROM optimization_review r WHERE r.tenant_id=optimization_event.tenant_id AND r.event_id=optimization_event.id
                  AND (r.action_at IS NOT NULL OR r.content_work_id IS NOT NULL OR (? AND r.status='TRACKING'))
              )
            """,reason,now,now,state.tenant(),state.plan(),state.version(),keepTrackingReviews);
    }
    public Instant latestRuleStartedAt(String tenant, String plan) {
        var latest = jdbc.queryForObject("""
            SELECT MAX(created_at) FROM optimization_event
            WHERE tenant_id=? AND plan_id=? AND kind='RULES_CHANGE' AND status='SUCCEEDED'
              AND title IN (?, '盯盘优化已恢复')
            """, Timestamp.class, tenant, plan, RULES_ENABLED_TITLE);
        return latest == null ? firstRuleEnabledAt(tenant, plan) : latest.toInstant();
    }

    public Instant firstRuleEnabledAt(String tenant, String plan) {
        return jdbc.query("""
            SELECT created_at, title, report_json FROM optimization_event
            WHERE tenant_id=? AND plan_id=? AND kind='RULES_CHANGE' AND status='SUCCEEDED'
              AND title IN (?, '盯盘规则已更新', '转投规则已核对')
            ORDER BY created_at
            """, rows -> {
            while (rows.next()) {
                if (RULES_ENABLED_TITLE.equals(rows.getString("title"))) return time(rows, "created_at");
                // Early rule records used the update title for both activation and edits.
                JsonNode report = node(rows.getString("report_json"));
                if (report != null && (!report.has("activity") || "TRANSFER_REVIEW_CONFIRMED".equals(report.path("activity").asText())) && report.path("enabled").asBoolean()) {
                    return time(rows, "created_at");
                }
            }
            return null;
        }, tenant, plan, RULES_ENABLED_TITLE);
    }

    public Page ruleHistory(String tenant,String plan,String category,int days,int page,int size){
        boolean metric=Set.of("FOUND","COMPLETED","PROTECTION").contains(category);
        if(page<1 || size<1 || size>50 || days<1 || days>180 || !metric && !Set.of("ALL","KEY","PATROL","RISK","GROWTH","RULES").contains(category))throw new BizException(1802,"工作记录筛选范围不正确");
        boolean finished=category.equals("COMPLETED") || category.equals("PROTECTION");
        String sql=" FROM optimization_event WHERE tenant_id=? AND plan_id=?";
        var args=new ArrayList<Object>(List.of(tenant,plan));
        if(!metric || days==1){
            sql+=finished?" AND finished_at>=?":" AND created_at>=?";
            var zone=ZoneId.of("Asia/Shanghai");
            args.add(Timestamp.from(LocalDate.now(zone).minusDays(days-1).atStartOfDay(zone).toInstant()));
        }
        sql+=switch(category){
            case "FOUND"->" AND "+FINDING;
            case "COMPLETED"->" AND "+VERIFIED_ACTION;
            case "PROTECTION"->" AND "+VERIFIED_ACTION+" AND kind='PAUSE'";
            case "KEY"->" AND (kind IS NULL OR kind NOT IN ('PATROL','RULES_CHANGE'))";
            case "PATROL"->" AND kind='PATROL'";case "RULES"->" AND kind='RULES_CHANGE'";case "GROWTH"->" AND kind IN ('BUDGET','ROI','BOOST','MATERIAL_FOLLOW','MATERIAL_GENERATE','MATERIAL_ADD','RULE_GROWTH_REVIEW','RULE_GROWTH','RULE_BUDGET_CONSTRAINT')";case "RISK"->" AND (kind IS NULL OR kind IN ('PAUSE','MATERIAL_REMOVE','PRODUCT_REMOVE','RULE_SPEND_REMINDER','RULE_ROI_PROTECTION','RULE_RUNAWAY_RISK','RULE_RUNAWAY_CHECK','RULE_EFFECT','RULE_NO_DELIVERY'))";default->"";};
        if(category.equals("ALL") || category.equals("KEY")){
            // Read the plan command ledger only; a difference between two polls is not evidence of a manual action.
            sql=" FROM (SELECT id,tenant_id,plan_id,account_id,plan_name,policy_version,kind,title,evidence,"
                +"proposal_json,report_json,status,error_message,actual_json,created_at,dispatched_at,finished_at"+sql+" "+"""
                UNION ALL SELECT id,tenant_id,ad_plan_id,NULL,NULL,0,'EXTERNAL',
                CASE WHEN action_type='MANUAL_DISABLE' THEN '人工暂停广告' ELSE '人工恢复广告' END,
                '来源：计划操作记录。此操作不计入盯盘完成数。',NULL,'{}','EXTERNAL',NULL,NULL,snapshot_ts,NULL,snapshot_ts
                FROM agent_action WHERE tenant_id=? AND ad_plan_id=? AND snapshot_ts>=?
                AND action_type IN ('MANUAL_ENABLE','MANUAL_DISABLE') AND result='DONE'
                ) combined
                """;
            args.addAll(List.of(tenant,plan,args.get(2)));
        }
        long count=jdbc.queryForObject("SELECT COUNT(*)"+sql,Long.class,args.toArray());args.add(size);args.add((long)(page-1)*size);
        return new Page(jdbc.query("SELECT *"+sql+" ORDER BY "+(finished?"finished_at":"created_at")+" DESC,id DESC LIMIT ? OFFSET ?",this::row,args.toArray()),count,page,size);
    }
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    public void notice(String tenant,String plan,String type,String title,String body){
        insertNotice(UUID.randomUUID().toString(),tenant,plan,type,title,body);
    }
    private void insertNotice(String id,String tenant,String plan,String type,String title,String body){
        jdbc.update("INSERT INTO notification(id,tenant_id,channel,title,body,biz_type,biz_id,sent_at) VALUES(?,?,'INBOX',?,?,?,?,?)",
            id,tenant,title,body,type,plan,Timestamp.from(Instant.now()));
    }
    private void ensureAccount(String tenant,String account){
        if(jdbc.queryForList("SELECT id FROM sys_tenant WHERE id=? FOR UPDATE",tenant).isEmpty())throw new BizException(1802,"租户不存在");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM optimization_account_guard WHERE tenant_id=? AND account_id=?",Integer.class,tenant,account)==0)jdbc.update("INSERT INTO optimization_account_guard(tenant_id,account_id) VALUES(?,?)",tenant,account);
    }
    public boolean claimAccount(String tenant,String account,String owner){return Boolean.TRUE.equals(tx.execute(s->{ensureAccount(tenant,account);var now=Instant.now();return jdbc.update("UPDATE optimization_account_guard SET lease_owner=?,lease_until=? WHERE tenant_id=? AND account_id=? AND (lease_until IS NULL OR lease_until<?)",owner,Timestamp.from(now.plusSeconds(180)),tenant,account,Timestamp.from(now))==1;}));}
    public boolean manualWriteActive(String tenant,String account){
        return jdbc.queryForObject("SELECT COUNT(*) FROM optimization_account_guard WHERE tenant_id=? AND account_id=? AND lease_owner LIKE 'manual:%' AND lease_until>?",
            Integer.class,tenant,account,Timestamp.from(Instant.now()))>0;
    }
    public void releaseAccount(String tenant,String account,String owner){jdbc.update("UPDATE optimization_account_guard SET lease_owner=NULL,lease_until=NULL WHERE tenant_id=? AND account_id=? AND lease_owner=?",tenant,account,owner);}
    public BigDecimal limit(String tenant,String account){var rows=jdbc.query("SELECT budget_limit FROM optimization_account_guard WHERE tenant_id=? AND account_id=?",(r,n)->r.getBigDecimal(1),tenant,account);return rows.isEmpty()?null:rows.getFirst();}
    public List<AccountLimit> limits(String tenant){return jdbc.query("SELECT account_id,budget_limit FROM optimization_account_guard WHERE tenant_id=?",(r,n)->new AccountLimit(r.getString(1),r.getBigDecimal(2)),tenant);}
    public List<Event> unreviewed(){return jdbc.query("SELECT e.* FROM optimization_event e LEFT JOIN optimization_review r ON r.tenant_id=e.tenant_id AND r.event_id=e.id WHERE r.id IS NULL AND e.status='SUCCEEDED' AND e.kind IN ('BUDGET','ROI','PAUSE','ENABLE','BOOST','MATERIAL_FOLLOW','MATERIAL_ADD','MATERIAL_REMOVE','PRODUCT_REMOVE') AND e.report_json LIKE '%merchant-rules-v2%' ORDER BY e.created_at LIMIT 20",this::row);}
    public void setLimit(String tenant,String account,BigDecimal limit){
        if(limit==null || limit.compareTo(new BigDecimal("50"))<0 || limit.compareTo(new BigDecimal("999999999"))>0 || limit.stripTrailingZeros().scale()>2)throw new BizException(1802,"账户总日预算上限须为50–999999999元，最多两位小数");
        tx.executeWithoutResult(s->{ensureAccount(tenant,account);if(jdbc.update("UPDATE optimization_account_guard SET budget_limit=? WHERE tenant_id=? AND account_id=? AND (lease_until IS NULL OR lease_until<?)",limit,tenant,account,Timestamp.from(Instant.now()))!=1)throw new BizException(1803,"账户操作处理中，请稍后调整上限");});
    }
    public void hold(String tenant,List<String> ids,String reason){tx.executeWithoutResult(s->{
        for(String id:ids){int changed=jdbc.update("UPDATE optimization_policy SET hold_reason=?,policy_version=policy_version+1,auto_paused_reason=NULL,auto_paused_at=NULL WHERE tenant_id=? AND plan_id=? AND hold_reason IS NULL",reason,tenant,id);
            jdbc.update("UPDATE optimization_event SET status='SKIPPED',error_message=?,finished_at=? WHERE tenant_id=? AND plan_id=? AND status='READY'",reason,Timestamp.from(Instant.now()),tenant,id);
            jdbc.update("UPDATE optimization_outbox SET status='CANCELLED',updated_at=? WHERE tenant_id=? AND plan_id=? AND status='PENDING'",Timestamp.from(Instant.now()),tenant,id);
            if(changed>0){
                var name=plans.findById(new TenantId(tenant),new PlanId(id)).map(AdPlan::name).map(nameValue->nameValue.text()).orElse(null);
                var copy=OptimizationInboxNotice.hold(name,reason);
                notice(tenant,id,"OPTIMIZATION_TAKEOVER",copy.title(),copy.body());
            }
        }
    });}
    public void baseline(OptimizationStore.State state,JsonNode facts){jdbc.update("UPDATE optimization_policy SET baseline_json=? WHERE tenant_id=? AND plan_id=? AND policy_version=? AND baseline_json IS NULL",encode(facts),state.tenant(),state.plan(),state.version());}
    public int actionsToday(String tenant,String plan){var start=LocalDate.now(ZoneId.of("Asia/Shanghai")).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();return jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE tenant_id=? AND plan_id=? AND dispatched_at>=? AND kind<>'PAUSE'",Integer.class,tenant,plan,Timestamp.from(start));}
    /** Reserve the full budget even for unknown/ended tasks; do not spend the same allowance twice. */
    public BigDecimal extraBudgetToday(String tenant,String plan){var start=LocalDate.now(ZoneId.of("Asia/Shanghai")).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();return jdbc.query("SELECT proposal_json FROM optimization_event WHERE tenant_id=? AND plan_id=? AND dispatched_at>=? AND kind IN ('BOOST','MATERIAL_FOLLOW')",(r,n)->new BigDecimal(node(r.getString(1)).path("budget").asText()),tenant,plan,Timestamp.from(start)).stream().reduce(BigDecimal.ZERO,BigDecimal::add);}
    public void rememberBefore(Event event,JsonNode facts){
        if(!event.report().path("rule_version").asText().equals("merchant-rules-v2"))return;
        var report=event.report().deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)report).set("pre_action_facts",facts);
        if(jdbc.update("UPDATE optimization_event SET report_json=? WHERE tenant_id=? AND id=? AND status='READY'",encode(report),event.tenant(),event.id())!=1)throw new BizException(1803,"修改前事实无法保存，暂不提交平台");
    }
    public void intent(Event event,JsonNode intent){var actual=json.createObjectNode();actual.set("operation",intent);if(jdbc.update("UPDATE optimization_event SET actual_json=? WHERE tenant_id=? AND id=? AND status='EXECUTING' AND actual_json IS NULL",encode(actual),event.tenant(),event.id())!=1)throw new BizException(1803,"执行意图无法持久化，不提交平台");}
    public boolean dispatch(Event event,String owner){return Boolean.TRUE.equals(tx.execute(s->{
        var guarded=jdbc.queryForList("SELECT account_id FROM optimization_account_guard WHERE tenant_id=? AND account_id=? AND lease_owner=? AND lease_until>? FOR UPDATE",event.tenant(),event.accountId(),owner,Timestamp.from(Instant.now()));
        var policy=jdbc.queryForList("SELECT plan_id FROM optimization_policy WHERE tenant_id=? AND plan_id=? AND policy_version=? AND enabled=TRUE AND hold_reason IS NULL FOR UPDATE",event.tenant(),event.planId(),event.version());
        if(guarded.isEmpty() || policy.isEmpty())return false;
        return jdbc.update("UPDATE optimization_event SET status='EXECUTING',dispatched_at=? WHERE tenant_id=? AND id=? AND status='READY'",Timestamp.from(Instant.now()),event.tenant(),event.id())==1;
    }));}
    public void finish(Event event,String status,String error,JsonNode actual){
        finish(event,status,error,actual,status);
    }
    // The journal records both preflight skips and rejected writes as SKIPPED. Only the latter failed at the platform.
    public void writeRejected(Event event,String error){
        finish(event,"SKIPPED",error,null,"FAILED");
    }
    private void finish(Event event,String status,String error,JsonNode actual,String noticeStatus){tx.executeWithoutResult(s->{
        int changed=jdbc.update("UPDATE optimization_event SET status=?,error_message=?,actual_json=?,finished_at=? WHERE tenant_id=? AND id=? AND status IN ('READY','EXECUTING','VERIFY_PENDING','UNKNOWN')",status,trim(error),actual==null?null:encode(actual),Set.of("VERIFY_PENDING","EXECUTING").contains(status)?null:Timestamp.from(Instant.now()),event.tenant(),event.id());
        if(changed>0 && !Set.of("VERIFY_PENDING","EXECUTING").contains(status)){
            var cause=event.proposal()==null?null:event.proposal().path("cause").asText(null);
            var copy=OptimizationInboxNotice.execution(event.planName(),event.kind(),cause,noticeStatus,event.evidence(),trim(error));
            notice(event.tenant(),event.planId(),"OPTIMIZATION_EXECUTION",copy.title(),copy.body());
        }
    });}
    public void succeeded(Event event,JsonNode facts){tx.executeWithoutResult(s->{
        if(jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE tenant_id=? AND id=? AND status IN ('EXECUTING','VERIFY_PENDING','UNKNOWN')",Integer.class,event.tenant(),event.id())!=1)return;
        finish(event,"SUCCEEDED",null,facts);var now=Timestamp.from(Instant.now());
        String cause="PAUSE".equals(event.kind())?event.proposal().path("cause").asText():null;
        var baseline=facts.deepCopy();if(baseline.isObject())((com.fasterxml.jackson.databind.node.ObjectNode)baseline).remove(List.of("operation","actionConfirmed"));
        jdbc.update("UPDATE optimization_policy SET baseline_json=?,last_action_at=?,auto_paused_reason=?,auto_paused_at=? WHERE tenant_id=? AND plan_id=? AND policy_version=? AND hold_reason IS NULL",encode(baseline),now,cause,cause==null?null:now,event.tenant(),event.planId(),event.version());
        if(Set.of("MATERIAL_ADD","MATERIAL_REMOVE","PRODUCT_ADD","PRODUCT_REMOVE").contains(event.kind()))jdbc.update("UPDATE optimization_policy SET result_json=NULL,next_check_at=? WHERE tenant_id=? AND plan_id=? AND policy_version=?",now,event.tenant(),event.planId(),event.version());
    });}
    public void resume(String tenant,String plan,long expectedVersion,JsonNode facts){tx.executeWithoutResult(s->{
        if(jdbc.update("UPDATE optimization_policy SET hold_reason=NULL,baseline_json=?,policy_version=policy_version+1,next_check_at=?,result_json=NULL,auto_paused_reason=NULL,auto_paused_at=NULL WHERE tenant_id=? AND plan_id=? AND policy_version=? AND (hold_reason IS NULL OR hold_reason NOT IN ('TRANSFER_REVIEW','TRANSFER_INACTIVE'))",encode(facts),Timestamp.from(Instant.now()),tenant,plan,expectedVersion)!=1)throw new BizException(1804,"盯盘设置已变化，请刷新后恢复");
        jdbc.update("UPDATE optimization_outbox SET status='CANCELLED',updated_at=? WHERE tenant_id=? AND plan_id=? AND status='PENDING'",Timestamp.from(Instant.now()),tenant,plan);
        jdbc.update("UPDATE optimization_event SET status='SKIPPED',error_message='已重新授权新的调控版本',finished_at=? WHERE tenant_id=? AND plan_id=? AND status='READY'",Timestamp.from(Instant.now()),tenant,plan);
        notice(tenant,plan,"OPTIMIZATION_RECOVERED","自动调控授权已恢复","后续使用最新平台状态重新判断。");
    });}
    public Page history(String tenant,String plan,String account,String status,Instant start,Instant end,int page,int size){
        if(page<1 || size<1 || size>100)throw new BizException(1802,"分页范围不正确");
        String sql=" FROM optimization_event WHERE tenant_id=? AND (kind IS NULL OR kind<>'PATROL')";List<Object> args=new ArrayList<>(List.of(tenant));
        for(var pair:List.of(new String[]{"plan_id",plan},new String[]{"account_id",account},new String[]{"status",status}))if(pair[1]!=null && !pair[1].isBlank()){sql+=" AND "+pair[0]+"=?";args.add(pair[1]);}
        if(start!=null){sql+=" AND created_at>=?";args.add(Timestamp.from(start));}if(end!=null){sql+=" AND created_at<?";args.add(Timestamp.from(end));}
        long count=jdbc.queryForObject("SELECT COUNT(*)"+sql,Long.class,args.toArray());args.add(size);args.add((long)(page-1)*size);
        return new Page(jdbc.query("SELECT *"+sql+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",this::row,args.toArray()),count,page,size);
    }
    private String trim(String value){return value==null?null:value.substring(0,Math.min(500,value.length()));}
}
