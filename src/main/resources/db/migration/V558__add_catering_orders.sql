-- Catering orders (KAN-304). The local date a catering order is for, which marks it as catering and
-- counts it under the location's daily limit. NULL for an everyday order.
ALTER TABLE orders
    ADD COLUMN catering_date date,
    ADD CONSTRAINT ck_orders_catering_date
        CHECK (catering_date IS NULL OR requested_time IS NOT NULL);

CREATE INDEX ix_orders_tenant_id_location_id_catering_date
    ON orders (tenant_id, location_id, catering_date)
    WHERE catering_date IS NOT NULL;

-- A catering order may ask for more of one item than an everyday order's 50, which the API checks.
ALTER TABLE order_items
    DROP CONSTRAINT ck_order_items_quantity,
    ADD CONSTRAINT ck_order_items_quantity CHECK (quantity BETWEEN 1 AND 500);
