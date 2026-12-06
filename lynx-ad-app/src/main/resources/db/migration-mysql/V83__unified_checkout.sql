CREATE TABLE billing_checkout (
 order_id VARCHAR(36) PRIMARY KEY,
 tenant_id VARCHAR(36) NOT NULL,
 payment_id VARCHAR(36) NOT NULL UNIQUE,
 actor_user_id VARCHAR(36) NOT NULL,
 agreement_version VARCHAR(32) NOT NULL,
 amount_fen INT NOT NULL CHECK(amount_fen>0),
 mode VARCHAR(16) NOT NULL,
 accepted_at DATETIME(3) NOT NULL,
 expires_at DATETIME(3),
 code_url TEXT,
 code_issued_at DATETIME(3),
 FOREIGN KEY (order_id) REFERENCES billing_order(id),
 FOREIGN KEY (tenant_id) REFERENCES sys_tenant(id),
 FOREIGN KEY (payment_id) REFERENCES billing_payment(id)
);
