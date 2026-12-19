CREATE TABLE point_workflow_consent (
    tenant_id VARCHAR(64) NOT NULL,
    workflow VARCHAR(32) NOT NULL,
    revision BIGINT NOT NULL,
    owner_id VARCHAR(64) NOT NULL,
    membership_id VARCHAR(64) NOT NULL,
    permission_version BIGINT NOT NULL,
    month_key VARCHAR(7) NOT NULL,
    limit_points BIGINT NOT NULL,
    tariff VARCHAR(80) NOT NULL,
    confirmed_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    PRIMARY KEY(tenant_id,workflow,revision),
    CHECK (limit_points>=0)
);
CREATE TABLE point_workflow_task (
    tenant_id VARCHAR(64) NOT NULL,
    task_key VARCHAR(128) NOT NULL,
    workflow VARCHAR(32) NOT NULL,
    month_key VARCHAR(7) NOT NULL,
    revision BIGINT NOT NULL,
    PRIMARY KEY(tenant_id,task_key)
);
CREATE INDEX ix_workflow_spend ON point_workflow_task(tenant_id,workflow,month_key);
CREATE TABLE point_supplier_usage (
    tenant_id VARCHAR(64) NOT NULL,
    task_key VARCHAR(128) NOT NULL,
    tariff_json TEXT NOT NULL,
    receipt_json TEXT NULL,
    provider_request VARCHAR(64) NULL UNIQUE,
    status VARCHAR(24) NOT NULL,
    updated_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
    PRIMARY KEY(tenant_id,task_key)
);
CREATE INDEX ix_supplier_usage_due ON point_supplier_usage(status,updated_at);
