-- Scheduled orders (KAN-301): when the kitchen starts an order for a later time, which is when its
-- ticket prints. NULL for an order for as soon as possible.
ALTER TABLE orders
    ADD COLUMN kitchen_at timestamptz,
    ADD CONSTRAINT ck_orders_kitchen_at CHECK (kitchen_at <= requested_time);

-- The staff list of upcoming orders reads one location's or every location's orders by time.
CREATE INDEX ix_orders_tenant_id_requested_time ON orders (tenant_id, requested_time, id)
    WHERE requested_time IS NOT NULL;
