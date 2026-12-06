-- Preserve opening balances and all existing orders, holds, and ledger entries.
-- Quiesce legacy wallet writers for cutover: they cannot maintain the new batch allocations.
CREATE TABLE point_batch (
 id VARCHAR(36) PRIMARY KEY, tenant_id VARCHAR(36) NOT NULL,
 source_key VARCHAR(160) NOT NULL, source_type VARCHAR(16) NOT NULL,
 issued NUMERIC(20,4) NOT NULL, available NUMERIC(20,4) NOT NULL,
 expired NUMERIC(20,4) NOT NULL DEFAULT 0, expires_at TIMESTAMP(3),
 UNIQUE(tenant_id,source_key),
 FOREIGN KEY(tenant_id) REFERENCES point_wallet(tenant_id),
 CHECK(issued>=0 AND available>=0 AND expired>=0)
);
CREATE INDEX idx_point_batch_tenant_expiry ON point_batch(tenant_id,expires_at);
CREATE INDEX idx_point_batch_due ON point_batch(expires_at,tenant_id);
INSERT INTO point_batch(id,tenant_id,source_key,source_type,issued,available)
 SELECT tenant_id,tenant_id,'legacy:opening','LEGACY',available,available FROM point_wallet WHERE available>0;

ALTER TABLE point_reservation ADD COLUMN lot_accounted BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE point_reservation ADD COLUMN open_debt NUMERIC(20,4) NOT NULL DEFAULT 0;
CREATE INDEX idx_point_reservation_debt ON point_reservation(tenant_id,open_debt);
CREATE TABLE point_batch_allocation (
 reservation_id VARCHAR(36) NOT NULL, batch_id VARCHAR(36) NOT NULL, spend_order INT NOT NULL,
 held NUMERIC(20,4) NOT NULL, charged NUMERIC(20,4) NOT NULL DEFAULT 0,
 expired_return NUMERIC(20,4) NOT NULL DEFAULT 0,
 PRIMARY KEY(reservation_id,batch_id),
 FOREIGN KEY(reservation_id) REFERENCES point_reservation(id),
 FOREIGN KEY(batch_id) REFERENCES point_batch(id),
 CHECK(held>=0 AND charged>=0 AND expired_return>=0)
);
ALTER TABLE point_ledger ADD COLUMN available_change NUMERIC(20,4);
-- Existing recharge orders had no recorded expiry. Only new orders opt in.
ALTER TABLE workspace_point_order ADD COLUMN validity_months INT;
