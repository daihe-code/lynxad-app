CREATE TABLE billing_plan_switch (
  quote_id VARCHAR(36) PRIMARY KEY,
  tenant_id VARCHAR(36) NOT NULL,
  source_id VARCHAR(36) NOT NULL,
  conversion_json TEXT NOT NULL,
  accepted_by VARCHAR(36),
  accepted_at DATETIME(3),
  agreement_version VARCHAR(32),
  rules_digest VARCHAR(64),
  quote_digest VARCHAR(64),
  FOREIGN KEY (quote_id) REFERENCES billing_contract_quote(id),
  FOREIGN KEY (source_id) REFERENCES billing_contract(id)
);
