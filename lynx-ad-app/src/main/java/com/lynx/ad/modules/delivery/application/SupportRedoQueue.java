package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import com.lynx.ad.modules.identity.application.AuthorizationCapabilityService;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Server-only bridge to the existing exact-slot retry. It never calls a wallet hold or settlement. */
@Service
public class SupportRedoQueue {
    private static final Map<String,String> ENGINE_TYPES=Map.of("VIDEO","video","IMAGE","product_card","CAROUSEL","image_text");
    private static final Set<String> UNCERTAIN=Set.of("VERIFYING","VERIFYING_RESULT");
    private static final Set<String> UNVERIFIED=Set.of("NO_RECEIPT","NOT_CONFIRMED","RESULT_NOT_FOUND","OUTPUT_PENDING","UNAVAILABLE");
    private static final Duration REVIEW_AFTER=Duration.ofHours(24),CLOSE_AFTER=Duration.ofHours(48),CHECK_FRESH=Duration.ofMinutes(15);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CreationStore store;
    private final GenerationCharges charges;
    private final AccountBindingRegistry bindings;
    private final AuthorizationCapabilityService capabilities;
    private final CreationEngineClient engine;

    public SupportRedoQueue(JdbcTemplate jdbc,ObjectMapper json,CreationStore store,GenerationCharges charges,
                            AccountBindingRegistry bindings,AuthorizationCapabilityService capabilities,CreationEngineClient engine){
        this.jdbc=jdbc;this.json=json;this.store=store;this.charges=charges;this.bindings=bindings;this.capabilities=capabilities;this.engine=engine;
    }

    public record Choice(String id,String productName,String type,String title,String slotId) {}
    public record Target(String planId,String engineJobId,String enginePlanId,String groupId,String productId,
                         String type,String slotId,String parentId,AccountBindingRegistry.ExecutionScope scope) {
        public String choiceId(){return UUID.nameUUIDFromBytes(String.join("\n",engineJobId,groupId,productId,type,slotId,parentId)
                .getBytes(StandardCharsets.UTF_8)).toString();}
        List<CreationState.GenerationRetryTarget> targets(){return List.of(new CreationState.GenerationRetryTarget(productId,slotId));}
        String engineType(){return ENGINE_TYPES.get(type);}
    }
    record Run(String caseId,String requestId,String status,String revisionId,String materialId,Target target,String order,String task) {}
    public record Review(String status,boolean needsReview,boolean canCheck,boolean canEndWait,Instant checkedAt,String checkResult) {}
    public record EndedWait(String requestId,Instant checkedAt,String checkResult) {}
    private record Wait(Run run,Instant since,Instant checkStarted,Instant checkedAt,String checkResult,String checkRevision,Instant deliveryVerifiedAt) {}
    private record Candidate(Target target,CreationState.GenerationIssue issue) {}
    private record Origin(String plan,String job,AccountBindingRegistry.ExecutionScope scope) {}

    public String encode(Target target){
        try{return target==null?null:json.writeValueAsString(target);}
        catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    public Target decode(String payload){
        try{return payload==null?null:json.readValue(payload,Target.class);}
        catch(java.io.IOException e){throw new IllegalStateException(e);}
    }

    public List<Choice> choices(String tenant,String order,String task){
        try {
            var from=origin(tenant,order,task);
            return candidates(store.get(tenant,from.plan),from).stream().map(c->new Choice(c.target.choiceId(),c.issue.productName(),
                    c.issue.type(),c.issue.title(),c.issue.slotId())).toList();
        }catch(BizException unavailable){return List.of();}
    }

    public Target target(String tenant,String order,String task,String choice){
        if(choice==null||choice.isBlank())throw new BizException(1001,"请选择原任务的一条已确认失败素材");
        var from=origin(tenant,order,task);
        return candidates(store.get(tenant,from.plan),from).stream().map(Candidate::target)
                .filter(t->t.choiceId().equals(choice)).findFirst().orElseThrow(SupportRedoQueue::changed);
    }

    /** Called in the administrator's order-support transaction; the draft and outbox are written atomically. */
    public void enqueue(String caseId,String tenant,String order,String task,Target approved){
        var from=origin(tenant,order,task);
        if(!from.plan.equals(approved.planId)||!from.job.equals(approved.engineJobId))throw changed();
        store.enqueueSupportRedo(tenant,from.plan,from.scope,s->{
            if(candidates(s,from).stream().noneMatch(c->approved.equals(c.target)))throw changed();
            String request=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO billing_support_redo_run(case_id,request_id,status,updated_at) VALUES(?,?,'QUEUED',?)",
                    caseId,request,now());
            var retry=new CreationState.GenerationRetry();retry.requestId=request;retry.supportCaseId=caseId;
            retry.type=approved.type;retry.targets=approved.targets();retry.status="SUPPORT_QUEUED";
            s.generationRetry=retry;s.generationStatus="UNCERTAIN";s.generationMessage="等待补做已确认的失败素材";s.changed();
        });
    }

