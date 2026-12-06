-- Approval records are intentionally disconnected from the refund worker and point wallet.
CREATE TABLE billing_refund_review (
 id VARCHAR(36) PRIMARY KEY, tenant_id VARCHAR(36) NOT NULL, order_id VARCHAR(36) NOT NULL,
 payment_id VARCHAR(36) NOT NULL, active_order_id VARCHAR(36) UNIQUE, kind VARCHAR(24) NOT NULL,
 amount_fen INT NOT NULL CHECK(amount_fen>0), basis_digest VARCHAR(64) NOT NULL, snapshot_json TEXT NOT NULL,
 status VARCHAR(16) NOT NULL, requested_by VARCHAR(36) NOT NULL, request_note VARCHAR(300) NOT NULL,
 requested_at TIMESTAMP(3) NOT NULL, decided_by VARCHAR(36), decision_note VARCHAR(300), decided_at TIMESTAMP(3)
);
CREATE INDEX idx_refund_review_status ON billing_refund_review(status,requested_at,id);
CREATE INDEX idx_refund_review_order ON billing_refund_review(order_id,requested_at);
