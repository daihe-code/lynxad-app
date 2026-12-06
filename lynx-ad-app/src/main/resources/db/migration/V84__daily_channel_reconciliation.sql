-- Only download/reconciliation progress; does not update billing, payments or wallet balances.
CREATE TABLE billing_recon_run (
 channel VARCHAR(16) NOT NULL, statement_day DATE NOT NULL,
 status VARCHAR(16) NOT NULL, attempts INTEGER NOT NULL,
 lease_token VARCHAR(36), lease_until TIMESTAMP(3), next_attempt_at TIMESTAMP(3),
 updated_at TIMESTAMP(3) NOT NULL, finished_at TIMESTAMP(3),
 artifact_sha256 VARCHAR(64), captures INTEGER, refunds INTEGER, limited_checks INTEGER, differences INTEGER, new_cases INTEGER,
 PRIMARY KEY(channel,statement_day)
);
CREATE INDEX idx_recon_case_order ON billing_recon_case(tenant_id,order_id,last_seen_at);
