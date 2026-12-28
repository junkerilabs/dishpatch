-- An operator working inside a restaurant (KAN-349) may cancel and refund its orders (KAN-350). Like
-- the audit log's actor, their id has no foreign key: they are not one of the restaurant's users.
-- Every existing row passes both checks, since its new column is empty, so nothing is checked now.
ALTER TABLE order_status_history ADD COLUMN changed_by_operator uuid;
ALTER TABLE order_status_history ADD CONSTRAINT ck_order_status_history_changed_by
    CHECK (changed_by IS NULL OR changed_by_operator IS NULL) NOT VALID;

ALTER TABLE refunds ADD COLUMN requested_by_operator uuid;
ALTER TABLE refunds DROP CONSTRAINT ck_refunds_requested_by;
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_requested_by
    CHECK (CASE WHEN source = 'DISHPATCH'
                THEN (requested_by IS NULL) <> (requested_by_operator IS NULL)
                ELSE requested_by IS NULL AND requested_by_operator IS NULL END) NOT VALID;
