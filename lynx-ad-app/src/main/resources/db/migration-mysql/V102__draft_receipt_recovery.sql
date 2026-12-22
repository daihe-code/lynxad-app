-- Only enqueue idle drafts. The worker validates each material and its account again.
CREATE INDEX idx_creation_receipt_poll ON delivery_creation(work_pending,lease_until,plan_id);
UPDATE delivery_creation SET work_pending=2
WHERE work_pending=0 AND state_json LIKE '%"excludedFromDelivery":true%'
  AND state_json LIKE '%"failureStage":"SYNC"%'
  AND EXISTS (SELECT 1 FROM ad_plan p WHERE p.tenant_id=delivery_creation.tenant_id
              AND p.id=delivery_creation.plan_id AND p.status='DRAFT');
