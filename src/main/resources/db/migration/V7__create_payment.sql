CREATE TABLE payment (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    reservation_id BIGINT       NOT NULL,
    amount         BIGINT       NOT NULL,
    status         VARCHAR(20)  NOT NULL,
    failure_reason VARCHAR(255) NULL,
    requested_at   DATETIME(6)  NOT NULL,
    approved_at    DATETIME(6)  NULL,
    completed_at   DATETIME(6)  NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_payment_reservation FOREIGN KEY (reservation_id) REFERENCES reservation (id)
);