    public Review review(String tenant,String caseId){
        var w=waitRow(tenant,caseId);
        if(w==null)return null;
        Instant at=Instant.now();
        return new Review(w.run.status,UNCERTAIN.contains(w.run.status)&&elapsed(w.since,REVIEW_AFTER,at),
                UNCERTAIN.contains(w.run.status)||"WAIT_CLOSED".equals(w.run.status),canEnd(w,at),w.checkedAt,w.checkResult);
    }

    private Wait waitRow(String tenant,String caseId){
        return jdbc.query("""
                SELECT r.request_id,r.status,r.revision_id,r.material_id,r.check_started_at,r.checked_at,r.check_result,r.check_revision_id,r.delivery_verified_at,
                    COALESCE(r.dispatched_at,c.executed_at) AS wait_since,c.redo_spec_json,c.order_id,c.task_key
                FROM billing_support_redo_run r JOIN billing_support_compensation c ON c.case_id=r.case_id
                WHERE r.case_id=? AND c.tenant_id=? AND c.effect='SAME_SPEC_REDO' AND c.status='EXECUTED'
                """,(rs,i)->new Wait(new Run(caseId,rs.getString("request_id"),rs.getString("status"),rs.getString("revision_id"),
                rs.getString("material_id"),decode(rs.getString("redo_spec_json")),rs.getString("order_id"),rs.getString("task_key")),
                instant(rs,"wait_since"),instant(rs,"check_started_at"),instant(rs,"checked_at"),rs.getString("check_result"),rs.getString("check_revision_id"),
                instant(rs,"delivery_verified_at")),caseId,tenant)
                .stream().findFirst().orElse(null);
    }

    /** One observation on the original receipt or its already verified revision; no writes to the engine or plan. */
    public void checkOriginalReceipt(String tenant,String caseId){
        var w=waitRow(tenant,caseId);
        if(w==null||!(UNCERTAIN.contains(w.run.status)||"WAIT_CLOSED".equals(w.run.status)))throw changed();
        Instant at=Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if(jdbc.update("""
                UPDATE billing_support_redo_run SET check_started_at=?
                WHERE case_id=? AND request_id=? AND status IN ('VERIFYING','VERIFYING_RESULT','WAIT_CLOSED')
                  AND (check_started_at IS NULL OR check_started_at<=? OR (checked_at>=check_started_at AND check_started_at<=?))
                """,Timestamp.from(at),caseId,w.run.requestId,Timestamp.from(at.minusSeconds(300)),Timestamp.from(at.minusSeconds(30)))!=1)
            throw new BizException(409,"正在核对或刚核对过，请稍后刷新");
        String result;
        try{result=observe(tenant,w.run);}catch(BizException unavailable){result="UNAVAILABLE";}
        jdbc.update("""
                UPDATE billing_support_redo_run SET checked_at=?,check_result=?,check_revision_id=?,
                    delivery_verified_at=CASE WHEN ?='OUTPUT_FOUND' THEN COALESCE(delivery_verified_at,?) ELSE delivery_verified_at END
                WHERE case_id=? AND request_id=? AND check_started_at=?
                """,now(),result,w.run.revisionId,result,now(),caseId,w.run.requestId,Timestamp.from(at));
    }

