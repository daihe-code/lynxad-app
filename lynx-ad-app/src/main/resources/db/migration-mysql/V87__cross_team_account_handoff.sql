-- Ownership of one transfer per real account; history/credentials keep their original tenant.
CREATE TABLE workspace_cross_team_handoff (
 id VARCHAR(36) PRIMARY KEY, real_account_id VARCHAR(64) NOT NULL, active_account_id VARCHAR(64) UNIQUE,
 source_tenant_id VARCHAR(36) NOT NULL, source_binding_id VARCHAR(36) NOT NULL, source_binding_version BIGINT NOT NULL,
 source_owner_id VARCHAR(36) NOT NULL, source_member_id VARCHAR(64), source_user_id VARCHAR(36),
 target_tenant_id VARCHAR(36) NOT NULL, target_owner_id VARCHAR(36), recipient_id VARCHAR(64), recipient_user_id VARCHAR(36),
 target_binding_id VARCHAR(36), status VARCHAR(24) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL, expires_at TIMESTAMP(3) NOT NULL, source_confirmed_at TIMESTAMP(3) NULL, accepted_at TIMESTAMP(3) NULL,
 reusable_at TIMESTAMP(3) NULL, recipient_assigned_at TIMESTAMP(3) NULL, completed_at TIMESTAMP(3) NULL
);
CREATE INDEX idx_cross_handoff_source ON workspace_cross_team_handoff(source_tenant_id,created_at);
CREATE INDEX idx_cross_handoff_target ON workspace_cross_team_handoff(target_tenant_id,created_at);
CREATE INDEX idx_cross_handoff_binding ON workspace_cross_team_handoff(source_binding_id,target_tenant_id,status);
