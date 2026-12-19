ALTER TABLE billing_invoice_request ADD COLUMN reconcile_at TIMESTAMP(3) WITH TIME ZONE NULL;
CREATE INDEX ix_invoice_due ON billing_invoice_request(status,reconcile_at);
CREATE TABLE billing_invoice_operation (
    id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    invoice_id VARCHAR(36) NOT NULL,
    operation VARCHAR(16) NOT NULL,
    amount_fen BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    channel_ref VARCHAR(128) NULL,
    document_no VARCHAR(64) NULL,
    created_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    CHECK (amount_fen>0)
);
CREATE INDEX ix_invoice_operations ON billing_invoice_operation(tenant_id,invoice_id,created_at);
