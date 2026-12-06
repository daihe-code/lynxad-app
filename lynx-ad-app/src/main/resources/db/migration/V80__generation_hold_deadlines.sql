ALTER TABLE point_reservation ADD COLUMN reconciliation_started_at TIMESTAMP(3) WITH TIME ZONE;
ALTER TABLE point_reservation ADD COLUMN settlement_timed_out_at TIMESTAMP(3) WITH TIME ZONE;
CREATE INDEX idx_point_reservation_deadline ON point_reservation(status,created_at,id);
