-- New execution facts only; no migration or backfill of existing orders or point wallets.
CREATE TABLE billing_approved_refund (
 review_id VARCHAR(36) PRIMARY KEY, refund_id VARCHAR(36) NOT NULL UNIQUE,
 tenant_id VARCHAR(36) NOT NULL, order_id VARCHAR(36) NOT NULL, payment_id VARCHAR(36) NOT NULL,
 active_payment_id VARCHAR(36) UNIQUE, channel VARCHAR(16) NOT NULL, trade_no VARCHAR(64) NOT NULL,
 kind VARCHAR(24) NOT NULL, original_fen INT NOT NULL, amount_fen INT NOT NULL,
 preflight_fen INT NOT NULL, points NUMERIC(20,4), batch_id VARCHAR(36), cutoff_at TIMESTAMP(3),
 status VARCHAR(16) NOT NULL, attempt INT NOT NULL DEFAULT 0, due_at TIMESTAMP(3),
 actor_id VARCHAR(36) NOT NULL, created_at TIMESTAMP(3) NOT NULL, refunded_at TIMESTAMP(3),
 provider_reference VARCHAR(64), detail VARCHAR(240),
 CHECK(amount_fen>0 AND original_fen>=amount_fen AND preflight_fen>=amount_fen),
 FOREIGN KEY(review_id) REFERENCES billing_refund_review(id)
);
CREATE INDEX idx_approved_refund_due ON billing_approved_refund(status,due_at);
CREATE INDEX idx_approved_refund_order ON billing_approved_refund(tenant_id,order_id);
CREATE INDEX idx_approved_refund_payment ON billing_approved_refund(payment_id,status);

-- Test-mode provider state, intentionally separate from an application payout record.
CREATE TABLE billing_mock_refund_provider (
 refund_id VARCHAR(36) PRIMARY KEY, payment_id VARCHAR(36) NOT NULL, trade_no VARCHAR(64) NOT NULL,
 original_fen INT NOT NULL, amount_fen INT NOT NULL,
 CHECK(amount_fen>0 AND original_fen>=amount_fen)
);
CREATE INDEX idx_mock_refund_payment ON billing_mock_refund_provider(payment_id);
