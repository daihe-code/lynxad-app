package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import com.lynx.ad.common.domain.Ids.TenantId;
import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ApprovedCheckoutRulesTest {
    static CheckoutRules fixture(JdbcTemplate db,String service,String refund,String digest) {
        return new CheckoutRules(db,new org.springframework.mock.env.MockEnvironment()
                .withProperty("lynx.ad.billing.personal-service-terms",service)
                .withProperty("lynx.ad.billing.personal-refund-terms",refund)
                .withProperty("lynx.ad.billing.personal-rules-digest",digest));
    }

    // Exercise the actual production profile and @Value binding, but never connect to a payment system.
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1"));
    private final ApplicationContextRunner config = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withPropertyValues("spring.profiles.active=prod")
            .withBean(JdbcTemplate.class, () -> db)
            .withBean(CheckoutRules.class);

    @Test void packagedApprovalCoversPurchasesRenewalsUpgradesAndTopUps() {
        config.run(context -> {
            var rules = context.getBean(CheckoutRules.class);
            var published = rules.published();
            assertEquals("subscription-terms-v4.4-p", published.version());
            assertEquals("19a639a6d2f207c7e0081fa4005107ecd0a37888123952d6856497df4bf10070", published.digest());
            assertEquals(PurchaseOffers.digest(String.join("\n", published.version(), published.service(), published.refund())), published.digest());
            assertTrue(published.service().startsWith("# 拾个向付费服务协议\n\n发布日期：2026年12月29日"));
            assertTrue(published.refund().startsWith("# 拾个向订阅与退款规则\n\n发布日期：2026年12月29日"));
            assertNull(published.points());
            assertTrue(published.service().contains("第十一条 积分性质、取得与购买价格"));
            assertTrue(published.refund().contains("您须选择保留账户"));
            assertTrue(published.refund().contains("未开始的已付完整服务月"));
            assertTrue(published.service().contains("暂不提供团队协作套餐"));
            assertTrue(published.refund().contains("暂不提供团队协作"));
            var accepted = published.version() + ":" + published.digest();
            db.execute("""
                    CREATE TABLE billing_contract_quote (tenant_id VARCHAR, id VARCHAR, buyer_id VARCHAR,
                        sku_json VARCHAR, term VARCHAR, action VARCHAR, bonus_points BIGINT, source_fingerprint VARCHAR)
                    """);
            db.execute("""
                    CREATE TABLE workspace_point_order (tenant_id VARCHAR, order_id VARCHAR, sku VARCHAR,
                        points BIGINT, validity_months INT, terms_version VARCHAR)
                    """);
            for (String action : List.of("START","NEXT","UPGRADE","TOPUP")) {
                boolean topUp = action.equals("TOPUP");
                if (topUp) {
                    db.update("INSERT INTO workspace_point_order VALUES ('tenant',?,'TOPUP_360_V41',28800,12,?)",
                            action, published.version());
                } else {
                    db.update("INSERT INTO billing_contract_quote VALUES ('tenant',?,'buyer',?,'MONTH',?,0,'source')",
                            action, "{\"termsVersion\":\""+published.version()+"\"}", action);
                }
                var type = topUp ? OrderType.POINT_RECHARGE : action.equals("UPGRADE") ? OrderType.UPGRADE : OrderType.FIRST_SUBSCRIBE;
                var order = order(action, type, PlanCode.P2);
                assertThrows(BizException.class, () -> rules.evidence(order, PaymentCommandService.CASHIER_AGREEMENT));
                assertThrows(BizException.class, () -> rules.evidence(order, published.version() + ":outdated"));
                var evidence = rules.evidence(order, accepted);
                assertEquals(published.digest(), evidence.rules());
                assertTrue(evidence.quote().matches("[0-9a-f]{64}"));
                // A pending order created before the cut-over still requires its original documents.
                String v43 = "subscription-terms-v4.3-p";
                if (topUp) db.update("UPDATE workspace_point_order SET terms_version=? WHERE order_id=?",v43,action);
                else db.update("UPDATE billing_contract_quote SET sku_json=? WHERE id=?","{\"termsVersion\":\""+v43+"\"}",action);
                var threeDocs = rules.forOrder(order);
                assertEquals("7d8e85fcd50eade7b32fe283274b18863a4e55e7537dd974aca1d3f76d092a2c",threeDocs.digest());
                assertTrue(threeDocs.points().contains("不预扣、不冻结"));
                assertTrue(threeDocs.points().contains("下次充值先抵欠分"));
                assertFalse(threeDocs.points().contains("最多扣至 0"));
                assertTrue(threeDocs.points().contains("任务积分以确认的报价为准。"));
                assertTrue(threeDocs.points().contains("已确认的最高扣分额不会事后上调"));
                assertFalse(threeDocs.points().matches("(?s).*(团队|成员|跨系列|管理员).*"));
                for (var internal : List.of("每秒", "每张", "向上取整", "720p", "换算口径"))
                    assertFalse(threeDocs.points().contains(internal));
                assertThrows(BizException.class, () -> rules.evidence(order,accepted));
                assertEquals(threeDocs.digest(),rules.evidence(order,v43+":"+threeDocs.digest()).rules());
                String v42 = "subscription-terms-v4.2-p";
                if (topUp) db.update("UPDATE workspace_point_order SET terms_version=? WHERE order_id=?",v42,action);
                else db.update("UPDATE billing_contract_quote SET sku_json=? WHERE id=?","{\"termsVersion\":\""+v42+"\"}",action);
                var prior = rules.forOrder(order);
                assertEquals("2bbff83251f23593aa3e574ae21e3f587da3bdbc50634b45f460df1edb8f5f27",prior.digest());
                assertEquals(threeDocs.points(),prior.points());
                assertTrue(prior.refund().contains("保留的千川账户"));
                assertThrows(BizException.class, () -> rules.evidence(order,accepted));
                assertEquals(prior.digest(),rules.evidence(order,v42+":"+prior.digest()).rules());
                String personal = ContractCatalog.PERSONAL_TERMS;
                if (topUp) db.update("UPDATE workspace_point_order SET terms_version=? WHERE order_id=?",personal,action);
                else db.update("UPDATE billing_contract_quote SET sku_json=? WHERE id=?","{\"termsVersion\":\""+personal+"\"}",action);
                var original = rules.forOrder(order);
                assertEquals("558d2699383dcb01adf9d54552f7dee114bcbcb1a7bdcdc84745733c5f8f7132",original.digest());
                assertTrue(original.refund().contains("保留的广告账户和客户空间"));
                assertThrows(BizException.class, () -> rules.evidence(order,accepted));
                String old = ContractCatalog.PREVIOUS_TERMS_VERSION;
                if (topUp) db.update("UPDATE workspace_point_order SET terms_version=? WHERE order_id=?",old,action);
                else db.update("UPDATE billing_contract_quote SET sku_json=? WHERE id=?","{\"termsVersion\":\""+old+"\"}",action);
                var previous = rules.forOrder(order);
                assertEquals(old,previous.version());
                assertEquals("3f2c8b753249ba74c53eac7d75a7a153822841124ba10f6b80605f643be974a7",previous.digest());
                assertTrue(previous.refund().contains("团队标准版"));
                assertThrows(BizException.class, () -> rules.evidence(order,accepted));
                assertEquals(previous.digest(),rules.evidence(order,old+":"+previous.digest()).rules());
                if (topUp) db.update("UPDATE workspace_point_order SET terms_version='unknown' WHERE order_id=?",action);
                else db.update("UPDATE billing_contract_quote SET sku_json='{}' WHERE id=?",action);
                assertThrows(BizException.class, () -> rules.forOrder(order));
                assertThrows(BizException.class, () -> rules.evidence(order,PaymentCommandService.CASHIER_AGREEMENT));
            }
            var legacy = order("legacy", OrderType.FIRST_SUBSCRIBE, PlanCode.BASIC);
            assertNull(rules.evidence(legacy, PaymentCommandService.CASHIER_AGREEMENT).rules());
        });
    }

    private static BillingOrder order(String id, OrderType type, PlanCode plan) {
        return new BillingOrder(id, new TenantId("tenant"), plan, null, type, OrderStatus.PENDING_PAY,
                36000, 36000, null, Instant.now(), null);
    }

    @Test void legacyPointsAreRequiredOnlyForThreeDocumentOrders() {
        config.withPropertyValues("lynx.ad.billing.personal-point-terms=").run(context -> {
            var rules = context.getBean(CheckoutRules.class);
            assertNotNull(rules.published().digest());
            db.execute("""
                    CREATE TABLE workspace_point_order (tenant_id VARCHAR, order_id VARCHAR, sku VARCHAR,
                        points BIGINT, validity_months INT, terms_version VARCHAR)
                    """);
            db.update("INSERT INTO workspace_point_order VALUES ('tenant','old','TOPUP_360_V41',28800,12,?)",
                    ContractCatalog.V43_PERSONAL_TERMS);
            var old = order("old", OrderType.POINT_RECHARGE, PlanCode.P2);
            assertNull(rules.forOrder(old).digest());
            assertThrows(BizException.class, () -> rules.evidence(old, PaymentCommandService.CASHIER_AGREEMENT));
        });
    }

    @Test void unapprovedOverridesDoNotPublishAnyTerms() {
        for (String override : List.of("personal-rules-digest=3c70b72bb395b82c7116ddbb95f9d5968e2e3ff045992179d85affa68f509fcd", "personal-service-terms=unapproved", "personal-refund-terms=", "personal-rules-digest=")) {
            config.withPropertyValues("lynx.ad.billing." + override).run(context ->
                    assertNull(context.getBean(CheckoutRules.class).published().digest()));
        }
    }
}
