package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.common.security.MemberRole;
import com.lynx.ad.modules.tenant.application.WorkspaceAccess;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BillingV41Test {
    @Test void invoiceLocksAndPartialReversal(){
        var row=new PaymentBillQuery.Row("o","p",null,null,null,null,true,10000,10000L,1000,2000);
        assertEquals(4000,BillingInvoices.calculate(row,2500,500,1000,false).availableFen());
        assertEquals("部分红冲",BillingInvoices.calculate(row,2500,0,1000,false).status());
        var over=BillingInvoices.calculate(row,10000,0,0,false);
        assertEquals("发票调整中",over.status());
        assertEquals(0,over.availableFen());
    }
    @Test void invoicesCannotBeReadOrEditedWithoutOwnership(){
        var access=mock(WorkspaceAccess.class);
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"无权限"));
        var invoices=new BillingInvoices(access,null,null,null);
        assertThrows(BizException.class,()->invoices.list(null,1));
        assertThrows(BizException.class,()->invoices.remove("x",1));
        assertThrows(BizException.class,()->invoices.apply(null));
    }
    @Test void invoiceBalancesAreIsolatedAndRefundAware(){
        var db=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:invoice_summary;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"));
        db.execute("CREATE TABLE billing_order(tenant_id VARCHAR,id VARCHAR,status VARCHAR)");
        db.execute("CREATE TABLE billing_invoice_request(tenant_id VARCHAR,order_id VARCHAR,status VARCHAR,amount_fen BIGINT,reversed_fen BIGINT)");
        db.update("INSERT INTO billing_order VALUES ('a','a1','PAID'),('a','a2','PAID'),('b','b1','PAID'),('a','a3','CLOSED')");
        db.update("INSERT INTO billing_invoice_request VALUES ('a','a1','ISSUED',3000,500),('b','a1','ISSUED',4000,0),('a','a1','PROCESSING',500,0)");
        var rows=java.util.stream.Stream.of("a1","a2","a3","b1").map(id->
                new PaymentBillQuery.Row(id,"p",null,null,null,null,true,10000,10000L,1000,2000)).toList();
        var result=BillingInvoices.balances(db,"a",rows);
        assertEquals(java.util.Set.of("a1","a2"),result.keySet());
        assertEquals(new BillingInvoices.Balance(2500,500,4000,"开票中"),result.get("a1"));
        assertEquals(new BillingInvoices.Balance(0,0,7000,"未申请"),result.get("a2"));
    }
    @Test void invoiceApplicationHistoryUsesOriginalHeaderAndBeijingDates(){
        var source=new DriverManagerDataSource("jdbc:h2:mem:application_list;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V96__billing_invoice_profiles.sql"),
                new ClassPathResource("db/migration/V98__invoice_operations.sql")).execute(source);
        var db=new JdbcTemplate(source);
        for(String tenant:java.util.List.of("a","b")){
            db.update("""
                INSERT INTO billing_invoice_request (id,tenant_id,order_id,actor_id,request_key,profile_id,profile_revision,
                  kind,title,tax_no,email,amount_fen,status,requested_at)
                VALUES (?,?,'order','u','key','p',1,'COMPANY','原始_抬头','tax','example',500,'ISSUED',?)
                """,tenant,tenant,java.sql.Timestamp.from(java.time.Instant.parse("2026-12-01T16:00:00Z")));
        }
        db.update("INSERT INTO billing_invoice_operation VALUES ('doc','a','a','ISSUE',500,'SUCCESS',NULL,NULL,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        var access=mock(WorkspaceAccess.class);
        when(access.require(MemberRole.OWNER)).thenReturn(new WorkspaceAccess.Membership("n","a","y",MemberRole.OWNER,1));
        var service=new BillingInvoices(access,db,null,null);
        var day=java.time.LocalDate.of(2026,12,2);
        var page=service.applications("ISSUED",day,day,"_抬头",1);
        assertEquals(1,page.count());
        assertEquals("doc",page.items().getFirst().documentId());
        assertEquals(0,service.applications(null,null,day.minusDays(1),"order",1).count());
        assertEquals(0,service.applications("FAILED",null,null,null,1).count());
        assertEquals(0,service.applications(null,null,null,"%",1).count());
        assertThrows(BizException.class,()->service.applications("INVALID",null,null,null,1));
        when(access.require(MemberRole.OWNER)).thenThrow(new BizException(403,"无权限"));
        assertThrows(BizException.class,()->service.applications(null,null,null,null,1));
    }
    @Test void profileRevisionAndTenantIsolation(){
        var source=new DriverManagerDataSource("jdbc:h2:mem:invoice;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V96__billing_invoice_profiles.sql")).execute(source);
        var db=new JdbcTemplate(source);
        db.execute("CREATE TABLE sys_tenant(id VARCHAR PRIMARY KEY,status VARCHAR)");
        db.update("INSERT INTO sys_tenant VALUES('a','ACTIVE'),('b','ACTIVE')");
        var access=mock(WorkspaceAccess.class);
        when(access.require(MemberRole.OWNER)).thenReturn(new WorkspaceAccess.Membership("m","a","x",MemberRole.OWNER,1));
        var invoices=new BillingInvoices(access,db,null,null);
        var id=invoices.save(new BillingInvoices.Profile(null,"PERSONAL","测试","","owner@example.invalid",false,0));
        invoices.save(new BillingInvoices.Profile(id,"PERSONAL","更新","","owner@example.invalid",true,1));
        assertThrows(BizException.class,()->invoices.remove(id,1));
        when(access.require(MemberRole.OWNER)).thenReturn(new WorkspaceAccess.Membership("n","b","y",MemberRole.OWNER,1));
        assertThrows(BizException.class,()->invoices.remove(id,2));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM billing_invoice_audit",Integer.class));
    }
    @Test void sharedIntroClaimBindsBuyerAndCanOnlyBeReleasedByClosingAnUnpaidOrder(){
        var source=new DriverManagerDataSource("jdbc:h2:mem:offers;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        var db=new JdbcTemplate(source);
        db.execute("CREATE TABLE sys_user(id VARCHAR PRIMARY KEY,status VARCHAR,phone VARCHAR)");
        db.execute("CREATE TABLE tenant_member(tenant_id VARCHAR,user_id VARCHAR,member_role VARCHAR,status VARCHAR)");
        db.execute("CREATE TABLE billing_contract_quote(id VARCHAR PRIMARY KEY,tenant_id VARCHAR,term VARCHAR,new_team_owner_id VARCHAR,status VARCHAR)");
        db.execute("CREATE TABLE billing_checkout(order_id VARCHAR,actor_user_id VARCHAR)");
        db.execute("CREATE TABLE workspace_point_order(order_id VARCHAR)");
        db.execute("CREATE TABLE billing_plan(code VARCHAR,list_price_fen INT,ad_account_limit INT)");
        db.execute("CREATE TABLE billing_order(id VARCHAR PRIMARY KEY,tenant_id VARCHAR,type VARCHAR,status VARCHAR,paid_at TIMESTAMP,cancellation_requested_at TIMESTAMP)");
        db.execute("CREATE TABLE account_closure(user_id VARCHAR,closed_phone VARCHAR,status VARCHAR)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V95__subscription_offers_v41.sql")).execute(source);
        db.update("INSERT INTO sys_user VALUES('x','ACTIVE','13000000000')");
        db.update("INSERT INTO tenant_member VALUES('a','x','OWNER','ACTIVE'),('b','x','OWNER','ACTIVE')");
        db.update("INSERT INTO billing_contract_quote(id,tenant_id,term) VALUES('one','a','MONTH'),('two','b','MONTH')");
        var offers=new PurchaseOffers(db);
        var now=java.time.Instant.now();
        assertTrue(offers.available("x","a",PurchaseOffers.INTRO,now));
        offers.bind("a","x","one",PurchaseOffers.INTRO,now.plusSeconds(600),now);
        assertFalse(offers.available("x","b",PurchaseOffers.INTRO,now));
        assertThrows(BizException.class,()->offers.verify("a","one","y"));
        offers.verify("a","one","x");
        db.update("INSERT INTO billing_order VALUES('one','a','FIRST_SUBSCRIBE','PENDING_PAY',NULL,NULL)");
        assertFalse(offers.available("x","b",PurchaseOffers.INTRO,now.plusSeconds(601)));
        db.update("UPDATE billing_order SET status='CLOSED'");
        assertTrue(offers.available("x","b",PurchaseOffers.INTRO,now));
        db.update("UPDATE billing_order SET status='PAID',paid_at=CURRENT_TIMESTAMP,cancellation_requested_at=CURRENT_TIMESTAMP");
        db.update("UPDATE billing_contract_quote SET status='VOID_REVIEW' WHERE id='one'");
        offers.releaseVoided("one");
        assertTrue(offers.available("x","a",PurchaseOffers.INTRO,now));
        offers.bind("b","x","two",PurchaseOffers.INTRO,now.plusSeconds(600),now);
        offers.releaseVoided("one");
        offers.verify("b","two",null);
        offers.redeem("two");
        assertFalse(offers.available("x","a",PurchaseOffers.INTRO,now));
    }
    @Test void onlyRoundTheRootTotal(){
        assertEquals(0,WorkspacePricing.costPoints(BigDecimal.ZERO));
        assertEquals(251,WorkspacePricing.costPoints(new BigDecimal("1.001")));
        assertEquals(6000,WorkspacePricing.costPoints(new BigDecimal("24.0")));
    }
    @Test void rulesRequireExactApproval(){
        assertNull(ApprovedCheckoutRulesTest.fixture(null,"a","b","c","").published().digest());
        var digest=PurchaseOffers.digest(ContractCatalog.TERMS_VERSION+"\na\nb\nc");
        assertEquals(digest,ApprovedCheckoutRulesTest.fixture(null,"a","b","c",digest).published().digest());
        assertNull(ApprovedCheckoutRulesTest.fixture(null,"a","b","d",digest).published().digest());
    }
}
