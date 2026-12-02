ALTER TABLE point_wallet ADD COLUMN debt NUMERIC(20,4) NOT NULL DEFAULT 0 CHECK(debt>=0);

-- NULL preserves existing holds, where the quoted and funded amounts are identical.
ALTER TABLE point_reservation ADD COLUMN funded_amount NUMERIC(20,4);
ALTER TABLE point_reservation ADD COLUMN admission_key VARCHAR(128);
ALTER TABLE point_reservation ADD CONSTRAINT chk_point_reservation_funded CHECK(
  (funded_amount IS NULL AND admission_key IS NULL) OR
  (funded_amount IS NOT NULL AND admission_key IS NOT NULL AND funded_amount>=0 AND funded_amount<=amount)
);

-- Planning checks only earmark an estimate; no wallet or ledger change precedes the storyboard.
CREATE TABLE workspace_generation_admission (
  tenant_id VARCHAR(36) NOT NULL,
  admission_key VARCHAR(128) NOT NULL,
  amount NUMERIC(20,4) NOT NULL,
  PRIMARY KEY(tenant_id,admission_key),
  CHECK(amount>0),
  FOREIGN KEY(tenant_id) REFERENCES point_wallet(tenant_id)
);
