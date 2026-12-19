package com.lynx.ad.modules.billing.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SettlementV41Test {
    JdbcTemplate db;
    DataSourceTransactionManager tm;
    TransactionTemplate tx;
    final WorkspaceAccess access=mock(WorkspaceAccess.class);
    final ObjectMapper json=new ObjectMapper();
    void setup(String mode) {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1");
        var dir="MySQL".equals(mode)?"db/migration-mysql/":"db/migration/";
        new ResourceDatabasePopulator(new ClassPathResource(dir+"V96__billing_invoice_profiles.sql"),
                new ClassPathResource(dir+"V98__invoice_operations.sql"),new ClassPathResource(dir+"V99__workflow_point_budget.sql")).execute(source);
        db=new JdbcTemplate(source);
        tm=new DataSourceTransactionManager(source);
        tx=new TransactionTemplate(tm);
        db.execute("CREATE TABLE sys_tenant(id VARCHAR(40) PRIMARY KEY,status VARCHAR(16))");
        db.execute("CREATE TABLE sys_user(id VARCHAR(40),status VARCHAR(16))");
        db.execute("CREATE TABLE tenant_member(tenant_id VARCHAR(40),user_id VARCHAR(40),member_role VARCHAR(16),status VARCHAR(16),membership_id VARCHAR(40),permission_version INT)");
        db.execute("CREATE TABLE point_reservation(tenant_id VARCHAR(40),task_key VARCHAR(128),status VARCHAR(16),amount BIGINT,settled BIGINT)");
        db.update("INSERT INTO sys_tenant VALUES('a','ACTIVE'),('b','ACTIVE')");
        db.update("INSERT INTO sys_user VALUES('owner','ACTIVE')");
        db.update("INSERT INTO tenant_member VALUES('a','owner','OWNER','ACTIVE','m',1)");
        when(access.require(MemberRole.OWNER)).thenReturn(new WorkspaceAccess.Membership("m","a","owner",MemberRole.OWNER,1));
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void budgetIsSharedAndCannotBeResetOrSpentTwice(String mode) throws Exception {
        setup(mode);
        var pricing=new WorkspacePricing();pricing.setEnabled(true);
        var service=new WorkflowBudgets(db,access,new SupplierTariff(json,pricing,""));
        var flow=WorkflowBudgets.Flow.MONITORING;
        var initial=service.read("a",flow);
        var start=new WorkflowBudgets.Change(initial.month(),0,100,initial.tariff(),true);
        tx.execute(s->service.change(flow,start));
        assertThrows(BizException.class,()->service.change(flow,start));
        Callable<Boolean> hold=()->{
            try {
                return tx.execute(s->{
                    String key=UUID.randomUUID().toString();
                    db.update("INSERT INTO point_reservation VALUES('a',?,'HELD',60,0)",key);
                    service.attach("a",key,flow,BigDecimal.valueOf(60));
                    return true;
                });
            }catch(BizException denied){assertEquals(1903,denied.code());return false;}
        };
        try(var pool=Executors.newFixedThreadPool(2)) {
            var results=pool.invokeAll(List.of(hold,hold));
            assertNotEquals(results.get(0).get(),results.get(1).get());
        }
        assertEquals(60,service.read("a",flow).held());
        tx.execute(s->service.change(flow,new WorkflowBudgets.Change(initial.month(),1,0,initial.tariff(),true)));
        assertFalse(hold.call());
        db.update("UPDATE point_reservation SET status='SETTLED',settled=48");
        assertEquals(48,service.read("a",flow).spent());
        tx.execute(s->service.change(flow,new WorkflowBudgets.Change(initial.month(),2,100,initial.tariff(),true)));
        assertFalse(hold.call());
        db.update("UPDATE tenant_member SET permission_version=2");
        assertEquals(0,service.read("a",flow).limitPoints());
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"forbidden"));
        assertThrows(BizException.class,service::list);
        assertThrows(BizException.class,()->service.change(flow,start));
    }

    @ParameterizedTest @ValueSource(strings={"PostgreSQL","MySQL"})
    void invoiceRetrievalAndPartialReversal(String mode) {
        setup(mode);
        db.execute("CREATE TABLE billing_order(id VARCHAR(64),tenant_id VARCHAR(64))");
        db.update("INSERT INTO billing_order VALUES('order','a')");
        db.update("""
                INSERT INTO billing_invoice_request(id,tenant_id,order_id,actor_id,request_key,profile_id,profile_revision,
                  kind,title,tax_no,email,amount_fen,status,requested_at)
                VALUES('invoice','a','order','owner','request','p',1,'PERSONAL','快照','','owner@example.invalid',1000,'PENDING',CURRENT_TIMESTAMP)
                """);
        var bills=mock(PaymentBillQuery.class);
        var dispatch=new InvoiceDispatch(db,tm,access,bills,json,"","","","");
        assertFalse(dispatch.acceptsOrdinaryInvoice("a"));
        var t=new InvoiceDispatch.Target("a","order","invoice");
        when(bills.invoiceOrders(any(),eq("order"),isNull(),eq(1))).thenReturn(cash(0),cash(250),cash(250),cash(1000));
        var first=tx.execute(s->dispatch.prepare(t));
        assertFalse(first.lookup());
        assertEquals("快照",first.command().title());
        assertNull(tx.execute(s->dispatch.prepare(t)));
        db.update("UPDATE billing_invoice_request SET reconcile_at=NULL");
        var poll=tx.execute(s->dispatch.prepare(t));
        assertTrue(poll.lookup());
        assertEquals(first.command().operationId(),poll.command().operationId());
        tx.executeWithoutResult(s->dispatch.complete(poll,new InvoiceDispatch.Result("SUCCESS","original","1")));
        var partial=tx.execute(s->dispatch.prepare(t));
        assertEquals("original",partial.command().originalRef());
        assertEquals(250,partial.command().amountFen());
        for(int i=0;i<2;i++)tx.executeWithoutResult(s->dispatch.complete(partial,new InvoiceDispatch.Result("SUCCESS","red1","2")));
        assertEquals(250,db.queryForObject("SELECT reversed_fen FROM billing_invoice_request",Integer.class));
        assertNull(tx.execute(s->dispatch.prepare(t)));
        db.update("UPDATE billing_invoice_request SET reconcile_at=NULL");
        var rest=tx.execute(s->dispatch.prepare(t));
        assertEquals(750,rest.command().amountFen());
        tx.executeWithoutResult(s->dispatch.complete(rest,new InvoiceDispatch.Result("FAILED",null,null)));
        assertEquals("REVIEW",db.queryForObject("SELECT status FROM billing_invoice_request",String.class));
        var entries=dispatch.history("order");
        assertEquals(3,entries.size());
        assertEquals(2,entries.stream().filter(e->"1".equals(e.originalNo())).count());
        var id=first.command().operationId();
        assertThrows(BizException.class,()->tx.execute(s->dispatch.claimMail(id,"changed@example.invalid")));
        assertEquals("original",tx.execute(s->dispatch.claimMail(id,"owner@example.invalid")).reference());
        assertThrows(BizException.class,()->tx.execute(s->dispatch.claimMail(id,"owner@example.invalid")));
        assertTrue(dispatch.history("other").isEmpty());
    }
    private List<PaymentBillQuery.Row> cash(long refunded){
        return List.of(new PaymentBillQuery.Row("order","p",null,null,null,null,true,1000,1000L,refunded,0));
    }

    @Test void oneRoundingPerRootAndNoDoubleCharging() throws Exception {
        var t=new SupplierTariff.Text("v1","p","m","fx",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO,300);
        var receipt=json.readTree("""
                {"provider":"p","model":"m","requestId":"q","inputTokens":1200,"outputTokens":100,"cachedTokens":300}
                """);
        var lines=new ArrayList<>(SupplierTariff.components(t,receipt));
        lines.addAll(SupplierTariff.components(t,receipt));
        lines.add(new SupplierTariff.Line("asset","image",5,new BigDecimal("0.20")));
        assertEquals(251,SupplierTariff.points(lines,300));
        assertEquals(249,SupplierTariff.points(lines,249));
        assertEquals(0,SupplierTariff.points(List.of(),300));
        lines.add(new SupplierTariff.Line("asset","image",6,new BigDecimal("0.20")));
        assertThrows(IllegalArgumentException.class,()->SupplierTariff.points(lines,300));
        ((com.fasterxml.jackson.databind.node.ObjectNode)receipt).remove("cachedTokens");
        assertThrows(IllegalArgumentException.class,()->SupplierTariff.components(t,receipt));
    }
}
