package com.lynx.ad.application.tenant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.domain.Ids.UserId;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.*;
import com.lynx.ad.modules.billing.application.GenerationCharges;
import com.lynx.ad.modules.billing.application.GenerationHoldReconciliation;
import com.lynx.ad.modules.billing.application.WorkspacePricing;
import com.lynx.ad.modules.billing.application.PaymentCommandService;
import com.lynx.ad.modules.billing.application.PointWalletService;
import com.lynx.ad.modules.billing.infrastructure.adapter.AlipayPaymentAdapter;
import com.lynx.ad.modules.creative.application.VideoRemakeService;
import com.lynx.ad.modules.creative.infrastructure.adapter.CreationEngineClient;
import com.lynx.ad.modules.delivery.application.CreationWorkflowService;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import com.lynx.ad.modules.delivery.infrastructure.adapter.CreationQianchuanGateway;
import com.lynx.ad.modules.delivery.infrastructure.persistence.CreationStore;
import com.lynx.ad.modules.tenant.application.WorkspaceTerminationService;
import com.lynx.ad.modules.tenant.domain.model.PasswordHasher;
import com.lynx.ad.modules.tenant.domain.port.OtpStore;
import com.lynx.ad.modules.tenant.domain.port.UserRepository;
import com.lynx.ad.starter.LynxAdApplication;
import com.lynx.ad.support.AbstractContainerIT;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(classes=LynxAdApplication.class,properties={"lynx.ad.team-termination.poll-ms=600000","lynx.ad.creation.poll-ms=600000",
        "lynx.ad.billing.generation-hold-initial-ms=600000"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WorkspaceTerminationIT extends AbstractContainerIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtService jwt;
    @Autowired WorkspaceTerminationService termination;
    @Autowired PointWalletService wallet;
    @Autowired GenerationHoldReconciliation holdReconciliation;
    @Autowired GenerationCharges charges;
    @Autowired CreationStore creations;
    @Autowired CreationWorkflowService workflow;
    @Autowired UserRepository users;
    @Autowired OtpStore otp;
    @Autowired PasswordHasher hashes;
    @Autowired PaymentCommandService payments;
    @Autowired VideoRemakeService remakes;
    @MockitoBean com.lynx.ad.modules.tenant.domain.port.SmsGateway closureSms;
    @MockitoBean CreationEngineClient engine;
    @MockitoBean CreationQianchuanGateway qianchuan;
    @MockitoBean AlipayPaymentAdapter alipay;

    @Test void terminationCancelsTheUnsentJobKeepsRunningWorkAndNeverChangesExistingAds() throws Exception {
        String phone="13900009501";
        UserId owner=user(phone), member=user("13900009502"), outsider=user("13900009503");
        TenantId tenant=tenant(owner,member);
        String id=tenant.value();
        wallet.credit(id,"initial",new BigDecimal("100"));
        wallet.reserve(id,"queued-test",null,owner.value(),new BigDecimal("15"));
        wallet.reserve(id,"sent-test",null,owner.value(),new BigDecimal("25"));
        jdbc.update("INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json) VALUES(?,?,?)",id,"queued-test",
                json.writeValueAsString(new GenerationCharges.Quote(null,Map.of("image",1),Map.of("image",new BigDecimal("15")))));
        CreationState queued=new CreationState();
        queued.planId=ad(id,"queued","draft",null);queued.tenantId=id;queued.userId=owner.value();
        queued.generationStatus="QUEUED";queued.generationChargeKey="queued-test";
        creations.insert(queued);
        String live=ad(id,"live-before-stop","delivering","123456720");
        String binding=uuid(), real=uuid();
        jdbc.update("INSERT INTO real_ad_account(id,platform,id_namespace,advertiser_id) VALUES(?,'QIANCHUAN','advertiser',?)",real,real);
        jdbc.update("INSERT INTO ad_account_binding(id,tenant_id,real_account_id,bound_user_id,status) VALUES(?,?,?,?,'ACTIVE')",binding,id,real,owner.value());
        String token=sms(owner,tenant), ordinary=jwt.issue(owner,Optional.of(tenant),MemberRole.OWNER,SysRole.USER);
        String memberJwt=jwt.issue(member,Optional.of(tenant),MemberRole.MEMBER,SysRole.USER);
        String outsideJwt=jwt.issue(outsider,Optional.empty(),null,SysRole.USER);
        var impact=ok(call(get(path(id)+"/preview"),token,null));
        assertEquals(2,impact.path("affectedMembers").asInt());
        assertEquals(40,impact.at("/equity/frozen").asInt());
        assertEquals("ACTIVE",status(id));
        assertEquals(403,call(post(path(id)),memberJwt,confirmation("隔离测试团队",2,true)).path("code").asInt());
        assertEquals(409,call(post(path(id)),ordinary,confirmation("隔离测试团队",2,true)).path("code").asInt());
        assertEquals(409,call(post(path(id)),token,confirmation("隔离测试团队",1,true)).path("code").asInt());
        assertEquals(400,call(post(path(id)),token,confirmation("隔离测试团队",2,false)).path("code").asInt());
        String closure="/api/v1/tenant/account/closure";
        String memberToken=jwt.issueForSmsLogin(users.findById(member).orElseThrow(),Optional.of(tenant),MemberRole.MEMBER,Instant.now());
        var pendingScope=ok(call(get(closure+"-preview"),memberToken,null));
        var pendingClosure=ok(call(post(closure+"/start"),memberToken,Map.of("scopeRevision",pendingScope.path("scopeRevision").asText())));
        String pendingId=pendingClosure.at("/progress/id").asText();
        var started=ok(call(post(path(id)),token,confirmation("隔离测试团队",2,true)));
        String caseId=started.at("/progress/id").asText(), key=started.path("receipt").asText();
        assertEquals(caseId,ok(call(post(path(id)),token,confirmation("隔离测试团队",2,true))).at("/progress/id").asText());
        assertEquals("TERMINATING",status(id));
        assertEquals("STALE",ok(call(get(closure+"/"+pendingId+"/progress")
                .header("X-Closure-Receipt",pendingClosure.path("receipt").asText()),null,null)).path("status").asText());
        assertEquals(403,call(get(path(id)),outsideJwt,null).path("code").asInt());
        assertEquals(401,call(get("/api/v1/tenant/workspaces/current"),memberJwt,null).path("code").asInt());
        assertEquals(401,call(get("/api/v1/tenant/workspaces/current"),token,null).path("code").asInt());
        assertEquals(403,call(get("/api/v1/tenant/team-termination/"+caseId+"/progress")
                .header("X-Termination-Receipt","0".repeat(64)),null,null).path("code").asInt());
        assertEquals("DRAINING",progress(caseId,key).path("taskStatus").asText());
        assertFalse(progress(caseId,key).path("automaticallyPausesAds").asBoolean(true));
        assertThrows(BizException.class,()->wallet.reserve(id,"new-work",null,owner.value(),BigDecimal.ONE));
        workflow.process(creations.get(id,queued.planId));
        assertEquals("RELEASED",reservation(id,"queued-test"));
        assertEquals("HELD",reservation(id,"sent-test"));
        termination.reconcile();
        assertEquals("TERMINATING",status(id));
        wallet.settleActualVideo(id,"sent-test",new BigDecimal("114"));
        termination.reconcile();
        assertEquals("TERMINATED",status(id));
        var finished=progress(caseId,key);
        assertEquals("RECONCILED",finished.path("taskStatus").asText());
        assertEquals("REVIEW_REQUIRED",finished.path("equityStatus").asText());
        assertEquals(14,finished.at("/equity/debt").asInt());
        assertEquals("delivering",jdbc.queryForObject("SELECT status FROM ad_plan WHERE id=?",String.class,live));
        assertEquals("123456720",jdbc.queryForObject("SELECT qc_plan_id FROM ad_plan WHERE id=?",String.class,live));
        assertEquals("ACTIVE",jdbc.queryForObject("SELECT status FROM ad_account_binding WHERE id=?",String.class,binding));
        verifyNoInteractions(engine,qianchuan);
        var aftercare=aftercare(phone,caseId,key);
        assertEquals(401,call(get("/api/v1/tenant/workspaces/current"),aftercare,null).path("code").asInt());
        assertEquals(401,call(post(path(id)),aftercare,confirmation("隔离测试团队",2,true)).path("code").asInt());
        var scope=ok(call(get(closure+"-preview"),aftercare,null));
        assertFalse(scope.path("services").get(0).path("requiresOwnerDisposition").asBoolean(true));
        var closing=ok(call(post(closure+"/send"),aftercare,Map.of("scopeRevision",scope.path("scopeRevision").asText())));
        var proof=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(closureSms).sendClosure(eq(new PhoneNumber(phone)),proof.capture());
        assertEquals("COMPLETED",ok(call(post(closure+"/"+closing.at("/progress/id").asText()+"/submit"),aftercare,
                Map.of("confirmed",true,"code",proof.getValue()))).path("status").asText());
        assertEquals("REVIEW_REQUIRED",progress(caseId,key).path("equityStatus").asText());
        assertEquals("delivering",jdbc.queryForObject("SELECT status FROM ad_plan WHERE id=?",String.class,live));
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void sentRemakeSettlesOnlyWithVerifiedUsageAndUnsentConfirmationReleasesItsHold(boolean verified) throws Exception {
        UserId owner=user(verified?"13900009521":"13900009523"), member=user(verified?"13900009522":"13900009524");
        TenantId tenant=tenant(owner,member);
        String id=tenant.value(), sent=uuid(), unsent=uuid(), external="rpt_"+"a".repeat(32);
        wallet.credit(id,"initial",new BigDecimal("100"));
        for(String task:new String[]{sent,unsent}) {
            String charge="remake:"+task;
            wallet.reserve(id,charge,null,owner.value(),new BigDecimal("10"));
            jdbc.update("INSERT INTO workspace_generation_charge(tenant_id,task_key,rates_json) VALUES(?,?,?)",id,charge,
                    json.writeValueAsString(new GenerationCharges.Quote(null,
                            Map.of(WorkspacePricing.REMAKE_720P_SECOND,10),Map.of(WorkspacePricing.REMAKE_720P_SECOND,BigDecimal.ONE))));
        }
        for(String task:new String[]{sent,unsent}) jdbc.update("""
                INSERT INTO creative_video_remake(tenant_id,id,actor_id,binding_id,product_name,phase,request_json,engine_id)
                VALUES(?,?,?,'isolated-binding','测试商品',?,'{}',?)
                """,id,task,owner.value(),task.equals(sent)?"GENERATING":"CONFIRMING",task.equals(sent)?external:"rpt_not_dispatched");
        var start=ok(call(post(path(id)),sms(owner,tenant),confirmation("隔离测试团队",2,true)));
        String caseId=start.at("/progress/id").asText(),key=start.path("receipt").asText();
        assertEquals(2,progress(caseId,key).at("/inFlight/remake").asInt());
        var receipt=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("""
                {"id":"%s","store_id":"%s","status":"succeeded","delivery":{"typography_passed":true,"video_url":"https://example.invalid/out.mp4","cover_url":"https://example.invalid/cover.jpg"}}
                """.formatted(external,id));
        if(verified)receipt.withObject("/delivery").put("renderer_version","muse-native-local-v1").put("slot_id","__final__").put("duration_seconds",7.2);
        when(engine.remake(eq("GET"),contains(external),isNull())).thenReturn(receipt);
        remakes.advance();
        assertEquals(verified?"SETTLED":"HELD",reservation(id,"remake:"+sent));
        assertEquals("RELEASED",reservation(id,"remake:"+unsent));
        assertEquals(verified?93:90,wallet.balance(id).available().intValueExact());
        if(!verified) {
            String task="remake:"+sent;
            Instant now=Instant.now();
            jdbc.update("UPDATE point_reservation SET created_at=? WHERE tenant_id=? AND task_key=?",Timestamp.from(now.minus(Duration.ofHours(23))),id,task);
            holdReconciliation.tick();
            assertNull(jdbc.queryForObject("SELECT reconciliation_started_at FROM point_reservation WHERE tenant_id=? AND task_key=?",
                    Timestamp.class,id,task));
            jdbc.update("UPDATE point_reservation SET created_at=? WHERE tenant_id=? AND task_key=?",Timestamp.from(now.minus(Duration.ofHours(25))),id,task);
            holdReconciliation.tick();
            assertNotNull(jdbc.queryForObject("SELECT reconciliation_started_at FROM point_reservation WHERE tenant_id=? AND task_key=?",
                    Timestamp.class,id,task));
            assertEquals("HELD",reservation(id,task));
            jdbc.update("UPDATE point_reservation SET created_at=? WHERE tenant_id=? AND task_key=?",Timestamp.from(now.minus(Duration.ofHours(49))),id,task);
            holdReconciliation.tick();
            assertNotNull(jdbc.queryForObject("SELECT settlement_timed_out_at FROM point_reservation WHERE tenant_id=? AND task_key=?",
                    Timestamp.class,id,task));
            assertEquals("RELEASED",reservation(id,task));
            charges.finishMeasured(id,task,new GenerationCharges.MeasuredUsage(Map.of(WorkspacePricing.REMAKE_720P_SECOND,7),List.of()));
            assertEquals("RELEASED",reservation(id,task));
            assertEquals(100,wallet.balance(id).available().intValueExact());
            assertEquals(0,wallet.balance(id).consumed().signum());
        }
        verify(engine).remake(eq("GET"),contains(external),isNull());
        verify(engine,never()).remake(eq("POST"),anyString(),any());
        verifyNoInteractions(qianchuan);
        termination.reconcile();
        if(verified)assertEquals("TERMINATED",progress(caseId,key).path("serviceStatus").asText());
    }

    @Test void unknownProviderWorkAndLateCashStayInOriginalCaseWithoutAnAutomaticRefundOrResubmission() throws Exception {
        UserId owner=user("13900009511"), member=user("13900009512");
        TenantId tenant=tenant(owner,member);
        String id=tenant.value(),order=uuid(),payment=uuid();
        wallet.credit(id,"initial",new BigDecimal("50"));
        wallet.reserve(id,"unknown",null,owner.value(),new BigDecimal("20"));
        jdbc.update("INSERT INTO billing_order(id,tenant_id,plan_code,type,status,list_price_fen,payable_fen) VALUES(?,?,'BASIC','FIRST_SUBSCRIBE','PENDING_PAY',29900,29900)",order,id);
        jdbc.update("INSERT INTO billing_payment(id,tenant_id,order_id,channel,status,amount_fen) VALUES(?,?,?,'ALIPAY','CREATED',29900)",payment,id,order);
        var start=ok(call(post(path(id)),sms(owner,tenant),confirmation("隔离测试团队",2,true)));
        String caseId=start.at("/progress/id").asText(), key=start.path("receipt").asText();
        assertEquals(1,progress(caseId,key).at("/equity/pendingOrders").asInt());
        when(alipay.notification(anyMap())).thenReturn(new AlipayPaymentAdapter.Trade(payment,AlipayPaymentAdapter.Status.PAID,"test-provider-receipt",29900));
        payments.alipayNotify(Map.of("test","verified"));
        payments.alipayNotify(Map.of("test","verified"));
        assertEquals("PAID",jdbc.queryForObject("SELECT status FROM billing_order WHERE id=?",String.class,order));
        assertEquals(1,progress(caseId,key).at("/equity/latePayments").asInt());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_subscription WHERE tenant_id=?",Integer.class,id));
        assertEquals(30,wallet.balance(id).available().intValueExact());
        jdbc.update("UPDATE workspace_termination SET deadline_at=CURRENT_TIMESTAMP-interval '1 second' WHERE id=?",caseId);
        termination.reconcile();
        assertEquals("TERMINATED",status(id));
        assertEquals("REVIEW_REQUIRED",progress(caseId,key).path("taskStatus").asText());
        assertEquals("HELD",reservation(id,"unknown"));
        assertEquals(403,call(post("/api/v1/tenant/auth/sms/aftercare"),null,Map.of(
                "caseId",caseId,"receipt",key,"phone","13900009512","code","123456")).path("code").asInt());
        wallet.release(id,"unknown");
        assertEquals("RECONCILED",progress(caseId,key).path("taskStatus").asText());
        assertEquals("REVIEW_REQUIRED",progress(caseId,key).path("equityStatus").asText());
        TenantContext.set(new TenantPrincipal(new UserId("test-ops"),Optional.empty(),Optional.empty(),SysRole.ADMIN));
        try {assertEquals("REVIEWED",termination.recordReview(id,"CASE-12345").equityStatus());}
        finally {TenantContext.clear();}
        assertEquals(50,wallet.balance(id).available().intValueExact());
        verifyNoInteractions(engine,qianchuan);
    }

    private String aftercare(String phone,String id,String key) throws Exception {
        otp.save(new PhoneNumber(phone),hashes.hash("399675"),Duration.ofMinutes(5));
        return ok(call(post("/api/v1/tenant/auth/sms/aftercare"),null,
                Map.of("phone",phone,"code","399675","caseId",id,"receipt",key))).path("token").asText();
    }
    private String sms(UserId owner,TenantId tenant) {
        return jwt.issueForSmsLogin(users.findById(owner).orElseThrow(),Optional.of(tenant),MemberRole.OWNER,Instant.now());
    }
    private UserId user(String phone) {
        var user=new UserId(uuid());
        jdbc.update("INSERT INTO sys_user(id,phone,status) VALUES(?,?,'ACTIVE')",user.value(),phone);
        return user;
    }
    private TenantId tenant(UserId owner,UserId member) {
        var id=new TenantId(uuid());
        jdbc.update("INSERT INTO sys_tenant(id,name,status) VALUES(?,'隔离测试团队','ACTIVE')",id.value());
        jdbc.update("INSERT INTO tenant_member(tenant_id,user_id,member_role,membership_id,status) VALUES(?,?,'OWNER',?,'ACTIVE'),(?,?,'MEMBER',?,'ACTIVE')",
                id.value(),owner.value(),uuid(),id.value(),member.value(),uuid());
        return id;
    }
    private String ad(String tenant,String name,String status,String qcId){
        String id=uuid();
        jdbc.update("INSERT INTO ad_plan(id,tenant_id,aweme_id,name,status,qc_plan_id) VALUES(?,?,'811',?,?,?)",id,tenant,name,status,qcId);
        return id;
    }
    private JsonNode progress(String id,String key) throws Exception {
        return ok(call(get("/api/v1/tenant/team-termination/"+id+"/progress").header("X-Termination-Receipt",key),null,null));
    }
    private String status(String tenant){return jdbc.queryForObject("SELECT status FROM sys_tenant WHERE id=?",String.class,tenant);}
    private String reservation(String tenant,String task){return jdbc.queryForObject("SELECT status FROM point_reservation WHERE tenant_id=? AND task_key=?",String.class,tenant,task);}
    private static String uuid(){return UUID.randomUUID().toString();}
    private static String path(String id){return "/api/v1/tenant/workspaces/"+id+"/termination";}
    private static Map<String,Object> confirmation(String name,int members,boolean confirmed){return Map.of("teamName",name,"affectedMembers",members,"confirmed",confirmed);}
    private JsonNode call(MockHttpServletRequestBuilder request,String token,Object body)throws Exception {
        if(token!=null)request.header("Authorization","Bearer "+token);
        if(body!=null)request.contentType("application/json").content(json.writeValueAsBytes(body));
        return json.readTree(mvc.perform(request).andReturn().getResponse().getContentAsString());
    }
    private JsonNode ok(JsonNode response){assertEquals(0,response.path("code").asInt(),response.path("message").asText());return response.path("data");}
}