    private String observe(String tenant,Run run){
        var t=run.target;
        String base="/api/v1/capabilities/generation/jobs/"+CreationEngineClient.query(t.engineJobId);
        String scope="?store_id="+CreationEngineClient.query(tenant);
        if(run.revisionId==null){
            var receipt=engine.findForCheck(base+"/retry-failed/"+CreationEngineClient.query(run.requestId)+scope);
            if(receipt==null)return "NO_RECEIPT";
            if(!receiptMatches(receipt,run,tenant)||receipt.path("errors").size()>0)return "NOT_CONFIRMED";
            var ops=receipt.path("operations");
            if(!ops.isArray())return "NOT_CONFIRMED";
            if("FAILED".equals(receipt.path("status").asText())&&ops.isEmpty())return "ENGINE_FAILED";
            if(ops.size()==1&&receiptOperationMatches(ops.get(0),t)){
                if("ACCEPTED".equals(receipt.path("status").asText())){
                    if(!"WAIT_CLOSED".equals(run.status))return "ACCEPTED";
                    // A late receipt may be inspected after closure; its revision ID is used only for this GET.
                    var late=new Run(run.caseId,run.requestId,run.status,ops.get(0).path("revision_id").asText(),run.materialId,t,run.order,run.task);
                    return observeRevision(tenant,late,base+scope);
                }
                if("FAILED".equals(receipt.path("status").asText())&&"failed".equals(ops.get(0).path("status").asText()))return "ENGINE_FAILED";
            }
            return "NOT_CONFIRMED";
        }
        return observeRevision(tenant,run,base+scope);
    }

    private String observeRevision(String tenant,Run run,String path){
        var job=engine.findForCheck(path);
        if(!jobMatches(job,run.target,tenant))return "RESULT_NOT_FOUND";
        var operation=operation(job,run);
        if(operation==null)return "RESULT_NOT_FOUND";
        return switch(operation.path("status").asText()){
            case "queued","pending","processing","paused" -> "ENGINE_ACTIVE";
            case "failed","cancelled" -> "ENGINE_FAILED";
            case "partial_failed" -> "OUTPUT_PENDING";
            case "succeeded" -> confirmedOutput(job,run,operation)==null?"OUTPUT_PENDING":"OUTPUT_FOUND";
            default -> "NOT_CONFIRMED";
        };
    }

    public EndedWait endWait(String tenant,String caseId){
        var w=waitRow(tenant,caseId);
        if(w==null||!canEnd(w,Instant.now()))throw new BizException(409,"须等待满 48 小时，并在结束前重新核对原回执；已确认的结果不能结束等待");
        var run=w.run;var t=run.target;
        store.closeSupportRedoWait(tenant,t.planId,caseId,run.requestId,s->{
            if(!matches(s,run)||!sameJob(s,t)||!Set.of("SENDING","ACCEPTED").contains(s.generationRetry.status))throw changed();
            if(jdbc.update("""
                    UPDATE billing_support_redo_run SET status='WAIT_CLOSED',updated_at=?
                    WHERE case_id=? AND request_id=? AND status IN ('VERIFYING','VERIFYING_RESULT') AND material_id IS NULL
                      AND checked_at=? AND check_started_at=? AND check_result=?
                      AND COALESCE(revision_id,'')=? AND delivery_verified_at IS NULL
                    """,now(),caseId,run.requestId,Timestamp.from(w.checkedAt),Timestamp.from(w.checkStarted),w.checkResult,
                    Objects.toString(run.revisionId,""))!=1)
                throw changed();
            s.closedSupportRedos.add(new CreationState.ClosedSupportRedo(t.engineJobId,t.groupId,t.productId,t.type,t.slotId,t.parentId));
            var dismissed=new CreationState.GenerationIssueDismissal(t.engineJobId,t.productId,t.type,t.slotId);
            if(!s.dismissedGenerationIssues.contains(dismissed))s.dismissedGenerationIssues.add(dismissed);
            boolean removed=s.generationIssues.removeIf(i->t.productId.equals(i.productId())&&t.type.equals(i.type())
                    &&t.slotId.equals(i.slotId())&&t.parentId.equals(i.materialId()));
            if(removed)s.generationCounts.replaceAll(c->t.type.equals(c.type())?new CreationState.GenerationCount(c.type(),c.completed(),
                    c.total()==null?null:Math.max(c.completed(),c.total()-1),Math.max(0,c.failed()-1)):c);
            s.generationRetry.status="WAIT_CLOSED";s.generationStatus="FAILED";s.generationStage="finished";
            s.generationMessage="补做已结束等待，已有素材已保留";s.generationReconciliationAttempts=10;s.changed();
        });
        return new EndedWait(run.requestId,w.checkedAt,w.checkResult);
    }

