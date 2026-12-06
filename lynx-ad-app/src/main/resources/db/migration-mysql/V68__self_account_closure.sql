CREATE TABLE account_closure (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL REFERENCES sys_user(id),
    scope_revision VARCHAR(64) NOT NULL,
    session_version BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL,
    code_hash VARCHAR(128),
    code_expires_at DATETIME(3),
    send_nonce VARCHAR(36),
    attempts INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL
);
CREATE INDEX idx_account_closure_user ON account_closure(user_id, created_at);

CREATE TABLE account_closure_sms_send (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL REFERENCES sys_user(id),
    sent_at DATETIME(3) NOT NULL
);
CREATE INDEX idx_account_closure_sms_send ON account_closure_sms_send(user_id, sent_at);

CREATE TABLE account_closure_approval (
    request_id VARCHAR(36) NOT NULL REFERENCES account_closure(id),
    tenant_id VARCHAR(36) NOT NULL REFERENCES sys_tenant(id),
    owner_only BOOLEAN NOT NULL,
    status VARCHAR(16) NOT NULL,
    approver_user_id VARCHAR(36) REFERENCES sys_user(id),
    decided_at DATETIME(3),
    PRIMARY KEY (request_id, tenant_id)
);
CREATE INDEX idx_account_closure_approval_queue ON account_closure_approval(tenant_id, status);

CREATE TABLE account_closure_notice (
    id VARCHAR(36) PRIMARY KEY,
    request_id VARCHAR(36) NOT NULL REFERENCES account_closure(id),
    tenant_id VARCHAR(36) NOT NULL REFERENCES sys_tenant(id),
    recipient_user_id VARCHAR(36) NOT NULL REFERENCES sys_user(id),
    stage VARCHAR(16) NOT NULL,
    member_label VARCHAR(24) NOT NULL,
    sent_at DATETIME(3) NOT NULL,
    read_at DATETIME(3),
    UNIQUE (request_id, tenant_id, stage, recipient_user_id)
);
CREATE INDEX idx_account_closure_notice_recipient ON account_closure_notice(tenant_id, recipient_user_id, sent_at);
