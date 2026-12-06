-- Optional facts for the task report only. Do not rewrite any existing charges, ledger, or wallet amounts.
ALTER TABLE workspace_generation_charge ADD COLUMN report_submitted_at TIMESTAMP(3) WITH TIME ZONE;
ALTER TABLE workspace_generation_charge ADD COLUMN report_types VARCHAR(80);
ALTER TABLE workspace_generation_charge ADD COLUMN report_outcome VARCHAR(16);
CREATE INDEX idx_point_ledger_reservation ON point_ledger(tenant_id,reservation_id,event_type);