    private static boolean canEnd(Wait w,Instant at){
        return UNCERTAIN.contains(w.run.status)&&w.run.materialId==null&&w.deliveryVerifiedAt==null&&elapsed(w.since,CLOSE_AFTER,at)
                &&w.checkStarted!=null&&w.checkedAt!=null&&!w.checkedAt.isBefore(w.checkStarted)
                &&Objects.equals(w.run.revisionId,w.checkRevision)
                &&!w.checkedAt.isBefore(at.minus(CHECK_FRESH))&&w.checkResult!=null&&UNVERIFIED.contains(w.checkResult);
    }
    private static boolean elapsed(Instant from,Duration delay,Instant now){return from!=null&&!from.plus(delay).isAfter(now);}
    private static Instant instant(ResultSet r,String key)throws SQLException{var time=r.getTimestamp(key);return time==null?null:time.toInstant();}

    Run run(CreationState state){
        var retry=state.generationRetry;
        if(retry==null||retry.supportCaseId==null)return null;
        return jdbc.query("""
                SELECT r.status,r.revision_id,r.material_id,c.redo_spec_json,c.order_id,c.task_key
                FROM billing_support_redo_run r JOIN billing_support_compensation c ON c.case_id=r.case_id
                WHERE r.case_id=? AND r.request_id=? AND c.tenant_id=? AND c.target_id=? AND c.effect='SAME_SPEC_REDO'
                """,(r,i)->new Run(retry.supportCaseId,retry.requestId,r.getString(1),r.getString(2),r.getString(3),
                decode(r.getString(4)),r.getString(5),r.getString(6)),retry.supportCaseId,retry.requestId,state.tenantId,state.planId)
                .stream().findFirst().orElse(null);
    }

    /** Run immediately before dispatch, before SENDING. Never rebind to a different user or account. */
    void verifyUnsent(CreationState state,Run run){
        var target=run.target;
        if(!matches(state,run)||!sameJob(state,target)||state.generationAdmissionKey!=null||state.generationChargeKey!=null
                ||!target.scope.equals(origin(state.tenantId,run.order,run.task).scope)
                ||!eligibleSlot(state,target))throw changed();
        capabilities.requireMaterials(new TenantId(state.tenantId),state.accountId);
    }

    void verifyDelivery(CreationState state,Run run){
        if(!matches(state,run)||!sameJob(state,run.target)||state.qcPlanId!=null||state.publishedEdit!=null
                ||!"NONE".equals(state.publishStatus))throw changed();
        bindings.validatePaid(run.target.scope);
        capabilities.requireMaterials(new TenantId(state.tenantId),state.accountId);
    }

    boolean claim(Run run){
        var at=now();
        return jdbc.update("UPDATE billing_support_redo_run SET status='SENDING',updated_at=?,dispatched_at=? WHERE case_id=? AND request_id=? AND status='QUEUED'",
                at,at,run.caseId,run.requestId)==1;
    }

    boolean receipt(Run run,String status,String revision){
        return jdbc.update("""
                UPDATE billing_support_redo_run SET status=?,revision_id=?,updated_at=?
                WHERE case_id=? AND request_id=? AND status IN ('SENDING','VERIFYING')
                """,status,revision,now(),run.caseId,run.requestId)==1;
    }

    void unconfirmed(Run run){
        jdbc.update("UPDATE billing_support_redo_run SET status='VERIFYING',updated_at=? WHERE case_id=? AND request_id=? AND status='SENDING'",
                now(),run.caseId,run.requestId);
    }

    boolean result(Run run,String status,String material){
        return jdbc.update("""
                UPDATE billing_support_redo_run SET status=?,material_id=COALESCE(material_id,?),updated_at=?
                WHERE case_id=? AND request_id=? AND status IN ('RUNNING','VERIFYING_RESULT') AND (material_id IS NULL OR material_id=?)
                """,status,material,now(),run.caseId,run.requestId,material)==1;
    }

    void rejectUnsent(Run run){
        jdbc.update("UPDATE billing_support_redo_run SET status='FAILED',updated_at=? WHERE case_id=? AND request_id=? AND status='QUEUED'",
                now(),run.caseId,run.requestId);
    }

