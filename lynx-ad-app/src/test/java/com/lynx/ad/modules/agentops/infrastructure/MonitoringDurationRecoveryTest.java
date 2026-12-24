package com.lynx.ad.modules.agentops.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class MonitoringDurationRecoveryTest {
    private final Instant start = Instant.parse("2026-12-23T08:47:15Z");
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings={"MySQL","PostgreSQL"})
    void onlyContinuousSpendChecksAreRecoveredOnce(String mode) {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:repair_"+UUID.randomUUID()+";MODE="+mode+";DB_CLOSE_DELAY=-1","sa","");
        var jdbc = new JdbcTemplate(ds);
        var path = "db/"+(mode.equals("MySQL")?"migration-mysql":"migration")+"/";
        new ResourceDatabasePopulator(new ClassPathResource(path+"V50__optimization_rule_details.sql")).execute(ds);
        jdbc.execute("""
            CREATE TABLE optimization_outbox(id INT PRIMARY KEY,tenant_id VARCHAR(64),plan_id VARCHAR(64),
              policy_version BIGINT,payload_json TEXT,status VARCHAR(20),created_at TIMESTAMP)
            """);
        for (var tenant : new String[]{"tenant","other"})
            jdbc.update("INSERT INTO optimization_rule_day(tenant_id,plan_id,day_key,effective_seconds) VALUES(?,?,?,?)",
                tenant,"plan","2026-12-23",tenant.equals("tenant")?0:500);
        new ResourceDatabasePopulator(new ClassPathResource(path+"V103__monitoring_duration.sql")).execute(ds);
        for(int i=0;i<=15;i++){
            var at=start.plusSeconds(i*65L);
            var data=json.createObjectNode().put("plan_status",i==2?"PAUSED":"DELIVERING")
                .put("observed_at",at.toString()).put("plan_checked_at",at.toString()).put("complete",true)
                .put("daily_spend","17.18").put("daily_spend_date","2026-12-23")
                .put("fetched_at",at.minusSeconds(i==7?121:0).toString())
                .put("execution_pending",i==9).put("observation_interrupted",i==5);
            data.putArray("observations");
            if(i==11)data.remove("execution_pending");
            if(i==13)data.put("write_review_required",true);
            jdbc.update("INSERT INTO optimization_outbox VALUES(?,?,?,?,?,?,?)",i,"tenant","plan",i<4?2:3,
                i==15?"bad json":data.toString(),i==6?"PENDING":"SENT",Timestamp.from(at));
        }
        var flyway=Flyway.configure().dataSource(ds).locations("classpath:db/shared")
            .baselineOnMigrate(true).baselineVersion("103").load();
        assertEquals(1,flyway.migrate().migrationsExecuted);
        assertEquals(0,flyway.migrate().migrationsExecuted);
        var metrics=new OptimizationRuleMetricsStore(jdbc);
        // Only checks 0 and 1 are consecutive eligible observations within the same rules.
        assertEquals(65,metrics.breakdown("tenant","plan",false).getFirst().monitoredSeconds());
        assertEquals(0,metrics.seconds("tenant","plan",false));
        assertEquals(500,metrics.breakdown("other","plan",false).getFirst().monitoredSeconds());
    }
}
