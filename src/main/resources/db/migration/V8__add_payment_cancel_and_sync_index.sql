ALTER TABLE payment
    ADD COLUMN canceled_at DATETIME(6) NULL AFTER completed_at;

CREATE INDEX idx_payment_status_requested_at
    ON payment (status, requested_at);
