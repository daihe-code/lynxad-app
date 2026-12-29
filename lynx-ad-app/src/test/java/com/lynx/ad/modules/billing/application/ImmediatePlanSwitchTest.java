package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.BillingOrder;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import com.lynx.ad.modules.billing.domain.port.OrderRepository;
import com.lynx.ad.modules.billing.domain.port.SubscriptionRepository;
import com.lynx.ad.modules.tenant.application.PersonalAccountScope;
import com.lynx.ad.modules.tenant.application.WorkspaceFoundation;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;

import static com.lynx.ad.modules.billing.application.ContractCatalog.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ImmediatePlanSwitchTest {
    final TenantId tenant=new TenantId("t");
    final PointWalletService wallet=mock(PointWalletService.class);
    final Map<String,BillingOrder> orders=new HashMap<>();
    final ContractRetention.Choice keep=new ContractRetention.Choice(List.of("a"),List.of("t"));
    final ObjectMapper json=new ObjectMapper();
    JdbcTemplate db;
    PlanContractService service;

    void setup(String mode) {
        var migration="db/"+("MySQL".equals(mode)?"migration-mysql":"migration")+"/";
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1");
        db=new JdbcTemplate(ds);
        db.execute("CREATE DOMAIN TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE");
        db.execute("CREATE TABLE billing_plan(code VARCHAR,name VARCHAR,list_price_fen INT,ad_account_limit INT,sort_no INT,benefits_json VARCHAR,suitable_for VARCHAR)");
        new ResourceDatabasePopulator(new ClassPathResource(migration+"V71__versioned_subscription_contracts.sql"),
                new ClassPathResource(migration+"V105__immediate_subscription_switch.sql")).execute(ds);
        db.execute("ALTER TABLE billing_contract ADD monthly_point_batches BOOLEAN");
        for(String col:List.of("monthly_point_batches BOOLEAN","retention_json VARCHAR","new_team_owner_id VARCHAR","fulfilled_team_id VARCHAR"))
            db.execute("ALTER TABLE billing_contract_quote ADD "+col);
        db.execute("CREATE TABLE billing_order(id VARCHAR PRIMARY KEY,status VARCHAR,paid_at TIMESTAMP WITH TIME ZONE)");
        db.execute("CREATE TABLE billing_approved_refund(tenant_id VARCHAR,order_id VARCHAR,kind VARCHAR,active_payment_id VARCHAR)");
        db.execute("CREATE TABLE billing_payment_receipt(tenant_id VARCHAR,primary_order_id VARCHAR,channel VARCHAR)");
        db.execute("CREATE TABLE tenant_member(tenant_id VARCHAR,status VARCHAR)");
        db.execute("CREATE TABLE client_space(id VARCHAR,tenant_id VARCHAR,name VARCHAR,is_default BOOLEAN)");
        db.execute("CREATE TABLE ad_account_binding(id VARCHAR,tenant_id VARCHAR,client_space_id VARCHAR,status VARCHAR,binding_version INT,updated_at TIMESTAMP)");
        db.execute("CREATE TABLE oauth_account(id VARCHAR,tenant_id VARCHAR,account_name VARCHAR,advertiser_id VARCHAR)");
        db.update("INSERT INTO tenant_member VALUES('t','ACTIVE')");
        db.update("INSERT INTO client_space VALUES('t','t','默认',true)");
        for(String id:List.of("a","b")){
            db.update("INSERT INTO ad_account_binding VALUES(?,'t','t','ACTIVE',1,null)",id);
            db.update("INSERT INTO oauth_account VALUES(?,'t','同名',?)",id,"123456789012345678"+id);
        }
        var workspace=mock(WorkspaceFoundation.class);
        when(workspace.lockForDispatch("t")).thenReturn(true);
        var scope=mock(PersonalAccountScope.class);
        when(scope.lockActiveOwner("owner")).thenReturn(true);
        when(scope.owns("t","owner")).thenReturn(true);
        var repo=mock(OrderRepository.class);
        when(repo.findById(eq(tenant),anyString())).thenAnswer(i->Optional.ofNullable(orders.get(i.getArgument(1,String.class))));
        doAnswer(i->{
            BillingOrder o=i.getArgument(0);
            if(orders.put(o.id(),o)==null)db.update("INSERT INTO billing_order VALUES(?,'PENDING_PAY',null)",o.id());
            else db.update("UPDATE billing_order SET status='PAID',paid_at=? WHERE id=?",Timestamp.from(o.paidAt()),o.id());
            return null;
        }).when(repo).save(any());
        service=new PlanContractService(db,json,workspace,scope,wallet,repo,mock(SubscriptionRepository.class),
                new DataSourceTransactionManager(ds),new ContractRetention(db,json));
        ReflectionTestUtils.setField(service,"offers",mock(PurchaseOffers.class));
    }

    void existing(String code,Term term) throws Exception {
        var start=Instant.now().minusSeconds(86400);
        var sku=require(code);
        db.update("""
                INSERT INTO billing_contract VALUES('old','t',?,?,8500,?,?,?,'ACTIVE',1,null,1,?,'ALIPAY',true)
                """,json.writeValueAsString(sku),term.name(),anchor(start),Timestamp.from(start),
                Timestamp.from(coverageEnd(start,anchor(start),term)),term==Term.YEAR?sku.yearFen():sku.monthFen());
    }
    PlanContractService.Quote quote(String code,Term term,ContractRetention.Choice choice) {
        return service.quoteForOwner(tenant,"owner",code,term,choice);
    }
    BillingOrder checkout(PlanContractService.Quote q){
        service.checkout(tenant,q.id(),TERMS_VERSION,"owner");
        var o=orders.get(q.id());
        service.verifyPaymentOrder(o);
        return o;
    }
    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void earlierContractGetsCapacityWithoutRewritingItsSignedBenefits(String mode) throws Exception {
        setup(mode);
        existing("P2",Term.MONTH);
        var original=new Sku(PlanCode.P2,"专业版","PERSONAL",3,
                249900,249900,0,0,30000,2,1,false,"historical","old-terms");
        String snapshot=json.writeValueAsString(original);
        db.update("UPDATE billing_contract SET sku_json=? WHERE id='old'",snapshot);
        var current=service.state(tenant,false).current().sku();
        assertEquals(10,current.accounts());
        assertEquals(current,service.activeSku(tenant));
        assertEquals(249900,current.monthFen());
        assertEquals(30000,current.monthlyPoints());
        assertFalse(current.monitoring());
        assertEquals("old-terms",current.termsVersion());
        db.update("INSERT INTO ad_account_binding VALUES('c','t','t','ACTIVE',1,null)");
        var retention=new ContractRetention(db,json);
        var choice=new ContractRetention.Choice(List.of("a","b","c"),List.of("t"));
        assertEquals(current,retention.options("t",original,null).target());
        assertEquals(choice,retention.decode(retention.validate("t",original,choice)));
        assertEquals(snapshot,db.queryForObject("SELECT sku_json FROM billing_contract WHERE id='old'",String.class));
        verifyNoInteractions(wallet);
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void annualDowngradeConvertsOnlyFutureMonthsAndPausesLocally(String mode) throws Exception {
        setup(mode);
        existing("P2",Term.YEAR);
        var q=quote("P1",Term.MONTH,keep);
        assertEquals(0,q.amountFen());
        assertEquals(new Conversion(11,1869065,89900,19,71065,89900),q.conversion());
        var o=checkout(q);
        service.settleCredit(o,"owner",new CheckoutRules.Evidence(TERMS_VERSION,"rules","quote"));
        assertEquals("FULFILLED",service.orderStatus(tenant,q.id()).status());
        assertEquals("REPLACED",db.queryForObject("SELECT status FROM billing_contract WHERE id='old'",String.class));
        assertEquals("PLAN_PAUSED",db.queryForObject("SELECT status FROM ad_account_binding WHERE id='b'",String.class));
        assertEquals("ACTIVE",db.queryForObject("SELECT status FROM ad_account_binding WHERE id='a'",String.class));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM oauth_account",Integer.class));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM billing_payment_receipt",Integer.class));
        service.fulfill(tenant,o.paidAt());
        verify(wallet).creditServiceMonth(eq("t"),eq("contract-month:"+o.id()+":1"),eq(BigDecimal.valueOf(20000)),any(),any());
        verifyNoMoreInteractions(wallet);
        var next=quote("P2",Term.MONTH,null);
        assertEquals(19,next.conversion().unusedMonths());
        assertEquals(19*89900,next.conversion().creditFen());
        var start=o.paidAt();
        var last=monthBoundary(start,anchor(start),20);
        service.fulfill(tenant,last);
        verify(wallet,times(21)).creditServiceMonth(any(),any(),any(),any(),any());
        verify(wallet).creditServiceMonth(eq("t"),eq("contract-month:"+o.id()+":21"),
                eq(BigDecimal.valueOf(20000L*71065/89900)),eq(q.conversion().end(start,Term.MONTH)),eq(last));
    }

    @Test void annualToAnnualAndMonthEndArePricedByServiceMonth() throws Exception {
        setup("PostgreSQL");
        existing("P2",Term.YEAR);
        var annual=quote("P3",Term.YEAR,null);
        assertEquals(4249915,annual.amountFen());
        assertEquals(11,annual.conversion().unusedMonths());
        var lower=quote("P1",Term.YEAR,keep);
        assertEquals(0,lower.amountFen());
        assertEquals(12,lower.conversion().extraMonths());
        Instant jan31=Instant.parse("2026-01-31T01:00:00Z");
        var feb28=monthBoundary(jan31,31,1);
        assertEquals(0,fullMonths(jan31,31,feb28.minusMillis(1)));
        assertEquals(1,fullMonths(jan31,31,feb28));
        assertEquals(Instant.parse("2026-03-31T01:00:00Z"),monthBoundary(jan31,31,2));
    }

    @Test void invalidOrChangedSelectionNeverPausesAccounts() throws Exception {
        setup("MySQL");
        existing("P2",Term.MONTH);
        assertThrows(BizException.class,()->quote("P1",Term.MONTH,null));
        assertThrows(BizException.class,()->quote("P1",Term.MONTH,new ContractRetention.Choice(List.of("a","x"),List.of("t"))));
        var q=quote("P1",Term.MONTH,keep);
        assertEquals(89900,q.amountFen());
        db.update("INSERT INTO ad_account_binding VALUES('c','t','t','ACTIVE',1,null)");
        assertThrows(BizException.class,()->checkout(q));
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM ad_account_binding WHERE status='ACTIVE'",Integer.class));
        verifyNoInteractions(wallet);
    }

    @Test void trialToFormalGrantsFullMonthOnceAndRenewsOnlySameTerm() throws Exception {
        setup("PostgreSQL");
        existing("P0",Term.TRIAL);
        var q=quote("P1",Term.MONTH,null);
        assertEquals("SWITCH",q.action().name());
        assertEquals(0,q.conversion().creditFen());
        var order=checkout(q);
        var at=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        order.markPaid(at);
        db.update("UPDATE billing_order SET status='PAID',paid_at=?",Timestamp.from(at));
        db.update("INSERT INTO billing_payment_receipt VALUES('t',?,'ALIPAY')",order.id());
        service.paymentRecorded(order,false);
        service.fulfill(tenant,at);
        service.fulfill(tenant,at);
        verify(wallet).creditServiceMonth("t","contract-month:"+q.id()+":1",BigDecimal.valueOf(20000),monthBoundary(at,anchor(at),1),at);
        verifyNoMoreInteractions(wallet);
        assertEquals("NEXT",quote("P1",Term.MONTH,null).action().name());
        var annual=quote("P1",Term.YEAR,null);
        assertEquals("SWITCH",annual.action().name());
        assertEquals(916980,annual.amountFen());
        assertEquals(599900,quote("P3",Term.MONTH,null).amountFen());
    }
}
