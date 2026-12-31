CREATE TABLE creative_studio_order (
    job_id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    binding_id VARCHAR(128) NOT NULL,
    product_id VARCHAR(128) NOT NULL,
    approval VARCHAR(32) NOT NULL UNIQUE,
    payload TEXT NOT NULL,
    points INTEGER NOT NULL,
    phase VARCHAR(24) NOT NULL,
    next_check BIGINT NOT NULL DEFAULT 0,
    video_asset VARCHAR(64),
    cover_asset VARCHAR(64),
    title VARCHAR(200) NOT NULL
);
CREATE INDEX studio_pending ON creative_studio_order(phase,next_check);
CREATE UNIQUE INDEX studio_asset ON creative_studio_order(tenant_id, video_asset);
