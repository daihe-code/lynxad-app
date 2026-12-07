-- Exact effects approved separately from execution; an old approval without a plan is not executable.
ALTER TABLE billing_support_event ADD COLUMN compensation_snapshot VARCHAR(1000);
CREATE TABLE billing_support_compensation (
 case_id VARCHAR(36) PRIMARY KEY, tenant_id VARCHAR(36) NOT NULL, order_id VARCHAR(36) NOT NULL,
 effect VARCHAR(24) NOT NULL, target_id VARCHAR(36) NOT NULL, task_key VARCHAR(128),
 points DECIMAL(20,4), before_end TIMESTAMP(3) NULL, after_end TIMESTAMP(3) NULL,
 incident_from TIMESTAMP(3) NULL, incident_to TIMESTAMP(3) NULL,
 status VARCHAR(16) NOT NULL, created_at TIMESTAMP(3) NOT NULL,
 executed_at TIMESTAMP(3) NULL, executed_by VARCHAR(36),
 FOREIGN KEY(case_id) REFERENCES billing_support_case(id)
);
CREATE INDEX idx_support_comp_effect ON billing_support_compensation(tenant_id,target_id,incident_from);
