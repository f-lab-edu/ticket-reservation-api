ALTER TABLE performance ADD COLUMN total_quantity INT NOT NULL DEFAULT 0 AFTER price;

UPDATE performance p
JOIN performance_stock s ON s.performance_id = p.id
SET p.total_quantity = s.total_quantity;

ALTER TABLE performance ALTER COLUMN total_quantity DROP DEFAULT;

DROP TABLE performance_stock;
