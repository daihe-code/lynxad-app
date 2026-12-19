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
        db.execute("CREATE TABLE billing_contract_quote(id VARCHAR PRIMARY KEY,tenant_id VARCHAR,term VARCHAR,new_team_owner_id VARCHAR)");
        db.execute("CREATE TABLE billing_checkout(order_id VARCHAR,actor_user_id VARCHAR)");
        db.execute("CREATE TABLE workspace_point_order(order_id VARCHAR)");
        db.execute("CREATE TABLE billing_plan(code VARCHAR,list_price_fen INT,ad_account_limit INT)");
        db.execute("CREATE TABLE billing_order(id VARCHAR PRIMARY KEY,tenant_id VARCHAR,type VARCHAR,status VARCHAR,paid_at TIMESTAMP)");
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
        db.update("INSERT INTO billing_order VALUES('one','a','FIRST_SUBSCRIBE','PENDING_PAY',NULL)");
        assertFalse(offers.available("x","b",PurchaseOffers.INTRO,now.plusSeconds(601)));
        db.update("UPDATE billing_order SET status='CLOSED'");
        assertTrue(offers.available("x","b",PurchaseOffers.INTRO,now));
        offers.bind("b","x","two",PurchaseOffers.INTRO,now.plusSeconds(600),now);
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
        assertNull(new CheckoutRules(null,"a","b","c","").published().digest());
        var digest=PurchaseOffers.digest(ContractCatalog.TERMS_VERSION+"\na\nb\nc");
        assertEquals(digest,new CheckoutRules(null,"a","b","c",digest).published().digest());
        assertNull(new CheckoutRules(null,"a","b","d",digest).published().digest());
    }
}
