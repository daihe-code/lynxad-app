package com.lynx.ad.modules.agentops.api;

import com.lynx.ad.common.api.ApiResponse;
import com.lynx.ad.common.domain.Ids.PlanId;
import com.lynx.ad.common.security.TenantContext;
import com.lynx.ad.modules.agentops.application.*;
import com.lynx.ad.modules.tenant.domain.port.UserRepository;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/delivery/plans/{id}/optimization")
public class OptimizationController {
    private final OptimizationMonitoringService service;
    private final UserRepository users;
    private OptimizationCreativeService creative;
    private OptimizationRuleDetailsService details;
    private OptimizationRuleResumeService resume;
    @org.springframework.beans.factory.annotation.Autowired public void resume(OptimizationRuleResumeService value){resume=value;}
    private OptimizationDecisionService decisions;private OptimizationReviewService reviews;
    @org.springframework.beans.factory.annotation.Autowired public void decisions(OptimizationDecisionService value,OptimizationReviewService review){decisions=value;reviews=review;}
    @org.springframework.beans.factory.annotation.Autowired public void details(OptimizationRuleDetailsService value){details=value;}
    @org.springframework.beans.factory.annotation.Autowired public void creative(OptimizationCreativeService value){creative=value;}
    public record Change(long expectedVersion,OptimizationPolicy policy) {}
    private final MonitoringTickets tickets;
    private final com.fasterxml.jackson.databind.ObjectMapper json;
    public OptimizationController(OptimizationMonitoringService service,UserRepository users,MonitoringTickets tickets,
                                  com.fasterxml.jackson.databind.ObjectMapper json) {
        this.service=service;this.users=users;this.tickets=tickets;this.json=json;
    }
    public record Checked(long version,java.time.LocalDate day,String planStatus,OptimizationRuleResumeService.Outcome outcome,String ticket) {
        OptimizationRuleResumeService.Confirmation confirmation(){
            return new OptimizationRuleResumeService.Confirmation(version,day,planStatus,outcome);
        }
    }
    private ApiResponse<?> preview(String id,String operation,OptimizationRuleResumeService.Preview p,OptimizationRules rules){
        var c=new OptimizationRuleResumeService.Confirmation(p.version(),p.day(),p.planStatus(),p.outcome());
        com.fasterxml.jackson.databind.node.ObjectNode value=json.valueToTree(p);
        return ApiResponse.ok(value.put("ticket",tickets.issue(tickets.scope(id,operation)+c+MonitoringTickets.amounts(rules))));
    }
    @GetMapping public ApiResponse<OptimizationMonitoringService.View> view(@PathVariable String id) {return ApiResponse.ok(service.view(TenantContext.requireTenantId(),new PlanId(id)));}
    public record RulesChange(long expectedVersion,boolean enabled,OptimizationRules rules,Checked confirmation,boolean confirmTransfer,String ticket) {
        String operation(){return "edit:"+expectedVersion+":"+enabled+":"+confirmTransfer;}
    }
    public record Intent(String ticket) {}
    @PostMapping("/rules/intent") public ApiResponse<Intent> intent(@PathVariable String id,@RequestBody RulesChange body) {
        // Authorize the precise edit, not an immediate platform pause. That branch needs its own preview.
        return ApiResponse.ok(new Intent(tickets.issue(tickets.scope(id,body.operation())+":"+MonitoringTickets.amounts(body.rules()))));
    }
    @PostMapping("/rules/preview") public ApiResponse<?> rulesPreview(@PathVariable String id,@RequestBody RulesChange body) {
        return preview(id,body.operation(),resume.configurationPreview(TenantContext.requireTenantId(),new PlanId(id),body.rules(),body.expectedVersion()),body.rules());
    }
    @GetMapping("/rules") public ApiResponse<OptimizationMonitoringService.View> rules(@PathVariable String id) {return ApiResponse.ok(service.rulesView(TenantContext.requireTenantId(),new PlanId(id)));}
    @GetMapping("/details") public ApiResponse<OptimizationRuleDetailsService.Details> details(@PathVariable String id,@RequestParam(defaultValue="false") boolean today,@RequestParam(defaultValue="ALL") String category,@RequestParam(defaultValue="7") int days,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize){return ApiResponse.ok(details.details(TenantContext.requireTenantId(),new PlanId(id),today,category,days,pageNum,pageSize));}
    @PutMapping("/rules") public ApiResponse<OptimizationMonitoringService.View> rules(@PathVariable String id,@RequestBody RulesChange body) {
        var tenant=TenantContext.requireTenantId();
        var plan=new PlanId(id);
        var checked=body.confirmation();
        String scope=tickets.scope(id,body.operation());
        if(checked==null)tickets.consume(body.ticket(),scope+":"+MonitoringTickets.amounts(body.rules()));
        else tickets.consume(checked.ticket(),scope+checked.confirmation()+MonitoringTickets.amounts(body.rules()));
        resume.configure(tenant,plan,body.rules(),body.enabled(),body.expectedVersion(),checked==null?null:checked.confirmation(),operatorName(),body.confirmTransfer());
        return ApiResponse.ok(service.rulesView(tenant,plan));
    }
    @GetMapping("/rules/resume-preview") public ApiResponse<?> resumePreview(@PathVariable String id){
        return preview(id,"resume",resume.preview(TenantContext.requireTenantId(),new PlanId(id)),null);
    }
    public record RulesPause(long expectedVersion,String ticket) {}
    @PostMapping("/rules/pause/intent") public ApiResponse<Intent> pauseIntent(@PathVariable String id,@RequestBody RulesPause body) {
        return ApiResponse.ok(new Intent(tickets.issue(tickets.scope(id,"pause:"+body.expectedVersion()))));
    }
    @PostMapping("/rules/pause") public ApiResponse<OptimizationMonitoringService.View> pause(@PathVariable String id,@RequestBody RulesPause body){
        var tenant=TenantContext.requireTenantId();var plan=new PlanId(id);
        tickets.consume(body.ticket(),tickets.scope(id,"pause:"+body.expectedVersion()));
        resume.pause(tenant,plan,body.expectedVersion(),operatorName());
        return ApiResponse.ok(service.rulesView(tenant,plan));
    }
    @PostMapping("/rules/discard/intent") public ApiResponse<Intent> discardIntent(@PathVariable String id,@RequestBody RulesPause body) {
        return ApiResponse.ok(new Intent(tickets.issue(tickets.scope(id,"discard:"+body.expectedVersion()))));
    }
    @PostMapping("/rules/discard") public ApiResponse<OptimizationMonitoringService.View> discard(@PathVariable String id,@RequestBody RulesPause body) {
        var tenant=TenantContext.requireTenantId();var plan=new PlanId(id);
        tickets.consume(body.ticket(),tickets.scope(id,"discard:"+body.expectedVersion()));
        resume.discardPending(tenant,plan,body.expectedVersion(),operatorName());
        return ApiResponse.ok(service.rulesView(tenant,plan));
    }
    @PostMapping("/rules/resume") public ApiResponse<OptimizationRuleResumeService.Result> resume(@PathVariable String id,@RequestBody Checked body){
        tickets.consume(body.ticket(),tickets.scope(id,"resume")+body.confirmation());
        return ApiResponse.ok(resume.resume(TenantContext.requireTenantId(),new PlanId(id),body.confirmation(),operatorName()));
    }
    private String operatorName(){
        return users.findById(TenantContext.userId()).flatMap(user->user.profile())
            .map(profile->profile.nickname()).filter(name->!name.isBlank()).orElse("操作人");
    }
    @GetMapping("/decisions/{event}/preview") public ApiResponse<?> preview(@PathVariable String id,@PathVariable String event){
        String scope=tickets.scope(id,"decision:"+event);
        var p=decisions.preview(TenantContext.requireTenantId().value(),id,event);
        com.fasterxml.jackson.databind.node.ObjectNode value=json.valueToTree(p);
        return ApiResponse.ok(value.put("hash",tickets.issue(scope+":"+p.hash())+"."+p.hash()));
    }
    public record Confirmation(long expectedVersion,String previewHash){}
    @PostMapping("/decisions/{event}/confirm") public ApiResponse<?> confirm(@PathVariable String id,@PathVariable String event,@RequestBody Confirmation body){
        String[] parts=java.util.Objects.toString(body.previewHash(),"").split("[.]",2);
        if(parts.length!=2)throw new com.lynx.ad.common.exception.BizException(1804,"请重新预览");
        tickets.consume(parts[0],tickets.scope(id,"decision:"+event)+":"+parts[1]);
        return ApiResponse.ok(decisions.confirm(TenantContext.requireTenantId().value(),id,event,TenantContext.userId().value(),body.expectedVersion(),parts[1]));
    }
    public record Workflow(String workflow){}
    @PostMapping("/decisions/{event}/track") public ApiResponse<?> track(@PathVariable String id,@PathVariable String event,@RequestBody Workflow body){tickets.scope(id,"track");return ApiResponse.ok(reviews.start(TenantContext.requireTenantId().value(),id,event,body.workflow()));}
    @PutMapping public ApiResponse<OptimizationMonitoringService.View> save(@PathVariable String id,@RequestBody Change body) {return ApiResponse.ok(service.save(TenantContext.requireTenantId(),new PlanId(id),body.policy()==null?null:body.policy().authorized(TenantContext.userId().value()),body.expectedVersion()));}
    @PostMapping("/check") public ApiResponse<OptimizationMonitoringService.View> check(@PathVariable String id) {return ApiResponse.ok(service.run(TenantContext.requireTenantId(),new PlanId(id)));}
    @GetMapping("/candidates") public ApiResponse<?> candidates(@PathVariable String id){return ApiResponse.ok(service.candidates(TenantContext.requireTenantId(),new PlanId(id)));}
    @GetMapping("/creative-jobs") public ApiResponse<?> creativeJobs(@PathVariable String id){return ApiResponse.ok(creative.history(TenantContext.requireTenantId().value(),id));}
    public record CreativeReview(boolean approved){}
    @PostMapping("/creative-jobs/{job}/review") public ApiResponse<?> review(@PathVariable String id,@PathVariable String job,@RequestBody CreativeReview body){creative.approve(TenantContext.requireTenantId().value(),id,job,body.approved());return ApiResponse.ok(null);}
}
