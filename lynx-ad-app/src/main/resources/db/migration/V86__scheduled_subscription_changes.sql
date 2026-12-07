-- A future change does not modify current entitlements or the original payment receipt.
ALTER TABLE billing_contract_quote ADD COLUMN retention_json TEXT;
CREATE TABLE billing_scheduled_cancellation (
 order_id VARCHAR(36) PRIMARY KEY, tenant_id VARCHAR(36) NOT NULL, requested_by VARCHAR(36) NOT NULL,
 review_id VARCHAR(36) NOT NULL UNIQUE, requested_at TIMESTAMP(3) NOT NULL
);
CREATE INDEX idx_scheduled_cancel_tenant ON billing_scheduled_cancellation(tenant_id,requested_at);
