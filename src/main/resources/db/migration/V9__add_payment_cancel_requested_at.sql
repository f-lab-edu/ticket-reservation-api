ALTER TABLE payment
    ADD COLUMN cancel_requested_at DATETIME(6) NULL AFTER completed_at;

UPDATE payment
SET cancel_requested_at = completed_at
WHERE status IN ('CANCEL_REQUESTED', 'CANCELED');
