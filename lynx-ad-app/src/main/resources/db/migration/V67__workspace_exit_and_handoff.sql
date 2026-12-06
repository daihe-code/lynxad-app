ALTER TABLE tenant_member ADD COLUMN voluntarily_left_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE ad_account_binding ADD COLUMN reusable_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE ad_account_binding ADD COLUMN handoff_membership_id VARCHAR(64);
CREATE INDEX idx_binding_reusable ON ad_account_binding(status, reusable_at);
ALTER TABLE oauth_account ADD COLUMN binding_slot VARCHAR(36) NOT NULL DEFAULT 'CURRENT';
ALTER TABLE oauth_account DROP CONSTRAINT oauth_account_tenant_id_platform_advertiser_id_key;
ALTER TABLE oauth_account ADD CONSTRAINT uk_oauth_account_slot UNIQUE (tenant_id, platform, advertiser_id, binding_slot);
ALTER TABLE oauth_authorization_session ADD COLUMN handoff_binding_id VARCHAR(36);

CREATE TABLE workspace_owner_transfer (
    id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(36) NOT NULL,
    owner_membership_id VARCHAR(64) NOT NULL,
    owner_version BIGINT NOT NULL,
    recipient_membership_id VARCHAR(64) NOT NULL,
    recipient_version BIGINT NOT NULL,
    code_hash VARCHAR(128),
    attempts INT NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_owner_transfer_tenant ON workspace_owner_transfer(tenant_id,status);
