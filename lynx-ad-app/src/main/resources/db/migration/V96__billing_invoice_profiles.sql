CREATE TABLE billing_invoice_profile (
    id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    title VARCHAR(160) NOT NULL,
    tax_no VARCHAR(32) NOT NULL,
    email VARCHAR(254) NOT NULL,
    default_for VARCHAR(64) UNIQUE,
    revision INTEGER NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    deleted_at TIMESTAMP(3) WITH TIME ZONE NULL
);
CREATE INDEX ix_invoice_profile_tenant ON billing_invoice_profile(tenant_id,deleted_at);

CREATE TABLE billing_invoice_request (
    id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    order_id VARCHAR(64) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    request_key VARCHAR(64) NOT NULL,
    profile_id VARCHAR(36) NOT NULL,
    profile_revision INTEGER NOT NULL,
    kind VARCHAR(16) NOT NULL,
    title VARCHAR(160) NOT NULL,
    tax_no VARCHAR(32) NOT NULL,
    email VARCHAR(254) NOT NULL,
    amount_fen BIGINT NOT NULL,
    reversed_fen BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(24) NOT NULL,
    requested_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    UNIQUE(tenant_id,request_key),
    CHECK (amount_fen>0 AND reversed_fen>=0 AND reversed_fen<=amount_fen)
);
CREATE INDEX ix_invoice_order ON billing_invoice_request(tenant_id,order_id);

CREATE TABLE billing_invoice_audit (
    id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    subject_id VARCHAR(64) NOT NULL,
    operation VARCHAR(32) NOT NULL,
    occurred_at TIMESTAMP(3) WITH TIME ZONE NOT NULL
);
