CREATE TABLE ticket (
    id             BIGINT NOT NULL AUTO_INCREMENT,
    performance_id BIGINT NOT NULL,
    reservation_id BIGINT NULL,
    PRIMARY KEY (id),
    KEY idx_ticket_performance_reservation (performance_id, reservation_id),
    CONSTRAINT fk_ticket_performance FOREIGN KEY (performance_id) REFERENCES performance (id),
    CONSTRAINT fk_ticket_reservation FOREIGN KEY (reservation_id) REFERENCES reservation (id)
);

INSERT /*+ SET_VAR(cte_max_recursion_depth = 100000) */ INTO ticket (performance_id, reservation_id)
WITH RECURSIVE seq (n) AS (
    SELECT 1
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < (SELECT COALESCE(MAX(total_quantity), 0) FROM performance_stock)
),
holding AS (
    SELECT id,
           performance_id,
           SUM(quantity) OVER (PARTITION BY performance_id ORDER BY id) - quantity AS start_no,
           SUM(quantity) OVER (PARTITION BY performance_id ORDER BY id) AS end_no
    FROM reservation
    WHERE status IN ('PENDING_PAYMENT', 'PAYMENT_IN_PROGRESS', 'CONFIRMED')
)
SELECT s.performance_id, h.id
FROM performance_stock s
JOIN seq ON seq.n <= s.total_quantity
LEFT JOIN holding h
       ON h.performance_id = s.performance_id
      AND seq.n > h.start_no
      AND seq.n <= h.end_no
ORDER BY s.performance_id, seq.n;
