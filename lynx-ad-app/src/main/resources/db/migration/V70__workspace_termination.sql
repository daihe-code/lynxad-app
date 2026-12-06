CREATE TABLE workspace_termination (
 id VARCHAR(36) PRIMARY KEY,
 tenant_id VARCHAR(36) NOT NULL UNIQUE,
 owner_user_id VARCHAR(36) NOT NULL,
 confirmed_name VARCHAR(128) NOT NULL,
 affected_members INT NOT NULL,
 status VARCHAR(20) NOT NULL,
 requested_at TIMESTAMPTZ NOT NULL,
 deadline_at TIMESTAMPTZ NOT NULL,
 stopped_at TIMESTAMPTZ,
 receipt_until TIMESTAMPTZ NOT NULL,
 reviewed_at TIMESTAMPTZ,
 review_reference VARCHAR(80)
);
CREATE INDEX idx_workspace_termination_work ON workspace_termination(status,requested_at);

CREATE TABLE workspace_termination_payment (
 order_id VARCHAR(36) PRIMARY KEY,
 tenant_id VARCHAR(36) NOT NULL,
 payment_id VARCHAR(64) NOT NULL,
 amount_fen INT NOT NULL,
 received_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_workspace_termination_payment_tenant ON workspace_termination_payment(tenant_id);
