-- Operational metadata only; do not modify orders, payments, contracts or point ledgers.
ALTER TABLE billing_recon_run ADD COLUMN failure_reason VARCHAR(40);
ALTER TABLE billing_recon_case ADD COLUMN assignee_id VARCHAR(36);
ALTER TABLE billing_recon_case ADD COLUMN assigned_at TIMESTAMP(3) NULL;
ALTER TABLE billing_recon_case ADD COLUMN resolution VARCHAR(32);
CREATE INDEX idx_recon_case_assignee ON billing_recon_case(assignee_id,status,last_seen_at);
