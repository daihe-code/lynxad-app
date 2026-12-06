ALTER TABLE point_reservation ADD COLUMN reconciliation_started_at DATETIME(3);
ALTER TABLE point_reservation ADD COLUMN settlement_timed_out_at DATETIME(3);
CREATE INDEX idx_point_reservation_deadline ON point_reservation(status,created_at,id);
