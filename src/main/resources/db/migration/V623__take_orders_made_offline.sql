-- KAN-382: an order that a till took while it had no connection, and sent later.
--
-- placed_at is when the till took it and received_at when it arrived. The order keeps the prices
-- the guest was told. till_total is what the till showed, and menu_total what the menu asked for
-- the same things when the order arrived; price_differs flags the order for a manager.
ALTER TABLE orders
    ADD COLUMN till_order_id uuid,
    ADD COLUMN till_number text,
    ADD COLUMN received_at timestamptz,
    ADD COLUMN till_total numeric(12, 2),
    ADD COLUMN menu_total numeric(12, 2),
    ADD COLUMN price_differs boolean;

-- Every existing row passes these checks, so nothing is checked now.
ALTER TABLE orders ADD CONSTRAINT ck_orders_offline CHECK (
    num_nulls(till_order_id, till_number, received_at, till_total, menu_total, price_differs)
        IN (0, 6)
    AND (till_order_id IS NULL OR (channel = 'TILL' AND device_id IS NOT NULL))) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_offline_times
    CHECK (received_at >= placed_at) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_offline_totals
    CHECK (till_total >= 0 AND menu_total >= 0) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_till_number
    CHECK (length(btrim(till_number)) BETWEEN 1 AND 20) NOT VALID;

-- However often a till sends an order, it is taken once. No order has an id yet, so building the
-- index is one short scan.
CREATE UNIQUE INDEX uq_orders_tenant_id_till_order_id ON orders (tenant_id, till_order_id)
    WHERE till_order_id IS NOT NULL;
