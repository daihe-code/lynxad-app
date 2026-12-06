ALTER TABLE workspace_generation_charge ADD COLUMN usage_pending_json TEXT;
ALTER TABLE workspace_generation_charge ADD COLUMN usage_retry_at TIMESTAMP(3) WITH TIME ZONE;
CREATE INDEX idx_generation_usage_retry ON workspace_generation_charge(usage_retry_at);
