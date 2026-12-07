package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import com.lynx.ad.modules.identity.application.AuthorizationCapabilityService;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Server-only bridge to the existing exact-slot retry. It never calls a wallet hold or settlement. */
@Service
public class SupportRedoQueue {
    private static final Map<String,String> ENGINE_TYPES=Map.of("VIDEO","video","IMAGE","product_card","CAROUSEL","image_text");
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CreationStore store;
    private final GenerationCharges charges;
    private final AccountBindingRegistry bindings;
    private final AuthorizationCapabilityService capabilities;

    public SupportRedoQueue(JdbcTemplate jdbc,ObjectMapper json,CreationStore store,GenerationCharges charges,
                            AccountBindingRegistry bindings,AuthorizationCapabilityService capabilities){
        this.jdbc=jdbc;this.json=json;this.store=store;this.charges=charges;this.bindings=bindings;this.capabilities=capabilities;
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

    public String progress(String caseId){
        return jdbc.queryForList("SELECT status FROM billing_support_redo_run WHERE case_id=?",String.class,caseId)
                .stream().findFirst().orElse(null);
    }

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
        return jdbc.update("UPDATE billing_support_redo_run SET status='SENDING',updated_at=? WHERE case_id=? AND request_id=? AND status='QUEUED'",
                now(),run.caseId,run.requestId)==1;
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
                         (b.source_type='SUBSCRIPTION' AND (b.source_key=? OR b.source_key LIKE ?))))
                """,Integer.class,order,tenant,task,parts[1],"recharge:"+order,"contract-upgrade:"+order,"contract-month:"+order+":%")!=1)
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
        var ops=new ArrayList<JsonNode>();
        for(var g:job.path("groups"))if(t.groupId.equals(g.path("group_id").asText()))
            for(var op:g.path("material_operations"))if(Objects.equals(run.revisionId,op.path("id").asText(null))
                    &&t.parentId.equals(op.path("parent_material_id").asText())&&t.engineType().equals(op.path("target").asText()))ops.add(op);
        return ops.size()==1?ops.getFirst():null;
    }

    private static BizException changed(){return new BizException(409,"原任务、失败素材或授权已变化，不能按此方案补做");}
    private static Timestamp now(){return Timestamp.from(Instant.now());}
}
