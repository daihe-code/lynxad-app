-- The default protects existing quotes and the entire previously paid term.
ALTER TABLE billing_contract_quote ADD COLUMN monthly_point_batches BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE billing_contract ADD COLUMN monthly_point_batches BOOLEAN NOT NULL DEFAULT FALSE;
