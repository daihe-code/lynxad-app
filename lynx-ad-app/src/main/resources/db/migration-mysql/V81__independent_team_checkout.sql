ALTER TABLE sys_tenant ADD COLUMN workspace_kind VARCHAR(16);
ALTER TABLE billing_contract_quote ADD COLUMN new_team_owner_id VARCHAR(36);
ALTER TABLE billing_contract_quote ADD COLUMN new_team_name VARCHAR(128);
ALTER TABLE billing_contract_quote ADD COLUMN fulfilled_team_id VARCHAR(36);
ALTER TABLE billing_contract_quote ADD CONSTRAINT fk_contract_quote_fulfilled_team FOREIGN KEY(fulfilled_team_id) REFERENCES sys_tenant(id);
ALTER TABLE billing_contract_quote ADD CONSTRAINT uq_contract_quote_fulfilled_team UNIQUE(fulfilled_team_id);
