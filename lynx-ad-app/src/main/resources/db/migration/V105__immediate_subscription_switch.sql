-- Immutable conversion and the explicit consent for an entirely credit-funded switch.
-- No fake channel payment / receipt is created for a zero-cash order.
CREATE TABLE billing_plan_switch (
  quote_id VARCHAR(36) PRIMARY KEY REFERENCES billing_contract_quote(id),
  tenant_id VARCHAR(36) NOT NULL,
  source_id VARCHAR(36) NOT NULL REFERENCES billing_contract(id),
  conversion_json TEXT NOT NULL,
  accepted_by VARCHAR(36),
  accepted_at TIMESTAMP WITH TIME ZONE,
  agreement_version VARCHAR(32),
  rules_digest VARCHAR(64),
  quote_digest VARCHAR(64)
);
