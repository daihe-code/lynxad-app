package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import java.util.*;

/** The closed slot is excluded from draft reads and retries; the original engine receipt remains unchanged. */
final class SupportRedoIsolation {
    private static final Map<String,String> EXPECTED=Map.of("VIDEO","videos","IMAGE","product_cards","CAROUSEL","image_texts");
    private SupportRedoIsolation() {}

    static boolean hasClosedSlot(CreationState s,String type){
        return s.closedSupportRedos.stream().anyMatch(t->t.jobId().equals(s.engineJobId)&&t.type().equals(type));
    }

    static boolean blocksRetry(CreationState s,CreationState.GenerationIssue issue){
        return s.closedSupportRedos.stream().anyMatch(t->t.jobId().equals(s.engineJobId)&&t.type().equals(issue.type())
                &&t.productId().equals(issue.productId())&&(t.slotId().equals(issue.slotId())||t.parentId().equals(issue.materialId())
                ||issue.materialId()==null||issue.slotId()==null));
    }

    static JsonNode draftJob(CreationState s,JsonNode job){
        var closed=s.closedSupportRedos.stream().filter(t->t.jobId().equals(job.path("job_id").asText())
                &&t.jobId().equals(s.engineJobId)&&t.productId().equals(s.generationGroupProducts.get(t.groupId()))).toList();
        if(closed.isEmpty()||!(job instanceof ObjectNode))return job;
        var masked=(ObjectNode)job.deepCopy();
        for(var row:masked.path("groups"))if(row instanceof ObjectNode group){
            String groupId=group.path("group_id").asText();
            var targets=closed.stream().filter(t->t.groupId().equals(groupId)).toList();
            if(targets.isEmpty())continue;
            var omit=new HashSet<String>();
            for(var target:targets){
                omit.add(target.parentId());
                for(var item:group.path("materials"))if(target.type().equals(type(item))
                        &&(target.slotId().equals(item.path("detail").path("set_id").asText())
                        ||target.slotId().equals(item.path("material_slot_id").asText())))addId(omit,item.path("material_id"));
            }
            boolean grew;
            do{
                int before=omit.size();
                for(var op:group.path("material_operations"))if(omit.contains(op.path("parent_material_id").asText()))addId(omit,op.path("material_id"));
                for(var item:group.path("materials"))if(omit.contains(item.path("detail").path("parent_material_id").asText()))addId(omit,item.path("material_id"));
                grew=omit.size()>before;
            }while(grew);
            if(group.path("materials") instanceof ArrayNode items)for(int n=items.size()-1;n>=0;n--){
                var item=items.get(n);
                if(omit.contains(item.path("material_id").asText())||omit.contains(item.path("detail").path("parent_material_id").asText()))items.remove(n);
            }
            if(group.path("generation_failures") instanceof ArrayNode failures)for(int n=failures.size()-1;n>=0;n--){
                var failure=failures.get(n);
                if(targets.stream().anyMatch(t->t.type().equals(type(failure))&&t.slotId().equals(failure.path("slot_id").asText())))failures.remove(n);
            }
            if(group.path("expected") instanceof ObjectNode expected)for(var t:targets){
                String key=EXPECTED.get(t.type());
                if(key!=null&&expected.path(key).isIntegralNumber())expected.put(key,Math.max(0,expected.path(key).asInt()-1));
            }
        }
        return masked;
    }

    private static String type(JsonNode item){return GenerationIssueMapper.type(item.path("material_type").asText());}
    private static void addId(Set<String> omit,JsonNode id){String value=id.asText("");if(!value.isBlank())omit.add(value);}
}