    static boolean matches(CreationState state,Run run){
        var retry=state.generationRetry;
        return retry!=null&&run.caseId.equals(retry.supportCaseId)&&run.requestId.equals(retry.requestId)
                &&Objects.equals(run.target.type,retry.type)&&run.target.targets().equals(retry.targets);
    }

    static boolean sameJob(CreationState state,Target t){
        return t.planId.equals(state.planId)&&t.enginePlanId.equals(state.enginePlanId)&&t.engineJobId.equals(state.engineJobId)
                &&t.scope.bindingId().equals(state.accountId)&&t.scope.tenantId().equals(state.tenantId)
                &&t.productId.equals(state.generationGroupProducts.get(t.groupId));
    }

    private Origin origin(String tenant,String order,String task){
        String[] parts=Objects.toString(task,"").split(":",-1);
        if(parts.length!=3||!Set.of("planned","initial").contains(parts[0])||!parts[1].matches("[A-Za-z0-9_-]{1,36}")
                ||!parts[2].matches("[A-Za-z0-9_-]{1,128}"))throw changed();
        String job=parts[2];
        if("initial".equals(parts[0])){
            var original=store.get(tenant,parts[1]);
            if(!task.equals(original.directGenerationOriginCharge)||original.directGenerationOriginJob==null
                    ||!original.directGenerationOriginJob.equals(original.engineJobId))throw changed();
            job=original.directGenerationOriginJob;
        }
        // Only original paid rights that funded this job. A released hold retains its original allocation provenance.
        if(jdbc.queryForObject("""
                SELECT COUNT(*) FROM point_reservation p JOIN billing_order o ON o.tenant_id=p.tenant_id AND o.id=?
                WHERE p.tenant_id=? AND p.task_key=? AND p.status IN ('SETTLED','RELEASED')
                  AND p.settlement_timed_out_at IS NULL AND o.status='PAID'
                  AND EXISTS(SELECT 1 FROM ad_plan d WHERE d.tenant_id=p.tenant_id AND d.id=? AND d.status='DRAFT')
                  AND NOT EXISTS(SELECT 1 FROM billing_approved_refund f WHERE f.tenant_id=o.tenant_id AND f.order_id=o.id)
                  AND EXISTS(SELECT 1 FROM point_batch_allocation a JOIN point_batch b ON b.id=a.batch_id AND b.tenant_id=p.tenant_id
                      WHERE a.reservation_id=p.id AND (a.held>0 OR a.charged>0) AND
                        ((b.source_type='RECHARGE' AND b.source_key=?) OR
                         (b.source_type='SUBSCRIPTION' AND (b.source_key IN (?,?) OR b.source_key LIKE ?))))
                """,Integer.class,order,tenant,task,parts[1],"recharge:"+order,"contract-upgrade:"+order,"contract-tail:"+order,"contract-month:"+order+":%")!=1)
            throw new BizException(409,"无法核实原生成任务使用了该订单的积分权益，暂不能补做");
        var quote=charges.quote(tenant,task);
        if(quote==null||quote.scope()==null||!tenant.equals(quote.scope().tenantId()))throw changed();
        bindings.validatePaid(quote.scope());
        return new Origin(parts[1],job,quote.scope());
    }

    private static List<Candidate> candidates(CreationState s,Origin from){
        if(!from.job.equals(s.engineJobId)||!from.plan.equals(s.planId)||s.enginePlanId==null
                ||!from.scope.bindingId().equals(s.accountId)||s.qcPlanId!=null||s.publishedEdit!=null||!"NONE".equals(s.publishStatus)
                ||!"FAILED".equals(s.generationStatus)||!from.job.equals(s.engineTerminalJobId)
                ||!Set.of("failed","partial_failed").contains(Objects.toString(s.engineTerminalStatus,""))
                ||s.generationRetry!=null||s.pendingAdditionId!=null||s.regeneration!=null||s.materialEditPending()
                ||s.titleGenerationPending()||s.generationChargeKey!=null||s.generationAdmissionKey!=null
                ||s.activeMaterials().size()>=100)return List.of();
        var results=new ArrayList<Candidate>();
        for(var issue:s.generationIssues){
            if(issue.type()==null||!ENGINE_TYPES.containsKey(issue.type())||issue.materialId()==null||issue.materialId().isBlank()||issue.materialId().length()>128
                    ||issue.slotId()==null||issue.slotId().isBlank()||issue.slotId().contains(":missing:")||issue.slotId().length()>256
                    ||issue.productId()==null||issue.productId().isBlank()||issue.productId().length()>128)continue;
            var groups=s.generationGroupProducts.entrySet().stream().filter(e->issue.productId().equals(e.getValue())).toList();
            if(groups.size()!=1)continue;
            var t=new Target(s.planId,s.engineJobId,s.enginePlanId,groups.getFirst().getKey(),issue.productId(),issue.type(),
                    issue.slotId(),issue.materialId(),from.scope);
            if(eligibleSlot(s,t))results.add(new Candidate(t,issue));
        }
        return List.copyOf(results);
    }

