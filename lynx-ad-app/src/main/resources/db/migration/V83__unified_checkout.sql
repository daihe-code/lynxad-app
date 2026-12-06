CREATE TABLE billing_checkout (
 order_id VARCHAR(36) PRIMARY KEY REFERENCES billing_order(id),
 tenant_id VARCHAR(36) NOT NULL REFERENCES sys_tenant(id),
 payment_id VARCHAR(36) NOT NULL UNIQUE REFERENCES billing_payment(id),
 actor_user_id VARCHAR(36) NOT NULL,
 agreement_version VARCHAR(32) NOT NULL,
 amount_fen INT NOT NULL CHECK(amount_fen>0),
 mode VARCHAR(16) NOT NULL,
 accepted_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
 expires_at TIMESTAMP(3) WITH TIME ZONE,
 code_url TEXT,
 code_issued_at TIMESTAMP(3) WITH TIME ZONE
);
