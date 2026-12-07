ALTER TABLE billing_recon_run ADD COLUMN requested_at TIMESTAMP(3);
ALTER TABLE billing_recon_run ADD COLUMN requested_by VARCHAR(36);
CREATE INDEX idx_recon_manual ON billing_recon_run(status,requested_at);
