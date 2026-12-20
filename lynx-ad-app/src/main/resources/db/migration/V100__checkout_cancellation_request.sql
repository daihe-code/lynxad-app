ALTER TABLE billing_order ADD COLUMN cancellation_requested_at TIMESTAMP WITH TIME ZONE NULL;
CREATE INDEX idx_billing_order_cancellation ON billing_order (status, cancellation_requested_at, id);