    private static boolean eligibleSlot(CreationState s,Target t){
        return s.products.stream().anyMatch(p->t.productId.equals(p.qcProductId()))
                &&!s.removedMaterialIds.contains(t.parentId)&&s.materials.stream().noneMatch(m->t.parentId.equals(m.id))
                &&s.generationIssues.stream().anyMatch(i->t.productId.equals(i.productId())&&t.type.equals(i.type())
                        &&t.slotId.equals(i.slotId())&&t.parentId.equals(i.materialId())&&!i.previewOnly()&&!s.generationIssueDismissed(i));
    }

    static JsonNode operation(JsonNode job,Run run){
        var t=run.target;
        if(run.revisionId==null)return null;
        var ops=new ArrayList<JsonNode>();
        // The public poll response carries operation lineage on the versioned item, not in material_operations.
        for(var g:job.path("groups"))if(t.groupId.equals(g.path("group_id").asText()))
            for(var item:g.path("materials"))if(run.revisionId.equals(item.path("detail").path("revision_id").asText())
                    &&t.parentId.equals(item.path("detail").path("parent_material_id").asText())
                    &&t.engineType().equals(item.path("material_type").asText()))ops.add(item);
        return ops.size()==1?ops.getFirst():null;
    }

    boolean receiptMatches(JsonNode receipt,Run run,String tenant){
        return receipt!=null&&run.target.engineJobId.equals(receipt.path("job_id").asText())
                &&tenant.equals(receipt.path("store_id").asText())&&run.target.type.equals(receipt.path("type").asText())
                &&run.requestId.equals(receipt.path("request_id").asText())&&json.valueToTree(run.target.targets()).equals(receipt.path("targets"));
    }

    static boolean receiptOperationMatches(JsonNode op,Target t){
        String revision=op.path("revision_id").asText();
        return !revision.isBlank()&&revision.length()<=128&&t.engineType().equals(op.path("target").asText())
                &&t.parentId.equals(op.path("parent_material_id").asText());
    }

    static boolean jobMatches(JsonNode job,Target t,String tenant){
        return job!=null&&t.engineJobId.equals(job.path("job_id").asText())&&t.enginePlanId.equals(job.path("ai_plan_task_id").asText())
                &&tenant.equals(job.path("store_id").asText());
    }

    static JsonNode confirmedOutput(JsonNode job,Run run,JsonNode operation){
        var t=run.target;
        String id=operation.path("material_id").asText();
        if(id.isBlank()||id.length()>128||t.parentId.equals(id)||run.materialId!=null&&!run.materialId.equals(id))return null;
        var matches=new ArrayList<JsonNode>();
        for(var group:job.path("groups"))if(t.groupId.equals(group.path("group_id").asText()))
            for(var item:group.path("materials"))if(id.equals(item.path("material_id").asText())
                    &&t.engineType().equals(item.path("material_type").asText())&&"succeeded".equals(item.path("status").asText())
                    &&t.scope.tenantId().equals(item.path("store_id").asText())
                    &&run.revisionId.equals(item.path("detail").path("revision_id").asText())
                    &&t.parentId.equals(item.path("detail").path("parent_material_id").asText())
                    &&!GenerationIssueMapper.previewOnly(item))matches.add(item);
        return matches.size()==1?matches.getFirst():null;
    }

    private static BizException changed(){return new BizException(409,"原任务、失败素材或授权已变化，不能按此方案补做");}
    private static Timestamp now(){return Timestamp.from(Instant.now());}
}
