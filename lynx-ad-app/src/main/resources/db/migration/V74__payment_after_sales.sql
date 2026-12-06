-- Record new verified receipts independently of the delivery of points/entitlements.
-- Historical orders are intentionally not backfilled or replayed.
CREATE TABLE billing_payment_receipt (
 payment_id VARCHAR(36) PRIMARY KEY, tenant_id VARCHAR(36) NOT NULL, order_id VARCHAR(36) NOT NULL,
 primary_order_id VARCHAR(36) UNIQUE, channel VARCHAR(16) NOT NULL, trade_no VARCHAR(64) NOT NULL,
 amount_fen INT NOT NULL CHECK(amount_fen>0), kind VARCHAR(24) NOT NULL, status VARCHAR(24) NOT NULL,
 paid_at TIMESTAMP(3) NOT NULL, received_at TIMESTAMP(3) NOT NULL,
 next_check_at TIMESTAMP(3), refund_id VARCHAR(36) UNIQUE, refund_attempt INT NOT NULL DEFAULT 0,
 refund_requested_by VARCHAR(36), refund_requested_at TIMESTAMP(3),
 refunded_at TIMESTAMP(3), refund_reference VARCHAR(64),
 UNIQUE(channel,trade_no)
);
CREATE INDEX idx_receipt_tenant_order ON billing_payment_receipt(tenant_id,order_id);
CREATE INDEX idx_receipt_due ON billing_payment_receipt(status,next_check_at);
