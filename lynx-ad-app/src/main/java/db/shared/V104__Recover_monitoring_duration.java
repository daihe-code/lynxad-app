package db.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.util.HashMap;
import java.util.Map;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Reconstruct only provable spend checks from the retained outbox. Never replay an ad action. */
public class V104__Recover_monitoring_duration extends BaseJavaMigration {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final ObjectMapper JSON = new ObjectMapper();
    private record Day(String tenant, String plan, String date) {}
    private record Check(Day day, long version, Instant at, Instant checked, String restart, boolean interrupted) {
        long secondsAfter(Check prior) {
            if (prior == null || interrupted || !day.equals(prior.day) || version != prior.version
                    || !restart.equals(prior.restart) || !checked.isAfter(prior.checked)
                    || !at.isAfter(prior.at) || at.isAfter(prior.at.plusSeconds(90))) return 0;
            return Duration.between(prior.at, at).getSeconds();
        }
    }

    @Override public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        Map<Day, Long> totals = new HashMap<>();
        // Read every completed observation in order: filtering failed checks out here could bridge a pause.
        try (var query = connection.prepareStatement("""
                SELECT o.tenant_id,o.plan_id,o.policy_version,o.payload_json
                FROM optimization_outbox o WHERE o.status='SENT' AND EXISTS (
                    SELECT 1 FROM optimization_rule_day d WHERE d.tenant_id=o.tenant_id AND d.plan_id=o.plan_id)
                ORDER BY o.tenant_id,o.plan_id,o.created_at,o.id
                """)) {
            query.setFetchSize(connection.getMetaData().getDatabaseProductName().contains("MySQL") ? Integer.MIN_VALUE : 128);
            try (var rows = query.executeQuery()) {
                Check previous = null;
                while (rows.next()) {
                    var current = check(rows.getString(1), rows.getString(2), rows.getLong(3), rows.getString(4));
                    if (current != null) {
                        long seconds = current.secondsAfter(previous);
                        if (seconds > 0) totals.merge(current.day, seconds, Long::sum);
                    }
                    previous = current;
                }
            }
        }
        // The old fully evaluated intervals can overlap spend monitoring. Never add the two totals.
        try (var update = connection.prepareStatement("""
                UPDATE optimization_rule_day SET monitored_seconds=GREATEST(monitored_seconds,?)
                WHERE tenant_id=? AND plan_id=? AND day_key=?
                """)) {
            for (var entry : totals.entrySet()) {
                var day = entry.getKey();
                update.setLong(1, entry.getValue());
                update.setString(2, day.tenant);
                update.setString(3, day.plan);
                update.setString(4, day.date);
                update.addBatch();
            }
            if (!totals.isEmpty()) update.executeBatch();
        }
    }

    private static Check check(String tenant, String plan, long version, String payload) {
        try {
            var data = JSON.readTree(payload);
            // Basic-only patrols omit execution_pending and observations. Neither they nor write holds count.
            if (!"DELIVERING".equals(data.path("plan_status").asText()) || !data.path("complete").asBoolean()
                    || data.path("basic_only").asBoolean() || data.path("write_review_required").asBoolean()
                    || data.path("execution_pending").asBoolean(true) || !data.path("observations").isArray()
                    || new BigDecimal(data.path("daily_spend").asText()).signum() < 0) return null;
            var at = OffsetDateTime.parse(data.path("observed_at").asText()).toInstant();
            var checked = Instant.parse(data.path("plan_checked_at").asText());
            var fetched = Instant.parse(data.path("fetched_at").asText());
            var date = at.atZone(ZONE).toLocalDate();
            if (!date.toString().equals(data.path("daily_spend_date").asText())
                    || !date.equals(fetched.atZone(ZONE).toLocalDate())
                    || fetched.isBefore(at.minusSeconds(120)) || fetched.isAfter(at.plusSeconds(30))) return null;
            return new Check(new Day(tenant, plan, date.toString()), version, at, checked,
                    data.path("optimization_restarted_at").asText(""), data.path("observation_interrupted").asBoolean());
        } catch (IOException | DateTimeException | NumberFormatException invalid) {
            return null; // Missing or malformed evidence breaks continuity.
        }
    }
}
