-- A binding ID represents one attribution period. Reauthorization of the same claim is not a new period.
ALTER TABLE ad_account_binding ADD COLUMN usage_started_at TIMESTAMP(3) WITH TIME ZONE;
ALTER TABLE ad_account_binding ADD COLUMN usage_ended_at TIMESTAMP(3) WITH TIME ZONE;
UPDATE ad_account_binding SET usage_started_at=(SELECT a.authorized_at FROM oauth_account a WHERE a.id=ad_account_binding.id);
UPDATE ad_account_binding SET usage_ended_at=reusable_at - INTERVAL '24 hours' WHERE reusable_at IS NOT NULL
 AND status IN ('RELEASING','HANDOFF_PENDING','RELEASED');

-- Only validated daily measurements are retained. Never key history by advertiser ID alone.
CREATE TABLE ad_account_usage_day (
 tenant_id VARCHAR(36) NOT NULL, binding_id VARCHAR(36) NOT NULL, qc_plan_id VARCHAR(32) NOT NULL,
 report_date DATE NOT NULL, metric_template VARCHAR(8) NOT NULL, metrics_json TEXT NOT NULL, fetched_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
 PRIMARY KEY(tenant_id,binding_id,report_date,metric_template,qc_plan_id),
 FOREIGN KEY(binding_id) REFERENCES ad_account_binding(id)
);

CREATE TABLE ad_account_usage_hour (
 tenant_id VARCHAR(36) NOT NULL, binding_id VARCHAR(36) NOT NULL, qc_plan_id VARCHAR(32) NOT NULL,
 hour_start TIMESTAMP(3) WITH TIME ZONE NOT NULL, metrics_json TEXT NOT NULL, fetched_at TIMESTAMP(3) WITH TIME ZONE NOT NULL,
 PRIMARY KEY(tenant_id,binding_id,hour_start,qc_plan_id),
 FOREIGN KEY(binding_id) REFERENCES ad_account_binding(id)
);
