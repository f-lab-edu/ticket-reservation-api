ALTER TABLE payment
    ADD COLUMN next_sync_at DATETIME(6) NULL AFTER canceled_at;

UPDATE payment
SET next_sync_at = requested_at + INTERVAL 1 MINUTE
WHERE status = 'IN_PROGRESS';

UPDATE payment
SET next_sync_at = cancel_requested_at + INTERVAL 1 MINUTE
WHERE status = 'CANCEL_REQUESTED';

DROP INDEX idx_payment_status_requested_at ON payment;

CREATE INDEX idx_payment_status_next_sync_at
    ON payment (status, next_sync_at);
