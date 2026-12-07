ALTER TABLE billing_support_redo_run ADD COLUMN dispatched_at TIMESTAMP(3);
ALTER TABLE billing_support_redo_run ADD COLUMN check_started_at TIMESTAMP(3);
ALTER TABLE billing_support_redo_run ADD COLUMN checked_at TIMESTAMP(3);
ALTER TABLE billing_support_redo_run ADD COLUMN check_result VARCHAR(24);
ALTER TABLE billing_support_redo_run ADD COLUMN check_revision_id VARCHAR(128);
ALTER TABLE billing_support_redo_run ADD COLUMN delivery_verified_at TIMESTAMP(3);
