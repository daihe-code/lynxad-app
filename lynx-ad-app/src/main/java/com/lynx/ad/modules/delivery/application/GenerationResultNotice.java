package com.lynx.ad.modules.delivery.application;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.tenant.domain.model.BizRef;
import com.lynx.ad.modules.tenant.domain.model.InboxResult;
import com.lynx.ad.modules.tenant.infrastructure.persistence.InboxOutboxStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/** Enqueued under the creation row lock; delivery cannot replay generation or platform uploads. */
@Component
public class GenerationResultNotice {
    private final InboxOutboxStore outbox;
    public GenerationResultNotice(InboxOutboxStore outbox){this.outbox=outbox;}
    public void additionFinished(CreationState state,CreationState.GenerationAddition job) {
        boolean success="SUCCEEDED".equals(job.status);
        if(!success&&!"FAILED".equals(job.status))return;
        String kind=switch(job.type){case "VIDEO"->"视频";case "IMAGE"->"商品卡图片";default->"图文";};
        String title=kind+(success?"已生成":"生成失败");
        String body="计划「"+state.name+"」\n"+(success?"新增"+kind+"已加入素材列表。":"本次未新增"+kind+"，已有素材不受影响。");
        var result=new InboxResult(success?"GENERATED":"FAILED",state.name,state.planId,job.engineJobId,
                "addition:"+job.id,job.materialId,job.type,success?1:0,success?0:1);
        var ref=state.publishedEdit==null?new BizRef("CREATION_GENERATED",state.planId,result)
                :new BizRef("CREATION_EDIT_GENERATED",state.publishedEdit.targetPlanId,result);
        outbox.enqueue(new TenantId(state.tenantId),eventKey("creation-addition:"+state.planId+":"+job.id+":"+job.status),
                title,body,ref,Instant.now());
    }
    public void generated(CreationState state) {
        var revision=state.regeneration;
        if(state.engineJobId==null||revision==null&&state.engineTerminalStatus==null)return;
        String operation=revision!=null?revision.requestId:state.generationRetry!=null?state.generationRetry.requestId:"batch";
        int produced;
        if(revision!=null) {
            // The original job also contains earlier outputs. Only this exact replacement counts.
            var candidate=state.materials.stream().filter(m->revision.sourceId.equals(m.reviewSourceId)
                    &&m.id.equals(revision.resultMaterialId)&&m.pendingVersion()).findFirst().orElse(null);
            if("FAILED".equals(revision.status))produced=0;
            else if(candidate!=null&&"READY".equals(candidate.status))produced=1;
            else if(candidate!=null&&"FAILED".equals(candidate.status)&&"FAILED".equals(state.generationStatus))produced=0;
            else return;
        } else produced=state.generationCounts.stream().mapToInt(CreationState.GenerationCount::completed).sum();
        boolean complete="succeeded".equals(state.engineTerminalStatus);
        String outcome=produced==0?"FAILED":state.regeneration!=null?"NEW_VERSION":complete?"GENERATED":"PARTIAL";
        String title=switch(outcome){case "FAILED"->"素材生成失败";case "NEW_VERSION"->"新版本已生成，待确认";case "PARTIAL"->"部分素材生成完成";default->"素材生成完成";};
        String description=switch(outcome){case "FAILED"->"本次未生成素材。";case "NEW_VERSION"->"新素材已生成，请预览后确认使用。";case "PARTIAL"->"已生成 "+produced+" 条素材，部分素材生成失败。";default->"已生成 "+produced+" 条素材，可查看本次结果。";};
        if(revision!=null&&produced==0) {
            operation="revision:"+revision.requestId;
            title="素材重新生成失败";
            description="原素材已保留，请在原素材下查看失败原因。";
        }
        String body="计划「"+state.name+"」\n"+description;
        String materialId=revision==null?null:produced==0?revision.sourceId:revision.resultMaterialId;
        String materialType=revision==null?null:state.materials.stream().filter(m->m.id.equals(revision.sourceId)).map(m->m.type).findFirst().orElse(null);
        // Only count explicit failures. An unfilled target can also mean cancellation or an unknown result.
        int failed = 0;
        if (revision != null) {
            failed = produced == 0 ? 1 : 0;
        } else if (!complete || produced == 0) {
            var failures = state.generationCounts.stream().filter(count -> count.failed() > 0).toList();
            failed = failures.stream().mapToInt(CreationState.GenerationCount::failed).sum();
            var types = failures.stream().map(CreationState.GenerationCount::type).distinct().toList();
            if (types.size() == 1) materialType = types.getFirst();
        }
        var result=new InboxResult(outcome,state.name,state.planId,state.engineJobId,operation,materialId,materialType,produced,failed);
        String key=eventKey("creation-generated:"+state.planId+":"+state.engineJobId+":"+operation+":"+(revision==null?state.engineTerminalStatus:outcome));
        outbox.enqueue(new TenantId(state.tenantId),key,title,body,new BizRef(state.publishedEdit==null?"CREATION_GENERATED":"CREATION_EDIT_GENERATED",state.publishedEdit==null?state.planId:state.publishedEdit.targetPlanId,result),Instant.now());
    }
    private static String eventKey(String identity) {
        // Keep the complete outcome identity for deduplication within event_key VARCHAR(64).
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException unavailable){throw new IllegalStateException("SHA-256 unavailable",unavailable);}
    }
}
