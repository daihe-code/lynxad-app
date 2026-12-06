-- Only reconciliation metadata; leave all source facts untouched.
CREATE TABLE billing_recon_channel (channel VARCHAR(16) PRIMARY KEY);
INSERT INTO billing_recon_channel(channel) VALUES('MOCK'),('WECHAT'),('ALIPAY');

CREATE TABLE billing_recon_case (
 id VARCHAR(36) PRIMARY KEY, channel VARCHAR(16) NOT NULL, kind VARCHAR(16) NOT NULL,
 reference_no VARCHAR(64) NOT NULL, issue VARCHAR(40) NOT NULL,
 tenant_id VARCHAR(36), order_id VARCHAR(36), payment_id VARCHAR(36),
 statement_day DATE NOT NULL, source_label VARCHAR(100) NOT NULL, evidence TEXT NOT NULL,
 status VARCHAR(12) NOT NULL, version BIGINT NOT NULL DEFAULT 1, first_seen_at TIMESTAMP(3) NOT NULL, last_seen_at TIMESTAMP(3) NOT NULL,
 first_seen_by VARCHAR(36) NOT NULL, reviewed_by VARCHAR(36), reviewed_at TIMESTAMP(3), review_note VARCHAR(300),
 UNIQUE(channel,kind,reference_no,issue)
);
CREATE INDEX idx_billing_recon_status ON billing_recon_case(status,last_seen_at,id);
CREATE INDEX idx_recon_receipt_channel_day ON billing_payment_receipt(channel,paid_at);
CREATE INDEX idx_recon_payment_channel_day ON billing_payment(channel,status,completed_at);
