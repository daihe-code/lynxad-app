-- Keep the stricter, fully evaluated time and its continuity marker intact.
ALTER TABLE optimization_rule_day ADD COLUMN monitored_seconds BIGINT NOT NULL DEFAULT 0;
ALTER TABLE optimization_rule_day ADD COLUMN last_monitored BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE optimization_rule_day SET monitored_seconds=effective_seconds, last_monitored=last_eligible;
