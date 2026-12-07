-- Ticket and approval metadata only. No wallet, payment, or generation mutation.
CREATE TABLE billing_support_case (
 id VARCHAR(36) PRIMARY KEY, tenant_id VARCHAR(36) NOT NULL, order_id VARCHAR(36) NOT NULL,
 submitted_by VARCHAR(36) NOT NULL, request_id VARCHAR(36) NOT NULL, first_message VARCHAR(1000) NOT NULL,
 kind VARCHAR(24) NOT NULL, task_key VARCHAR(128),
 active_key VARCHAR(64) UNIQUE, approved_key VARCHAR(64) UNIQUE,
 status VARCHAR(24) NOT NULL, outcome VARCHAR(32), version BIGINT NOT NULL,
 proposed_by VARCHAR(36), created_at TIMESTAMP(3) NOT NULL, updated_at TIMESTAMP(3) NOT NULL,
 UNIQUE(tenant_id,request_id)
);
CREATE INDEX idx_support_tenant_order ON billing_support_case(tenant_id,order_id,created_at);
CREATE INDEX idx_support_status ON billing_support_case(status,updated_at);
CREATE TABLE billing_support_event (
 id VARCHAR(36) PRIMARY KEY, case_id VARCHAR(36) NOT NULL, case_version BIGINT NOT NULL,
 actor_id VARCHAR(36) NOT NULL, audience_actor VARCHAR(12) NOT NULL, action VARCHAR(32) NOT NULL,
 public_note VARCHAR(1000) NOT NULL, internal_note VARCHAR(1000), happened_at TIMESTAMP(3) NOT NULL,
 UNIQUE(case_id,case_version), FOREIGN KEY(case_id) REFERENCES billing_support_case(id)
);
