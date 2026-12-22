package com.lynx.ad.modules.delivery.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.SysRole;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.identity.application.AccountBindingRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Repository
public class CreationStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private DraftExpiryStore expiry;
    @org.springframework.beans.factory.annotation.Autowired
    private com.lynx.ad.modules.tenant.application.WorkspaceAccess workspace;
    @org.springframework.beans.factory.annotation.Autowired public void draftExpiry(DraftExpiryStore value) { expiry=value; }
    private com.lynx.ad.modules.identity.application.AccountBindingRegistry executionBindings;
    @org.springframework.beans.factory.annotation.Autowired public void executionBindings(com.lynx.ad.modules.identity.application.AccountBindingRegistry value) { executionBindings=value; }
    public CreationStore(JdbcTemplate jdbc,ObjectMapper json,PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.json=json; tx=new TransactionTemplate(manager);
    }
    public void insert(CreationState state) {
        requireUserExecution(state);
        jdbc.update("INSERT INTO delivery_creation(plan_id,tenant_id,revision,state_json,work_pending,updated_at) VALUES(?,?,?,?,?,?)",
                state.planId,state.tenantId,state.revision,encode(state),work(state),now());
    }
    public CreationState get(String tenant,String id) {
        var state=read(tenant,id,false);
        if(workspace!=null)workspace.requireReadableBinding(tenant,state.accountId);
        return state;
    }
    public Optional<com.fasterxml.jackson.databind.JsonNode> publishedPayload(String tenant,String id) {
        return jdbc.query("SELECT payload_json FROM delivery_publish_attempt WHERE tenant_id=? AND plan_id=? AND status='CREATED' ORDER BY created_at DESC LIMIT 1",
                (r,n)->{try{return json.readTree(r.getString(1));}catch(Exception e){throw new IllegalStateException(e);}},tenant,id).stream().findFirst();
    }
    public Optional<com.fasterxml.jackson.databind.JsonNode> publishedInstancePayload(String tenant,String id,String qcId) {
        return jdbc.query("""
                SELECT payload_json FROM delivery_publish_attempt
                WHERE tenant_id=? AND plan_id=? AND qc_plan_id=? AND status='CREATED'
                ORDER BY created_at DESC LIMIT 1
                """,(r,n)->{try{return json.readTree(r.getString(1));}catch(java.io.IOException e){throw new IllegalStateException(e);}},
                tenant,id,qcId).stream().findFirst();
    }
    private CreationState read(String tenant,String id,boolean lock) {
        if(expiry!=null)expiry.assertAvailable(tenant,id,Instant.now());
        var state=jdbc.query("SELECT state_json FROM delivery_creation WHERE tenant_id=? AND plan_id=?"+(lock?" FOR UPDATE":""),
                (r,n)->decode(r.getString(1)),tenant,id).stream().findFirst().orElseThrow(()->new BizException(1403,"创建草稿不存在或不属于当前账户"));
        if(lock && expiry!=null)expiry.assertAvailable(tenant,id,Instant.now());
        return state;
    }
    public CreationState mutate(String tenant,String id,Integer expected,Consumer<CreationState> change) {
        return mutateChecked(tenant,id,expected,change,this::requireUserExecution);
    }
    /** The separately authorized aftercare command may enqueue on the original member's unchanged scope. */
    public CreationState enqueueSupportRedo(String tenant,String id,AccountBindingRegistry.ExecutionScope scope,Consumer<CreationState> enqueue) {
        var principal=TenantContext.require();
        boolean admin=principal.sysRole()==SysRole.ADMIN&&principal.tenantId().isEmpty();
        boolean originalOwner=principal.sysRole()==SysRole.USER&&principal.tenantId().filter(t->tenant.equals(t.value())).isPresent()
                &&principal.memberRole().orElse(null)==MemberRole.OWNER&&scope.actorUserId().equals(principal.userId().value());
        if(!(admin||originalOwner)||executionBindings==null)throw new BizException(403,"只能使用原广告账户的已审批补做资格");
        return mutateChecked(tenant,id,null,enqueue,state->{
            if(!tenant.equals(scope.tenantId())||!tenant.equals(state.tenantId)||!Objects.equals(scope.bindingId(),state.accountId))
                throw new BizException(403,"原广告账户归属已变化，不能补做");
            executionBindings.validatePaid(scope);
        });
    }
    /** Ending local wait must still work after expiry or loss of the original ad authorization. No platform write is allowed. */
    public CreationState closeSupportRedoWait(String tenant,String id,String caseId,String requestId,Consumer<CreationState> close) {
        var admin=TenantContext.require();
        if(admin.sysRole()!=SysRole.ADMIN||admin.tenantId().isPresent())throw new BizException(403,"仅平台售后可结束补做等待");
        return mutateChecked(tenant,id,null,close,state->{
            var retry=state.generationRetry;
            if(retry==null||!caseId.equals(retry.supportCaseId)||!requestId.equals(retry.requestId)
                    ||state.qcPlanId!=null||state.publishedEdit!=null||!"NONE".equals(state.publishStatus)
                    ||state.generationAdmissionKey!=null||state.generationChargeKey!=null)
                throw new BizException(409,"原草稿的补做状态已变化，请刷新再核对");
        });
    }
    private CreationState mutateChecked(String tenant,String id,Integer expected,Consumer<CreationState> change,Consumer<CreationState> guard) {
        return tx.execute(status->{
            var state=read(tenant,id,true);
            guard.accept(state);
            if(expected!=null && state.revision!=expected) throw new BizException(1404,"草稿已更新，请刷新后重试");
            change.accept(state);
            guard.accept(state);
            jdbc.update("UPDATE delivery_creation SET revision=?,state_json=?,work_pending=?,updated_at=? WHERE tenant_id=? AND plan_id=?",
                    state.revision,encode(state),work(state),now(),tenant,id);
            return state;
        });
    }
    public void delete(String tenant,String id) {
        tx.executeWithoutResult(status->{
            for(var state:jdbc.query("SELECT state_json FROM delivery_creation WHERE tenant_id=? AND plan_id=? FOR UPDATE",(r,n)->decode(r.getString(1)),tenant,id))requireUserExecution(state);
            jdbc.update("DELETE FROM delivery_creation WHERE tenant_id=? AND plan_id=?",tenant,id);
        });
    }
    private void requireUserExecution(CreationState state) {
        if(executionBindings==null||com.lynx.ad.common.security.TenantContext.current().isEmpty())return;
        var principal=com.lynx.ad.common.security.TenantContext.require();
        if(principal.tenantId().isEmpty()||!state.tenantId.equals(principal.tenantId().get().value()))throw new BizException(403,"计划工作空间不匹配");
        if(state.accountId!=null&&!state.accountId.isBlank())executionBindings.executionScope(state.tenantId,state.accountId,principal.userId().value());
    }
    public void assertExecutionAllowed(CreationState snapshot) { requireUserExecution(snapshot); }
    // No web principal on the worker: check the original actor, not the current owner by default.
    public void assertRecoveryAllowed(CreationState snapshot) {
        requireUserExecution(snapshot);
        if(snapshot.userId==null||snapshot.userId.isBlank())throw new BizException(403,"缺少草稿操作人");
        if(executionBindings!=null)executionBindings.validatePaid(
                executionBindings.executionScope(snapshot.tenantId,snapshot.accountId,snapshot.userId));
    }
    private static final int WAITING_FOR_RECEIPTS=2;
    public List<CreationState> awaitingReceipts() {
        return jdbc.query("SELECT state_json FROM delivery_creation c WHERE work_pending=? AND (lease_until IS NULL OR lease_until<?)"
                        +(expiry==null?"":" AND EXISTS (SELECT 1 FROM ad_plan p WHERE p.tenant_id=c.tenant_id AND p.id=c.plan_id AND p.status='DRAFT')")
                        +" ORDER BY lease_until,plan_id LIMIT 12",
                (r,n)->decode(r.getString(1)),WAITING_FOR_RECEIPTS,now());
    }
    public List<CreationState> due() {
        return jdbc.query("SELECT state_json FROM delivery_creation c WHERE work_pending=1 AND (lease_until IS NULL OR lease_until<?)"
                        +(expiry==null?"":" AND NOT EXISTS (SELECT 1 FROM ad_plan p WHERE p.tenant_id=c.tenant_id AND p.id=c.plan_id AND p.status='DELETED')")+" ORDER BY updated_at LIMIT 100",
                (r,n)->decode(r.getString(1)),now());
    }
    public boolean claim(CreationState s) {
        if(expiry!=null)try{expiry.assertAvailable(s.tenantId,s.planId,Instant.now());}catch(BizException gone){if(gone.code()==1405)return false;throw gone;}
        return jdbc.update("UPDATE delivery_creation SET lease_until=? WHERE tenant_id=? AND plan_id=? AND (lease_until IS NULL OR lease_until<?)"
                        +(expiry==null?"":" AND NOT EXISTS (SELECT 1 FROM ad_plan p WHERE p.tenant_id=delivery_creation.tenant_id AND p.id=delivery_creation.plan_id AND p.status='DELETED')"),
            Timestamp.from(Instant.now().plusSeconds(600)),s.tenantId,s.planId,now())==1; }
    public void heartbeat(CreationState s) { jdbc.update("UPDATE delivery_creation SET lease_until=? WHERE tenant_id=? AND plan_id=?", Timestamp.from(Instant.now().plusSeconds(600)),s.tenantId,s.planId); }
    public void release(CreationState s) {
        boolean support=s.generationRetry!=null&&s.generationRetry.supportCaseId!=null
                &&Set.of("SUPPORT_QUEUED","SENDING","ACCEPTED").contains(s.generationRetry.status);
        jdbc.update("UPDATE delivery_creation SET lease_until=? WHERE tenant_id=? AND plan_id=?",
                Timestamp.from(Instant.now().plusSeconds(support||s.needsGenerationReconciliation()?30:5)),s.tenantId,s.planId);
    }
    public record Attempt(String id,String tenant,String planId,int revision,String key,String hash,String payload,String status,String qcId,String error) {}
    public Optional<Attempt> attempt(String tenant,String key) {
        return jdbc.query("SELECT * FROM delivery_publish_attempt WHERE tenant_id=? AND request_key=?",(r,n)->new Attempt(r.getString("id"),tenant,r.getString("plan_id"),r.getInt("revision"),key,r.getString("payload_hash"),r.getString("payload_json"),r.getString("status"),r.getString("qc_plan_id"),r.getString("error_message")),tenant,key).stream().findFirst();
    }
    public void attempt(Attempt a) {
        if(executionBindings!=null) {
            var state=read(a.tenant,a.planId,false);
            var scope=executionBindings.executionScope(a.tenant,state.accountId,
                com.lynx.ad.common.security.TenantContext.current().map(p->p.userId().value()).orElse(state.userId));
            try {jdbc.update("INSERT INTO workspace_publish_scope(tenant_id,request_key,scope_json) VALUES(?,?,?)",a.tenant,a.key,json.writeValueAsString(scope));}
            catch(com.fasterxml.jackson.core.JsonProcessingException ex){throw new IllegalStateException(ex);}
        }
        jdbc.update("INSERT INTO delivery_publish_attempt(id,tenant_id,plan_id,revision,request_key,payload_hash,payload_json,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                a.id,a.tenant,a.planId,a.revision,a.key,a.hash,a.payload,a.status,now(),now());
    }
    public void validatePublishScope(Attempt attempt) {
        if(executionBindings==null)return;
        var scopes=jdbc.queryForList("SELECT scope_json FROM workspace_publish_scope WHERE tenant_id=? AND request_key=?",String.class,attempt.tenant,attempt.key);
        if(scopes.isEmpty())throw new BizException(403,"发布授权需要重新确认");
        try {executionBindings.validatePaid(json.readValue(scopes.getFirst(),com.lynx.ad.modules.identity.application.AccountBindingRegistry.ExecutionScope.class));}
        catch(com.fasterxml.jackson.core.JsonProcessingException ex){throw new IllegalStateException(ex);}
    }
    // Waiting rows contain a selection fingerprint, never a sendable platform request.
    // Share the creation lease with generation and receipt recovery across all nodes.
    public List<CreationState> waitingForMedia() {
        return jdbc.query("""
                SELECT c.state_json FROM delivery_publish_attempt a
                JOIN delivery_creation c ON c.plan_id=a.plan_id AND c.tenant_id=a.tenant_id
                WHERE a.status='WAITING_MEDIA' AND (c.lease_until IS NULL OR c.lease_until<?)
                ORDER BY CASE WHEN c.lease_until IS NULL THEN 0 ELSE 1 END,c.lease_until,a.created_at,a.id LIMIT 2
                """,(r,n)->decode(r.getString(1)),now());
    }
    public boolean promoteWaiting(Attempt a,String payload,String hash) {
        return jdbc.update("""
                UPDATE delivery_publish_attempt SET status='QUEUED',payload_json=?,payload_hash=?,updated_at=?
                WHERE tenant_id=? AND plan_id=? AND request_key=? AND status='WAITING_MEDIA' AND payload_hash=?
                """,payload,hash,now(),a.tenant,a.planId,a.key,a.hash)==1;
    }
    public boolean failWaiting(Attempt a,String message) {
        return jdbc.update("""
                UPDATE delivery_publish_attempt SET status='FAILED',error_message=?,updated_at=?
                WHERE tenant_id=? AND plan_id=? AND request_key=? AND status='WAITING_MEDIA'
                """,message,now(),a.tenant,a.planId,a.key)==1;
    }
    public boolean claimPublish(String tenant,String key) { return jdbc.update("UPDATE delivery_publish_attempt SET status='SENDING',updated_at=? WHERE tenant_id=? AND request_key=? AND status='QUEUED'",now(),tenant,key)==1; }
    public void finishPublish(String tenant,String key,String state,String qcId,String error) { jdbc.update("UPDATE delivery_publish_attempt SET status=?,qc_plan_id=?,error_message=?,updated_at=? WHERE tenant_id=? AND request_key=? AND status<>'CREATED'",state,qcId,error,now(),tenant,key); }
    public List<Attempt> queued() { return jdbc.query("SELECT tenant_id,request_key FROM delivery_publish_attempt WHERE status='QUEUED' ORDER BY created_at LIMIT 10",(r,n)->attempt(r.getString(1),r.getString(2)).orElseThrow()); }
    public List<Attempt> staleSending() { return jdbc.query("SELECT tenant_id,request_key FROM delivery_publish_attempt WHERE status='SENDING' AND updated_at<?",(r,n)->attempt(r.getString(1),r.getString(2)).orElseThrow(),Timestamp.from(Instant.now().minusSeconds(300))); }
    public List<Attempt> receipts() { return jdbc.query("SELECT tenant_id,request_key FROM delivery_publish_attempt WHERE status='CREATED' AND applied=0 LIMIT 20",(r,n)->attempt(r.getString(1),r.getString(2)).orElseThrow()); }
    public void applied(Attempt a) { jdbc.update("UPDATE delivery_publish_attempt SET applied=1 WHERE tenant_id=? AND request_key=? AND status='CREATED'",a.tenant,a.key); }
    private static int work(CreationState s) {
        if("QUEUED".equals(s.publishStatus))return 0; // The publish worker now owns this selection.
        if(s.publishedEdit!=null&&"SUCCEEDED".equals(s.publishedEdit.status))return 0;
        boolean missingRevisionReceipt=s.regeneration!=null&&"UNCERTAIN".equals(s.regeneration.status)
                &&(s.regeneration.revisionId==null||s.regeneration.executionJobId==null);
        return s.publishedEditPending()||s.materialEditPending()||Set.of("QUEUED","RUNNING").contains(s.analysisStatus)||!missingRevisionReceipt&&Set.of("QUEUED","SUBMITTING","RUNNING","IMPORTING","REVISING","UNCERTAIN").contains(s.generationStatus)
                ||s.batchTitleRecheckPending()||s.needsGenerationReconciliation()||s.needsMaterialRecovery()||s.materials.stream().anyMatch(m->"PROCESSING".equals(m.status)) ? 1
                : s.materials.stream().anyMatch(m->com.lynx.ad.modules.delivery.domain.service.CreationSyncRecovery.recoveryCandidate(s,m)) ? WAITING_FOR_RECEIPTS : 0;
    }
    public Set<String> usedMedia(String tenant) {
        Set<String> result=new HashSet<>();
        for(String body:jdbc.query("SELECT payload_json FROM delivery_publish_attempt WHERE tenant_id=? AND status='CREATED'",(r,n)->r.getString(1),tenant))try {
            for(var c:json.readTree(body).path("multi_product_creative_list")) {
                for(var v:c.path("video_material")){result.add(v.path("video_id").asText());result.add(v.path("video_cover_id").asText());}
                for(var image:c.path("image_material"))for(var id:image.path("image_ids"))result.add(id.asText());
                for(var card:c.path("carousel_material"))result.add(card.path("carousel_id").asText());
            }
        }catch(Exception ex){throw new IllegalStateException("Invalid durable publish payload",ex);}
        for(var s:jdbc.query("SELECT state_json FROM delivery_creation WHERE tenant_id=?",(r,n)->decode(r.getString(1)),tenant))if("CREATED".equals(s.publishStatus))for(var m:s.materials){
            if(m.carouselId!=null)result.add(m.carouselId);if(m.textAssetId!=null)result.add(m.textAssetId);
        }
        result.remove("");return result;
    }
    /** Explicit product bindings only; filenames and inferred categories are not associations. */
    public Set<String> productMedia(String tenant,String account,String product) {
        Set<String> result=new HashSet<>();
        for(var state:jdbc.query("SELECT state_json FROM delivery_creation WHERE tenant_id=?",(r,n)->decode(r.getString(1)),tenant)) {
            if(!Objects.equals(account,state.accountId))continue;
            for(var material:state.materials)if(Objects.equals(product,material.productId)) {
                if(material.videoAssetId!=null)result.add(material.videoAssetId);
                if(material.carouselId!=null)result.add(material.carouselId);
                result.addAll(material.imageAssetIds);
            }
        }
        return result;
    }
    /** Reuse selected product snapshots until the platform list provides its own product metadata. */
    public Map<String,List<CreationState.Product>> productsByPlan(String tenant,List<String> planIds) {
        Map<String,List<CreationState.Product>> result=new HashMap<>();
        summariesByPlan(tenant,planIds).forEach((id,summary)->result.put(id,summary.products()));
        return result;
    }
    public record PlanSummary(List<CreationState.Product> products,com.fasterxml.jackson.databind.JsonNode recommendations,String materialCoverAssetId) {
        public PlanSummary(List<CreationState.Product> products,com.fasterxml.jackson.databind.JsonNode recommendations){this(products,recommendations,null);}
    }
    /** Read product snapshots, budget forecasts and material covers without a query per plan. */
    public Map<String,PlanSummary> summariesByPlan(String tenant,List<String> planIds) {
        Map<String,PlanSummary> result=new HashMap<>();
        if(planIds.isEmpty())return result;
        String placeholders=String.join(",",Collections.nCopies(planIds.size(),"?"));
        var params=new ArrayList<Object>();params.add(tenant);params.addAll(planIds);
        jdbc.query("SELECT plan_id,state_json FROM delivery_creation WHERE tenant_id=? AND plan_id IN ("+placeholders+")",
                (org.springframework.jdbc.core.RowCallbackHandler)row->{
                    var state=decode(row.getString(2));
                    result.put(row.getString(1),new PlanSummary(List.copyOf(state.products),state.recommendations,
                            com.lynx.ad.modules.delivery.domain.service.PlanMaterialCover.localAsset(state)));
                },params.toArray());
        return result;
    }
    private static Timestamp now() { return Timestamp.from(Instant.now()); }
    private String encode(CreationState s) { try{return json.writeValueAsString(s);}catch(Exception e){throw new IllegalStateException(e);} }
    private CreationState decode(String s) { try{return json.readValue(s,CreationState.class);}catch(Exception e){throw new IllegalStateException(e);} }
}
