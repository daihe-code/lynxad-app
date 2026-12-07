CREATE TABLE account_access_appeal_gate (id INT PRIMARY KEY);
INSERT INTO account_access_appeal_gate VALUES(1);
CREATE TABLE account_access_appeal (
 id VARCHAR(36) PRIMARY KEY, subject_id VARCHAR(36), masked_phone VARCHAR(24) NOT NULL,
 phone_key VARCHAR(64) NOT NULL, network_key VARCHAR(64) NOT NULL, receipt_digest VARCHAR(64) NOT NULL,
 purpose VARCHAR(20) NOT NULL, status VARCHAR(20) NOT NULL, version BIGINT NOT NULL,
 proposed_by VARCHAR(36), evidence_ref VARCHAR(80), decided_by VARCHAR(36),
 created_at TIMESTAMP(3) NOT NULL, updated_at TIMESTAMP(3) NOT NULL
);
CREATE INDEX idx_access_appeal_phone ON account_access_appeal(phone_key,created_at);
CREATE INDEX idx_access_appeal_network ON account_access_appeal(network_key,created_at);
CREATE INDEX idx_access_appeal_queue ON account_access_appeal(status,created_at);
