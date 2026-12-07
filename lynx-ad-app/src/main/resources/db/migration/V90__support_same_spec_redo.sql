ALTER TABLE billing_support_compensation ADD COLUMN redo_spec_json TEXT;
CREATE TABLE billing_support_redo_run (
 case_id VARCHAR(36) PRIMARY KEY, request_id VARCHAR(36) NOT NULL UNIQUE,
 status VARCHAR(16) NOT NULL, revision_id VARCHAR(128), material_id VARCHAR(128),
 updated_at TIMESTAMP(3) NOT NULL,
 FOREIGN KEY(case_id) REFERENCES billing_support_compensation(case_id)
);
