package com.lynx.ad.modules.agentops.infrastructure;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.lynx.ad.common.domain.Ids.*;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.agentops.application.*;
import com.lynx.ad.modules.delivery.application.PlanInsightsService;
import com.lynx.ad.modules.delivery.domain.model.*;
import com.lynx.ad.modules.delivery.domain.port.AdPlanRepository;
import com.lynx.ad.modules.delivery.infrastructure.persistence.PlanTransferStore;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class OptimizationDecisionPersistenceTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    JdbcTemplate jdbc;OptimizationStore store;OptimizationAutomationStore journal;OptimizationConfirmationStore confirmations;OptimizationReviewStore reviews;OptimizationStore.State state;AdPlan plan;AdPlanRepository repo;
    private JdbcTemplate scratch;
    private String schema;

    // Only a disposable local MySQL instance can opt into the same suite as H2.
    private DriverManagerDataSource database() {
        if(!"true".equals(System.getenv("LYNXAD_MONITOR_LOCAL_MYSQL")))
            return new DriverManagerDataSource("jdbc:h2:mem:monitor_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE","sa","");
        String url="jdbc:mysql://127.0.0.1:55406/";
        String options="?allowPublicKeyRetrieval=true&useSSL=false&connectionTimeZone=Asia/Shanghai";
        String password=Objects.requireNonNull(System.getenv("LYNXAD_MONITOR_TEST_PASSWORD"));
        scratch=new JdbcTemplate(new DriverManagerDataSource(url+options,"root",password));
        String unique="lynxad_monitor_verify_"+UUID.randomUUID().toString().replace("-","");
        scratch.execute("CREATE DATABASE "+unique);
        schema=unique;
        return new DriverManagerDataSource(url+schema+options,"root",password);
    }
    @AfterEach void releaseLocalTestSchema(){
        if(schema!=null && schema.matches("lynxad_monitor_verify_[a-f0-9]{32}"))
            scratch.execute("DROP DATABASE "+schema);
    }

    @BeforeEach void setup()throws Exception{
        var ds=database();jdbc=new JdbcTemplate(ds);var tx=new DataSourceTransactionManager(ds);
        try(var c=ds.getConnection()){for(String migration:List.of("V22__plan_transfer.sql","V28__optimization_monitor.sql","V29__optimization_execution.sql","V50__optimization_rule_details.sql","V51__optimization_decision_reviews.sql","V55__optimization_rule_lifecycle.sql","V103__monitoring_duration.sql"))ScriptUtils.executeSqlScript(c,new ClassPathResource("db/migration-mysql/"+migration));}
        jdbc.execute("CREATE TABLE sys_tenant(id VARCHAR(64) PRIMARY KEY)");jdbc.update("INSERT INTO sys_tenant VALUES('tenant')");jdbc.execute("CREATE TABLE notification(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(64),channel VARCHAR(20),title VARCHAR(255),body TEXT,biz_type VARCHAR(64),biz_id VARCHAR(64),sent_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE agent_action(id VARCHAR(36),tenant_id VARCHAR(64),ad_plan_id VARCHAR(64),action_type VARCHAR(32),result VARCHAR(16),snapshot_ts TIMESTAMP(3))");
        var p=mock(AdPlan.class);plan=p;when(p.tenantId()).thenReturn(new TenantId("tenant"));when(p.id()).thenReturn(new PlanId("plan"));when(p.accountId()).thenReturn(new AccountId("account"));when(p.awemeId()).thenReturn(new AwemeId("aweme"));when(p.name()).thenReturn(new PlanName("测试计划"));when(p.qcPlanId()).thenReturn(Optional.of(new QcPlanId("123")));when(p.status()).thenReturn(PlanStatus.DELIVERING);
        repo=mock(AdPlanRepository.class);when(repo.findById(new TenantId("tenant"),new PlanId("plan"))).thenReturn(Optional.of(p));store=new OptimizationStore(jdbc,json,tx);journal=new OptimizationAutomationStore(jdbc,json,tx,repo);confirmations=new OptimizationConfirmationStore(jdbc,json,tx);reviews=new OptimizationReviewStore(jdbc,json);
        var d=OptimizationPolicy.defaults();var rules=new OptimizationRules(BigDecimal.ONE,new BigDecimal("400"),new BigDecimal("480"),"CONFIRM",5,new BigDecimal("100"),new BigDecimal("100"),new BigDecimal("200"));
        store.save(p,new OptimizationPolicy(true,"OBSERVE",d.dailySpendLimit(),d.maxLoss(),d.minSpend(),3,3,60,List.of(),null,null,null,rules),0);state=store.get(new TenantId("tenant"),new PlanId("plan")).orElseThrow();
    }
    ObjectNode report(String object){var n=json.createObjectNode().put("rule_version","merchant-rules-v2").put("complete",true).put("business_ready",true).put("diagnostics_ready",true);var advice=n.putArray("recommendations").addObject().put("type","GROWTH_BUDGET").put("object_id",object).put("title","预算方案").put("evidence","平台预算限制已核实").put("requires_confirmation",true).put("execution_allowed",false);advice.putObject("action").put("kind","BUDGET").put("expected","300").put("target","400").put("cause","MERCHANT_GROWTH");return n;}
    OptimizationAutomationStore.Event create(String object){journal.recordAdvice(state,report(object));return journal.ruleActions("tenant","plan",state.version()).stream().filter(e->e.report().path("recommendations").get(0).path("object_id").asText().equals(object)).findFirst().orElseThrow();}
    void approve(OptimizationAutomationStore.Event e,BigDecimal amount){confirmations.approve(e,"user",json.createObjectNode(),e.proposal(),e.report(),amount,new BigDecimal("200"),"owner");}
    OptimizationPolicy policy(boolean enabled){var p=state.policy();return new OptimizationPolicy(enabled,p.mode(),p.dailySpendLimit(),p.maxLoss(),p.minSpend(),p.minOrders(),p.persistenceWindows(),p.conversionDelayMinutes(),p.economics(),p.automation(),p.tactics(),p.creativeGeneration(),p.rules());}

    @Test void manualWriteKeepsRulesEnabledAndInvalidatesPreviouslyQueuedWork() {
        store.automationStore(journal);
        var event=create("before-manual");
        assertTrue(journal.claimAccount("tenant","account","owner"));
        approve(event,BigDecimal.TEN);
        journal.releaseAccount("tenant","account","owner");
        var tracked=create("tracked");
        var review=reviews.start(tracked,"budget",json.createObjectNode().put("budget","300"),
            json.createObjectNode(),MonitoringStrategy.Parameters.shadow());
        assertTrue(store.claim(state,"old-worker",Instant.now()));
        var oldReport=store.enqueue(state,"old-worker",Map.of("request_id","old-observation"));
        var gateway=mock(OptimizationExecutionGateway.class);
        when(gateway.related(plan)).thenReturn(List.of("plan"));
        var execution=new OptimizationExecutionService(store,journal,gateway,mock(PlanInsightsService.class));

        var owner=execution.manualClaim(plan);
        assertTrue(journal.manualWriteActive("tenant","account"));
        var refreshed=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertTrue(refreshed.enabled());
        assertNull(refreshed.holdReason());
        assertEquals(state.policy().rules(),refreshed.policy().rules());
        assertEquals(state.version()+1,refreshed.version());
        assertNull(refreshed.lastSuccess());
        assertEquals("RESOLVED",journal.event("tenant",event.id()).orElseThrow().status());
        assertEquals("RECOMMENDED",journal.event("tenant",tracked.id()).orElseThrow().status());
        assertEquals("NOT_SENT",confirmations.find("tenant",event.id()).orElseThrow().status());
        assertTrue(store.pending(refreshed).isEmpty());
        assertThrows(BizException.class,()->store.complete(state,"old-worker",oldReport,report("plan")));
        assertFalse(jdbc.queryForList("SELECT biz_type FROM notification",String.class).contains("OPTIMIZATION_TAKEOVER"));
        assertThrows(BizException.class,()->execution.manualClaim(plan));
        assertEquals(refreshed.version(),store.get(plan.tenantId(),plan.id()).orElseThrow().version());

        var actual=json.createObjectNode().put("budget","400");
        assertTrue(reviews.applied(review,actual));
        reviews.verifiedWorkflow(review,actual);
        assertEquals("SUCCEEDED",journal.event("tenant",tracked.id()).orElseThrow().status());
        execution.release(plan,owner);
        assertFalse(journal.manualWriteActive("tenant","account"));
        store.release(state,"old-worker",null);
        assertTrue(store.claim(refreshed,"fresh-worker",Instant.now()));
        var fresh=store.enqueue(refreshed,"fresh-worker",Map.of("request_id","fresh-observation"));
        store.complete(refreshed,"fresh-worker",fresh,report("after-manual"));
        assertNotNull(store.get(plan.tenantId(),plan.id()).orElseThrow().lastSuccess());
    }

    @ParameterizedTest
    @CsvSource({"ROI_PROTECTION,净成交ROI低于本计划要求,净成交 ROI 低于预期",
        "E4-02,净成交ROI走弱且低于要求,净成交 ROI 低于预期",
        "E4-02,净成交ROI走弱，当前仍达到要求,净成交 ROI 走弱"})
    void inboxSeparatesRoiBelowGoalFromRelativeDecline(String type,String summary,String title){
        var data=report("roi");
        data.withArray("recommendations").removeAll().addObject().put("type",type)
            .put("title",summary).put("evidence","净成交ROI 2.40 → 1.80");
        journal.recordAdvice(state,data);
        journal.recordAdvice(state,data);
        var row=jdbc.queryForMap("SELECT title,body,biz_id FROM notification WHERE biz_type='OPTIMIZATION_ADVICE'");
        assertEquals(title,row.get("title"));
        assertEquals("测试计划："+summary+"。净成交ROI 2.40 → 1.80",row.get("body"));
        assertEquals("plan",row.get("biz_id"));
    }

    @Test void adviceRemainsPendingAfterReadingButNotAfterDecisionOrPolicyChange(){
        var first=create("one");
        var both=report("one");
        both.withArray("recommendations").add(report("two").path("recommendations").get(0));
        journal.recordAdvice(state,both);
        var second=journal.ruleActions("tenant","plan",state.version()).stream()
                .filter(event->!event.id().equals(first.id())).findFirst().orElseThrow();
        var advice=new OptimizationInboxAdvice(jdbc);
        jdbc.execute("ALTER TABLE notification ADD COLUMN read_at TIMESTAMP NULL");
        jdbc.update("UPDATE notification SET read_at=CURRENT_TIMESTAMP WHERE id=?",first.id());
        assertEquals(new OptimizationInboxAdvice.Decision("测试计划","BUDGET",true),
                advice.decisions("tenant").get(first.id()));
        assertTrue(advice.decisions("other").isEmpty());
        jdbc.update("UPDATE optimization_event SET status='READY' WHERE id=?",first.id());
        var updated=advice.decisions("tenant");
        assertFalse(updated.get(first.id()).pending());
        assertTrue(updated.get(second.id()).pending());
        jdbc.update("UPDATE optimization_policy SET policy_version=policy_version+1 WHERE tenant_id='tenant'");
        assertFalse(advice.decisions("tenant").get(second.id()).pending());
        jdbc.update("UPDATE notification SET biz_id='unrelated' WHERE id=?",second.id());
        assertFalse(advice.decisions("tenant").containsKey(second.id()));
    }

    @Test void runawayCanQueueOnlyWithItsOwnAuthorizationAndOnlyOnce(){
        var r=state.policy().rules();
        var automatic=new OptimizationRules(r.roiFloor(),r.spendReminder(),r.spendProtection(),
            OptimizationRules.CONFIRM,r.runawayMinutes(),r.runawaySpend(),r.maxAddition(),r.dailyAddition(),OptimizationRules.AUTO_PAUSE);
        store.save(plan,automatic.policy(true),state.version());
        var enabled=store.get(plan.tenantId(),plan.id()).orElseThrow();
        var data=report("runaway");
        data.withArray("recommendations").removeAll().addObject().put("type","RUNAWAY_RISK")
            .put("title","触发跑飞拦截").put("execution_allowed",true)
            .putObject("action").put("kind","PAUSE").put("cause","RUNAWAY");
        journal.recordAdvice(enabled,data);
        journal.recordAdvice(enabled,data);
        assertEquals("READY",jdbc.queryForObject("SELECT status FROM optimization_event WHERE kind='PAUSE'",String.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE biz_type='OPTIMIZATION_ADVICE'",Integer.class));
        var gateway=mock(OptimizationExecutionGateway.class);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        var insights=mock(PlanInsightsService.class);
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,mock(OptimizationExecutionService.class),json);
        service.configure(plan.tenantId(),plan.id(),r,true,enabled.version(),null,"测试操作人");
        verifyNoInteractions(insights);
        var held=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertEquals(OptimizationStore.REVISION_HOLD,held.holdReason());
        assertEquals(OptimizationRules.CONFIRM,held.pendingRules().runawayAction());
        assertTrue(journal.pending().stream().noneMatch(e->"READY".equals(e.status())));
    }

    @Test void queuedAutomaticProtectionDoesNotRequestManualConfirmation(){
        var rules=state.policy().rules();
        var automatic=new OptimizationRules(rules.roiFloor(),rules.spendReminder(),rules.spendProtection(),
            OptimizationRules.AUTO_PAUSE,rules.runawayMinutes(),rules.runawaySpend(),rules.maxAddition(),rules.dailyAddition());
        store.save(plan,automatic.policy(true),state.version());
        var enabled=store.get(plan.tenantId(),plan.id()).orElseThrow();
        var data=report("protection");
        data.withArray("recommendations").removeAll().addObject().put("type","SPEND_PROTECTION")
            .put("title","当天消耗达到保护金额").put("execution_allowed",true)
            .putObject("action").put("kind","PAUSE").put("cause","DAILY_LIMIT");
        journal.recordAdvice(enabled,data);
        assertEquals("READY",jdbc.queryForObject("SELECT status FROM optimization_event WHERE kind='PAUSE'",String.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE biz_type='OPTIMIZATION_ADVICE'",Integer.class));
        var id=jdbc.queryForObject("SELECT id FROM optimization_event WHERE kind='PAUSE'",String.class);
        journal.finish(journal.event("tenant",id).orElseThrow(),"SKIPPED","最新消耗尚未达到每日限额",null);
        assertEquals("未执行：暂停投放",jdbc.queryForObject("SELECT title FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'",String.class));
    }

    @Test void executionInboxDistinguishesVerifiedSpendPauseFromAnUnconfirmedOrManualReview(){
        var event=create("spend-pause");
        var proposal=json.createObjectNode().put("kind","PAUSE").put("cause","DAILY_LIMIT").put("target","PAUSED");
        jdbc.update("UPDATE optimization_event SET kind='PAUSE',status='EXECUTING',proposal_json=?,evidence=? WHERE id=?",
                proposal.toString(),"当天消耗 ¥125，保护金额 ¥120。",event.id());
        var submitted=journal.event("tenant",event.id()).orElseThrow();
        journal.finish(submitted,"VERIFY_PENDING",null,null);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'",Integer.class));
        journal.finish(submitted,"UNKNOWN",null,null);
        var uncertain=jdbc.queryForMap("SELECT title,body FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'");
        assertEquals("暂停投放结果待核对",uncertain.get("title"));
        assertTrue(uncertain.get("body").toString().contains("平台结果尚未确认"));

        var actual=json.createObjectNode().put("status","PAUSED").put("qcStatus","DISABLE");
        journal.succeeded(submitted,actual);
        journal.succeeded(submitted,actual);
        var verified=jdbc.queryForMap("SELECT title,body,biz_id FROM notification WHERE title='消耗保护：已暂停投放'");
        assertEquals("plan",verified.get("biz_id"));
        assertTrue(verified.get("body").toString().contains("计划「测试计划」已暂停投放，平台已核实"));
        assertTrue(verified.get("body").toString().contains("当天消耗 ¥125，保护金额 ¥120"));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'",Integer.class));

        var reviewed=create("manual-review");
        jdbc.update("UPDATE optimization_event SET status='UNKNOWN' WHERE id=?",reviewed.id());
        journal.finish(reviewed,"ACKNOWLEDGED",null,actual);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE title LIKE '已人工核对：%'",Integer.class));
    }

    @ParameterizedTest @CsvSource({"true,true","false,true","true,false"})
    void confirmedModeTransferFreezesOldAuthorizationAndNeedsFreshReviewWithoutResuming(boolean sourceEnabled,boolean targetEnabled) {
        store.automationStore(journal);
        var tenant=plan.tenantId();
        var source=plan.id();
        var target=new PlanId("new-plan");
        var before=state.policy().rules();
        var automatic=new OptimizationRules(before.roiFloor(),before.spendReminder(),before.spendProtection(),
                OptimizationRules.AUTO_PAUSE,before.runawayMinutes(),before.runawaySpend(),before.maxAddition(),before.dailyAddition());
        store.save(plan,automatic.policy(sourceEnabled),state.version());
        when(plan.setting()).thenReturn(new DeliverySetting(SmartBidType.CUSTOM,null,Optional.empty(),null,null));

        var next=mock(AdPlan.class);
        when(next.id()).thenReturn(target);when(next.tenantId()).thenReturn(tenant);when(next.accountId()).thenReturn(new AccountId("account"));
        when(next.name()).thenReturn(new PlanName("转投后的计划"));when(next.status()).thenReturn(PlanStatus.PAUSED);
        when(next.qcPlanId()).thenReturn(Optional.of(new QcPlanId("456")));
        when(next.setting()).thenReturn(new DeliverySetting(SmartBidType.CONSERVATIVE,null,Optional.empty(),null,null));
        when(repo.findById(tenant,target)).thenReturn(Optional.of(next));
        if(!targetEnabled)store.save(next,before.policy(false),0);
        var transfers=new PlanTransferStore(jdbc,new DataSourceTransactionManager(jdbc.getDataSource()));
        transfers.events(event -> store.stageTransferredRules((PlanTransferStore.ModeTransferred)event));
        transfers.ensure(plan);
        var attempt=new PlanTransferStore.Attempt(tenant.value(),"mode-review",source.value(),source.value(),target.value(),"{}","{}",true,"123","RUNNING","PREPARED",null,Instant.now());
        transfers.claim(attempt);
        transfers.finish(tenant,attempt.key(),"UNCERTAIN","尚未确认");
        assertNull(store.get(tenant,source).orElseThrow().holdReason());
        transfers.member(tenant,source.value(),SmartBidType.CONSERVATIVE,target.value());
        transfers.finish(tenant,attempt.key(),"SUCCEEDED",null);
        assertEquals(target.value(),transfers.group(tenant,source).active());
        var frozen=store.get(tenant,source).orElseThrow();
        var review=store.get(tenant,target).orElseThrow();
        assertEquals(OptimizationStore.TRANSFER_INACTIVE_HOLD,frozen.holdReason());
        assertFalse(store.claim(frozen,"old-authorization",Instant.now()));
        assertEquals(OptimizationStore.TRANSFER_REVIEW_HOLD,review.holdReason());
        assertEquals(sourceEnabled&&targetEnabled,review.enabled());
        assertEquals(automatic,review.policy().rules());
        assertTrue(review.basicOnly());
        assertTrue(store.due(Instant.now()).stream().anyMatch(s->target.value().equals(s.plan())));
        assertTrue(store.claim(review,"new-unreviewed",Instant.now()));
        var beforeConfirmed=Instant.now().minusSeconds(2);
        var raw=Map.<String,Object>of("request_id","read-only", "plan_status","DELIVERING",
            "plan_checked_at",beforeConfirmed.toString(),"observed_at",beforeConfirmed.toString(),"daily_spend","600","complete",true);
        var patrol=store.enqueue(review,"new-unreviewed",raw);
        assertThrows(BizException.class,()->store.complete(review,"new-unreviewed",patrol,report("must-ignore")));
        store.complete(review,"new-unreviewed",patrol,OptimizationRulesEvaluator.basicObservation(patrol.payload()));
        store.release(review,"new-unreviewed",null);
        assertEquals(1,journal.ruleHistory(tenant.value(),target.value(),"PATROL",7,1,20).total());
        assertEquals(0,journal.ruleSummary(tenant.value(),target.value(),false).completed());
        assertTrue(journal.ruleActions(tenant.value(),target.value(),review.version()).isEmpty());
        assertEquals("CUSTOM",journal.transferReview(tenant.value(),target.value()).sourceMode());
        assertEquals("CONSERVATIVE",journal.transferReview(tenant.value(),target.value()).targetMode());
        transfers.finish(tenant,attempt.key(),"SUCCEEDED",null);
        assertEquals(review.version(),store.get(tenant,target).orElseThrow().version());

        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        var execution=mock(OptimizationExecutionService.class);
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        when(gateway.rulePlan(tenant.value(),target.value())).thenReturn(next);
        when(gateway.ready()).thenReturn(true);
        when(gateway.readPlanFacts(next,false)).thenReturn(planFacts("PAUSED","DISABLE"));
        assertEquals(1803,assertThrows(BizException.class,
                ()->service.configure(tenant,target,automatic,true,review.version(),null,"测试操作人",true)).code());
        assertEquals(OptimizationStore.TRANSFER_REVIEW_HOLD,store.get(tenant,target).orElseThrow().holdReason());
        verifyNoInteractions(insights);
        var fresh=planFacts("PAUSED","DISABLE");
        ((ObjectNode)fresh.facts()).put("qcId","456").put("bidType","CONSERVATIVE");
        when(gateway.readPlanFacts(next,false)).thenReturn(fresh);
        when(insights.data(eq(tenant),eq(target),any(),eq(true)))
                .thenReturn(new PlanInsightsService.Statistics(Map.of(),List.of(),null,Instant.now(),null),spend("520"));

        assertThrows(BizException.class,()->service.preview(tenant,target));
        assertThrows(BizException.class,()->service.configure(tenant,target,automatic,true,review.version(),null,"测试操作人"));
        assertThrows(BizException.class,()->service.configure(tenant,target,automatic,true,review.version(),null,"测试操作人",true));
        assertEquals(OptimizationStore.TRANSFER_REVIEW_HOLD,store.get(tenant,target).orElseThrow().holdReason());
        if(review.enabled()) {
            var delivering=planFacts("DELIVERING","ENABLE");
            ((ObjectNode)delivering.facts()).put("qcId","456").put("bidType","CONSERVATIVE");
            when(gateway.readPlanFacts(next,false)).thenReturn(delivering);
            assertEquals(1815,assertThrows(BizException.class,
                ()->service.configure(tenant,target,automatic,true,review.version(),null,"测试操作人",true)).code());
            var wrongBranch=new OptimizationRuleResumeService.Confirmation(review.version(),
                LocalDate.now(ZoneId.of("Asia/Shanghai")),"DELIVERING",OptimizationRuleResumeService.Outcome.BELOW_LIMIT);
            assertEquals(1804,assertThrows(BizException.class,
                ()->service.configure(tenant,target,automatic,true,review.version(),wrongBranch,"测试操作人",true)).code());
            assertEquals(OptimizationStore.TRANSFER_REVIEW_HOLD,store.get(tenant,target).orElseThrow().holdReason());
            when(gateway.readPlanFacts(next,false)).thenReturn(fresh);
        }
        service.configure(tenant,target,automatic,true,review.version(),null,"测试操作人",true);
        var approved=store.get(tenant,target).orElseThrow();
        assertNull(approved.holdReason());
        assertNull(approved.pendingRules());
        assertEquals(sourceEnabled&&targetEnabled,approved.enabled());
        assertEquals(automatic,approved.policy().rules());
        assertTrue(journal.ruleActions(tenant.value(),target.value(),approved.version()).isEmpty());
        var audit=journal.ruleHistory(tenant.value(),target.value(),"RULES",7,1,20).records().getFirst();
        assertEquals("TRANSFER_REVIEW_CONFIRMED",audit.report().path("activity").asText());
        assertEquals("PAUSED",audit.report().path("verification").path("plan_status").asText());
        verify(gateway,never()).write(any(),any());verifyNoInteractions(execution);
    }

    @Test void recentWorkCountsOnlyCompletedScopedPlatformChecksAndKeepsMissingSpendDistinctFromZero() {
        var metrics=new OptimizationRuleMetricsStore(jdbc);var timestamp=Timestamp.from(Instant.now().minusSeconds(1));
        String snapshot=json.createObjectNode().put("plan_checked_at",timestamp.toInstant().toString()).put("complete",true)
                .put("daily_spend","0").put("fetched_at",timestamp.toInstant().toString()).toString();
        String missing="{\"plan_checked_at\":\"fixture\",\"complete\":false}";
        for(var row:List.of(List.of("valid","tenant","SENT",snapshot),List.of("no-amount","tenant","SENT",missing),
                List.of("pending","tenant","PENDING",snapshot),List.of("legacy","tenant","SENT","{}"),List.of("foreign","other","SENT",snapshot)))
            jdbc.update("INSERT INTO optimization_outbox VALUES(?,?,?,1,?,?,0,?,?)",row.get(0),row.get(1),"plan",row.get(3),row.get(2),timestamp,timestamp);
        var checks=metrics.recentChecks("tenant","plan",false,null);
        assertEquals(2,checks.count());assertEquals(BigDecimal.ZERO,checks.lastSpend());assertNotNull(checks.spendAsOf());
        assertNull(metrics.recentChecks("tenant","different-plan",false,null).lastSpend());
        assertEquals(0,metrics.recentChecks("tenant","plan",false,timestamp.toInstant().minusSeconds(1)).count());
    }

    @Test void archivedManualHistoryStaysSeparateFromAutomaticWorkAcrossMidnight(){
        // External-plan history: only the command types, order and offsets survive anonymization.
        var first=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(2)
                .atTime(16,0).atZone(ZoneId.of("Asia/Shanghai")).toInstant();
        long[] offsets={0,75184,19147373,60451540};
        String[] actions={"MANUAL_DISABLE","MANUAL_ENABLE","MANUAL_DISABLE","MANUAL_ENABLE"};
        for(int i=0;i<offsets.length;i++){
            var at=first.plusMillis(offsets[i]);
            jdbc.update("INSERT INTO agent_action VALUES(?, 'tenant','plan',?,'DONE',?)",
                    "manual-"+i,actions[i],Timestamp.from(at));
            var change=store.deliveryChange("tenant","plan",at.minusMillis(1)).orElseThrow();
            assertEquals(at,change.at());
            assertEquals(actions[i],change.type());
        }
        var page=journal.ruleHistory("tenant","plan","KEY",7,1,20);
        assertEquals(4,page.total());
        assertEquals(List.of("人工恢复广告","人工暂停广告","人工恢复广告","人工暂停广告"),
                page.records().stream().map(OptimizationAutomationStore.Event::title).toList());
        assertTrue(page.records().stream().allMatch(event->"EXTERNAL".equals(event.kind())));
        assertEquals(0,journal.ruleHistory("tenant","plan","COMPLETED",7,1,20).total());
        assertEquals(0,journal.ruleHistory("tenant","plan","PROTECTION",7,1,20).total());
        assertEquals(0,journal.ruleHistory("other","plan","ALL",7,1,20).total());
        assertEquals(new OptimizationAutomationStore.RuleSummary(0,0,0),journal.ruleSummary("tenant","plan",false));
    }

    @Test void onlyRecordedManualChangesAreExternalAndNeverCountedAsWork(){
        jdbc.update("INSERT INTO agent_action VALUES('one','tenant','plan','MANUAL_DISABLE','DONE',?)",Timestamp.from(Instant.now()));
        jdbc.update("INSERT INTO agent_action VALUES('two','tenant','plan','MANUAL_ENABLE','UNKNOWN',?)",Timestamp.from(Instant.now()));
        var records=journal.ruleHistory("tenant","plan","KEY",7,1,20);
        assertEquals(1,records.total());
        assertEquals("EXTERNAL",records.records().getFirst().kind());
        assertEquals("人工暂停广告",records.records().getFirst().title());
        assertEquals(1,journal.ruleHistory("tenant","plan","ALL",7,1,20).total());
        assertEquals(0,journal.ruleHistory("other","plan","ALL",7,1,20).total());
        assertEquals(0,journal.ruleHistory("tenant","plan","FOUND",7,1,20).total());
        assertEquals(new OptimizationAutomationStore.RuleSummary(0,0,0),journal.ruleSummary("tenant","plan",false));
    }

    @Test void lateObservationFromBeforeVerifiedProtectionCannotQueueASecondPause(){
        store.automationStore(journal);
        var rules=new OptimizationRules(BigDecimal.ONE,new BigDecimal("400"),new BigDecimal("480"),"AUTO_PAUSE",
            5,new BigDecimal("100"),new BigDecimal("100"),new BigDecimal("200"));
        store.save(plan,rules.policy(true),state.version(),"operator");
        state=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertTrue(store.claim(state,"watch",Instant.now()));
        assertTrue(journal.claimAccount("tenant","account","verify"));
        // Three archived DAILY_LIMIT receipts took ~3s. Inject a poll begun while the pause was in flight.
        var start=Instant.now().minusSeconds(3);
        for(int offset:List.of(0,2)){
            var at=start.plusSeconds(offset).toString();
            var raw=Map.<String,Object>of("request_id","inflight-"+offset,"plan_id","123","plan_checked_at",at,
                "observed_at",at,"plan_status","DELIVERING","platform_status","DELIVERY_OK","daily_spend","485.70","complete",true);
            var pending=store.enqueue(state,"watch",raw);
            var report=OptimizationRulesEvaluator.evaluate(pending.payload(),state.result(),state.policy());
            store.complete(state,"watch",pending,report);
            if(offset==0){
                var event=journal.ruleActions("tenant","plan",state.version()).getFirst();
                assertEquals("DAILY_LIMIT",event.proposal().path("cause").asText());
                assertTrue(journal.dispatch(event,"verify"));
                var facts=json.createObjectNode().put("status","PAUSED").put("qcStatus","DISABLE").put("qcId","123");
                journal.succeeded(event,facts);
                journal.succeeded(event,facts);
            }
        }
        assertTrue(journal.ruleActions("tenant","plan",state.version()).isEmpty(),"pre-receipt poll reopened protection");
        assertEquals("CANCELLED",jdbc.queryForObject("SELECT status FROM optimization_outbox WHERE id='inflight-2'",String.class));
        assertEquals(1,journal.ruleSummary("tenant","plan",false).protectedCount());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM agent_action",Integer.class));
        assertTrue(store.deliveryChangedSinceReport(store.get(plan.tenantId(),plan.id()).orElseThrow()));
    }

    @ParameterizedTest @CsvSource({"AUTO_PAUSE,READY","CONFIRM,RECOMMENDED"})
    void confirmedPauseAndLaterDeliveryStartANewProtectionStage(String mode,String expected){
        store.automationStore(journal);
        var rules=new OptimizationRules(BigDecimal.ONE,new BigDecimal("400"),new BigDecimal("480"),mode,
            5,new BigDecimal("100"),new BigDecimal("100"),new BigDecimal("200"));
        store.save(plan,rules.policy(true),state.version(),"owner");
        state=store.get(plan.tenantId(),plan.id()).orElseThrow();
        var original=create("initial");
        var proposal=json.createObjectNode().put("kind","PAUSE").put("cause","DAILY_LIMIT").put("target","PAUSED");
        jdbc.update("UPDATE optimization_event SET kind='PAUSE',status='EXECUTING',proposal_json=? WHERE id=?",
            proposal.toString(),original.id());
        var submitted=journal.event("tenant",original.id()).orElseThrow();
        var receipt=json.createObjectNode().put("status","PAUSED").put("qcStatus","DISABLE");
        journal.succeeded(submitted,receipt);
        journal.succeeded(submitted,receipt);
        assertEquals(1,journal.ruleSummary("tenant","plan",false).protectedCount());
        assertTrue(store.claim(state,"watch",Instant.now()));
        // Shift the same-day pair to a test day. A manual enable is followed by a verified restart,
        // then a fresh protection check 17s later. CONFIRM is the counterfactual permission control.
        var start=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1).atTime(12,0).atZone(ZoneId.of("Asia/Shanghai")).toInstant();
        jdbc.update("UPDATE optimization_policy SET auto_paused_at=? WHERE tenant_id='tenant' AND plan_id='plan'",Timestamp.from(start));
        var restart=start.plusSeconds(9499);
        for(int offset:List.of(1,638,9516,9576)){
            var at=start.plusSeconds(offset);
            if(offset==9516)jdbc.update("INSERT INTO agent_action VALUES('manual','tenant','plan','MANUAL_ENABLE','DONE',?)",
                Timestamp.from(restart.minusMillis(1400)));
            var input=json.createObjectNode().put("plan_id","123").put("observed_at",at.toString())
                .put("plan_checked_at",at.toString()).put("plan_status",at.isBefore(restart)?"PAUSED":"DELIVERING")
                .put("complete",true).put("daily_spend",at.isBefore(restart)?"485.70":"486.30").put("request_id","check-"+offset);
            if(!at.isBefore(restart))input.put("optimization_restarted_at",restart.toString());
            state=store.get(plan.tenantId(),plan.id()).orElseThrow();
            var pending=store.enqueue(state,"watch",json.convertValue(input,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
            store.complete(state,"watch",pending,OptimizationRulesEvaluator.evaluate(input,state.result(),state.policy()));
            if(at.isBefore(restart))assertTrue(journal.ruleActions("tenant","plan",state.version()).isEmpty());
        }
        var current=journal.ruleActions("tenant","plan",state.version());
        assertEquals(1,current.size());
        assertNotEquals(original.id(),current.getFirst().id());
        assertEquals("PAUSE",current.getFirst().kind());
        assertEquals(expected,current.getFirst().status());
        assertEquals(1,journal.ruleSummary("tenant","plan",false).protectedCount());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM agent_action WHERE action_type='MANUAL_ENABLE'",Integer.class));
    }

    @Test void archivedExecutionNoticesReachAllVerifiedPausesDespiteLaterPatrols(){
        // Preserve counts, relative order, and the gap between manual recovery and the third receipt.
        var start=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(25).atTime(1,0).atZone(ZoneId.of("Asia/Shanghai")).toInstant();
        var events=new ArrayList<Object[]>();
        var types=List.of("MANUAL_ENABLE","RULES_CHANGE","RULES_CHANGE","RULE_SPEND_REMINDER","PAUSE",
            "MANUAL_ENABLE","MANUAL_ENABLE","MANUAL_ENABLE","RULE_RUNAWAY_CHECK","RULES_CHANGE","PAUSE",
            "MANUAL_ENABLE","PAUSE","RULES_CHANGE");
        long[] offsets={0,1124,12999,13145,14885,143727,143787,145028,153139,155655,155742,165242,165260,2087966};
        for(int i=0;i<types.size();i++){
            var at=start.plusSeconds(offsets[i]);
            var type=types.get(i);
            String id="event-"+i;
            if(type.equals("MANUAL_ENABLE")){
                jdbc.update("INSERT INTO agent_action VALUES(?,'tenant','plan','MANUAL_ENABLE','DONE',?)",id,Timestamp.from(at));
                continue;
            }
            boolean pause=type.equals("PAUSE");
            String status=!pause && !type.equals("RULES_CHANGE")?"RESOLVED":"SUCCEEDED";
            events.add(new Object[]{id,id,type,status,Timestamp.from(at),Timestamp.from(pause?at.plusSeconds(3):at)});
        }
        for(int i=0;i<319;i++){
            var time=Timestamp.from(start.plus(Duration.ofDays(14)).plusSeconds(2400L*i));
            events.add(new Object[]{"check-"+i,"check-"+i,"PATROL","SUCCEEDED",time,time});
        }
        jdbc.batchUpdate("""
            INSERT INTO optimization_event(id,tenant_id,plan_id,account_id,plan_name,fingerprint,policy_version,
                kind,title,report_json,status,created_at,finished_at)
            VALUES(?,'tenant','plan','account','测试计划',?,1,?,'测试记录','{}',?,?,?)
            """,events);
        var all=journal.ruleHistory("tenant","plan","ALL",30,1,20);
        assertEquals(333,all.total());
        assertTrue(all.records().stream().noneMatch(e->"PAUSE".equals(e.kind())));
        var key=journal.ruleHistory("tenant","plan","KEY",30,1,20);
        assertEquals(10,key.total());
        assertEquals(List.of("event-12","event-10","event-4"),key.records().stream()
            .filter(e->"PAUSE".equals(e.kind())).map(OptimizationAutomationStore.Event::id).toList());
        assertEquals(5,key.records().stream().filter(e->"EXTERNAL".equals(e.kind())).count());
        assertEquals(3,journal.ruleSummary("tenant","plan",false).completed());
        assertEquals(3,journal.ruleSummary("tenant","plan",false).protectedCount());
        assertEquals(0,journal.ruleHistory("other","plan","KEY",30,1,20).total());
    }

    @Test void repeatedPauseSnapshotsCannotBeReplacedByAnOlderDeliveryCheck(){
        store.automationStore(journal);
        var start=Instant.now().minusSeconds(700);
        assertTrue(store.claim(state,"poll",Instant.now()));
        // Two reads of the same paused plan with monitoring still enabled. Inject an out-of-order delivery result.
        for(int delay:List.of(0,637,10)){
            var at=start.plusSeconds(delay).toString();
            boolean late=delay==10;
            var raw=Map.<String,Object>of("request_id","poll-"+delay,"observed_at",at,"plan_checked_at",at,
                    "plan_id","123","plan_status",late?"DELIVERING":"PAUSED","platform_status",late?"DELIVERY_OK":"DISABLE");
            var pending=store.enqueue(state,"poll",raw);
            ObjectNode result=json.valueToTree(raw);
            if(late){
                result.put("optimization_restarted_at",at);
                result.put("rule_version","merchant-rules-v2").putArray("recommendations").addObject()
                        .put("type","SPEND_PROTECTION").put("title","迟到的旧状态");
            }
            store.complete(state,"poll",pending,result);
            if(!late)store.complete(state,"poll",pending,result);
        }
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM optimization_outbox WHERE status='SENT'",Integer.class));
        var saved=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertEquals("PAUSED",saved.result().path("plan_status").asText());
        assertTrue(saved.enabled());
        assertFalse(saved.result().hasNonNull("optimization_restarted_at"));
        assertEquals("CANCELLED",jdbc.queryForObject("SELECT status FROM optimization_outbox WHERE id='poll-10'",String.class));
        assertTrue(journal.ruleActions("tenant","plan",saved.version()).isEmpty());
        assertEquals(0,journal.ruleSummary("tenant","plan",false).completed());
        assertEquals(0,journal.ruleHistory("tenant","plan","KEY",7,1,20).total());
    }

    @Test void patrolMergesRepeatedChecksWithoutInflatingProgressAndKeepsScope() {
        store.automationStore(journal);
        var clock=LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1).atTime(12,0).atZone(ZoneId.of("Asia/Shanghai")).toInstant();
        for(int i=0;i<3;i++) {
            String status=i<2?"DELIVERING":"PAUSED";
            String owner="patrol-"+i;
            assertTrue(store.claim(state,owner,Instant.now()));
            var at=clock.plusSeconds(i*30).toString();
            var raw=Map.<String,Object>of("request_id",owner,"observed_at",at,"plan_checked_at",at,"plan_status",status,
                "complete",i<2,"daily_spend",String.valueOf(i),"fetched_at",at,"platform_status",i<2?"ENABLE":"DISABLE");
            var pending=store.enqueue(state,owner,raw);
            store.complete(state,owner,pending,json.valueToTree(raw));
            store.release(state,owner,null);
        }
        var history=journal.ruleHistory("tenant","plan","PATROL",7,1,20);
        assertEquals(2,history.total());
        assertEquals("PAUSED",history.records().getFirst().report().path("plan_status").asText());
        var paused=history.records().getFirst().report();
        assertEquals(1,paused.path("check_count").asInt());
        assertFalse(paused.has("daily_spend"));
        assertEquals("DISABLE",paused.path("platform_status").asText());
        var active=history.records().getLast().report();
        assertEquals(2,active.path("check_count").asInt());
        assertEquals("0",active.path("first_daily_spend").asText());
        assertEquals("1",active.path("daily_spend").asText());
        assertFalse(active.has("source_as_of"));
        assertEquals(Instant.parse(clock.plusSeconds(30).toString()).getEpochSecond(),history.records().getLast().finishedAt().getEpochSecond());
        assertEquals(0,journal.ruleHistory("other","plan","PATROL",7,1,20).total());
        assertEquals(new OptimizationAutomationStore.RuleSummary(0,0,0),journal.ruleSummary("tenant","plan",false));
    }

    @Test void protectionConfirmedTodayIsCountedByVerificationNotDiscovery() {
        var action=create("123");
        var start=LocalDate.now(ZoneId.of("Asia/Shanghai")).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();
        jdbc.update("UPDATE optimization_event SET created_at=?,finished_at=?,kind='PAUSE',status='SUCCEEDED' WHERE id=?",
            Timestamp.from(start.minusSeconds(1)),Timestamp.from(start),action.id());
        assertEquals(new OptimizationAutomationStore.RuleSummary(0,1,1),journal.ruleSummary("tenant","plan",true));
        assertEquals(action.id(),journal.recentVerifiedActions("tenant","plan",true,null).getFirst().id());
        assertEquals(1,journal.ruleHistory("tenant","plan","COMPLETED",1,1,20).total());
        assertEquals(1,journal.ruleHistory("tenant","plan","PROTECTION",1,1,20).total());
        assertEquals(0,journal.ruleHistory("tenant","plan","FOUND",1,1,20).total());
        assertEquals(1,journal.ruleHistory("tenant","plan","FOUND",180,1,20).total());
    }

    @Test void localPauseDoesNotNeedProviderAndKeepsIndependentSubscriptionAndRevisionBlocks() {
        store.automationStore(journal);
        var rules=state.policy().rules();
        store.deferRules(plan,state,rules,OptimizationStore.SERVICE_HOLD,"tester");
        var blocked=store.get(plan.tenantId(),plan.id()).orElseThrow();
        var gateway=mock(OptimizationExecutionGateway.class);
        var execution=mock(OptimizationExecutionService.class);
        var insights=mock(PlanInsightsService.class);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        service.pause(plan.tenantId(),plan.id(),blocked.version(),"tester");
        service.pause(plan.tenantId(),plan.id(),blocked.version(),"tester");
        var paused=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertFalse(paused.enabled());
        assertEquals(blocked.version()+1,paused.version());
        assertEquals(OptimizationStore.SERVICE_HOLD,paused.holdReason());
        assertNotNull(paused.pendingRules());
        var revisions=journal.revisions("tenant","plan",paused.version(),true);
        assertNotNull(revisions.pending());
        assertEquals(state.version()+1,revisions.pending().number());
        assertNull(revisions.pending().effectiveAt());
        verify(gateway,never()).writable(any());
        verifyNoInteractions(insights,execution);
    }

    @ParameterizedTest
    @CsvSource({"SERVICE_EXPIRED","AUTHORIZATION_REQUIRED","REVISION_REQUIRED"})
    void editingPausedRulesMustNotResolveAnIndependentHold(String hold){
        store.automationStore(journal);
        var rules=state.policy().rules();
        store.deferRules(plan,state,rules,hold,"first");
        var blocked=store.get(plan.tenantId(),plan.id()).orElseThrow();
        var gateway=mock(OptimizationExecutionGateway.class);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        var service=new OptimizationRuleResumeService(store,journal,gateway,null,confirmations,null,json);
        service.pause(plan.tenantId(),plan.id(),blocked.version(),"first");
        var paused=store.get(plan.tenantId(),plan.id()).orElseThrow();
        var revised=new OptimizationRules(BigDecimal.ONE,new BigDecimal("300"),new BigDecimal("450"),
                "CONFIRM",5,new BigDecimal("100"),new BigDecimal("100"),new BigDecimal("200"));
        service.configure(plan.tenantId(),plan.id(),revised,false,paused.version(),null,"second");
        var saved=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertFalse(saved.enabled());
        assertEquals(hold,saved.holdReason());
        assertNull(saved.pendingRules());
        assertEquals(revised,saved.policy().rules());
        verify(gateway,never()).writable(any());
    }

    @Test void unpublishedDraftAndRejectedPlanCannotBeMonitored(){
        var gateway=new OptimizationExecutionGateway(repo,null,null,null,null,null,null,null,null,json,
                new DataSourceTransactionManager(jdbc.getDataSource()));
        when(plan.qcPlanId()).thenReturn(Optional.empty());
        for(var status:List.of(PlanStatus.DRAFT,PlanStatus.REJECTED)){
            when(plan.status()).thenReturn(status);
            assertEquals(1405,assertThrows(BizException.class,()->gateway.rulePlan("tenant","plan")).code());
            assertEquals(1405,assertThrows(BizException.class,()->gateway.plan("tenant","plan")).code());
        }
    }

    @Test void historicalManualHoldClearsOnlyAfterUpdatedPlanStatusIsVerified() {
        var rules=state.policy().rules();
        var automatic=new OptimizationRules(rules.roiFloor(),rules.spendReminder(),rules.spendProtection(),
            OptimizationRules.AUTO_PAUSE,rules.runawayMinutes(),rules.runawaySpend(),rules.maxAddition(),rules.dailyAddition());
        store.save(plan,automatic.policy(true),state.version());
        store.automationStore(journal);
        journal.hold("tenant",List.of("plan"),"用户正在手动操作计划，自动调控已暂停");
        var held=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertNull(held.visibleHoldReason());
        assertTrue(held.waitingForManualRefresh());
        assertTrue(store.claim(held,"worker",Instant.now()));
        var first=store.enqueue(held,"worker",Map.of("request_id","unverified"));
        store.complete(held,"worker",first,report("unverified"));
        assertTrue(store.get(plan.tenantId(),plan.id()).orElseThrow().waitingForManualRefresh());

        var fresh=store.enqueue(held,"worker",Map.of("request_id","verified"));
        var verified=report("verified").put("plan_checked_at",Instant.now().toString()).put("plan_status","DELIVERING");
        var advice=verified.withArray("recommendations").removeAll().addObject().put("type","SPEND_PROTECTION")
            .put("title","当天消耗达到保护金额").put("execution_allowed",true);
        advice.putObject("action").put("kind","PAUSE").put("cause","DAILY_LIMIT");
        store.complete(held,"worker",fresh,verified);
        var recovered=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertNull(recovered.holdReason());
        assertTrue(recovered.enabled());
        assertEquals(held.version()+1,recovered.version());
        assertTrue(journal.pending().stream().anyMatch(event->"PAUSE".equals(event.kind()) && event.version()==recovered.version()));
    }

    @Test void collectionRetryKeepsItsStatusAndOnlyNotifiesForAdvice() {
        store.automationStore(journal);
        assertTrue(store.claim(state, "worker", Instant.now()));
        var pending = store.enqueue(state, "worker", Map.of("request_id", "collection"));
        String collectionError = OptimizationCollectionError.publicMessage("千川报表请求失败");
        store.release(state, "worker", collectionError);

        var retry = store.get(plan.tenantId(), plan.id()).orElseThrow();
        assertEquals(collectionError, retry.error());
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM optimization_outbox WHERE id=?", Integer.class, pending.id()));
        assertTrue(jdbc.queryForList("SELECT biz_type FROM notification", String.class).isEmpty());

        assertTrue(store.claim(retry, "retry-worker", Instant.now()));
        store.complete(retry, "retry-worker", pending, report("plan"));

        var recovered = store.get(plan.tenantId(), plan.id()).orElseThrow();
        assertNull(recovered.error());
        assertNotNull(recovered.lastSuccess());
        assertEquals(List.of("OPTIMIZATION_ADVICE"), jdbc.queryForList("SELECT biz_type FROM notification", String.class));
    }

    @Test void ruleLifecyclePersistsOneInboxMessageWithTheSavedVersion(){
        store.automationStore(journal);store.save(plan,policy(false),1);
        assertEquals("盯盘优化已暂停",jdbc.queryForObject("SELECT title FROM notification",String.class));
        assertThrows(BizException.class,()->store.save(plan,policy(true),1));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification",Integer.class));
        assertThrows(BizException.class,()->store.save(plan,policy(true),2));
        store.resumeRules(plan,store.get(plan.tenantId(),plan.id()).orElseThrow(),json.createObjectNode(),json.createObjectNode(),"测试操作人");
        store.save(plan,policy(true),3);
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE tenant_id='tenant' AND biz_id='plan' AND biz_type='OPTIMIZATION_RULES' AND channel='INBOX'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE title='盯盘优化已恢复' AND body LIKE '%ROI%400%480%确认暂停%'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE title='盯盘规则已更新'",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE tenant_id='other'",Integer.class));
    }

    @Test void firstRuleStartIsIndependentOfEditsResumesAndTheHistoryWindow() {
        var first = Instant.now().minus(Duration.ofDays(200)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        journal.ruleChanged(plan, policy(false), null, null, 0, null, "operator", first.minusSeconds(60));
        journal.ruleChanged(plan, policy(true), state, null, 0, null, "operator", first.minusSeconds(30));
        assertNull(journal.firstRuleEnabledAt("tenant", "plan"));

        journal.ruleChanged(plan, policy(true), null, null, 0, null, "operator", first);
        journal.ruleChanged(plan, policy(true), state, null, 0, json.createObjectNode(), "operator", Instant.now());
        assertEquals(1, journal.ruleHistory("tenant", "plan", "RULES", 7, 1, 20).total());
        assertEquals(first, journal.firstRuleEnabledAt("tenant", "plan"));
        assertNull(journal.firstRuleEnabledAt("other", "plan"));
        assertNull(journal.firstRuleEnabledAt("tenant", "another-plan"));
    }

    @Test void legacyDisableWithoutActorOrSnapshotIsNotPermissionToResume() {
        store.automationStore(journal);
        store.save(plan,policy(false),1);
        var legacy=json.createObjectNode().put("enabled",false);
        legacy.set("rules",json.valueToTree(state.policy().rules()));
        assertEquals(1,jdbc.update("UPDATE optimization_event SET title='盯盘优化已关闭',report_json=? " +
            "WHERE kind='RULES_CHANGE' AND policy_version=2",legacy.toString()));

        var paused=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertFalse(paused.enabled());
        assertTrue(paused.basicOnly());
        assertNull(journal.lastRulePause("tenant","plan",paused.version()).orElseThrow().snapshot());
        assertTrue(journal.lastRulePause("other","plan",paused.version()).isEmpty());
        assertThrows(BizException.class,()->store.save(plan,policy(true),paused.version(),"operator"));
        assertTrue(journal.ruleActions("tenant","plan",paused.version()).isEmpty());
    }

    @Test void firstRuleStartReadsHistoricalActivationRecordedAsAnUpdate() {
        var first = Instant.parse("2026-11-05T02:27:38Z");
        journal.ruleChanged(plan, policy(true), null, null, 0, null, "operator", first);
        jdbc.update("UPDATE optimization_event SET title=?, report_json=? WHERE kind='RULES_CHANGE'",
            "盯盘规则已更新", json.createObjectNode().put("enabled", true).toString());
        journal.ruleChanged(plan, policy(true), null, null, 0, null, "operator", first.plusSeconds(60));
        assertEquals(first, journal.firstRuleEnabledAt("tenant", "plan"));
    }

    @Test void startupNoticesAreDeduplicatedAcrossMidnightAndEscalateOnce() {
        var report = json.createObjectNode().put("rule_version","merchant-rules-v2").put("complete",true);
        report.putObject("delivery_observation").put("had_volume",false);
        report.put("daily_spend_date","2026-11-22");
        report.putArray("recommendations").addObject().put("type","DELIVERY_OBSERVING").put("title","继续观察")
            .put("evidence","确认连续 1 小时无量");
        journal.recordAdvice(state,report);
        report.put("daily_spend_date","2026-11-23");
        journal.recordAdvice(state,report);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE body LIKE '%继续观察%'",Integer.class));

        report.put("state","NO_DELIVERY").putArray("recommendations").addObject()
            .put("type","DELIVERY_NO_ACTIVITY").put("title","持续未起量，请排查").put("evidence","确认满 4 个有效投放小时");
        journal.recordAdvice(state,report);
        report.put("daily_spend_date","2026-11-24");
        journal.recordAdvice(state,report);
        assertEquals(1,journal.ruleHistory("tenant","plan","RISK",7,1,20).total());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE body LIKE '%确认满 4 个有效投放小时%'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE kind='RULE_DELIVERY_OBSERVING' AND status='RESOLVED'",Integer.class));
        report.putArray("recommendations");
        report.put("state","WAITING_DATA").put("complete",false);
        journal.recordAdvice(state,report);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE status='RECOMMENDED'",Integer.class));
        ((ObjectNode)report.path("delivery_observation")).put("had_volume",true);
        journal.recordAdvice(state,report);
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE status='RESOLVED'",Integer.class));
    }

    @Test void pausedEditsAndLaterVerificationDoNotChangeTheSnapshot(){
        store.automationStore(journal);
        store.ruleMetrics(new OptimizationRuleMetricsStore(jdbc));
        var observed=Instant.now();
        jdbc.update("INSERT INTO optimization_rule_day(tenant_id,plan_id,day_key,effective_seconds,last_observed_at,last_eligible) VALUES(?,?,?,?,?,?)","tenant","plan","2026-11-06",5400,Timestamp.from(observed),true);
        jdbc.update("UPDATE optimization_policy SET result_json=?",
            json.createObjectNode().put("daily_spend","320.00").put("observed_at",observed.toString()).toString());
        var event=create("one");
        jdbc.update("UPDATE optimization_event SET status='VERIFY_PENDING' WHERE id=?",event.id());
        var advice=create("two");
        store.save(plan,policy(false),1,"测试操作人");
        assertEquals("RESOLVED",journal.event("tenant",advice.id()).orElseThrow().status());
        assertEquals("VERIFY_PENDING",journal.event("tenant",event.id()).orElseThrow().status());
        jdbc.update("UPDATE optimization_event SET status='SUCCEEDED',finished_at=? WHERE id=?",Timestamp.from(Instant.now()),event.id());
        store.save(plan,policy(false),2);
        var pause=journal.lastRulePause("tenant","plan",3).orElseThrow();
        assertEquals(5400,pause.snapshot().effectiveSeconds());
        assertEquals("320.00",pause.snapshot().dailySpend().asText());
        assertEquals(observed.toString(),pause.snapshot().dataAt());
        assertEquals(0,pause.snapshot().summary().completed());
        assertEquals(1,journal.ruleSummary("tenant","plan",false).completed());
        var history=journal.ruleHistory("tenant","plan","RULES",1,1,20);
        assertEquals(List.of("EDIT","ADVICE_EXPIRED","PAUSE"),history.records().stream()
            .map(e->e.report().path("activity").asText()).toList());
        assertEquals(5,history.records().getFirst().report().path("previous_rules").path("runawayMinutes").asInt());
        assertEquals(1,history.records().get(1).report().path("expired_count").asInt());
        assertEquals(1,history.records().get(2).report().path("pending_count").asInt());
        assertEquals("测试操作人",history.records().get(2).report().path("operator").asText());
        assertEquals(0,journal.ruleHistory("other","plan","RULES",1,1,20).total());
        assertTrue(journal.lastRulePause("other","plan",3).isEmpty());
        assertFalse(store.get(plan.tenantId(),plan.id()).orElseThrow().enabled());
    }
    @ParameterizedTest @CsvSource({"SUCCEEDED","VERIFY_PENDING","SKIPPED"})
    void resumeRechecksSpendAndRequiresConfirmationForTheNewOutcome(String expected){
        boolean timeout=expected.equals("VERIFY_PENDING");
        boolean forbidden=expected.equals("SKIPPED");
        store.automationStore(journal);
        var rules=state.policy().rules();
        var automatic=new OptimizationRules(rules.roiFloor(),rules.spendReminder(),rules.spendProtection(),
            OptimizationRules.AUTO_PAUSE,rules.runawayMinutes(),rules.runawaySpend(),rules.maxAddition(),rules.dailyAddition());
        var policy=state.policy();
        store.save(plan,new OptimizationPolicy(false,policy.mode(),policy.dailySpendLimit(),policy.maxLoss(),
            policy.minSpend(),policy.minOrders(),policy.persistenceWindows(),policy.conversionDelayMinutes(),
            List.of(),null,null,null,automatic),1);
        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        var execution=new OptimizationExecutionService(store,journal,gateway,insights);
        when(plan.status()).thenReturn(PlanStatus.DELIVERING);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        when(gateway.plan("tenant","plan")).thenReturn(plan);
        when(gateway.ready()).thenReturn(true);
        var platformStatus=new java.util.concurrent.atomic.AtomicReference<>("DELIVERING");
        when(gateway.readPlanFacts(plan,false)).thenAnswer(call->planFacts(platformStatus.get(), "PAUSED".equals(platformStatus.get())?"DISABLE":"DELIVERY_OK"));
        doAnswer(call->{
            if(timeout)throw new IllegalStateException("模拟平台提交超时");
            if(forbidden)throw new BizException(403,"模拟平台拒绝写入");
            platformStatus.set("PAUSED");return null;
        }).when(gateway).write(eq(plan),any());
        when(insights.data(eq(new TenantId("tenant")),eq(new PlanId("plan")),any(),eq(true)))
            .thenReturn(spend("320"),spend("480"),spend("480"),spend("520"));
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        var below=service.preview(plan.tenantId(),plan.id());
        assertEquals(OptimizationRuleResumeService.Outcome.BELOW_LIMIT,below.outcome());
        assertThrows(BizException.class,()->service.resume(plan.tenantId(),plan.id(),confirm(below),"测试操作人"));
        assertFalse(store.get(plan.tenantId(),plan.id()).orElseThrow().enabled());
        assertEquals(1,journal.ruleHistory("tenant","plan","RULES",1,1,20).total());
        verify(gateway,never()).write(any(),any());
        var over=service.preview(plan.tenantId(),plan.id());
        assertEquals(OptimizationRuleResumeService.Outcome.LIMIT_PAUSE,over.outcome());
        assertEquals(expected,service.resume(plan.tenantId(),plan.id(),confirm(over),"测试操作人").pauseStatus());
        var saved=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertTrue(saved.enabled());
        assertEquals(automatic,saved.policy().rules());
        var pause=journal.ruleHistory("tenant","plan","RISK",1,1,20).records().getFirst();
        assertEquals("PAUSE",pause.kind());
        assertEquals("520",pause.report().path("daily_spend").asText());
        var receipts=jdbc.queryForList("SELECT title FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'",String.class);
        assertEquals(timeout?List.of():List.of(forbidden?"消耗保护暂停未成功":"消耗保护：已暂停投放"),receipts);
        if(forbidden)assertTrue(jdbc.queryForObject("SELECT body FROM notification WHERE biz_type='OPTIMIZATION_EXECUTION'",
            String.class).contains("平台拒绝写入"));
        if(forbidden){
            assertEquals(OptimizationStore.WRITE_HOLD,saved.holdReason());
            assertTrue(journal.rulePending("tenant","plan").isEmpty());
            assertEquals(0,journal.ruleSummary("tenant","plan",false).completed());
            assertTrue(store.claim(saved,"readonly",Instant.now()));
            var input=json.createObjectNode().put("observed_at",OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).toString())
                    .put("plan_status","DELIVERING").put("daily_spend","525").put("complete",true)
                    .put("write_review_required",true);
            var report=OptimizationRulesEvaluator.evaluate(input,null,saved.policy());
            assertFalse(report.path("recommendations").get(0).path("execution_allowed").asBoolean(true));
            journal.recordAdvice(saved,report);
            assertEquals("RECOMMENDED",journal.ruleActions("tenant","plan",saved.version()).getFirst().status());
            store.release(saved,"readonly",null);
            assertThrows(BizException.class,()->service.resume(plan.tenantId(),plan.id(),confirm(over),"重复提交"));
            var next=service.preview(plan.tenantId(),plan.id());
            assertEquals(OptimizationStore.WRITE_HOLD,store.get(plan.tenantId(),plan.id()).orElseThrow().holdReason());
            service.pause(plan.tenantId(),plan.id(),saved.version(),"暂停");
            assertThrows(BizException.class,()->service.resume(plan.tenantId(),plan.id(),confirm(next),"旧确认"));
            assertFalse(store.get(plan.tenantId(),plan.id()).orElseThrow().enabled());
            verify(gateway,times(1)).write(eq(plan),any());
            return;
        }
        if(timeout){
            assertEquals(0,journal.ruleSummary("tenant","plan",false).completed());
            assertFalse(journal.rulePending("tenant","plan").isEmpty());
            execution.verify(pause,true);
            assertEquals(0,journal.ruleSummary("tenant","plan",false).completed());
            platformStatus.set("PAUSED");
            execution.verify(journal.event("tenant",pause.id()).orElseThrow(),true);
            assertEquals(1,journal.ruleSummary("tenant","plan",false).completed());
            assertTrue(journal.rulePending("tenant","plan").isEmpty());
        }
        assertEquals("PAUSED",journal.event("tenant",pause.id()).orElseThrow().actual().path("status").asText());
        assertThrows(BizException.class,()->service.resume(plan.tenantId(),plan.id(),confirm(over),"测试操作人"));
        var records=journal.ruleHistory("tenant","plan","RULES",1,1,20).records();
        assertEquals(List.of("RESUME","RESUME_CHECK","PAUSE"),records.stream().map(e->e.report().path("activity").asText()).toList());
        assertEquals("测试操作人",records.getFirst().report().path("operator").asText());
        assertEquals("LIMIT_PAUSE",records.getFirst().report().path("resume_outcome").asText());
        assertTrue(records.getFirst().report().hasNonNull("paused_at"));
        var checked=records.get(1).report();
        assertEquals("小灵",checked.path("operator").asText());
        assertEquals("520",checked.path("daily_spend").asText());
        assertEquals("DELIVERING",checked.path("plan_status").asText());
        assertTrue(checked.hasNonNull("daily_committed_addition"));
        assertEquals(1,journal.ruleSummary("tenant","plan",false).completed());
        verify(gateway,times(1)).write(eq(plan),eq(pause.proposal()));
    }
    @Test void resumingReminderRulesRecordsAdviceWithoutSubmittingAPause(){
        store.automationStore(journal);
        store.save(plan,policy(false),1);
        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        var execution=mock(OptimizationExecutionService.class);
        when(plan.status()).thenReturn(PlanStatus.DELIVERING);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        when(gateway.ready()).thenReturn(true);
        when(gateway.readPlanFacts(plan,false)).thenReturn(planFacts("DELIVERING","DELIVERY_OK"));
        when(insights.data(eq(new TenantId("tenant")),eq(new PlanId("plan")),any(),eq(true))).thenReturn(spend("520"));
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        var preview=service.preview(plan.tenantId(),plan.id());
        assertEquals(OptimizationRuleResumeService.Outcome.LIMIT_REMINDER,preview.outcome());
        assertNull(service.resume(plan.tenantId(),plan.id(),confirm(preview),"测试操作人").pauseStatus());
        assertEquals("RECOMMENDED",journal.ruleActions("tenant","plan",3).getFirst().status());
        verifyNoInteractions(execution);
        verify(gateway,never()).write(any(),any());
    }
    @Test void expiredAuthorizationLeavesRulesPausedEvenAfterSuccessfulPreview(){
        store.automationStore(journal);
        var pausedPolicy=policy(false);
        store.save(plan,pausedPolicy,1);
        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        var execution=mock(OptimizationExecutionService.class);
        when(plan.status()).thenReturn(PlanStatus.DELIVERING);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        when(gateway.ready()).thenReturn(true);
        when(gateway.readPlanFacts(plan,false)).thenReturn(planFacts("DELIVERING","DELIVERY_OK"));
        when(insights.data(eq(new TenantId("tenant")),eq(new PlanId("plan")),any(),eq(true)))
            .thenReturn(spend("520"))
            .thenThrow(new BizException(1211,"授权已失效"));
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        var preview=service.preview(plan.tenantId(),plan.id());
        var error=assertThrows(BizException.class,()->service.resume(plan.tenantId(),plan.id(),confirm(preview),"测试操作人"));
        assertEquals(1211,error.code());
        assertEquals(1211,assertThrows(BizException.class,()->service.preview(plan.tenantId(),plan.id())).code());
        var saved=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertFalse(saved.enabled());
        assertEquals(preview.version(),saved.version());
        assertEquals(pausedPolicy.rules(),saved.policy().rules());
        assertTrue(journal.ruleActions("tenant","plan",preview.version()+1).isEmpty());
        verifyNoInteractions(execution);
        verify(gateway,never()).write(any(),any());
    }
    @Test void manuallyPausedPlanResumesRulesWithoutAnyDeliveryWriteEvenAboveProtectionLimit(){
        store.automationStore(journal);
        var p=state.policy();
        var rules=p.rules();
        var automatic=new OptimizationRules(rules.roiFloor(),rules.spendReminder(),rules.spendProtection(),
            OptimizationRules.AUTO_PAUSE,rules.runawayMinutes(),rules.runawaySpend(),rules.maxAddition(),rules.dailyAddition());
        store.save(plan,new OptimizationPolicy(false,p.mode(),p.dailySpendLimit(),p.maxLoss(),p.minSpend(),p.minOrders(),
            p.persistenceWindows(),p.conversionDelayMinutes(),List.of(),null,null,null,automatic),1);
        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        var execution=mock(OptimizationExecutionService.class);
        when(plan.status()).thenReturn(PlanStatus.PAUSED);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        when(gateway.ready()).thenReturn(true);
        when(gateway.readPlanFacts(plan,false)).thenReturn(planFacts("PAUSED","DISABLE"),planFacts("DELIVERING","DELIVERY_OK"),planFacts("PAUSED","DISABLE"));
        when(insights.data(eq(new TenantId("tenant")),eq(new PlanId("plan")),any(),eq(true))).thenAnswer(call->spend("520"));
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        var preview=service.preview(plan.tenantId(),plan.id());
        assertEquals("DISABLE",preview.qcStatus());
        assertEquals(OptimizationRuleResumeService.Outcome.PLAN_NOT_DELIVERING,preview.outcome());
        assertEquals(1804,assertThrows(BizException.class,()->service.resume(plan.tenantId(),plan.id(),confirm(preview),"测试操作人")).code());
        assertFalse(store.get(plan.tenantId(),plan.id()).orElseThrow().enabled());

        var checked=service.preview(plan.tenantId(),plan.id());
        assertNull(service.resume(plan.tenantId(),plan.id(),confirm(checked),"测试操作人").pauseStatus());
        var resumed=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertTrue(resumed.enabled());
        assertEquals(automatic,resumed.policy().rules());
        assertEquals("PAUSED",resumed.result().path("state").asText());
        assertEquals("520",resumed.result().path("daily_spend").asText());
        assertTrue(journal.ruleActions("tenant","plan",resumed.version()).isEmpty());
                verify(gateway,never()).write(any(),any());
        verifyNoInteractions(execution);
    }
    @Test void transferPausedPlanCanConfigureAndResumeMonitoringWithoutCallingTheDeliveryPlatform(){
        store.automationStore(journal);
        when(plan.transferArchived()).thenReturn(true);
        when(plan.status()).thenReturn(PlanStatus.PAUSED);
        when(plan.qcStatus()).thenReturn(AdPlan.TRANSFER_ARCHIVED);
        when(plan.qcPlanId()).thenReturn(Optional.empty());
        var gateway=mock(OptimizationExecutionGateway.class);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        when(gateway.ready()).thenReturn(true);
        var insights=mock(PlanInsightsService.class);
        when(insights.logicalData(eq(new TenantId("tenant")),eq(new PlanId("plan")),any(),eq(false)))
            .thenReturn(new PlanInsightsService.Statistics(Map.of("cost",new BigDecimal("600")),List.of(),"stat_time_day",null,null));
        var execution=mock(OptimizationExecutionService.class);
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        var rules=state.policy().rules();
        service.configure(plan.tenantId(),plan.id(),rules,true,1,null,"测试操作人");
        assertTrue(store.get(plan.tenantId(),plan.id()).orElseThrow().enabled());
        service.configure(plan.tenantId(),plan.id(),rules,false,2,null,"测试操作人");
        var preview=service.preview(plan.tenantId(),plan.id());
        assertEquals(OptimizationRuleResumeService.Outcome.PLAN_NOT_DELIVERING,preview.outcome());
        assertEquals(new BigDecimal("600"),preview.spend());
        assertNull(service.resume(plan.tenantId(),plan.id(),confirm(preview),"测试操作人").pauseStatus());
        var resumed=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertTrue(resumed.enabled());
        assertEquals("PAUSED",resumed.result().path("plan_status").asText());
        assertFalse(resumed.result().path("complete").asBoolean(true));
        verify(gateway,never()).readPlanFacts(any(),anyBoolean());
        verify(insights,never()).data(any(),any(),any(),anyBoolean());
        verifyNoInteractions(execution);
        var plans=mock(AdPlanRepository.class);
        when(plans.findById(plan.tenantId(),plan.id())).thenReturn(Optional.of(plan));
        var engine=mock(MonitoringEngineClient.class);
        var management=mock(com.lynx.ad.modules.delivery.application.PlanManagementService.class);
        var monitor=new OptimizationMonitoringService(plans,store,engine,insights,management,null,
            new com.lynx.ad.common.config.LynxAdProperties());
        monitor.cycle(resumed);
        assertNull(store.get(plan.tenantId(),plan.id()).orElseThrow().error());
        verifyNoInteractions(engine,management);
    }

    @Test void confirmingUnchangedRulesClearsTheConfigurationHoldOnlyAfterVerification(){
        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        var execution=mock(OptimizationExecutionService.class);
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,execution,json);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        when(gateway.ready()).thenReturn(true);
        when(gateway.readPlanFacts(plan,false)).thenReturn(planFacts("DELIVERING","DELIVERY_OK"));
        var tenant=plan.tenantId();
        var id=plan.id();
        when(insights.data(eq(tenant),eq(id),any(),eq(true)))
            .thenReturn(spend("320"),new PlanInsightsService.Statistics(Map.of(),List.of(),null,Instant.now(),null),spend("320"));
        journal.hold("tenant",List.of("plan"),"配置待核对");
        var held=store.get(tenant,id).orElseThrow();
        assertEquals("配置待核对",held.visibleHoldReason());
        var original=held.policy().rules();
        assertEquals(OptimizationRuleResumeService.Outcome.BELOW_LIMIT,service.configurationPreview(tenant,id,original,held.version()).outcome());
        assertEquals(held.holdReason(),store.get(tenant,id).orElseThrow().holdReason());

        service.configure(tenant,id,original,true,held.version(),null,"测试操作人");
        var stillHeld=store.get(tenant,id).orElseThrow();
        assertEquals(held.holdReason(),stillHeld.holdReason());
        assertEquals(original,stillHeld.policy().rules());

        service.configure(tenant,id,original,true,stillHeld.version(),null,"测试操作人");
        var confirmed=store.get(tenant,id).orElseThrow();
        assertNull(confirmed.holdReason());
        assertNull(confirmed.pendingRules());
        assertTrue(confirmed.enabled());
        assertEquals(original,confirmed.policy().rules());
        verify(gateway,never()).write(any(),any());
        verifyNoInteractions(execution);
    }

    @Test void enablingWithoutReliableSpendDoesNotSaveRules(){
        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        when(gateway.ready()).thenReturn(true);
        when(gateway.readPlanFacts(plan,false)).thenReturn(planFacts("DELIVERING","DELIVERY_OK"));
        var newPlan=new PlanId("new");
        when(plan.id()).thenReturn(newPlan);
        when(gateway.rulePlan("tenant","new")).thenReturn(plan);
        when(insights.data(eq(new TenantId("tenant")),eq(newPlan),any(),eq(true)))
            .thenReturn(new PlanInsightsService.Statistics(Map.of(),List.of(),null,Instant.now(),null));
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,mock(OptimizationExecutionService.class),json);
        assertEquals(1803,assertThrows(BizException.class,
            ()->service.configure(plan.tenantId(),newPlan,state.policy().rules(),true,0,null,"测试操作人")).code());
        assertTrue(store.get(plan.tenantId(),newPlan).isEmpty());
        verify(gateway,never()).write(any(),any());
    }

    @Test void serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion(){
        store.automationStore(journal);
        var gateway=mock(OptimizationExecutionGateway.class);
        var insights=mock(PlanInsightsService.class);
        var service=new OptimizationRuleResumeService(store,journal,gateway,insights,confirmations,mock(OptimizationExecutionService.class),json);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        when(gateway.ready()).thenReturn(true);
        doThrow(new com.lynx.ad.common.exception.DomainException(1102,"服务到期"))
            .doNothing().when(gateway).writable(plan);
        var old=state.policy().rules();
        var changed=new OptimizationRules(new BigDecimal("4.2"),old.spendReminder(),old.spendProtection(),
            old.protectionAction(),old.runawayMinutes(),old.runawaySpend(),old.maxAddition(),old.dailyAddition());
        service.configure(plan.tenantId(),plan.id(),changed,true,1,null,"测试操作人");
        var held=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertEquals(OptimizationStore.SERVICE_HOLD,held.holdReason());
        assertEquals(old,held.policy().rules());
        assertEquals(changed,held.pendingRules());
        when(gateway.readPlanFacts(plan,false)).thenReturn(planFacts("DELIVERING","DELIVERY_OK"));
        when(insights.data(eq(new TenantId("tenant")),eq(new PlanId("plan")),any(),eq(true))).thenReturn(spend("320"));
        var preview=service.preview(plan.tenantId(),plan.id());
        assertEquals(changed,preview.rules());
        assertEquals(1804,assertThrows(BizException.class,()->service.resume(plan.tenantId(),plan.id(),
            new OptimizationRuleResumeService.Confirmation(1,preview.day(),preview.planStatus(),preview.outcome()),"测试操作人")).code());
        service.resume(plan.tenantId(),plan.id(),confirm(preview),"测试操作人");
        var recovered=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertNull(recovered.holdReason());
        assertNull(recovered.pendingRules());
        assertEquals(changed,recovered.policy().rules());
        var effective=journal.revisions("tenant","plan",recovered.version(),false).active();
        assertNotNull(effective);
        assertEquals(held.version(),effective.number());
        assertNotNull(effective.effectiveAt());
        verify(gateway,never()).write(any(),any());
    }

    @Test void revocationFencesNewDispatchAndKeepsSentOperations(){
        store.automationStore(journal);
        var sent=create("sent");
        assertTrue(journal.claimAccount("tenant","account","owner"));
        approve(sent,new BigDecimal("40"));
        assertTrue(journal.dispatch(sent,"owner"));
        var unsent=create("unsent");
        approve(unsent,new BigDecimal("60"));
        journal.finish(sent,"VERIFY_PENDING","等待回查",null);
        var old=state.policy().rules();
        var automatic=new OptimizationRules(old.roiFloor(),old.spendReminder(),old.spendProtection(),
            OptimizationRules.AUTO_PAUSE,old.runawayMinutes(),old.runawaySpend(),old.maxAddition(),old.dailyAddition());
        jdbc.update("UPDATE optimization_policy SET config_json=? WHERE tenant_id='tenant' AND plan_id='plan'",
            json.valueToTree(automatic.policy(true)).toString());
        var gateway=mock(OptimizationExecutionGateway.class);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        var service=new OptimizationRuleResumeService(store,journal,gateway,mock(PlanInsightsService.class),
            confirmations,mock(OptimizationExecutionService.class),json);
        service.configure(plan.tenantId(),plan.id(),old,true,1,null,"测试操作人");
        var held=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertEquals(OptimizationStore.REVISION_HOLD,held.holdReason());
        assertEquals(old,held.pendingRules());
        assertFalse(journal.dispatch(unsent,"owner"));
        assertEquals("VERIFY_PENDING",journal.event("tenant",sent.id()).orElseThrow().status());
        assertThrows(BizException.class,()->service.discardPending(plan.tenantId(),plan.id(),1,"过期确认"));
        service.discardPending(plan.tenantId(),plan.id(),held.version(),"测试操作人");
        var discarded=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertEquals(OptimizationStore.REVISION_HOLD,discarded.holdReason());
        assertNull(discarded.pendingRules());
        assertEquals(held.version()+1,discarded.version());
        assertFalse(store.claim(discarded,"cannot-restart",Instant.now()));
        assertFalse(journal.dispatch(unsent,"owner"));
        assertEquals("VERIFY_PENDING",journal.event("tenant",sent.id()).orElseThrow().status());
        assertThrows(BizException.class,()->service.discardPending(plan.tenantId(),plan.id(),held.version(),"重复提交"));
        assertEquals(1,journal.ruleHistory("tenant","plan","RULES",7,1,20).records().stream()
                .filter(entry->"DISCARD_PENDING".equals(entry.report().path("activity").asText())).count());
        verify(gateway,never()).readPlanFacts(any(),anyBoolean());
    }

    @Test void discardRechecksTheOperatorAndCannotUndoPauseOrServiceExpiry(){
        store.automationStore(journal);
        var gateway=mock(OptimizationExecutionGateway.class);
        when(gateway.rulePlan("tenant","plan")).thenReturn(plan);
        var service=new OptimizationRuleResumeService(store,journal,gateway,null,confirmations,null,json);
        store.deferRules(plan,state,state.policy().rules(),OptimizationStore.SERVICE_HOLD,"first");
        service.pause(plan.tenantId(),plan.id(),state.version()+1,"first");
        var paused=store.get(plan.tenantId(),plan.id()).orElseThrow();
        doThrow(new BizException(403,"只读")).doNothing().when(gateway).requireRuleOperator(plan);
        assertEquals(403,assertThrows(BizException.class,()->service.discardPending(plan.tenantId(),plan.id(),paused.version(),"viewer")).code());
        assertNotNull(store.get(plan.tenantId(),plan.id()).orElseThrow().pendingRules());
        service.discardPending(plan.tenantId(),plan.id(),paused.version(),"first");
        var saved=store.get(plan.tenantId(),plan.id()).orElseThrow();
        assertNull(saved.pendingRules());
        assertFalse(saved.enabled());
        assertEquals(OptimizationStore.SERVICE_HOLD,saved.holdReason());
        verify(gateway,never()).write(any(),any());
    }

    @ParameterizedTest @CsvSource({"AUTHORIZATION_REQUIRED,OPTIMIZATION_ACCOUNT_HOLD","SERVICE_EXPIRED,OPTIMIZATION_SERVICE_HOLD"})
    void sameScopeHoldMergesInboxButPreservesEachPlanHistory(String hold,String notice){
        store.automationStore(journal);
        var secondId=new PlanId("second");
        var second=mock(AdPlan.class);
        when(second.tenantId()).thenReturn(new TenantId("tenant"));
        when(second.accountId()).thenReturn(new AccountId("account"));
        when(second.id()).thenReturn(secondId);
        when(second.name()).thenReturn(new PlanName("第二个计划"));
        store.save(second,policy(true),0);
        store.suspend(plan,state,hold);
        store.suspend(second,store.get(plan.tenantId(),secondId).orElseThrow(),hold);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE biz_type=?",Integer.class,notice));
        if(OptimizationStore.SERVICE_HOLD.equals(hold))
            assertNull(jdbc.queryForObject("SELECT biz_id FROM notification WHERE biz_type=?",String.class,notice));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM agent_action",Integer.class));
        for(var id:List.of(plan.id(),secondId)) {
            var held=store.get(plan.tenantId(),id).orElseThrow();
            assertEquals(hold,held.holdReason());
            assertTrue(held.enabled());
            assertEquals(hold,journal.ruleHistory("tenant",id.value(),"RULES",7,1,20).records().getFirst().report().path("reason").asText());
            assertEquals("SUSPENDED",journal.ruleHistory("tenant",id.value(),"RULES",7,1,20).records().getFirst().report().path("activity").asText());
            assertFalse(store.claim(held,"poll",Instant.now()));
        }
    }

    private OptimizationExecutionGateway.PlanFacts planFacts(String status,String qcStatus){
        return new OptimizationExecutionGateway.PlanFacts(json.createObjectNode().put("qcId","123").put("status",status).put("qcStatus",qcStatus),qcStatus);
    }
    private PlanInsightsService.Statistics spend(String amount){
        return new PlanInsightsService.Statistics(Map.of("cost",new BigDecimal(amount)),List.of(),null,Instant.now(),null);
    }
    private OptimizationRuleResumeService.Confirmation confirm(OptimizationRuleResumeService.Preview preview){
        return new OptimizationRuleResumeService.Confirmation(preview.version(),preview.day(),preview.planStatus(),preview.outcome());
    }
    @Test void notificationFailureCannotLeaveRulesSilentlySaved(){
        store.automationStore(journal);jdbc.execute("ALTER TABLE notification ADD CONSTRAINT reject_rules CHECK (biz_type<>'OPTIMIZATION_RULES')");
        var failure=assertThrows(org.springframework.dao.DataAccessException.class,()->store.save(plan,policy(false),1));
        var cause=assertInstanceOf(java.sql.SQLException.class,failure.getMostSpecificCause());
        if(scratch!=null)assertEquals(3819,cause.getErrorCode());
        else assertInstanceOf(org.springframework.dao.DataIntegrityViolationException.class,failure);
        var actual=store.get(plan.tenantId(),plan.id()).orElseThrow();assertEquals(1,actual.version());assertTrue(actual.enabled());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event",Integer.class));
    }
    @Test void midnightSeparatesCommitmentsWithoutForgettingUnresolvedDispatches(){
        var sent=create("yesterday");
        assertTrue(journal.claimAccount("tenant","account","owner"));
        approve(sent,new BigDecimal("150"));
        assertTrue(journal.dispatch(sent,"owner"));
        var approval=confirmations.find("tenant",sent.id()).orElseThrow();
        confirmations.dispatched(approval);
        String previous=LocalDate.parse(approval.day()).minusDays(1).toString();
        jdbc.update("UPDATE optimization_confirmation SET day_key=? WHERE event_id=?",previous,sent.id());
        assertEquals(0,confirmations.committed("tenant","plan",approval.day()).signum());
        var next=create("today");
        approve(next,new BigDecimal("80"));
        assertTrue(journal.dispatch(next,"owner"));
        confirmations.dispatched(confirmations.find("tenant",next.id()).orElseThrow());
        store.pauseConfiguredRules(plan,state,"user");
        assertEquals("EXECUTING",journal.event("tenant",sent.id()).orElseThrow().status());
        assertEquals("EXECUTING",journal.event("tenant",next.id()).orElseThrow().status());
        assertEquals(new BigDecimal("150.00"),confirmations.committed("tenant","plan",previous));
        assertEquals(new BigDecimal("80.00"),confirmations.committed("tenant","plan",approval.day()));
    }

    @Test void concurrentRuleEditsCannotOverwriteTheWinningVersion() throws Exception {
        var gate=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            var results=List.of("450","550").stream().map(limit->pool.submit(()->{
                var db=new JdbcTemplate(jdbc.getDataSource());
                var client=new OptimizationStore(db,json,new DataSourceTransactionManager(db.getDataSource()));
                var rules=new OptimizationRules(BigDecimal.ONE,new BigDecimal("300"),new BigDecimal(limit),
                        "CONFIRM",5,new BigDecimal("100"),new BigDecimal("100"),new BigDecimal("200"));
                gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
                try{
                    client.save(plan,rules.policy(false),state.version(),"editor-"+limit);
                    return rules;
                }catch(BizException ex){assertEquals(1804,ex.code());return null;}
            })).toList();
            var a=results.get(0).get();var b=results.get(1).get();
            assertNotEquals(a==null,b==null);
            var winner=store.get(plan.tenantId(),plan.id()).orElseThrow();
            assertEquals(state.version()+1,winner.version());
            assertEquals(a==null?b:a,winner.policy().rules());
        }
    }

    @Test void concurrentApprovalsCannotSpendTheSameRemainingLimitTwice() throws Exception {
        var a=create("first");var b=create("second");
        assertTrue(journal.claimAccount("tenant","account","owner"));
        var gate=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            var results=List.of(a,b).stream().map(event->pool.submit(()->{
                var db=new JdbcTemplate(jdbc.getDataSource());
                var client=new OptimizationConfirmationStore(db,json,new DataSourceTransactionManager(db.getDataSource()));
                gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
                try{
                    client.approve(event,event.id(),json.createObjectNode(),event.proposal(),event.report(),
                            new BigDecimal("150"),new BigDecimal("200"),"owner");
                    return true;
                }catch(BizException ex){assertEquals(1803,ex.code());return false;}
            })).toList();
            assertNotEquals(results.get(0).get(),results.get(1).get());
        }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM optimization_confirmation",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM optimization_event WHERE status='READY'",Integer.class));
    }

    @Test void repeatedPollUpdatesOneIssueAndOneNotification(){journal.recordAdvice(state,report("object"));journal.recordAdvice(state,report("object"));assertEquals(1,journal.ruleActions("tenant","plan",state.version()).size());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification",Integer.class));assertTrue(journal.ruleActions("other","plan",state.version()).isEmpty());}
    @Test void deliveryRestartExpiresUnsentAdviceButKeepsDispatchedAllowance() {
        var sent=create("dispatched");
        assertTrue(journal.claimAccount("tenant","account","owner"));
        approve(sent,new BigDecimal("100"));
        assertTrue(journal.dispatch(sent,"owner"));
        var approval=confirmations.find("tenant",sent.id()).orElseThrow();
        confirmations.dispatched(approval);
        var queued=create("queued");
        approve(queued,new BigDecimal("100"));
        var suggested=create("suggested");

        journal.expireDeliveryAdvice(state);

        assertEquals("EXECUTING",journal.event("tenant",sent.id()).orElseThrow().status());
        assertEquals("RESOLVED",journal.event("tenant",queued.id()).orElseThrow().status());
        assertEquals("RESOLVED",journal.event("tenant",suggested.id()).orElseThrow().status());
        assertEquals(new BigDecimal("100.00"),confirmations.committed("tenant","plan",approval.day()));
    }
    @Test void positiveCommitmentsSurviveDispatchTimeoutAndRetries(){var e=create("one");assertTrue(journal.claimAccount("tenant","account","owner"));approve(e,new BigDecimal("100"));approve(e,new BigDecimal("100"));var c=confirmations.find("tenant",e.id()).orElseThrow();assertEquals("user",c.actor());assertEquals(new BigDecimal("100.00"),confirmations.committed("tenant","plan",c.day()));confirmations.dispatched(c);confirmations.notSent(c);assertEquals(new BigDecimal("100.00"),confirmations.committed("tenant","plan",c.day()));assertTrue(confirmations.find("other",e.id()).isEmpty());assertEquals(0,confirmations.committed("other","plan",c.day()).signum());}
    @Test void onlyDefinitelyUnsentReservationsReleaseAllowance(){var e=create("one");journal.claimAccount("tenant","account","owner");approve(e,new BigDecimal("100"));var c=confirmations.find("tenant",e.id()).orElseThrow();confirmations.notSent(c);assertEquals(0,confirmations.committed("tenant","plan",c.day()).signum());}
    @Test void beforeSnapshotSurvivesTheFinalReadback(){var e=create("one");journal.claimAccount("tenant","account","owner");approve(e,new BigDecimal("100"));e=journal.event("tenant",e.id()).orElseThrow();var before=json.createObjectNode().put("budget","300");journal.rememberBefore(e,before);assertTrue(journal.dispatch(e,"owner"));journal.succeeded(e,json.createObjectNode().put("budget","400"));var finalEvent=journal.event("tenant",e.id()).orElseThrow();assertEquals("300",finalEvent.report().path("pre_action_facts").path("budget").asText());assertEquals("400",finalEvent.actual().path("budget").asText());}
    @Test void dailyCapAndWrongLeaseRollbackEventAndReservation(){var one=create("one");journal.claimAccount("tenant","account","owner");approve(one,new BigDecimal("150"));var two=create("two");assertThrows(BizException.class,()->approve(two,new BigDecimal("100")));assertEquals("RECOMMENDED",journal.event("tenant",two.id()).orElseThrow().status());assertTrue(confirmations.find("tenant",two.id()).isEmpty());journal.releaseAccount("tenant","account","owner");assertThrows(BizException.class,()->approve(two,BigDecimal.ZERO));}
    @Test void changedPolicyCannotCommitAStaleConfirmation(){var e=create("one");journal.claimAccount("tenant","account","owner");jdbc.update("UPDATE optimization_policy SET policy_version=policy_version+1");assertThrows(BizException.class,()->approve(e,new BigDecimal("100")));assertTrue(confirmations.find("tenant",e.id()).isEmpty());assertEquals("RECOMMENDED",journal.event("tenant",e.id()).orElseThrow().status());}
    @Test void reviewIsIdempotentAndOnlyRealReadbackCountsAsCompleted(){var e=create("one");var facts=json.createObjectNode().put("budget","300");var r=reviews.start(e,"budget",facts,json.createObjectNode(),MonitoringStrategy.Parameters.shadow());assertEquals(r.id(),reviews.start(e,"budget",facts,json.createObjectNode(),MonitoringStrategy.Parameters.shadow()).id());assertTrue(reviews.find("other",r.id()).isEmpty());assertEquals("RECOMMENDED",journal.event("tenant",e.id()).orElseThrow().status());assertTrue(reviews.applied(r,json.createObjectNode().put("budget","400")));assertFalse(reviews.applied(r,json.createObjectNode().put("budget","500")));reviews.verifiedWorkflow(r,json.createObjectNode().put("budget","400"));assertEquals("SUCCEEDED",journal.event("tenant",e.id()).orElseThrow().status());assertEquals("400",reviews.find("tenant",r.id()).orElseThrow().after().path("budget").asText());}
    @Test void disabledRulesDoNotErasePendingReviewWork(){var e=create("one");var r=reviews.start(e,"budget",json.createObjectNode(),json.createObjectNode(),MonitoringStrategy.Parameters.shadow());reviews.applied(r,json.createObjectNode().put("budget","400"));jdbc.update("UPDATE optimization_policy SET enabled=FALSE");jdbc.update("UPDATE optimization_review SET next_check_at=?",Timestamp.from(Instant.now().minusSeconds(1)));assertEquals(1,reviews.due().size());assertEquals(0,reviews.history("other","plan",false).size());}
}
