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

    void verifyWalletUnchanged() {
        verify(wallet,never()).creditServiceMonth(any(),any(),any(),any(),any());
        verify(wallet,never()).switchPoints(any(),any(),any(),any(),anyLong());
    }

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
        db.execute("CREATE TABLE billing_order(id VARCHAR PRIMARY KEY,status VARCHAR,paid_at TIMESTAMP WITH TIME ZONE,tenant_id VARCHAR,payable_fen INT)");
        db.execute("CREATE TABLE billing_approved_refund(tenant_id VARCHAR,order_id VARCHAR,kind VARCHAR,active_payment_id VARCHAR,status VARCHAR)");
        db.execute("""
                CREATE TABLE billing_payment_receipt(tenant_id VARCHAR,primary_order_id VARCHAR,channel VARCHAR,order_id VARCHAR,
                  amount_fen INT,status VARCHAR,refund_id VARCHAR,refunded_at TIMESTAMP)
                """);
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
            if(orders.put(o.id(),o)==null)db.update("INSERT INTO billing_order VALUES(?,'PENDING_PAY',null,'t',?)",o.id(),o.payableFen());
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
        service.checkout(tenant,q.id(),TERMS_VERSION,"owner",q.conversion()==null||q.conversion().points()==null
                ?null:q.conversion().points().firstMonthEndMs());
        var o=orders.get(q.id());
        service.verifyPaymentOrder(o);
        return o;
    }

    Instant recordCash(BillingOrder order){
        var at=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        order.markPaid(at);
        db.update("UPDATE billing_order SET status='PAID',paid_at=? WHERE id=?",Timestamp.from(at),order.id());
        db.update("INSERT INTO billing_payment_receipt VALUES('t',?,'ALIPAY',?,?,'RECORDED',null,null)",
                order.id(),order.id(),order.payableFen());
        service.paymentRecorded(order,false);
        return at;
    }

    String renew(Term term) {
        var q=quote("P2",term,null);
        assertEquals(PlanContractService.Action.NEXT,q.action());
        service.fulfill(tenant,recordCash(checkout(q)));
        assertEquals("SCHEDULED",service.orderStatus(tenant,q.id()).status());
        return q.id();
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
        assertEquals(new Conversion(11,1869065,89900,19,71065,89900,null,q.conversion().points()),q.conversion());
        assertEquals(56852,q.conversion().points().remainderPoints());
        assertThrows(BizException.class,()->service.checkout(tenant,q.id(),TERMS_VERSION,"owner"));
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
        verify(wallet).switchPoints("t",o.id(),o.paidAt(),monthBoundary(o.paidAt(),anchor(o.paidAt()),1),56852);
        var next=quote("P2",Term.MONTH,null);
        assertEquals(19,next.conversion().unusedMonths());
        assertEquals(19*89900,next.conversion().creditFen());
        var start=o.paidAt();
        var last=monthBoundary(start,anchor(start),20);
        service.fulfill(tenant,last);
        assertEquals(last,q.conversion().end(start,Term.MONTH));
        verify(wallet,times(20)).creditServiceMonth(any(),any(),any(),any(),any());
        verify(wallet,never()).creditServiceMonth(any(),eq("contract-month:"+o.id()+":21"),any(),any(),any());
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void paidMonthlyRenewalOffsetsAnnualPriceButNeverActivatesOrGrantsAgain(String mode) throws Exception {
        setup(mode);
        existing("P2",Term.MONTH);
        var id=renew(Term.MONTH);
        var before=service.state(tenant,true);
        assertTrue(before.renewalCreditable());
        assertThrows(BizException.class,()->quote("P2",Term.MONTH,null));
        var q=quote("P2",Term.YEAR,null);
        assertEquals(new RenewalCredit(id,1,1,199900),q.conversion().renewal());
        assertEquals(1,q.conversion().unusedMonths());
        assertEquals(2038980,q.conversion().priceFen());
        assertEquals(1839080,q.amountFen());
        var order=checkout(q);
        assertEquals(q.amountFen(),order.payableFen());
        assertEquals("SCHEDULED",service.orderStatus(tenant,id).status());
        verifyWalletUnchanged();
        var paid=recordCash(order);
        service.fulfill(tenant,paid);
        service.fulfill(tenant,paid);
        assertEquals("CREDITED",service.orderStatus(tenant,id).status());
        assertNull(service.state(tenant,true).next());
        assertEquals(q.id(),service.state(tenant,true).current().id());
        service.fulfill(tenant,before.next().startsAt());
        assertEquals(0,db.queryForObject("SELECT months_granted FROM billing_contract WHERE id=?",Integer.class,id));
        verify(wallet).creditServiceMonth("t","contract-month:"+q.id()+":1",BigDecimal.valueOf(96000),
                monthBoundary(paid,anchor(paid),1),paid);
        verify(wallet).switchPoints("t",q.id(),paid,monthBoundary(paid,anchor(paid),1),0);
        assertNull(quote("P2",Term.MONTH,null).conversion().renewal());
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void annualRenewalAndRemainingMonthsExtendMonthlyPlanAfterConsent(String mode) throws Exception {
        setup(mode);
        existing("P2",Term.YEAR);
        var id=renew(Term.YEAR);
        var q=quote("P2",Term.MONTH,null);
        assertEquals(0,q.amountFen());
        assertEquals(23,q.conversion().unusedMonths());
        assertEquals(23*169915,q.conversion().creditFen());
        assertEquals(new RenewalCredit(id,1,12,2038980),q.conversion().renewal());
        assertEquals(18,q.conversion().extraMonths());
        var order=checkout(q);
        assertEquals("SCHEDULED",service.orderStatus(tenant,id).status());
        service.settleCredit(order,"owner",new CheckoutRules.Evidence(TERMS_VERSION,"rules","quote"));
        assertEquals("CREDITED",service.orderStatus(tenant,id).status());
        assertEquals(q.conversion().end(order.paidAt(),Term.MONTH),service.state(tenant,true).current().endsAt());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM billing_payment_receipt",Integer.class));
    }

    @Test void staleQuoteAndConcurrentCancellationCannotSpendTheSameRenewal() throws Exception {
        setup("PostgreSQL");
        existing("P2",Term.MONTH);
        var before=quote("P2",Term.YEAR,null);
        var id=renew(Term.MONTH);
        assertThrows(BizException.class,()->checkout(before));
        var order=checkout(quote("P2",Term.YEAR,null));
        var workspace=mock(WorkspaceFoundation.class);
        var scope=mock(PersonalAccountScope.class);
        when(workspace.lockForDispatch("t")).thenReturn(true);
        when(scope.owns("t","owner")).thenReturn(true);
        var cancellation=spy(new ScheduledPlanCancellation(db,json,workspace,scope,mock(RefundQuoteQuery.class)));
        doReturn(null).when(cancellation).progress(tenant,UUID.fromString(id));
        var error=assertThrows(BizException.class,()->cancellation.request(tenant,UUID.fromString(id),"owner"));
        assertTrue(error.getMessage().contains("变更订单"));
        db.update("UPDATE billing_order SET status='CLOSED' WHERE id=?",order.id());
        assertEquals(id,quote("P2",Term.YEAR,null).conversion().renewal().orderId());
        assertEquals("SCHEDULED",service.orderStatus(tenant,id).status());
        verifyWalletUnchanged();
    }

    @Test void failedFirstGrantRollsBackBothContractsAndRetryConsumesRenewalOnce() throws Exception {
        setup("MySQL");
        existing("P2",Term.MONTH);
        var id=renew(Term.MONTH);
        var order=checkout(quote("P2",Term.YEAR,null));
        var paid=recordCash(order);
        doThrow(new IllegalStateException("wallet unavailable")).doNothing().when(wallet)
                .creditServiceMonth(eq("t"),eq("contract-month:"+order.id()+":1"),any(),any(),any());
        assertThrows(IllegalStateException.class,()->service.fulfill(tenant,paid));
        assertEquals("old",service.state(tenant,true).current().id());
        assertEquals("SCHEDULED",service.orderStatus(tenant,id).status());
        assertEquals("PAYMENT_RECORDED",service.orderStatus(tenant,order.id()).status());
        service.fulfill(tenant,paid);
        assertEquals("CREDITED",service.orderStatus(tenant,id).status());
        assertEquals(order.id(),service.state(tenant,true).current().id());
    }

    @Test void invalidReceiptOrRefundCannotBeCredited() throws Exception {
        setup("PostgreSQL");
        existing("P2",Term.MONTH);
        var id=renew(Term.MONTH);
        var q=quote("P2",Term.YEAR,null);
        db.update("UPDATE billing_payment_receipt SET amount_fen=1");
        assertFalse(service.state(tenant,true).renewalCreditable());
        assertThrows(BizException.class,()->checkout(q));
        assertThrows(BizException.class,()->quote("P2",Term.YEAR,null));
        db.update("UPDATE billing_payment_receipt SET amount_fen=199900,refund_id='refund'");
        assertThrows(BizException.class,()->quote("P2",Term.YEAR,null));
        assertEquals("SCHEDULED",service.orderStatus(tenant,id).status());
        verifyWalletUnchanged();
    }

    @Test void changedRenewalBlocksPaymentAndLateReceiptsDoNotDisplaceEitherContract() throws Exception {
        setup("MySQL");
        existing("P2",Term.MONTH);
        var id=renew(Term.MONTH);
        var order=checkout(quote("P3",Term.MONTH,null));
        assertEquals(400000,order.payableFen());
        db.update("UPDATE billing_contract SET version=version+1 WHERE id=?",id);
        assertThrows(BizException.class,()->service.verifyPaymentOrder(order));
        service.fulfill(tenant,recordCash(order));
        assertEquals("REVIEW_REQUIRED",service.orderStatus(tenant,order.id()).status());
        assertEquals("SCHEDULED",service.orderStatus(tenant,id).status());
        assertEquals("old",service.state(tenant,false).current().id());
        verifyWalletUnchanged();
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
        verifyWalletUnchanged();
    }

    @ParameterizedTest @ValueSource(strings={"MySQL","PostgreSQL"})
    void creditSwitchMovesRealBatchesOnceAndExpiresAllThreeAtTheFirstBoundary(String mode) throws Exception {
        setup(mode);
        existing("P2",Term.YEAR);
        db.execute("CREATE TABLE point_wallet(tenant_id VARCHAR(36) PRIMARY KEY,available NUMERIC(20,4),debt INT,frozen INT,consumed INT,version INT)");
        db.execute("CREATE TABLE point_reservation(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(36),status VARCHAR(16))");
        db.execute("CREATE TABLE point_ledger(id VARCHAR(36),tenant_id VARCHAR(36),event_key VARCHAR(160),event_type VARCHAR(16),amount NUMERIC(20,4),actor_user_id VARCHAR(36),UNIQUE(tenant_id,event_key))");
        db.execute("CREATE TABLE workspace_point_order(order_id VARCHAR(36))");
        var migration="db/"+("MySQL".equals(mode)?"migration-mysql":"migration")+"/";
        new ResourceDatabasePopulator(new ClassPathResource(migration+"V72__point_batches.sql")).execute(db.getDataSource());
        db.update("INSERT INTO point_wallet VALUES('t',0,0,0,0,1)");
        var real=new PointWalletService(db,mock(WorkspaceFoundation.class),mock(PointActivityNotice.class),mock(org.springframework.context.ApplicationEventPublisher.class));
        ReflectionTestUtils.setField(service,"wallet",real);
        var oldEnd=Instant.now().plusSeconds(86400).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        real.creditServiceMonth("t","contract-month:old:1",new BigDecimal("8000.2500"),oldEnd,Instant.now());
        var q=quote("P1",Term.MONTH,keep);
        assertEquals(List.of(new CarryBalance(oldEnd.toEpochMilli(),new BigDecimal("8000.2500"))),q.conversion().points().balances());
        var order=checkout(q);
        service.settleCredit(order,"owner",new CheckoutRules.Evidence(TERMS_VERSION,"rules","quote"));
        var end=monthBoundary(order.paidAt(),anchor(order.paidAt()),1);
        service.fulfill(tenant,oldEnd);
        assertEquals(new BigDecimal("84852.2500"),real.balance("t").available());
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM point_batch WHERE expires_at=?",Integer.class,Timestamp.from(end)));
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM point_ledger WHERE event_type='CREDIT'",Integer.class));
        service.fulfill(tenant,end);
        assertEquals(new BigDecimal("20000.0000"),real.balance("t").available());
    }

    @Test void termsExampleConverts935FenNowForAnnualAndMonthlyAndRoundsUpOneFen() {
        var at=Instant.parse("2026-01-31T01:00:00Z");
        var target=atPrice(require("P1"),require("P1").standardMonthFen());
        for(var term:List.of(Term.MONTH,Term.YEAR)) {
            var c=convert(require("P2"),Term.YEAR,9,target,term,null);
            assertEquals(1529235,c.creditFen());
            assertEquals(935,c.remainderFen());
            assertEquals(748,c.convertedPoints());
            var priced=c.withPoints(new SwitchPoints(monthBoundary(at,31,1).toEpochMilli(),List.of(),748));
            assertEquals(monthBoundary(at,31,term==Term.MONTH?17:20),priced.end(at,term));
        }
        assertEquals(1,convert(require("P2"),Term.MONTH,0,target,Term.MONTH,
                new RenewalCredit("renewal",1,1,89901)).convertedPoints());
    }

    @Test void historicalQuoteKeepsFractionalMonthAndDoesNotAlsoReceivePoints() throws Exception {
        setup("PostgreSQL");
        existing("P2",Term.YEAR);
        var q=quote("P1",Term.MONTH,keep);
        var snapshot=json.valueToTree(q.conversion());
        ((com.fasterxml.jackson.databind.node.ObjectNode)snapshot).remove("points");
        db.update("UPDATE billing_plan_switch SET conversion_json=? WHERE quote_id=?",snapshot.toString(),q.id());
        var order=checkout(q);
        service.settleCredit(order,"owner",new CheckoutRules.Evidence(TERMS_VERSION,"rules","quote"));
        var end=service.state(tenant,true).current().endsAt();
        var last=monthBoundary(order.paidAt(),anchor(order.paidAt()),20);
        assertTrue(end.isAfter(last));
        service.fulfill(tenant,last);
        verify(wallet,never()).switchPoints(any(),any(),any(),any(),anyLong());
        verify(wallet).creditServiceMonth(eq("t"),eq("contract-month:"+order.id()+":21"),
                eq(BigDecimal.valueOf(20000L*71065/89900)),eq(end),eq(last));
    }

    @Test void shortenedExpiryNeedsConsentAndChangedBalanceRequiresRequote() throws Exception {
        setup("PostgreSQL");
        existing("P1",Term.MONTH);
        var balance=new CarryBalance(Instant.now().plusSeconds(60*86400).toEpochMilli(),new BigDecimal("123.2500"));
        when(wallet.carryBalances(eq("t"),any())).thenReturn(List.of(balance));
        var q=quote("P2",Term.YEAR,null);
        assertTrue(q.conversion().points().shortensExpiry());
        assertThrows(BizException.class,()->service.checkout(tenant,q.id(),TERMS_VERSION,"owner"));
        assertThrows(BizException.class,()->service.checkout(tenant,q.id(),TERMS_VERSION,"owner",123L));
        when(wallet.carryBalances(eq("t"),any())).thenReturn(List.of());
        assertThrows(BizException.class,()->checkout(q));
        assertTrue(orders.isEmpty());
        verifyWalletUnchanged();
    }

    @Test void trialToFormalGrantsFullMonthOnceAndRenewsOnlySameTerm() throws Exception {
        setup("PostgreSQL");
        existing("P0",Term.TRIAL);
        var q=quote("P1",Term.MONTH,null);
        assertEquals("SWITCH",q.action().name());
        assertEquals(0,q.conversion().creditFen());
        var order=checkout(q);
        var at=recordCash(order);
        service.fulfill(tenant,at);
        service.fulfill(tenant,at);
        verify(wallet).creditServiceMonth("t","contract-month:"+q.id()+":1",BigDecimal.valueOf(20000),monthBoundary(at,anchor(at),1),at);
        verify(wallet).switchPoints("t",q.id(),at,monthBoundary(at,anchor(at),1),0);
        assertEquals("NEXT",quote("P1",Term.MONTH,null).action().name());
        var annual=quote("P1",Term.YEAR,null);
        assertEquals("SWITCH",annual.action().name());
        assertEquals(916980,annual.amountFen());
        assertEquals(599900,quote("P3",Term.MONTH,null).amountFen());
    }
}
