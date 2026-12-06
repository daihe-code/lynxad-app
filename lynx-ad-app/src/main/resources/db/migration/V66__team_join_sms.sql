CREATE TABLE workspace_team_join_code (
    id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(36) NOT NULL,
    actor_user_id VARCHAR(36) NOT NULL,
    actor_membership_id VARCHAR(64) NOT NULL,
    actor_permission_version BIGINT NOT NULL,
    phone VARCHAR(32) NOT NULL,
    target_role VARCHAR(16) NOT NULL,
    code_hash VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_team_join_phone_date ON workspace_team_join_code(phone,created_at);
CREATE INDEX idx_team_join_actor_date ON workspace_team_join_code(actor_user_id,created_at);
UPDATE workspace_child_invite SET status='REVOKED' WHERE status='PENDING';
