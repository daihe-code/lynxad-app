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
            assertEquals("subscription-terms-v4.1", published.version());
            assertEquals("3f2c8b753249ba74c53eac7d75a7a153822841124ba10f6b80605f643be974a7", published.digest());
            assertTrue(published.service().startsWith("拾个向付费服务协议\n"));
            assertTrue(published.refund().startsWith("拾个向订阅与退款规则\n"));
            assertTrue(published.points().contains("不预扣、不冻结"));
            assertTrue(published.points().contains("下次充值先抵欠分"));
            assertFalse(published.points().contains("最多扣至 0"));
            assertTrue(published.points().contains("任务积分以确认的报价为准。"));
            assertTrue(published.points().contains("已确认的最高扣分额不会事后上调"));
            for (var internal : List.of("每秒", "每张", "向上取整", "720p", "换算口径"))
                assertFalse(published.points().contains(internal));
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
                    db.update("INSERT INTO billing_contract_quote VALUES ('tenant',?,'buyer','{}','MONTH',?,0,'source')",
                            action, action);
                }
                var type = topUp ? OrderType.POINT_RECHARGE : action.equals("UPGRADE") ? OrderType.UPGRADE : OrderType.FIRST_SUBSCRIBE;
                var order = order(action, type, PlanCode.P2);
                assertThrows(BizException.class, () -> rules.evidence(order, PaymentCommandService.CASHIER_AGREEMENT));
                assertThrows(BizException.class, () -> rules.evidence(order, published.version() + ":outdated"));
                var evidence = rules.evidence(order, accepted);
                assertEquals(published.digest(), evidence.rules());
                assertTrue(evidence.quote().matches("[0-9a-f]{64}"));
            }
            var legacy = order("legacy", OrderType.FIRST_SUBSCRIBE, PlanCode.BASIC);
            assertNull(rules.evidence(legacy, PaymentCommandService.CASHIER_AGREEMENT).rules());
        });
    }

    private static BillingOrder order(String id, OrderType type, PlanCode plan) {
        return new BillingOrder(id, new TenantId("tenant"), plan, null, type, OrderStatus.PENDING_PAY,
                36000, 36000, null, Instant.now(), null);
    }

    @Test void unapprovedOverridesDoNotPublishAnyTerms() {
        for (String override : List.of("v41-rules-digest=3c70b72bb395b82c7116ddbb95f9d5968e2e3ff045992179d85affa68f509fcd", "point-terms=unapproved", "refund-terms=", "v41-rules-digest=")) {
            config.withPropertyValues("lynx.ad.billing." + override).run(context ->
                    assertNull(context.getBean(CheckoutRules.class).published().digest()));
        }
    }
}
